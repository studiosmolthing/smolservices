#!/usr/bin/env python3
"""Verify, extract, or repack the canonical transparent birb PNG frames."""
import argparse
import hashlib
import io
import json
from pathlib import Path
from zipfile import ZipFile, ZIP_DEFLATED, ZipInfo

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


def source_frames(name, bird, use_edits=False):
    folder = SOURCE / name
    expected = {f"pose-{int(pose):03d}.png" for pose in bird["frames"]}
    with ZipFile(folder / "poses.zip") as archive:
        archived = set(archive.namelist())
        if len(archive.namelist()) != len(archived) or not archived <= expected:
            raise ValueError(f"{name}: archive contains unexpected pose IDs; preserve obsolete sources separately")
        if not use_edits and archived != expected:
            raise ValueError(f"{name}: source archive does not match manifest pose IDs")
        result = {}
        for filename in sorted(expected):
            local = folder / filename
            if use_edits and local.exists():
                data = local.read_bytes()
            elif filename in archived:
                data = archive.read(filename)
            else:
                raise ValueError(f"{name}/{filename}: new pose PNG is missing")
            with Image.open(io.BytesIO(data)) as source:
                if source.mode != "RGBA" or source.size != (256, 192):
                    raise ValueError(f"{name}/{filename}: expected 256x192 transparent RGBA PNG")
            result[int(filename[5:-4])] = data
        return result


def unpack(name, frames):
    for pose, data in frames.items():
        path = SOURCE / name / f"pose-{pose:03d}.png"
        if path.exists() and path.read_bytes() != data:
            raise ValueError(f"{path}: not overwriting edited source")
        path.write_bytes(data)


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


def write_archive(name, frames):
    path = SOURCE / name / "poses.zip"
    with ZipFile(path, "w") as archive:
        for pose, data in sorted(frames.items()):
            info = ZipInfo(f"pose-{pose:03d}.png", date_time=(1980, 1, 1, 0, 0, 0))
            archive.writestr(info, data, compress_type=ZIP_DEFLATED, compresslevel=9)


def rebuild(manifest, version):
    w, h, cols = (manifest[k] for k in ("frameWidth", "frameHeight", "columns"))
    portraits = Image.new("RGBA", (len(manifest["birds"]) * w, h))
    for index, (name, bird) in enumerate(manifest["birds"].items()):
        frames = source_frames(name, bird, use_edits=True)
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
        atlas.save(output, lossless=True, method=6)
        bird.update(frames=slots, width=atlas.width, height=atlas.height, sha256=sha256(output.read_bytes()))
        portraits.paste(cells[slots["8"]], (index*w, 0))
        write_archive(name, frames)
    portraits.save(RUNTIME / "portraits.webp", lossless=True, method=6)
    manifest["version"] = version
    MANIFEST.write_text(json.dumps(manifest, separators=(",", ":")) + "\n")
    verify(manifest)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--unpack", action="store_true", help="extract individual editable PNG files without overwriting edits")
    mode.add_argument("--rebuild", type=int, metavar="NEW_VERSION", help="repack edited sources, atlases and manifest")
    args = parser.parse_args()
    manifest = json.loads(MANIFEST.read_text())
    if args.unpack:
        for name, bird in manifest["birds"].items():
            unpack(name, source_frames(name, bird))
    elif args.rebuild is not None:
        if args.rebuild <= manifest["version"]:
            parser.error("NEW_VERSION must be greater than the current manifest version")
        rebuild(manifest, args.rebuild)
    else:
        verify(manifest)


if __name__ == "__main__":
    main()
