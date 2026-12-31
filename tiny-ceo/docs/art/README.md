# Birb art and motion library

## Canonical artwork

- v12 approved eight birds × 19 motions.
- Individual 256 × 192 transparent PNG poses are inside each species' `art-source/birbs/<bird>/poses.zip`. The archives keep the Git diff manageable; unpack them when editing. Each numbered pose remains independently editable.
- `office-app/public/art/birbs/manifest.json` records source pose IDs, packed frame slots, timing, colour and SHA-256.
- Eight 128 × 96 cell lossless WebP atlases plus one small portrait strip are generated for the app. Do not resize or stretch a bird to animate it.
- Prior drafts remain archived separately and are not loaded by the app.

## Edit or repack

From `tiny-ceo/`, install Pillow (`python -m pip install -r tools/art/requirements.txt`), then:

```sh
python tools/art/pack_sprites.py          # verify approved pixels and checksums
python tools/art/pack_sprites.py --unpack # individual PNG files, never overwrite edits
# Edit the desired individual transparent PNG poses.
python tools/art/pack_sprites.py --rebuild 13
```

Rebuilding preserves visible pixels using nearest-neighbour downsampling, packs deduplicated frames, updates checksums, rewrites the source archives and produces the compact portrait image. The binary WebP encoder may differ, so visible pixels (not encoder bytes) are the source-of-truth comparison for rebuilt images.

After a version change, update the version query in office-app's manifest and portrait URLs; copy the same generated atlases and manifest to the SmolBrain motion studio and update its version reference. For new motions/pose IDs, add source pose files and update the manifest's corresponding frame IDs and timelines before repacking. Do not reuse old pose IDs for unrelated motions.

## Canvas behaviour

| Motion | Trigger |
|---|---|
| Walking | Real path between backend destinations; facing follows direction |
| Typing | Connected, online and at desk |
| Sleep / rest / play | Actual state and destination |
| New ticket | Distinct new ticket or customer message; queued until texture ready |
| Scratch / wiggle / other actions | Play with the office controls (cosmetic only) |

All four cockatiels share Lulu's side wiggle frames 24 and 25 with 155 ms alternating holds, ending in a 75 ms hold (2.4 s total). The renderer translates them by one pixel. The scratch bow isolates the approved pose's connected body; sleep adds two pixelated Zs. Reduced motion uses stable poses.

The artwork never changes routing, capacity, ticket state, presence, or authorization.
