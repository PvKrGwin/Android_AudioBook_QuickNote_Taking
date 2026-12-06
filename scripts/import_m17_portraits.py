#!/usr/bin/env python3
"""One-time reproducible importer. Phone and ordinary Gradle builds never access the web.

Uses the explicit, reviewed Commons filenames in PortraitCatalog.kt. Only existing
assets are reused; missing files are fetched directly from upload.wikimedia.org,
decoded and validated, then atomically written as bounded, feathered PNGs.
"""
import argparse
import hashlib
import io
import json
import re
import sys
import time
from pathlib import Path
from urllib.parse import quote
from urllib.request import Request, urlopen

from PIL import Image, ImageOps

ROOT = Path(__file__).resolve().parents[1]
CATALOG = ROOT / "app/src/main/java/com/praveen/ridernotes/appearance/PortraitCatalog.kt"
OUT = ROOT / "app/src/main/assets/theme-portraits"
MAX_BYTES = 48 * 1024 * 1024
MAX_SIDE = 820
UA = "RiderNotes/17.1 (curated offline educational wallpaper assets; GitHub Actions; Wikimedia Commons attribution)"
Image.MAX_IMAGE_PIXELS = 65_000_000


def catalog():
    rows = re.findall(r'PortraitSource\("([a-z0-9-]+)", "([^"]+)",', CATALOG.read_text(encoding="utf-8"))
    if len(rows) < 24 or len({key for key, _ in rows}) != len(rows):
        raise RuntimeError("Portrait catalog incomplete or duplicate")
    return rows


def direct_url(filename):
    canonical = filename.replace(" ", "_")
    digest = hashlib.md5(canonical.encode("utf-8")).hexdigest()
    return f"https://upload.wikimedia.org/wikipedia/commons/{digest[0]}/{digest[:2]}/{quote(canonical)}"


def fetch(filename):
    url = direct_url(filename)
    err = None
    for attempt in range(3):
        try:
            request = Request(url, headers={"User-Agent": UA, "Accept": "image/*"})
            with urlopen(request, timeout=45) as response:
                if not response.url.startswith("https://upload.wikimedia.org/"):
                    raise ValueError("Unexpected media host")
                mime = response.headers.get("Content-Type", "")
                if not mime.startswith("image/"):
                    raise ValueError(f"Not an image: {mime}")
                blob = response.read(MAX_BYTES + 1)
            if not blob or len(blob) > MAX_BYTES:
                raise ValueError("Empty or oversized source image")
            return blob
        except Exception as exc:
            err = exc
            if attempt < 2:
                time.sleep(3 * (attempt + 1))
    raise RuntimeError(f"{filename}: {err}")


def make_asset(blob, key):
    with Image.open(io.BytesIO(blob)) as source:
        if source.width < 120 or source.height < 120:
            raise ValueError("Source too small")
        img = ImageOps.exif_transpose(source).convert("RGB")
    # Keep the whole original image, including source markings; do not invent a face.
    img.thumbnail((MAX_SIDE, MAX_SIDE), Image.Resampling.LANCZOS)
    # Soft edges without changing the historical face or painted features.
    # Pad the image so all original pixels can still be viewed in the picker.
    w, h = img.size
    border = max(12, int(min(w, h) * .10))
    padded = Image.new("RGBA", (w + 2 * border, h + 2 * border))
    # Fill an edge-fade band using extended edge pixels so the face is not cut off.
    # The alpha transition is restricted to the outer 12–18% of the image.
    rgba = img.convert("RGBA")
    mask = Image.new("L", (w, h))
    alpha = []
    left = max(1.0, w * .13)
    top = max(1.0, h * .10)
    bottom = max(1.0, h * .20)
    for y in range(h):
        vertical = min(1.0, y / top, (h - 1 - y) / bottom)
        for x in range(w):
            edge = max(0.0, min(vertical, x / left, (w - 1 - x) / left))
            alpha.append(round(255 * edge * edge * (3 - 2 * edge)))
    mask.putdata(alpha)
    rgba.putalpha(mask)
    padded.paste(rgba, (border, border))
    return padded


def verify_asset(path):
    with Image.open(path) as img:
        img.load()
        if img.format != "PNG" or img.mode != "RGBA" or min(img.size) < 120 or max(img.size) > 1020:
            raise ValueError(f"Invalid portrait asset: {path.name}")
        if img.getchannel("A").getextrema() != (0, 255):
            raise ValueError(f"No protected edge fade in {path.name}")


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--verify-only", action="store_true")
    args = parser.parse_args()
    OUT.mkdir(parents=True, exist_ok=True)
    records = []
    failed = []
    for key, filename in catalog():
        target = OUT / (key + ".png")
        try:
            if target.is_file():
                verify_asset(target)
            elif args.verify_only:
                raise FileNotFoundError(target)
            else:
                blob = fetch(filename)
                image = make_asset(blob, key)
                temp = target.with_suffix(".tmp")
                try:
                    image.save(temp, format="PNG", optimize=True)
                    verify_asset(temp)
                    temp.replace(target)
                finally:
                    temp.unlink(missing_ok=True)
                time.sleep(.65)
            records.append({"id": key, "source": "https://commons.wikimedia.org/wiki/File:" + quote(filename.replace(" ", "_")),
                            "sha256": hashlib.sha256(target.read_bytes()).hexdigest()})
            print("Verified", key, target.stat().st_size, flush=True)
        except Exception as exc:
            failed.append(f"{key}: {exc}")
            print("FAILED", failed[-1], file=sys.stderr, flush=True)
    if failed:
        print("Missing or invalid portrait files:\n" + "\n".join(failed), file=sys.stderr)
        return 1
    manifest = OUT / "manifest.json"
    data = json.dumps(records, indent=2, ensure_ascii=False) + "\n"
    if args.verify_only:
        if not manifest.is_file() or manifest.read_text(encoding="utf-8") != data:
            raise ValueError("Portrait manifest mismatch")
    else:
        manifest.write_text(data, encoding="utf-8")
    print(f"Verified {len(records)} offline portrait assets.", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
