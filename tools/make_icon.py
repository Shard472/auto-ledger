# -*- coding: utf-8 -*-
"""生成小账 2.0 的启动图标与通知栏图标。

启动图标只使用 tools/XiaoZhang-ledger.svg 的账本形象：
- 标准 legacy PNG（mipmap-*）
- 圆形 legacy PNG（ic_launcher_round）
- 自适应前景 PNG（drawable-*）+ adaptive XML + 渐变背景 vector

通知栏小图标是从同一本账本取出的单色剪影（透明底，系统负责染色）。

依赖：Pillow；Windows 的 Microsoft Edge 或 Chrome（用于把 SVG 栅格化，不联网）。
用法：
    python tools/make_icon.py
"""
import os
import shutil
import subprocess
import sys
import tempfile
import time
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parent.parent
SVG = ROOT / "tools" / "XiaoZhang-ledger.svg"
RENDER_SIZE = 1024

LAUNCHER_SIZES = (
    ("mipmap-mdpi", 48),
    ("mipmap-hdpi", 72),
    ("mipmap-xhdpi", 96),
    ("mipmap-xxhdpi", 144),
    ("mipmap-xxxhdpi", 192),
)
FOREGROUND_SIZES = (
    ("drawable-mdpi", 108),
    ("drawable-hdpi", 162),
    ("drawable-xhdpi", 216),
    ("drawable-xxhdpi", 324),
    ("drawable-xxxhdpi", 432),
)
STAT_SIZES = (
    ("drawable-mdpi", 24),
    ("drawable-hdpi", 36),
    ("drawable-xhdpi", 48),
    ("drawable-xxhdpi", 72),
    ("drawable-xxxhdpi", 96),
)

EDGE_CANDIDATES = (
    r"C:\Program Files (x86)\Microsoft\Edge\Application\msedge.exe",
    r"C:\Program Files\Microsoft\Edge\Application\msedge.exe",
    r"C:\Program Files\Google\Chrome\Application\chrome.exe",
    r"C:\Program Files (x86)\Google\Chrome\Application\chrome.exe",
)


def find_browser():
    for path in EDGE_CANDIDATES:
        if os.path.exists(path):
            return path
    for name in ("msedge", "chrome", "chromium", "chromium-browser", "google-chrome"):
        found = shutil.which(name)
        if found:
            return found
    raise SystemExit(
        "找不到 Edge/Chrome。请先安装 Edge（或 Chrome），或者把浏览器路径加入 EDGE_CANDIDATES。"
    )


def render_svg(browser, svg_path, out_png, transparent):
    """用无头浏览器渲染 SVG。Edge 写文件是异步的，所以轮询到有效 PNG。"""
    with tempfile.TemporaryDirectory(prefix="xiaozhang-icon-profile-") as profile:
        args = [
            browser,
            "--headless=new",
            "--disable-gpu",
            "--hide-scrollbars",
            "--no-sandbox",
            "--force-device-scale-factor=1",
            f"--window-size={RENDER_SIZE},{RENDER_SIZE}",
            f"--screenshot={out_png}",
            f"--user-data-dir={profile}",
        ]
        if transparent:
            args.append("--default-background-color=00000000")
        args.append(Path(svg_path).resolve().as_uri())
        subprocess.run(args, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, timeout=120)
        for _ in range(80):
            if os.path.exists(out_png) and os.path.getsize(out_png) > 1000:
                try:
                    with Image.open(out_png) as im:
                        im.verify()
                    return
                except Exception:
                    pass
            time.sleep(0.25)
    raise RuntimeError("浏览器没有生成有效截图：" + out_png)


def open_square(path):
    im = Image.open(path).convert("RGBA")
    if im.size != (RENDER_SIZE, RENDER_SIZE):
        im = im.resize((RENDER_SIZE, RENDER_SIZE), Image.Resampling.LANCZOS)
    return im


def save_densities(img, sizes, folder, name):
    for folder_name, size in sizes:
        out_dir = ROOT / "res" / folder_name
        out_dir.mkdir(parents=True, exist_ok=True)
        img.resize((size, size), Image.Resampling.LANCZOS).save(out_dir / name, "PNG")


def write_text(path, text):
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)


def make_adaptive_xml():
    xml = '''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background" />
    <foreground android:drawable="@drawable/ic_launcher_foreground" />
</adaptive-icon>
'''
    for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
        write_text(ROOT / "res" / "mipmap-anydpi-v26" / name, xml)

    background = '''<?xml version="1.0" encoding="utf-8"?>
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient
                android:startX="0"
                android:startY="0"
                android:endX="0"
                android:endY="108"
                android:type="linear">
                <item android:color="#FFF3F8FF" android:offset="0" />
                <item android:color="#FFC6E0FF" android:offset="1" />
            </gradient>
        </aapt:attr>
    </path>
</vector>
'''
    write_text(ROOT / "res" / "drawable" / "ic_launcher_background.xml", background)


def make_stat(ledger, size):
    """通知栏纯账本单色剪影：保留书、书签、封面的 alpha 轮廓，白底透明。"""
    alpha = ledger.getchannel("A").crop(ledger.getbbox())
    scale = min((size * 0.84) / alpha.width, (size * 0.84) / alpha.height)
    tw = max(1, int(round(alpha.width * scale)))
    th = max(1, int(round(alpha.height * scale)))
    alpha = alpha.resize((tw, th), Image.Resampling.LANCZOS)
    glyph = Image.new("RGBA", (tw, th), (255, 255, 255, 0))
    glyph.putalpha(alpha)
    canvas = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    canvas.alpha_composite(glyph, ((size - tw) // 2, (size - th) // 2))
    return canvas


def main():
    if not SVG.exists():
        raise SystemExit("缺少图标源文件：" + str(SVG))
    browser = find_browser()

    svg_text = SVG.read_text(encoding="utf-8")
    full_svg = svg_text.replace('width="512" height="512"', f'width="{RENDER_SIZE}" height="{RENDER_SIZE}"')
    if full_svg == svg_text:
        # 兼容以后改过尺寸的 SVG
        full_svg = svg_text.replace('width="512"', f'width="{RENDER_SIZE}"').replace(
            'height="512"', f'height="{RENDER_SIZE}"')
    group_svg = full_svg.replace('<path fill="url(#paper)" d="M0 0H512V512H0Z"/>', "")
    group_svg = group_svg.replace(
        '<svg xmlns="http://www.w3.org/2000/svg"',
        '<svg xmlns="http://www.w3.org/2000/svg" style="background:transparent"',
    )

    with tempfile.TemporaryDirectory(prefix="xiaozhang-icon-") as tmp:
        tmp = Path(tmp)
        full_path = tmp / "full.svg"
        group_path = tmp / "ledger.svg"
        full_png = tmp / "full.png"
        group_png = tmp / "ledger.png"
        full_path.write_text(full_svg, encoding="utf-8", newline="\n")
        group_path.write_text(group_svg, encoding="utf-8", newline="\n")
        render_svg(browser, full_path, full_png, False)
        render_svg(browser, group_path, group_png, True)
        full = open_square(full_png)
        ledger = open_square(group_png)

        # legacy 标准图标
        save_densities(full, LAUNCHER_SIZES, "mipmap", "ic_launcher.png")

        # legacy 圆形图标
        ring_mask = Image.new("L", (RENDER_SIZE, RENDER_SIZE), 0)
        ImageDraw.Draw(ring_mask).ellipse([0, 0, RENDER_SIZE - 1, RENDER_SIZE - 1], fill=255)
        round_icon = Image.new("RGBA", (RENDER_SIZE, RENDER_SIZE), (0, 0, 0, 0))
        round_icon.alpha_composite(full)
        round_icon.putalpha(ring_mask)
        save_densities(round_icon, LAUNCHER_SIZES, "mipmap", "ic_launcher_round.png")

        # 自适应前景：去掉背景，把透明账本缩进安全区
        bbox = ledger.getbbox()
        if bbox is None:
            raise RuntimeError("账本 SVG 透明组为空")
        cropped = ledger.crop(bbox)
        target = 256
        scale = min(target / cropped.width, target / cropped.height)
        fw = max(1, int(round(cropped.width * scale)))
        fh = max(1, int(round(cropped.height * scale)))
        cropped = cropped.resize((fw, fh), Image.Resampling.LANCZOS)
        foreground = Image.new("RGBA", (432, 432), (0, 0, 0, 0))
        foreground.alpha_composite(cropped, ((432 - fw) // 2, (432 - fh) // 2))
        save_densities(foreground, FOREGROUND_SIZES, "drawable", "ic_launcher_foreground.png")

        make_adaptive_xml()

        # 通知栏账本剪影
        for folder_name, size in STAT_SIZES:
            out_dir = ROOT / "res" / folder_name
            out_dir.mkdir(parents=True, exist_ok=True)
            make_stat(ledger, size).save(out_dir / "ic_stat.png", "PNG")

    print("wrote icons from", SVG)


if __name__ == "__main__":
    try:
        main()
    except Exception as exc:
        print("ICON_GENERATION_FAILED:", exc, file=sys.stderr)
        raise
