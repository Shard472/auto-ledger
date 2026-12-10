# -*- coding: utf-8 -*-
"""生成 Android 启动图标（各密度 PNG）。深色底 + 绿色 ¥ 记号。"""
import os
from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SIZES = {"mipmap-hdpi": 72, "mipmap-xhdpi": 96, "mipmap-xxhdpi": 144, "mipmap-xxxhdpi": 192}

BG_TOP = (26, 32, 48)
BG_BOT = (13, 16, 23)
ACCENT = (74, 222, 128)
BAR = (255, 255, 255)


def find_font():
    for p in (r"C:\Windows\Fonts\msyhbd.ttc", r"C:\Windows\Fonts\msyh.ttc",
              r"C:\Windows\Fonts\seguisb.ttf", r"C:\Windows\Fonts\arialbd.ttf"):
        if os.path.exists(p):
            return p
    return None


def make(size):
    S = size * 4
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    # 垂直渐变背景
    grad = Image.new("RGB", (1, S))
    gd = ImageDraw.Draw(grad)
    for y in range(S):
        t = y / float(S - 1)
        gd.point((0, y), tuple(int(BG_TOP[i] + (BG_BOT[i] - BG_TOP[i]) * t) for i in range(3)))
    grad = grad.resize((S, S))
    # 圆角遮罩
    mask = Image.new("L", (S, S), 0)
    ImageDraw.Draw(mask).rounded_rectangle([0, 0, S - 1, S - 1], radius=int(S * 0.22), fill=255)
    img.paste(grad, (0, 0), mask)

    d = ImageDraw.Draw(img)
    font_path = find_font()
    glyph = "\u00a5"
    fs = int(S * 0.62)
    font = ImageFont.truetype(font_path, fs) if font_path else ImageFont.load_default()
    d.text((S / 2, S * 0.46), glyph, font=font, fill=ACCENT, anchor="mm")

    # 底部短横线，象征"一笔账"
    bw, bh = int(S * 0.34), max(2, int(S * 0.045))
    x0 = (S - bw) / 2
    y0 = S * 0.78
    d.rounded_rectangle([x0, y0, x0 + bw, y0 + bh], radius=bh / 2, fill=BAR)
    return img.resize((size, size), Image.LANCZOS)


def make_stat(size):
    """通知栏小图标：必须单色（白）+ 透明底，系统会自己染色。"""
    S = size * 8
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    font_path = find_font()
    fs = int(S * 0.78)
    font = ImageFont.truetype(font_path, fs) if font_path else ImageFont.load_default()
    d.text((S / 2, S * 0.46), "\u00a5", font=font, fill=(255, 255, 255, 255), anchor="mm")
    bw, bh = int(S * 0.46), max(2, int(S * 0.07))
    x0 = (S - bw) / 2
    y0 = S * 0.84
    d.rounded_rectangle([x0, y0, x0 + bw, y0 + bh], radius=bh / 2, fill=(255, 255, 255, 255))
    return img.resize((size, size), Image.LANCZOS)


STAT_SIZES = {"drawable-mdpi": 24, "drawable-hdpi": 36, "drawable-xhdpi": 48,
              "drawable-xxhdpi": 72, "drawable-xxxhdpi": 96}


def main():
    for folder, size in SIZES.items():
        out = os.path.join(ROOT, "res", folder)
        os.makedirs(out, exist_ok=True)
        path = os.path.join(out, "ic_launcher.png")
        make(size).save(path, "PNG")
        print("wrote", path, size)
    for folder, size in STAT_SIZES.items():
        out = os.path.join(ROOT, "res", folder)
        os.makedirs(out, exist_ok=True)
        path = os.path.join(out, "ic_stat.png")
        make_stat(size).save(path, "PNG")
        print("wrote", path, size)


if __name__ == "__main__":
    main()
