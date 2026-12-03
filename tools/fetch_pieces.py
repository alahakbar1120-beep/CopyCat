"""Prepare optional, credited chess artwork for APK builds."""
import pathlib
import subprocess
import urllib.request
import cairosvg

root = pathlib.Path(__file__).resolve().parents[1] / "app/src/main/assets/pieces"
root.mkdir(parents=True, exist_ok=True)
url = "https://github.com/lichess-org/lila.git"
rev = subprocess.check_output(["git", "ls-remote", url, "refs/heads/master"], text=True).split()[0]
raw = f"https://raw.githubusercontent.com/lichess-org/lila/{rev}/"
credits = [
    "Artwork from Lichess, upstream revision " + rev,
    "Chessnut: Alexis Luengas, Apache-2.0.",
    "https://github.com/LexLuengas/chessnut-pieces",
    "Cburnett: Colin M. L. Burnett, GPL-2.0-or-later.",
    "https://en.wikipedia.org/wiki/User:Cburnett",
    "Original SVG source is included alongside rasterized PNG files.",
    "https://github.com/lichess-org/lila/blob/" + rev + "/COPYING.md",
]
for theme in ("chessnut", "cburnett"):
    folder = root / theme
    folder.mkdir(exist_ok=True)
    for color in "wb":
        for kind in "KQRBNP":
            name = color + kind
            svg = urllib.request.urlopen(raw + "public/piece/" + theme + "/" + name + ".svg", timeout=30).read()
            (folder / (name + ".svg")).write_bytes(svg)
            cairosvg.svg2png(bytestring=svg, write_to=str(folder / (name + ".png")), output_width=256, output_height=256)
(root / "credits.txt").write_text("\n".join(credits) + "\n")
(root / "upstream-COPYING.md").write_bytes(urllib.request.urlopen(raw + "COPYING.md", timeout=30).read())
