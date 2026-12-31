#!/usr/bin/env python3
"""Verify or repack the canonical individual transparent birb PNG frames."""
import argparse
import hashlib
import io
import json
from pathlib import Path

from PIL import Image

ROOT = Path(__file__).resolve().parents[2]
SOURCE = ROOT / "art-source" / "birbs"
RUNTIME = ROOT / "office-app" / "public" / "art" / "birbs"
MANIFEST = RUNTIME / "manifest.json"


def visible_pixels(image):
    """Ignore RGB values under fully transparent pixels only."""
    rgba = bytearray(image.convert("RGBA").tobytes())
    for i in range(0, len(rgba), 4):
        if rgba[i + 3] == 0:
            rgba[i:i + 3] = b"\0\0\0"
    return bytes(rgba)


def sha256(data):
    return hashlib.sha256(data).hexdigest()


def source_frames(name, bird):
    folder = SOURCE / name
    expected = {f"pose-{int(pose):03d}.png" for pose in bird["frames"]}
    actual = {p.name for p in folder.glob("pose-*.png")}
    if actual != expected:
        raise ValueError(f"{name}: source PNGs do not match manifest IDs; move obsolete sources separately")
    result = {}
    for filename in sorted(expected):
        data = (folder / filename).read_bytes()
        with Image.open(io.BytesIO(data)) as source:
            if source.mode != "RGBA" or source.size != (256, 192):
                raise ValueError(f"{name}/{filename}: expected 256x192 transparent RGBA PNG")
        result[int(filename[5:-4])] = data
    return result


def reduced(data, width, height):
    with Image.open(io.BytesIO(data)) as source:
        return source.resize((width, height), Image.Resampling.NEAREST)


def slot_image(atlas, slot, cols, width, height):
    x, y = slot % cols * width, slot // cols * height
    return atlas.crop((x, y, x + width, y + height))


def verify(manifest):
    w, h, cols = (manifest[k] for k in ("frameWidth", "frameHeight", "columns"))
    portraits = Image.open(RUNTIME / "portraits.webp").convert("RGBA")
    total = 0
    for index, (name, bird) in enumerate(manifest["birds"].items()):
        frames = source_frames(name, bird)
        path = RUNTIME / bird["atlas"]
        if sha256(path.read_bytes()) != bird["sha256"]:
            raise ValueError(f"{name}: atlas file checksum mismatch")
        atlas = Image.open(path).convert("RGBA")
        if atlas.size != (bird["width"], bird["height"]):
            raise ValueError(f"{name}: atlas dimensions mismatch")
        for pose, data in frames.items():
            expected = reduced(data, w, h)
            actual = slot_image(atlas, bird["frames"][str(pose)], cols, w, h)
            if visible_pixels(actual) != visible_pixels(expected):
                raise ValueError(f"{name}: pose {pose} differs from source")
            total += 1
        idle = slot_image(atlas, bird["frames"]["8"], cols, w, h)
        if visible_pixels(idle) != visible_pixels(portraits.crop((index*w, 0, (index+1)*w, h))):
            raise ValueError(f"{name}: portrait differs from idle pose")
    print(f"Verified {total} original PNG poses and all runtime atlases/portraits.")


def rebuild(manifest, version):
    w, h, cols = (manifest[k] for k in ("frameWidth", "frameHeight", "columns"))
    portraits = Image.new("RGBA", (len(manifest["birds"]) * w, h))
    # Validate all original frames and finish every encoding before touching runtime files.
    all_sources = {name: source_frames(name, bird) for name, bird in manifest["birds"].items()}
    outputs = {}
    for index, (name, bird) in enumerate(manifest["birds"].items()):
        frames = all_sources[name]
        cells, slots, by_pixel = [], {}, {}
        for pose, data in sorted(frames.items()):
            image = reduced(data, w, h)
            pixels = visible_pixels(image)
            slot = by_pixel.get(pixels)
            if slot is None:
                slot = len(cells)
                by_pixel[pixels] = slot
                cells.append(image)
            slots[str(pose)] = slot
        atlas = Image.new("RGBA", (cols * w, ((len(cells)+cols-1)//cols)*h))
        for slot, cell in enumerate(cells):
            atlas.paste(cell, (slot % cols * w, slot // cols * h))
        output = RUNTIME / bird["atlas"]
        encoded = io.BytesIO()
        atlas.save(encoded, format="WEBP", lossless=True, method=6)
        outputs[output] = encoded.getvalue()
        bird.update(frames=slots, width=atlas.width, height=atlas.height, sha256=sha256(outputs[output]))
        portraits.paste(cells[slots["8"]], (index*w, 0))
    encoded = io.BytesIO()
    portraits.save(encoded, format="WEBP", lossless=True, method=6)
    outputs[RUNTIME / "portraits.webp"] = encoded.getvalue()
    manifest["version"] = version
    outputs[MANIFEST] = (json.dumps(manifest, separators=(",", ":")) + "\n").encode()
    for path, data in outputs.items():
        path.write_bytes(data)
    verify(manifest)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--rebuild", type=int, metavar="NEW_VERSION", help="repack edited sources, atlases and manifest")
    args = parser.parse_args()
    manifest = json.loads(MANIFEST.read_text())
    if args.rebuild is not None:
        if args.rebuild <= manifest["version"]:
            parser.error("NEW_VERSION must be greater than the current manifest version")
        rebuild(manifest, args.rebuild)
    else:
        verify(manifest)


if __name__ == "__main__":
    main()
