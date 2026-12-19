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

from PIL import Image, ImageFilter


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


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("source")
    parser.add_argument("--android-res", required=True)
    parser.add_argument("--desktop-icon", required=True)
    args = parser.parse_args()

    img = Image.open(args.source).convert("RGBA")
    box = logo_square(img)
    print("crop", box, "side", box[2] - box[0])
    logo = img.crop(box)

    resize(logo, 256).save(args.desktop_icon, optimize=True)

    for folder, size in {
        "mipmap-mdpi": 48,
        "mipmap-hdpi": 72,
        "mipmap-xhdpi": 96,
        "mipmap-xxhdpi": 144,
        "mipmap-xxxhdpi": 192,
    }.items():
        target = f"{args.android_res}/{folder}/ic_launcher.png"
        resize(logo, size).convert("RGB").save(target, optimize=True)
        print("wrote", target)

    # Adaptive foreground: 108dp canvas. The logo is 72dp (the visible
    # circle diameter) so the circle is fully inside the artwork, and the
    # rest is a blurred continuation of the logo instead of a black ring.
    canvas = resize(logo, 432).filter(ImageFilter.GaussianBlur(24))
    crisp = resize(logo, 288)
    canvas.paste(crisp, ((432 - 288) // 2, (432 - 288) // 2), crisp)
    px = canvas.load()
    w, h = canvas.size
    edge = [px[x, y] for x in range(w) for y in range(h)
            if px[x, y][3] >= 200 and min(x, y, w - 1 - x, h - 1 - y) < 6]
    n = max(1, len(edge))
    fill = tuple(sum(c[i] for c in edge) // n for i in range(3)) + (255,)
    for y in range(h):
        for x in range(w):
            if px[x, y][3] < 8:
                px[x, y] = fill
    target = f"{args.android_res}/drawable-nodpi/ic_launcher_foreground.png"
    canvas.save(target, optimize=True)
    print("wrote", target)


if __name__ == "__main__":
    main()
