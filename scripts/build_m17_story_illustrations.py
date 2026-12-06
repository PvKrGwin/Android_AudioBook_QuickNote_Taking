#!/usr/bin/env python3
"""Build a non-photorealistic default portrait collection completely offline.

The original Wikimedia files remain credited reference materials. The app renders
only the illustrated derivatives, never the originals. Optional generative AI
artwork is supplied separately as a verified ZIP; it can be imported in either app
or installed as build assets with --pack. No external API or image fetching.
"""
import argparse
import hashlib
import io
import json
import re
import zipfile
from pathlib import Path
from PIL import Image, ImageChops, ImageEnhance, ImageFilter, ImageOps

ROOT = Path(__file__).resolve().parents[1]
ASSETS = ROOT / "app/src/main/assets"
SOURCE = ASSETS / "theme-portraits"
OUT = ASSETS / "theme-illustrations"
CATALOG = ROOT / "shared/src/main/kotlin/com/praveen/ridernotes/appearance/PortraitCatalog.kt"
DIVINE = {"krishna-reading", "saraswati-reading", "ganesha-reading",
          "vishnu-elegant", "rama-reading", "vishwaroopa-elegant"}
# Crop framed/scene references to the subject region, never label the result an authentic portrait.
CROPS = {
    "einstein": (.17, .14, .83, .78), "raman": (.15, .12, .83, .84),
    "aryabhata": (.26, .08, .83, .78), "brahmagupta": (.06, .20, .52, .87),
    "kalam": (.48, .12, .96, .91), "madhva": (.26, .18, .77, .87),
    "ramanuja": (.20, .14, .82, .83), "shankara": (.24, .24, .62, .83),
    "vyasa": (.04, .18, .49, .85), "sarabhai": (.30, .10, .87, .83),
    "noether": (.24, .08, .77, .71),
}
ANCIENT = {"aryabhata", "brahmagupta", "shankara", "ramanuja", "madhva", "vyasa"}


def ids():
    return re.findall(r'PortraitSource\("([a-z0-9-]+)",', CATALOG.read_text(encoding="utf-8"))


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def smooth(t):
    t = min(1.0, max(0.0, t))
    return t * t * (3 - 2 * t)


def painterly(key, source):
    with Image.open(source) as raw:
        image = raw.convert("RGBA")
    if key in CROPS:
        w, h = image.size
        image = image.crop(tuple(round(v * (w if i % 2 == 0 else h))
                                 for i, v in enumerate(CROPS[key])))
    image.thumbnail((600, 720), Image.Resampling.LANCZOS)
    w, h = image.size
    rgb = image.convert("RGB")
    # Smooth photographic texture, simplify tonal regions and add illustration linework.
    rgb = rgb.filter(ImageFilter.MedianFilter(5)).filter(ImageFilter.SMOOTH_MORE)
    gray = ImageOps.autocontrast(ImageOps.grayscale(rgb), cutoff=1)
    palette = ImageOps.colorize(gray, "#1c203c", "#ffe4be", mid="#986e63", midpoint=132)
    if key in ANCIENT:
        palette = ImageOps.colorize(gray, "#252039", "#ffe1aa", mid="#ad805c", midpoint=133)
    # Flat colour regions with soft contours produce a painterly study, not a raw photo.
    poster = ImageOps.posterize(ImageEnhance.Color(rgb).enhance(1.24), 4)
    toned = Image.blend(poster, palette, .48)
    toned = ImageEnhance.Contrast(toned).enhance(1.14).filter(ImageFilter.SMOOTH)
    contour = gray.filter(ImageFilter.FIND_EDGES).filter(ImageFilter.MaxFilter(3))
    contour = contour.point(lambda v: max(0, min(98, (v - 22) * 2)))
    ink = Image.new("RGB", (w, h), "#35304e")
    final = Image.composite(ink, toned, contour)
    final = ImageEnhance.Color(final).enhance(1.22).filter(ImageFilter.UnsharpMask(1.1, 135, 4))
    alpha = image.getchannel("A")
    feather = Image.new("L", (w, h))
    vals = []
    for y in range(h):
        yn = (y + .5) / h
        for x in range(w):
            xn = (x + .5) / w
            edge = smooth(min(xn, 1-xn) / .16) * smooth(min(yn, 1-yn) / .15)
            # Elliptical bust mask and a stronger lower fade remove visible rectangular source frames.
            ellipse = smooth((1.06 - (((xn-.5)/.53)**2 + ((yn-.47)/.59)**2)**.5) / .24)
            vals.append(round(255 * edge * ellipse * smooth((1-yn)/.26)))
    feather.putdata(vals)
    final.putalpha(ImageChops.multiply(alpha, feather))
    return final


def validate_png(data):
    with Image.open(io.BytesIO(data)) as img:
        img.load()
        assert img.format == "PNG" and img.mode == "RGBA"
        assert min(img.size) >= 32 and max(img.size) <= 1600
        assert img.getchannel("A").getextrema()[0] < 15


def install_generated_pack(pack):
    required = set(ids())
    allowed = required | DIVINE
    with zipfile.ZipFile(pack) as archive:
        members = archive.infolist()
        assert len(members) <= len(allowed)+1
        assert sum(m.file_size for m in members) <= 48 * 1024 * 1024
        manifest = json.loads(archive.read("manifest.json"))
        assert manifest["schema"] == 1
        rows = manifest["assets"]
        keys = [r["id"] for r in rows]
        assert len(keys) == len(set(keys)) and required <= set(keys) <= allowed
        assert set(archive.namelist()) == {"manifest.json"} | {key + ".png" for key in keys}
        checked = {}
        for row in rows:
            key = row["id"]
            data = archive.read(key + ".png")
            assert len(data) <= 5 * 1024 * 1024
            validate_png(data)
            assert hashlib.sha256(data).hexdigest() == row["sha256"]
            checked[key] = data
    OUT.mkdir(parents=True, exist_ok=True)
    for key, data in checked.items():
        (OUT / (key+".png")).write_bytes(data)
    manifest["kind"] = "generative-ai"
    (OUT / "manifest.json").write_text(json.dumps(manifest, indent=2)+"\n", encoding="utf-8")
    print("Imported generated artwork pack:", len(checked))


def verify():
    manifest = json.loads((OUT/"manifest.json").read_text(encoding="utf-8"))
    rows = manifest["assets"]
    keys = [r["id"] for r in rows]
    assert set(ids()) <= set(keys) <= set(ids()) | DIVINE
    assert len(keys) == len(set(keys))
    for row in rows:
        path = OUT/(row["id"]+".png")
        validate_png(path.read_bytes())
        assert sha(path) == row["sha256"]
    assert manifest.get("kind") in {"painterly-reference", "generative-ai"}
    print("Verified", len(rows), manifest["kind"], "artworks")
    return manifest


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--verify-only", action="store_true")
    parser.add_argument("--pack", type=Path, help="Install the separately generated art ZIP as build assets")
    args = parser.parse_args()
    if args.pack:
        install_generated_pack(args.pack)
        verify()
        return
    if args.verify_only:
        verify()
        return
    # A full generative pack installed intentionally must not be overwritten by reference studies.
    if (OUT/"manifest.json").is_file():
        try:
            if verify()["kind"] == "generative-ai":
                return
        except Exception:
            pass
    OUT.mkdir(parents=True, exist_ok=True)
    records = []
    for key in ids():
        src = SOURCE/(key+".png")
        assert src.is_file(), f"Missing already bundled reference: {src.name}"
        target = OUT/(key+".png")
        painterly(key, src).save(target, optimize=True)
        records.append({"id": key, "sha256": sha(target), "referenceSha256": sha(src)})
    manifest = {"schema": 1, "name": "M17 illustrated reference studies",
                "kind": "painterly-reference", "assets": records}
    (OUT/"manifest.json").write_text(json.dumps(manifest, indent=2)+"\n", encoding="utf-8")
    verify()


if __name__ == "__main__":
    main()
