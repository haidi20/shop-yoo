"""Crops the centered logo square and writes the desktop and Android icons.

Usage (from the repo root):

    python tools/icon/make_icons.py <source image> \
        --android-res android/app/src/main/res \
        --desktop-icon D:/projects/shop-yoo-desktop/desktop/assets/icon.png

The logo square is either the opaque artwork bounds (images with a
transparent backdrop) or the flat region in the middle of the gradient
backdrop, found by the longest run of near-identical pixels.
"""

import argparse
import math

from PIL import Image, ImageFilter


ADAPTIVE_CANVAS = 432
ADAPTIVE_SAFE_RADIUS = 132
ADAPTIVE_CONTENT_MARGIN = 4
LEGACY_LOGO_RATIO = 0.78
IOS_ICON_SIZE = 1024


def flat_bounds(values, tolerance=10):
    best = (0, len(values) - 1)
    start = 0
    for i in range(1, len(values)):
        if max(abs(a - b) for a, b in zip(values[i - 1], values[i])) > tolerance:
            if i - start > best[1] - best[0]:
                best = (start, i - 1)
            start = i
    if len(values) - start > best[1] - best[0]:
        best = (start, len(values) - 1)
    return best


def logo_square(img):
    if img.mode == "RGBA":
        opaque = img.getchannel("A").point(lambda a: 255 if a >= 128 else 0)
        bbox = opaque.getbbox()
        if bbox is not None:
            left, top, right, bottom = bbox
            side = min(right - left, bottom - top)
            x0 = (left + right - side) // 2
            y0 = (top + bottom - side) // 2
            return (x0, y0, x0 + side, y0 + side)
    w, h = img.size
    px = img.load()
    row = [px[x, h // 2] for x in range(w)]
    col = [px[w // 2, y] for y in range(h)]
    x0, x1 = flat_bounds(row)
    y0, y1 = flat_bounds(col)
    # Keep a 1% margin so the square's edge is not cut.
    margin = max(2, (x1 - x0) // 100)
    box = (max(0, x0 - margin), max(0, y0 - margin), min(w, x1 + 1 + margin), min(h, y1 + 1 + margin))
    side = min(box[2] - box[0], box[3] - box[1])
    left = (box[0] + box[2] - side) // 2
    top = (box[1] + box[3] - side) // 2
    return (left, top, left + side, top + side)


def resize(img, size):
    return img.resize((size, size), Image.LANCZOS)


def edge_color(logo):
    """Average of the opaque artwork edge, used instead of black padding."""
    sample = resize(logo, 256)
    w, h = sample.size
    px = sample.load()
    band = max(2, min(w, h) // 32)
    edge = [
        px[x, y]
        for y in range(h)
        for x in range(w)
        if px[x, y][3] >= 200 and min(x, y, w - 1 - x, h - 1 - y) < band
    ]
    if not edge:
        edge = [px[x, y] for y in range(h) for x in range(w) if px[x, y][3] >= 200]
    if not edge:
        return (255, 255, 255)
    count = len(edge)
    return tuple(round(sum(color[i] for color in edge) / count) for i in range(3))


def adaptive_logo_size(logo, canvas=ADAPTIVE_CANVAS, radius=ADAPTIVE_SAFE_RADIUS):
    """Largest crisp logo whose opaque pixels stay inside the adaptive safe circle."""
    w, h = logo.size
    px = logo.load()
    max_radius = 0.0
    for y in range(h):
        for x in range(w):
            if px[x, y][3] >= 128:
                nx = (x + 0.5) / w - 0.5
                ny = (y + 0.5) / h - 0.5
                max_radius = max(max_radius, math.hypot(nx, ny))
    if max_radius <= 0:
        return 208
    return max(1, min(int(canvas * 2 / 3), int((radius - ADAPTIVE_CONTENT_MARGIN) / max_radius)))


def opaque_layer(logo, size, crisp_size, fill):
    """Blurred full-bleed backdrop with the crisp logo centered on top."""
    base = Image.new("RGB", logo.size, fill)
    base.paste(logo, (0, 0), logo)
    blurred = resize(base, size).filter(ImageFilter.GaussianBlur(max(2, round(size / 18))))
    crisp = resize(logo, crisp_size)
    offset = (size - crisp_size) // 2
    blurred.paste(crisp, (offset, offset), crisp)
    return blurred


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("source")
    parser.add_argument("--android-res", required=True)
    parser.add_argument("--desktop-icon", required=True)
    parser.add_argument(
        "--ios-icon",
        help="AppIcon 1024x1024 opaque PNG (Assets.xcassets/AppIcon.appiconset)",
    )
    args = parser.parse_args()

    img = Image.open(args.source).convert("RGBA")
    box = logo_square(img)
    print("crop", box, "side", box[2] - box[0])
    logo = img.crop(box)

    resize(logo, 256).save(args.desktop_icon, optimize=True)

    fill = edge_color(logo)

    for folder, size in {
        "mipmap-mdpi": 48,
        "mipmap-hdpi": 72,
        "mipmap-xhdpi": 96,
        "mipmap-xxhdpi": 144,
        "mipmap-xxxhdpi": 192,
    }.items():
        target = f"{args.android_res}/{folder}/ic_launcher.png"
        crisp_size = max(1, round(size * LEGACY_LOGO_RATIO))
        opaque_layer(logo, size, crisp_size, fill).save(target, optimize=True)
        print("wrote", target)

    # Adaptive foreground: 108dp canvas. The crisp logo is sized from its opaque
    # bounds so every pixel stays inside the 66dp safe circle, while the blurred
    # full-bleed continuation keeps launcher masks free of black empty space.
    crisp_size = adaptive_logo_size(logo)
    target = f"{args.android_res}/drawable-nodpi/ic_launcher_foreground.png"
    opaque_layer(logo, ADAPTIVE_CANVAS, crisp_size, fill).save(target, optimize=True)
    print("wrote", target, "crisp", crisp_size)

    if args.ios_icon:
        # App Store icons may not carry an alpha channel: a 1024px opaque
        # square is all Apple reads, so the same full-bleed backdrop is used
        # instead of a transparent image with rounded corners.
        opaque_layer(logo, IOS_ICON_SIZE, round(IOS_ICON_SIZE * LEGACY_LOGO_RATIO), fill) \
            .save(args.ios_icon, optimize=True)
        print("wrote", args.ios_icon)


if __name__ == "__main__":
    main()
