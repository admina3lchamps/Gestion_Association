#!/usr/bin/env python3
"""Images du site à partir d'un logo : logo du menu, icône de l'onglet et icônes de l'application installée.

Usage : python3 scripts/icons/make-pwa-icons.py [logo.png|logo.svg]

Sans argument : les icônes de l'application installée (Android, iPhone) sont refaites à partir de
frontend/public/logo.png. Avec un logo (au moins 1024 px de large pour des icônes nettes, fond transparent ; ou SVG :
nécessite cairosvg) : frontend/public/logo.png (256 px) et favicon.png (64 px) sont refaits aussi.
Nécessite Pillow (pip install pillow).
"""
import io
import sys
from pathlib import Path

from PIL import Image, ImageFilter

ROOT = Path(__file__).resolve().parents[2]
PUBLIC = ROOT / "frontend" / "public"
OUT = PUBLIC / "icons"


def load(path: Path) -> Image.Image:
    if path.suffix.lower() == ".svg":
        import cairosvg  # type: ignore
        return Image.open(io.BytesIO(cairosvg.svg2png(url=str(path), output_width=2048))).convert("RGBA")
    return Image.open(path).convert("RGBA")


def trim(img: Image.Image) -> Image.Image:
    box = img.getchannel("A").point(lambda a: 255 if a > 8 else 0).getbbox()
    return img.crop(box) if box else img


def icon(logo: Image.Image, size: int, ratio: float, background=(255, 255, 255, 255)) -> Image.Image:
    """Logo centré sur fond blanc ; ratio = largeur maximale du logo par rapport à l'icône."""
    canvas = Image.new("RGBA", (size, size), background)
    scale = min(size * ratio / logo.width, size * ratio / logo.height)
    w, h = max(1, round(logo.width * scale)), max(1, round(logo.height * scale))
    resized = logo.resize((w, h), Image.LANCZOS)
    if scale > 1:
        # Agrandissement : léger renforcement des contours pour limiter le flou
        resized = resized.filter(ImageFilter.UnsharpMask(radius=1.2, percent=60, threshold=2))
    canvas.alpha_composite(resized, ((size - w) // 2, (size - h) // 2))
    return canvas


def fit(logo: Image.Image, size: int) -> Image.Image:
    """Logo ramené dans un carré de cette taille, fond transparent, proportions gardées."""
    scale = min(size / logo.width, size / logo.height)
    return logo.resize((max(1, round(logo.width * scale)), max(1, round(logo.height * scale))), Image.LANCZOS)


def main() -> None:
    given = len(sys.argv) > 1
    source = Path(sys.argv[1]) if given else PUBLIC / "logo.png"
    logo = trim(load(source))
    OUT.mkdir(parents=True, exist_ok=True)
    if given:
        fit(logo, 256).save(PUBLIC / "logo.png", optimize=True)
        favicon = Image.new("RGBA", (64, 64), (0, 0, 0, 0))
        small = fit(logo, 64)
        favicon.alpha_composite(small, ((64 - small.width) // 2, (64 - small.height) // 2))
        favicon.save(PUBLIC / "favicon.png", optimize=True)
    # « any » : logo presque bord à bord ; « maskable » : logo dans la zone sûre (cercle de 80 %) des icônes Android
    icon(logo, 192, 0.86).convert("RGB").save(OUT / "icon-192.png", optimize=True)
    icon(logo, 512, 0.86).convert("RGB").save(OUT / "icon-512.png", optimize=True)
    icon(logo, 192, 0.62).convert("RGB").save(OUT / "icon-maskable-192.png", optimize=True)
    icon(logo, 512, 0.62).convert("RGB").save(OUT / "icon-maskable-512.png", optimize=True)
    icon(logo, 180, 0.80).convert("RGB").save(OUT / "apple-touch-icon.png", optimize=True)
    print(f"Icônes créées dans {OUT} à partir de {source} ({logo.width} × {logo.height} px)")


if __name__ == "__main__":
    main()
