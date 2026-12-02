"""Builds the app icons from the web's logo (../web/static/img/logo-flat.svg; the colours and the bevel follow
logo128.png, which is only 128 px).

Run through tools/app-icon.sh. Reads only from the web's folder and writes only into this repository:

  apple/App/Assets.xcassets/AppIcon.appiconset/
    icon-ios-1024.png           iOS / iPadOS: the logo on a light, full-bleed square (the system rounds it).
    icon-mac-<n>.png            macOS: the logo on a rounded square inside Apple's 1024 grid (824 px, a shadow),
                                at 16, 32, 64, 128, 256, 512 and 1024 px.
  androidApp/src/main/res/
    mipmap-anydpi-v26/ic_launcher.xml, ic_launcher_round.xml
                                the adaptive icon: the background colour, the foreground and the monochrome layer
                                (themed icons, Android 13+).
    mipmap-<dpi>/ic_launcher_foreground.png
                                the logo inside the adaptive icon's 66 dp safe zone (108 dp layer).
    drawable/ic_launcher_monochrome.xml
                                the flat logo as a vector (the system tints it).
    values/ic_launcher_colors.xml
                                the background colour.
  desktopApp/icons/
    TogetherTunes.icns          the macOS icon (the same as the Mac app's).
    TogetherTunes.ico           Windows: the logo on transparent, 16 to 256 px.
    TogetherTunes.png           Linux: the logo on transparent, 512 px.
  desktopApp/src/main/resources/io/siggi/togethertunes/desktop/icon.png
                                the window icon (256 px, the logo on transparent).

Needs rsvg-convert and ImageMagick (`magick`; Homebrew: librsvg, imagemagick) and macOS's iconutil.

Usage: python3 -I tools/app-icon.py <web img dir> <app root>
"""

import json
import os
import re
import shutil
import subprocess
import sys
import tempfile

# The logo's colours (sampled from logo128.png).
HEART = "#FA576E"
HEART_LIGHT = "#FFFFFF"
HEART_DARK = "#B8304A"
NOTE = "#8364FD"
NOTE_DARK = "#4A33B0"
# The icon's background: white, warming to a pale pink at the bottom.
BG_TOP = "#FFFFFF"
BG_BOTTOM = "#FFE3E9"
ANDROID_BG = "#FFF1F4"


def logo_paths(svg_text):
    """The flat logo's single path split into the heart (first subpath) and the note (the rest)."""
    m = re.search(r'<path[^>]*\sd="([^"]*)"', svg_text, re.S)
    if not m:
        raise SystemExit("app-icon: no path in logo-flat.svg")
    d = " ".join(m.group(1).split())
    i = d.find("M", 1)
    if i < 0:
        raise SystemExit("app-icon: logo-flat.svg's path has no second subpath (the note)")
    return d, d[:i].strip(), d[i:].strip()


def logo_group(heart, note, scale, cx, cy):
    """The coloured logo (512 units square, centred on 256,256) scaled by [scale] and centred on cx,cy."""
    tx = cx - 256 * scale
    ty = cy - 256 * scale
    return f"""
  <g transform="translate({tx:.3f} {ty:.3f}) scale({scale:.5f})">
    <path d="{heart}" fill="url(#heartFill)" filter="url(#bevel)"/>
    <path d="{note}" fill="{NOTE}" filter="url(#inset)"/>
  </g>"""


DEFS = f"""
  <defs>
    <linearGradient id="heartFill" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="#FB6A7F"/>
      <stop offset="0.55" stop-color="{HEART}"/>
      <stop offset="1" stop-color="#EE4C65"/>
    </linearGradient>
    <linearGradient id="bg" x1="0" y1="0" x2="0" y2="1">
      <stop offset="0" stop-color="{BG_TOP}"/>
      <stop offset="1" stop-color="{BG_BOTTOM}"/>
    </linearGradient>
    <!-- The heart's bevel: light along the top left edge, dark along the bottom right. -->
    <filter id="bevel" x="-5%" y="-5%" width="110%" height="110%" color-interpolation-filters="sRGB">
      <feGaussianBlur in="SourceAlpha" stdDeviation="9" result="blur"/>
      <feOffset in="blur" dx="-9" dy="-9" result="up"/>
      <feComposite in="SourceAlpha" in2="up" operator="out" result="lowEdge"/>
      <feFlood flood-color="{HEART_DARK}" flood-opacity="0.75"/>
      <feComposite in2="lowEdge" operator="in" result="dark"/>
      <feOffset in="blur" dx="9" dy="9" result="down"/>
      <feComposite in="SourceAlpha" in2="down" operator="out" result="highEdge"/>
      <feFlood flood-color="{HEART_LIGHT}" flood-opacity="0.45"/>
      <feComposite in2="highEdge" operator="in" result="light"/>
      <feMerge result="all"><feMergeNode in="SourceGraphic"/><feMergeNode in="dark"/><feMergeNode in="light"/></feMerge>
      <feComposite in="all" in2="SourceAlpha" operator="in"/>
    </filter>
    <!-- The note sits in the heart: a shadow along its top left edge. -->
    <filter id="inset" x="-5%" y="-5%" width="110%" height="110%" color-interpolation-filters="sRGB">
      <feGaussianBlur in="SourceAlpha" stdDeviation="5" result="blur"/>
      <feOffset in="blur" dx="6" dy="6" result="down"/>
      <feComposite in="SourceAlpha" in2="down" operator="out" result="edge"/>
      <feFlood flood-color="{NOTE_DARK}" flood-opacity="0.8"/>
      <feComposite in2="edge" operator="in" result="shade"/>
      <feMerge result="all"><feMergeNode in="SourceGraphic"/><feMergeNode in="shade"/></feMerge>
      <feComposite in="all" in2="SourceAlpha" operator="in"/>
    </filter>
    <filter id="drop" x="-10%" y="-10%" width="120%" height="125%">
      <feGaussianBlur in="SourceAlpha" stdDeviation="12"/>
      <feOffset dy="10" result="s"/>
      <feFlood flood-color="#000000" flood-opacity="0.28"/>
      <feComposite in2="s" operator="in" result="shadow"/>
      <feMerge><feMergeNode in="shadow"/><feMergeNode in="SourceGraphic"/></feMerge>
    </filter>
  </defs>"""


def svg(size, body):
    return (f'<svg xmlns="http://www.w3.org/2000/svg" width="{size}" height="{size}" viewBox="0 0 {size} {size}">'
            + DEFS + body + "\n</svg>\n")


def ios_svg(heart, note):
    # Full bleed (iOS masks it); the heart about 70 % wide.
    return svg(1024, '\n  <rect width="1024" height="1024" fill="url(#bg)"/>' + logo_group(heart, note, 1.42, 512, 522))


def mac_svg(heart, note):
    # Apple's macOS grid: an 824 px rounded square at 100,100 (radius 185), with a soft shadow.
    return svg(1024, '\n  <rect x="100" y="100" width="824" height="824" rx="185" ry="185" fill="url(#bg)" filter="url(#drop)"/>'
               + logo_group(heart, note, 1.14, 512, 520))


def plain_svg(heart, note):
    # The logo alone on transparent (Windows, Linux, the window icon).
    return svg(1024, logo_group(heart, note, 1.98, 512, 512))


def android_fg_svg(heart, note):
    # 108 dp layer, 66 dp safe zone: the heart about 56 dp wide, centred (a little low, like the logo's weight).
    return svg(1024, logo_group(heart, note, 1024 / 108 * 56 / 492, 512, 520))


def run(*cmd):
    subprocess.run(cmd, check=True)


def render(svg_text, tmp, name, size, out):
    src = os.path.join(tmp, name + ".svg")
    with open(src, "w") as f:
        f.write(svg_text)
    os.makedirs(os.path.dirname(out), exist_ok=True)
    run("rsvg-convert", "-w", str(size), "-h", str(size), "-o", out, src)
    # Drop metadata (timestamps) so a rerun writes the same bytes.
    run("magick", out, "-strip", "-define", "png:exclude-chunks=date,time", out)


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, "w") as f:
        f.write(text)


def monochrome_vector(full_d):
    # The flat logo (heart with the note cut out) inside the 66 dp safe zone; the system tints it.
    s = 56 / 492
    tx = 54 - 256 * s
    ty = 55 - 256 * s
    return f"""<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by tools/app-icon.sh from ../web/static/img/logo-flat.svg; don't edit. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    android:width="108dp"
    android:height="108dp"
    android:viewportWidth="108"
    android:viewportHeight="108">
    <group android:translateX="{tx:.4f}" android:translateY="{ty:.4f}" android:scaleX="{s:.6f}" android:scaleY="{s:.6f}">
        <path android:fillColor="#FF000000" android:pathData="{full_d}" />
    </group>
</vector>
"""


ADAPTIVE = """<?xml version="1.0" encoding="utf-8"?>
<!-- Generated by tools/app-icon.sh; don't edit. -->
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@color/ic_launcher_background" />
    <foreground android:drawable="@mipmap/ic_launcher_foreground" />
    <monochrome android:drawable="@drawable/ic_launcher_monochrome" />
</adaptive-icon>
"""

ANDROID_DENSITIES = [("mdpi", 108), ("hdpi", 162), ("xhdpi", 216), ("xxhdpi", 324), ("xxxhdpi", 432)]
MAC_SIZES = [16, 32, 64, 128, 256, 512, 1024]


def main():
    if len(sys.argv) != 3:
        raise SystemExit("usage: app-icon.py <web img dir> <app root>")
    web, root = sys.argv[1], sys.argv[2]
    for tool in ("rsvg-convert", "magick", "iconutil"):
        if shutil.which(tool) is None:
            raise SystemExit(f"app-icon: {tool} not found (rsvg-convert: brew install librsvg; magick: brew install imagemagick)")
    with open(os.path.join(web, "logo-flat.svg")) as f:
        full_d, heart, note = logo_paths(f.read())

    with tempfile.TemporaryDirectory() as tmp:
        # Apple: one 1024 px iOS icon (Xcode makes the sizes), the macOS sizes.
        appicon = os.path.join(root, "apple", "App", "Assets.xcassets", "AppIcon.appiconset")
        if os.path.isdir(appicon):
            shutil.rmtree(appicon)
        render(ios_svg(heart, note), tmp, "ios", 1024, os.path.join(appicon, "icon-ios-1024.png"))
        mac = mac_svg(heart, note)
        for n in MAC_SIZES:
            render(mac, tmp, "mac", n, os.path.join(appicon, f"icon-mac-{n}.png"))
        images = [{"filename": "icon-ios-1024.png", "idiom": "universal", "platform": "ios", "size": "1024x1024"}]
        for pt in (16, 32, 128, 256, 512):
            for scale in (1, 2):
                images.append({"filename": f"icon-mac-{pt * scale}.png", "idiom": "mac", "scale": f"{scale}x", "size": f"{pt}x{pt}"})
        write(os.path.join(appicon, "Contents.json"), json.dumps({"images": images, "info": {"author": "xcode", "version": 1}}, indent=2) + "\n")

        # Android: the adaptive icon.
        res = os.path.join(root, "androidApp", "src", "main", "res")
        fg = android_fg_svg(heart, note)
        for dpi, px in ANDROID_DENSITIES:
            render(fg, tmp, "android", px, os.path.join(res, f"mipmap-{dpi}", "ic_launcher_foreground.png"))
        write(os.path.join(res, "mipmap-anydpi-v26", "ic_launcher.xml"), ADAPTIVE)
        write(os.path.join(res, "mipmap-anydpi-v26", "ic_launcher_round.xml"), ADAPTIVE)
        write(os.path.join(res, "drawable", "ic_launcher_monochrome.xml"), monochrome_vector(full_d))
        write(os.path.join(res, "values", "ic_launcher_colors.xml"),
              '<?xml version="1.0" encoding="utf-8"?>\n<!-- Generated by tools/app-icon.sh; don\'t edit. -->\n<resources>\n'
              f'    <color name="ic_launcher_background">{ANDROID_BG}</color>\n</resources>\n')

        # Desktop: .icns (the Mac icon), .ico and .png (the logo on transparent), the window icon.
        icons = os.path.join(root, "desktopApp", "icons")
        os.makedirs(icons, exist_ok=True)
        iconset = os.path.join(tmp, "TogetherTunes.iconset")
        os.makedirs(iconset)
        for pt in (16, 32, 128, 256, 512):
            shutil.copyfile(os.path.join(appicon, f"icon-mac-{pt}.png"), os.path.join(iconset, f"icon_{pt}x{pt}.png"))
            shutil.copyfile(os.path.join(appicon, f"icon-mac-{pt * 2}.png"), os.path.join(iconset, f"icon_{pt}x{pt}@2x.png"))
        run("iconutil", "-c", "icns", "-o", os.path.join(icons, "TogetherTunes.icns"), iconset)
        plain = plain_svg(heart, note)
        ico_parts = []
        for n in (16, 24, 32, 48, 64, 128, 256):
            p = os.path.join(tmp, f"plain-{n}.png")
            render(plain, tmp, "plain", n, p)
            ico_parts.append(p)
        run("magick", *ico_parts, os.path.join(icons, "TogetherTunes.ico"))
        render(plain, tmp, "plain", 512, os.path.join(icons, "TogetherTunes.png"))
        render(plain, tmp, "plain", 256,
               os.path.join(root, "desktopApp", "src", "main", "resources", "io", "siggi", "togethertunes", "desktop", "icon.png"))
        # The master pictures, for review.
        if os.environ.get("APP_ICON_PREVIEW"):
            out = os.environ["APP_ICON_PREVIEW"]
            os.makedirs(out, exist_ok=True)
            render(fg, tmp, "android", 432, os.path.join(out, "android-fg.png"))
    print("app-icon: done")


if __name__ == "__main__":
    main()
