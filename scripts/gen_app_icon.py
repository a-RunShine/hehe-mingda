#!/usr/bin/env python3
"""Generate the new Hehe app icon assets from the user-supplied red/white artwork.

Source: /tmp/hehe-new-app-icon-20261218.jpg (1254x1254, red #C2433C, white glyph).
Run from the repo root: python3 scripts/gen_app_icon.py
Needs Pillow (not required by CI; this script is only run when regenerating icons).
Outputs:
  - adaptive foreground PNGs (mdpi..xxxhdpi), 108dp canvas, glyph inside 66dp safe circle
  - drawable-nodpi/swun_app_icon.png (in-app icon tile)
  - docs/shared-assets/app-icon.png (1024x1024 master)
  - preview comparison image (not committed)
"""
from __future__ import annotations

import math
import sys
from pathlib import Path

from PIL import Image, ImageDraw

REPO = Path(__file__).resolve().parent.parent
SRC = Path("/tmp/hehe-new-app-icon-20261218.jpg")
RED = (194, 67, 60)  # #C2433C, dominant background colour sampled from the source
WHITE = (255, 255, 255)

# Source geometry measured from the JPEG: the glyph's farthest opaque pixel from
# the image centre sits at this radius (in source pixels).
SRC_MAX_RADIUS = 644.25
SRC_SIZE = 1254

# Adaptive icon: 108dp canvas, content must stay inside the 66dp safe circle
# (33dp radius). Keep the glyph's max radius at 32dp -> 1dp margin.
ADAPTIVE_GLYPH_RADIUS_DP = 32.0
ADAPTIVE_CANVAS_DP = 108.0

# In-app tile: full-bleed square; keep the glyph at the same ratio it has inside
# the 72dp visible viewport of the adaptive icon (32/36 of half the tile).
INAPP_TILE_PX = 336
INAPP_GLYPH_RATIO = 32.0 / 36.0

DENSITIES = {
    "mdpi": 1.0,
    "hdpi": 1.5,
    "xhdpi": 2.0,
    "xxhdpi": 3.0,
    "xxxhdpi": 4.0,
}


def source_alpha() -> Image.Image:
    """Extract the white glyph as an antialiased alpha mask from the JPEG."""
    im = Image.open(SRC).convert("RGB")
    assert im.size == (SRC_SIZE, SRC_SIZE), im.size
    w, h = im.size
    px = im.load()
    mask = Image.new("L", (w, h))
    mp = mask.load()
    lo, hi = 108.0, 248.0  # background luma <= 105.2, white = 254
    for y in range(h):
        for x in range(w):
            r, g, b = px[x, y]
            lum = 0.299 * r + 0.587 * g + 0.114 * b
            a = (lum - lo) / (hi - lo)
            a = 0.0 if a < 0 else (1.0 if a > 1 else a)
            mp[x, y] = int(round(a * 255))
    return mask


def glyph_mask_scaled(mask: Image.Image, target_size: int, glyph_radius_px: float) -> Image.Image:
    """Scale the source mask so the glyph's max radius equals glyph_radius_px,
    returning a target_size x target_size alpha mask centred on the image centre."""
    scale = glyph_radius_px / SRC_MAX_RADIUS
    new_size = int(round(SRC_SIZE * scale))
    scaled = mask.resize((new_size, new_size), Image.LANCZOS)
    out = Image.new("L", (target_size, target_size), 0)
    offset = (target_size - new_size) // 2
    out.paste(scaled, (offset, offset))
    return out


def white_rgba(mask: Image.Image) -> Image.Image:
    out = Image.new("RGBA", mask.size, WHITE + (0,))
    out.putalpha(mask)
    return out


def main() -> int:
    mask = source_alpha()

    # --- Adaptive foreground layers (transparent bg, white glyph) ---
    # Build a high-res master at 20 px/dp then downsample per density.
    master_px = int(ADAPTIVE_CANVAS_DP * 20)
    master_mask = glyph_mask_scaled(mask, master_px, ADAPTIVE_GLYPH_RADIUS_DP * 20)
    master = white_rgba(master_mask)

    for name, scale in DENSITIES.items():
        size = int(round(ADAPTIVE_CANVAS_DP * scale))
        fg_mask = master_mask.resize((size, size), Image.LANCZOS)
        out = REPO / "android/app/src/main/res" / f"mipmap-{name}" / "ic_launcher_foreground.png"
        out.parent.mkdir(parents=True, exist_ok=True)
        white_rgba(fg_mask).save(out, optimize=True)
        print("wrote", out, size)

    # --- In-app icon tile (red background + white glyph, opaque full-bleed square) ---
    tile = Image.new("RGBA", (INAPP_TILE_PX, INAPP_TILE_PX), RED + (255,))
    radius = INAPP_TILE_PX / 2.0 * INAPP_GLYPH_RATIO
    tile_mask = glyph_mask_scaled(mask, INAPP_TILE_PX, radius)
    tile.alpha_composite(white_rgba(tile_mask))
    inapp = REPO / "android/app/src/main/res/drawable-nodpi/swun_app_icon.png"
    tile.save(inapp, optimize=True)
    print("wrote", inapp)

    # --- Shared master 1024x1024 ---
    master_tile = Image.new("RGBA", (1024, 1024), RED + (255,))
    m_mask = glyph_mask_scaled(mask, 1024, 512.0 * INAPP_GLYPH_RATIO)
    master_tile.alpha_composite(white_rgba(m_mask))
    shared = REPO / "docs/shared-assets/app-icon.png"
    master_tile.save(shared, optimize=True)
    print("wrote", shared)

    # --- Preview: circle / rounded-square / square desktop masks ---
    preview(REPO, master_mask, INAPP_TILE_PX)
    return 0


def preview(repo: Path, fg_mask: Image.Image, tile_px: int) -> None:
    """Render 3 desktop crops from the actual adaptive layers (108dp canvas,
    visible 72dp viewport) to check the glyph is not clipped."""
    canvas_px = 432  # xxxhdpi adaptive canvas
    fg = white_rgba(fg_mask.resize((canvas_px, canvas_px), Image.LANCZOS))
    layer = Image.new("RGBA", (canvas_px, canvas_px), RED + (255,))
    layer.alpha_composite(fg)
    # Launcher masks the central 72dp of the 108dp layer -> 288px at 4x.
    visible = int(round(canvas_px * 72.0 / 108.0))
    off = (canvas_px - visible) // 2
    view = layer.crop((off, off, off + visible, off + visible))

    def mask_shape(shape: str) -> Image.Image:
        m = Image.new("L", (visible, visible), 0)
        d = ImageDraw.Draw(m)
        if shape == "circle":
            d.ellipse((0, 0, visible - 1, visible - 1), fill=255)
        elif shape == "squircle":
            r = int(visible * 0.22)
            d.rounded_rectangle((0, 0, visible - 1, visible - 1), radius=r, fill=255)
        elif shape == "teardrop":
            # Circle with one corner square (teardrop style).
            r = int(visible * 0.5)
            d.ellipse((0, 0, visible - 1, visible - 1), fill=255)
            d.rectangle((0, 0, visible // 2, visible // 2), fill=255)
        else:
            d.rectangle((0, 0, visible - 1, visible - 1), fill=255)
        return m

    shapes = [("circle", "Circle"), ("squircle", "Rounded rect"),
              ("teardrop", "Teardrop"), ("square", "Square")]
    pad, label_h = 32, 36
    W = pad + len(shapes) * (visible + pad)
    H = visible + label_h + pad * 2
    out = Image.new("RGB", (W, H), (245, 245, 245))
    draw = ImageDraw.Draw(out)
    for i, (shape, label) in enumerate(shapes):
        x = pad + i * (visible + pad)
        y = pad
        crop = Image.new("RGBA", (visible, visible), (0, 0, 0, 0))
        crop.paste(view, (0, 0))
        crop.putalpha(mask_shape(shape))
        out.paste(crop, (x, y), crop)
        draw.text((x, y + visible + 8), label, fill=(30, 30, 30))
    preview_path = Path("/tmp/hehe-icon-preview-masks.png")
    out.save(preview_path)
    print("wrote", preview_path)


if __name__ == "__main__":
    sys.exit(main())
