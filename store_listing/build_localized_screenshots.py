#!/usr/bin/env python3
"""Generate localized promotional store screenshots and App Store creative banners.

Outputs (all opaque RGB PNG, zero alpha channel):
  - store_listing/screenshots/localized/android-phone/<play-locale>/01..07.png  (1080x1920)
  - store_listing/screenshots/localized/iphone-69/<asc-locale>/01..06.png       (1320x2868)
  - store_listing/ios_creative/localized/<asc-locale>/search-3840x2560.png      (3840x2560)

Run:
    uv run --with pillow python3 store_listing/build_localized_screenshots.py
"""
import math
import pathlib
import subprocess
import tempfile
from PIL import Image, ImageDraw, ImageFilter, ImageFont

REPO = pathlib.Path(__file__).resolve().parent.parent
OUT_ANDROID = REPO / "store_listing/screenshots/localized/android-phone"
OUT_IOS = REPO / "store_listing/screenshots/localized/iphone-69"
OUT_CREATIVE = REPO / "store_listing/ios_creative/localized"

SRC_ANDROID = REPO / "store_listing/screenshots/phone_v1.10.2"
SRC_IOS = REPO / "store_listing/ios_screenshots/iphone-69"
APP_ICON = REPO / "ios/Assets.xcassets/AppIcon.appiconset/AppIcon.png"

FONT_BOLD_CANDIDATES = [
    "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
    "/usr/share/fonts/truetype/ubuntu/UbuntuSans[wdth,wght].ttf",
]
FONT_REG_CANDIDATES = [
    "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf",
    "/usr/share/fonts/truetype/ubuntu/UbuntuSans[wdth,wght].ttf",
]

def pick_font(candidates):
    for c in candidates:
        if pathlib.Path(c).exists():
            return c
    raise FileNotFoundError(candidates)

FONT_BOLD = pick_font(FONT_BOLD_CANDIDATES)
FONT_REG = pick_font(FONT_REG_CANDIDATES)

# Use DejaVuSans for crisp Cyrillic coverage if Ubuntu misses any glyph (Ubuntu has full Russian too!).
def load_font(path: str, size: int) -> ImageFont.FreeTypeFont:
    return ImageFont.truetype(path, size)

def fit_text(draw: ImageDraw.ImageDraw, text: str, font_path: str, start_size: int, max_width: int, min_size: int = 24):
    size = start_size
    while size >= min_size:
        f = load_font(font_path, size)
        bbox = draw.textbbox((0, 0), text, font=f)
        if bbox[2] - bbox[0] <= max_width:
            return f
        size -= 2
    return load_font(font_path, min_size)

# ---------------------------------------------------------------------------
# Copy tables — all 6 locales
# ---------------------------------------------------------------------------
ANDROID_SLIDES = [
    ("01_customize_3d.png", 535, 595),
    ("02_colour_picker.png", 518, 568),
    ("03_multicolour_ams.png", 518, 572),
    ("04_gcode_preview.png", 465, 525),
    ("05_discover_models.png", 455, 492),
    ("06_printer_control.png", 510, 558),
    ("07_themes.png", 595, 640),
]

ANDROID_COPY = {
    "en-US": [
        ("MAKERWORLD CUSTOMIZER", "Customize 3D Models\nRight on Your Phone", "Edit text, pick 48+ fonts & preview in live 3D"),
        ("COLOUR PICKER", "Pick Exact Filament\nColours in One Tap", "20 quick swatches plus custom RGB sliders"),
        ("MULTI-COLOUR AMS & CANVAS", "Automatic Multi-Colour\nSpool Matching", "Maps 3MF colours straight to your loaded spools"),
        ("ON-DEVICE SLICER", "Layer-by-Layer 3D\nG-code Preview", "OrcaSlicer 2.5.4 engine — no PC needed"),
        ("4 MODEL COMMUNITIES", "Discover Thousands\nof Printable Models", "MakerWorld, Printables, Thingiverse & Nexprint"),
        ("CLOUD & LAN CONTROL", "Monitor & Control\nEvery Printer Live", "Centauri Carbon, Bambu, Klipper & more"),
        ("LIGHT & DARK THEMES", "Crafted for Comfort\nDay or Night", "Warm light and sleek dark interfaces"),
    ],
    "de-DE": [
        ("MAKERWORLD-CUSTOMIZER", "3D-Modelle direkt\nam Handy anpassen", "Text ändern, 48+ Schriften & Live-3D-Vorschau"),
        ("FARBAUSWAHL", "Exakte Filamentfarben\nmit einem Tipp", "20 Schnellfarben plus eigene RGB-Regler"),
        ("MEHRFARBEN AMS & CANVAS", "Automatischer\nSpulenabgleich", "Ordnet 3MF-Farben deinen Spulen direkt zu"),
        ("SLICER AUF DEM GERÄT", "Schichtweise 3D-\nG-code-Vorschau", "OrcaSlicer-2.5.4-Engine — ganz ohne PC"),
        ("4 MODELL-PLATTFORMEN", "Tausende 3D-Modelle\ndirekt entdecken", "MakerWorld, Printables, Thingiverse & Nexprint"),
        ("CLOUD- & LAN-STEUERUNG", "Jeden Drucker live\nim Blick behalten", "Centauri Carbon, Bambu, Klipper & mehr"),
        ("HELL- & DUNKELMODUS", "Angenehmes Design\nbei Tag und Nacht", "Warmes Hell- und elegantes Dunkel-Design"),
    ],
    "fr-FR": [
        ("MAKERWORLD CUSTOMIZER", "Personnalisez vos 3D\nsur votre téléphone", "Texte, 48+ polices et aperçu 3D en direct"),
        ("SÉLECTEUR DE COULEURS", "Choisissez vos couleurs\nde filament en 1 tap", "20 nuances rapides et curseurs RVB"),
        ("MULTICOLORE AMS & CANVAS", "Association auto\ndes bobines AMS", "Relie vos couleurs 3MF aux bobines chargées"),
        ("SLICER INTÉGRÉ", "Aperçu G-code 3D\ncouche par couche", "Moteur OrcaSlicer 2.5.4 — sans PC"),
        ("4 BIBLIOTHÈQUES 3D", "Découvrez des milliers\nde modèles à imprimer", "MakerWorld, Printables, Thingiverse & Nexprint"),
        ("CONTRÔLE CLOUD & LAN", "Suivez et pilotez\nchaque imprimante", "Centauri Carbon, Bambu, Klipper et plus"),
        ("THÈMES CLAIR & SOMBRE", "Conçu pour le confort\njour et nuit", "Interfaces claires et sombres soignées"),
    ],
    "es-ES": [
        ("MAKERWORLD CUSTOMIZER", "Personaliza modelos 3D\nen tu móvil", "Edita texto, 48+ fuentes y vista 3D en vivo"),
        ("SELECTOR DE COLOR", "Elige colores exactos\nde filamento al toque", "20 muestras rápidas y controles RGB"),
        ("MULTICOLOR AMS & CANVAS", "Emparejamiento auto\nde bobinas AMS", "Asigna colores 3MF a tus bobinas cargadas"),
        ("LAMINADOR NATIVO", "Vista previa G-code 3D\ncapa por capa", "Motor OrcaSlicer 2.5.4 — sin usar PC"),
        ("4 COMUNIDADES 3D", "Descubre miles de\nmodelos imprimibles", "MakerWorld, Printables, Thingiverse y Nexprint"),
        ("CONTROL CLOUD Y LAN", "Supervisa y controla\ntu impresora en vivo", "Centauri Carbon, Bambu, Klipper y más"),
        ("TEMAS CLARO Y OSCURO", "Diseñado para imprimir\nde día o de noche", "Estilos cálido claro y oscuro elegante"),
    ],
    "it-IT": [
        ("MAKERWORLD CUSTOMIZER", "Personalizza modelli 3D\ndirettamente dal telefono", "Testo, 48+ font e anteprima 3D live"),
        ("SELETTORE COLORE", "Scegli i colori giusti\nin un solo tocco", "20 campioni rapidi e cursori RGB"),
        ("MULTICOLORE AMS & CANVAS", "Abbinamento auto\nbobine AMS", "Collega i colori 3MF alle bobine caricate"),
        ("SLICER SUL DISPOSITIVO", "Anteprima G-code 3D\nlayer per layer", "Motore OrcaSlicer 2.5.4 — senza PC"),
        ("4 COMMUNITY 3D", "Scopri migliaia di\nmodelli stampabili", "MakerWorld, Printables, Thingiverse e Nexprint"),
        ("CONTROLLO CLOUD E LAN", "Monitora e controlla\nogni stampante live", "Centauri Carbon, Bambu, Klipper e altro"),
        ("TEMI CHIARO E SCURO", "Pensato per il comfort\ngiorno e notte", "Temi chiaro caldo e scuro elegante"),
    ],
    "ru-RU": [
        ("MAKERWORLD CUSTOMIZER", "Настраивайте 3D-модели\nпрямо на телефоне", "Текст, 48+ шрифтов и живое 3D-превью"),
        ("ВЫБОР ЦВЕТА", "Точный цвет филамента\nв одно касание", "20 быстрых оттенков и ползунки RGB"),
        ("МНОГОЦВЕТ AMS & CANVAS", "Автоподбор катушек\nдля многоцветной печати", "Привязка цветов 3MF к вашим катушкам"),
        ("НАТИВНЫЙ СЛАЙСЕР", "Послойное 3D-превью\nG-code на телефоне", "Движок OrcaSlicer 2.5.4 — без ПК"),
        ("4 КАТАЛОГА МОДЕЛЕЙ", "Тысячи готовых\n3D-моделей для печати", "MakerWorld, Printables, Thingiverse, Nexprint"),
        ("CLOUD И LAN-КОНТРОЛЬ", "Мониторинг и управление\nпринтерами онлайн", "Centauri Carbon, Bambu, Klipper и др."),
        ("СВЕТЛАЯ И ТЁМНАЯ ТЕМЫ", "Удобный интерфейс\nднём и ночью", "Тёплая светлая и строгая тёмная темы"),
    ],
}

IOS_SLIDES = [
    "01-home.png",
    "02-print-setup-multicolour.png",
    "03-gcode-preview.png",
    "04-edit3d-text.png",
    "05-printer-camera.png",
    "06-files-gcode-history.png",
]

IOS_COPY = {
    "en-US": [
        ("4 MODEL COMMUNITIES", "Browse & Discover\n3D Models", "MakerWorld, Printables, Thingiverse & Nexprint"),
        ("MULTI-COLOUR AMS", "Easy Spool Mapping\nfor Every Print", "Auto-match 3MF colours to your printer slots"),
        ("METAL 3D PREVIEW", "Inspect Every Layer\nBefore Printing", "OrcaSlicer 2.5.4 engine with speed & travel views"),
        ("3D TEXT ENGRAVING", "Carve or Raise Text\non Any Surface", "Curved-surface wrapping & multi-colour slots"),
        ("LIVE PRINTER CONTROL", "Camera, Temps &\nControls in One Place", "Centauri Carbon, Bambu, COSMOS & Klipper"),
        ("G-CODE ARCHIVE", "Keep Every Sliced\nPrint Ready", "Re-print or share saved G-code anytime"),
    ],
    "de-DE": [
        ("4 MODELL-PLATTFORMEN", "3D-Modelle suchen\n& direkt laden", "MakerWorld, Printables, Thingiverse & Nexprint"),
        ("MEHRFARBEN AMS", "Einfacher Spulenabgleich\nfür jeden Druck", "3MF-Farben automatisch den Slots zuordnen"),
        ("METAL-3D-VORSCHAU", "Jede Schicht prüfen\nvor dem Druckstart", "OrcaSlicer 2.5.4 mit Tempo- & Leerfahrtansicht"),
        ("3D-TEXTGRAVUR", "Text auf jeder Fläche\ngravieren & prägen", "Passt sich gekrümmten Oberflächen an"),
        ("LIVE-STEUERUNG", "Kamera, Temperaturen\n& Steuerung vereint", "Centauri Carbon, Bambu, COSMOS & Klipper"),
        ("G-CODE-ARCHIV", "Alle geslicten Drucke\njederzeit griffbereit", "Gespeicherten G-code teilen oder nachdrucken"),
    ],
    "fr-FR": [
        ("4 BIBLIOTHÈQUES 3D", "Trouvez et chargez\nvos modèles 3D", "MakerWorld, Printables, Thingiverse & Nexprint"),
        ("MULTICOLORE AMS", "Association simple\ndes bobines AMS", "Reliez vos couleurs 3MF en un instant"),
        ("APERÇU METAL 3D", "Vérifiez chaque couche\navant d'imprimer", "Moteur OrcaSlicer 2.5.4 — vitesse & trajets"),
        ("GRAVURE TEXTE 3D", "Gravez du texte sur\ntoutes les surfaces", "Texte courbé et emplacements multicolores"),
        ("CONTRÔLE EN DIRECT", "Caméra, températures\net contrôles réunis", "Centauri Carbon, Bambu, COSMOS & Klipper"),
        ("ARCHIVE G-CODE", "Tous vos G-code\nprêts à réimprimer", "Partagez ou relancez vos impressions"),
    ],
    "es-ES": [
        ("4 COMUNIDADES 3D", "Busca y descarga\nmodelos 3D", "MakerWorld, Printables, Thingiverse y Nexprint"),
        ("MULTICOLOR AMS", "Emparejamiento fácil\nde bobinas AMS", "Asigna colores 3MF a tus ranuras"),
        ("VISTA METAL 3D", "Revisa cada capa\nantes de imprimir", "OrcaSlicer 2.5.4 con vistas de velocidad y viajes"),
        ("GRABADO TEXTO 3D", "Graba o eleva texto\nen cualquier cara", "Adaptación a superficies curvas y AMS"),
        ("CONTROL EN VIVO", "Cámara, temperaturas\ny controles unidos", "Centauri Carbon, Bambu, COSMOS y Klipper"),
        ("ARCHIVO G-CODE", "Tus archivos G-code\nlistos para reimprimir", "Comparte o repite tus impresiones"),
    ],
    "it": [
        ("4 COMMUNITY 3D", "Scopri e scarica\nmodelli 3D", "MakerWorld, Printables, Thingiverse e Nexprint"),
        ("MULTICOLORE AMS", "Abbinamento rapido\ndelle bobine AMS", "Collega i colori 3MF agli slot della stampante"),
        ("ANTEPRIMA METAL 3D", "Controlla ogni layer\nprima di stampare", "OrcaSlicer 2.5.4 con viste velocità e percorsi"),
        ("INCISIONE TESTO 3D", "Incidi o solleva testo\nsu ogni superficie", "Adattamento su superfici curve e slot AMS"),
        ("CONTROLLO LIVE", "Videocamera, temp.\ne controlli in un tap", "Centauri Carbon, Bambu, COSMOS e Klipper"),
        ("ARCHIVIO G-CODE", "Tutti i G-code\npronti da ristampare", "Condividi o rilancia i tuoi file salvati"),
    ],
    "ru": [
        ("4 КАТАЛОГА МОДЕЛЕЙ", "Ищите и загружайте\n3D-модели", "MakerWorld, Printables, Thingiverse, Nexprint"),
        ("МНОГОЦВЕТ AMS", "Удобный подбор\nкатушек для печати", "Автопривязка цветов 3MF к слотам"),
        ("METAL 3D ПРЕВЬЮ", "Проверьте каждый слой\nперед печатью", "OrcaSlicer 2.5.4: скорость и траектории"),
        ("ГРАВИРОВКА ТЕКСТА", "Текст на любой грани\nи изогнутой форме", "Вдавливание, рельеф и цвета AMS"),
        ("ЖИВОЙ КОНТРОЛЬ", "Камера, температуры\nи управление рядом", "Centauri Carbon, Bambu, COSMOS и Klipper"),
        ("АРХИВ G-CODE", "Все готовые файлы\nвсегда под рукой", "Повторная печать и экспорт G-code"),
    ],
}

CREATIVE_COPY = {
    "en-US": ("Slice & print", "from your iPhone"),
    "de-DE": ("Slicen & drucken", "direkt vom iPhone"),
    "fr-FR": ("Tranchez & imprimez", "depuis votre iPhone"),
    "es-ES": ("Lamina e imprime", "desde tu iPhone"),
    "it": ("Slice e stampa", "dal tuo iPhone"),
    "ru": ("Слайсинг и печать", "прямо с iPhone"),
}

# ---------------------------------------------------------------------------
# Drawing helpers
# ---------------------------------------------------------------------------
def draw_centered_pill(draw: ImageDraw.ImageDraw, cx: int, y: int, text: str, font_path: str, size: int,
                       bg_rgba, border_rgba, fg_rgb, max_w: int):
    font = fit_text(draw, text, font_path, size, max_w - 60, min_size=18)
    bb = draw.textbbox((0, 0), text, font=font)
    tw, th = bb[2] - bb[0], bb[3] - bb[1]
    pad_x, pad_y = 32, 16
    rw, rh = tw + pad_x * 2, th + pad_y * 2
    x0, y0 = cx - rw // 2, y
    draw.rounded_rectangle([x0, y0, x0 + rw, y0 + rh], radius=rh // 2, fill=bg_rgba, outline=border_rgba, width=2)
    draw.text((cx - tw // 2 - bb[0], y0 + pad_y - bb[1]), text, font=font, fill=fg_rgb)
    return y0 + rh

def draw_centered_lines(draw: ImageDraw.ImageDraw, cx: int, y: int, text: str, font_path: str,
                        start_size: int, fill_rgb, max_w: int, line_gap: int = 12) -> int:
    lines = text.split("\n")
    # Use a single consistent font size that fits the widest line
    size = start_size
    while size >= 28:
        f = load_font(font_path, size)
        if all((draw.textbbox((0, 0), ln, font=f)[2] - draw.textbbox((0, 0), ln, font=f)[0]) <= max_w for ln in lines):
            break
        size -= 2
    f = load_font(font_path, max(size, 28))
    cur_y = y
    for ln in lines:
        bb = draw.textbbox((0, 0), ln, font=f)
        tw, th = bb[2] - bb[0], bb[3] - bb[1]
        draw.text((cx - tw // 2 - bb[0], cur_y - bb[1]), ln, font=f, fill=fill_rgb)
        cur_y += th + line_gap
    return cur_y

def build_android_slide(src_path: pathlib.Path, out_path: pathlib.Path, pill: str, headline: str, sub: str,
                        solid_end: int, fade_end: int):
    im = Image.open(src_path).convert("RGBA")
    w, h = im.size  # 1080x1920
    # Paint a smooth dark-slate header band covering the baked English pill/headline/subtitle
    # and feather smoothly into the ambient glow below so the phone frame + glow stay pristine.
    overlay = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    px = overlay.load()
    bg = im.getpixel((30, 30))[:3]
    for y in range(fade_end):
        if y < solid_end:
            a = 255
        else:
            t = (y - solid_end) / max(1, (fade_end - solid_end))
            a = int(255 * (1.0 - t * t * (3 - 2 * t)))
        for x in range(w):
            px[x, y] = (bg[0], bg[1], bg[2], a)
    im = Image.alpha_composite(im, overlay)

    draw = ImageDraw.Draw(im, "RGBA")
    y_after_pill = draw_centered_pill(
        draw, w // 2, 74, pill, FONT_BOLD, 23,
        bg_rgba=(32, 40, 44, 210), border_rgba=(120, 145, 145, 140), fg_rgb=(215, 228, 225), max_w=w - 100
    )
    y_after_hl = draw_centered_lines(
        draw, w // 2, y_after_pill + 38, headline, FONT_BOLD, 64, (248, 248, 248), max_w=w - 100, line_gap=16
    )
    draw_centered_lines(
        draw, w // 2, y_after_hl + 24, sub, FONT_REG, 30, (206, 212, 216), max_w=w - 100, line_gap=8
    )

    out_path.parent.mkdir(parents=True, exist_ok=True)
    im.convert("RGB").save(out_path, "PNG")

def make_ios_brand_canvas(w: int, h: int) -> Image.Image:
    # Cream base (#F5EEE7) with peach center, teal bottom-right, mint top-left radial glows
    base = Image.new("RGBA", (w, h), (245, 238, 231, 255))
    def add_glow(cx, cy, radius, color_rgb, peak_alpha):
        glow = Image.new("RGBA", (w // 4, h // 4), (0, 0, 0, 0))
        gd = ImageDraw.Draw(glow)
        gcx, gcy, gr = cx / 4, cy / 4, radius / 4
        steps = 28
        for i in range(steps, 0, -1):
            frac = i / steps
            r = gr * frac
            a = int(peak_alpha * (1.0 - frac) ** 1.3)
            if a <= 0:
                continue
            gd.ellipse([gcx - r, gcy - r, gcx + r, gcy + r], fill=(color_rgb[0], color_rgb[1], color_rgb[2], a))
        glow = glow.resize((w, h), Image.Resampling.BILINEAR)
        return Image.alpha_composite(base, glow)
    base = add_glow(w * 0.5, h * 0.52, max(w, h) * 0.65, (248, 210, 182), 140)
    base = add_glow(w * 0.88, h * 0.90, max(w, h) * 0.52, (166, 214, 200), 170)
    base = add_glow(w * 0.12, h * 0.10, max(w, h) * 0.45, (206, 236, 222), 150)

    # Gold plus sparkles matching AppIcon / creative assets
    d = ImageDraw.Draw(base, "RGBA")
    for sx, sy, sz, alpha in [
        (int(w * 0.09), int(h * 0.19), 52, 125),
        (int(w * 0.91), int(h * 0.16), 44, 110),
        (int(w * 0.89), int(h * 0.86), 58, 120),
        (int(w * 0.08), int(h * 0.82), 40, 100),
    ]:
        t = max(8, int(sz * 0.28))
        col = (232, 184, 74, alpha)
        d.line([(sx - sz // 2, sy), (sx + sz // 2, sy)], fill=col, width=t)
        d.line([(sx, sy - sz // 2), (sx, sy + sz // 2)], fill=col, width=t)
    return base

def frame_iphone(shot_path: pathlib.Path, target_w: int) -> Image.Image:
    raw = Image.open(shot_path).convert("RGBA")
    sw = target_w
    sh = int(raw.height * (target_w / raw.width))
    raw = raw.resize((sw, sh), Image.Resampling.LANCZOS)
    bezel = max(24, int(sw * 0.032))
    r_screen = int(sw * 0.11)
    r_outer = r_screen + bezel
    pad = 80
    fw, fh = sw + bezel * 2, sh + bezel * 2

    canvas = Image.new("RGBA", (fw + pad * 2, fh + pad * 2), (0, 0, 0, 0))
    # Soft drop shadow
    shadow = Image.new("RGBA", canvas.size, (0, 0, 0, 0))
    sd = ImageDraw.Draw(shadow)
    sd.rounded_rectangle([pad, pad + 32, pad + fw, pad + 32 + fh], radius=r_outer, fill=(65, 38, 22, 85))
    shadow = shadow.filter(ImageFilter.GaussianBlur(36))
    canvas = Image.alpha_composite(canvas, shadow)

    # Dark hardware bezel
    bd = ImageDraw.Draw(canvas)
    bd.rounded_rectangle([pad, pad, pad + fw, pad + fh], radius=r_outer, fill=(28, 28, 32, 255),
                         outline=(88, 88, 94, 255), width=5)

    # Rounded screen mask
    mask = Image.new("L", (sw, sh), 0)
    md = ImageDraw.Draw(mask)
    md.rounded_rectangle([0, 0, sw, sh], radius=r_screen, fill=255)
    canvas.paste(raw, (pad + bezel, pad + bezel), mask)
    return canvas

def build_ios_slide(shot_path: pathlib.Path, out_path: pathlib.Path, pill: str, headline: str, sub: str):
    w, h = 1320, 2868
    im = make_ios_brand_canvas(w, h)
    d = ImageDraw.Draw(im, "RGBA")

    y_after_pill = draw_centered_pill(
        d, w // 2, 130, pill, FONT_BOLD, 30,
        bg_rgba=(255, 250, 244, 225), border_rgba=(217, 79, 61, 120), fg_rgb=(196, 62, 46), max_w=w - 140
    )
    y_after_hl = draw_centered_lines(
        d, w // 2, y_after_pill + 50, headline, FONT_BOLD, 92, (43, 36, 32), max_w=w - 130, line_gap=20
    )
    y_after_sub = draw_centered_lines(
        d, w // 2, y_after_hl + 30, sub, FONT_REG, 40, (98, 86, 78), max_w=w - 140, line_gap=10
    )

    framed = frame_iphone(shot_path, target_w=960)
    phone_y = max(y_after_sub + 10, 620)
    phone_x = (w - framed.width) // 2
    im.alpha_composite(framed, (phone_x, phone_y))

    out_path.parent.mkdir(parents=True, exist_ok=True)
    im.convert("RGB").save(out_path, "PNG")

def build_ios_search_creative(asc_locale: str, line1: str, line2: str, out_path: pathlib.Path):
    """Build 3840x2560 App Store search creative matching store_listing/ios_creative/build.sh."""
    base_search = REPO / "store_listing/ios_creative/search-3840x2560.png"
    # Render clean localized canvas + mascot + phones using ImageMagick (reusing exact build.sh look)
    with tempfile.TemporaryDirectory() as td:
        tmp = pathlib.Path(td)
        # Cut mascot from AppIcon just like build.sh
        subprocess.run([
            "convert", str(APP_ICON), "-colorspace", "gray", "-threshold", "22%", "-negate",
            "-fill", "red", "-draw", "color 0,0 floodfill", "-fill", "white", "+opaque", "red",
            "-fill", "black", "-opaque", "red", str(tmp / "blob.png"),
        ], check=True)
        subprocess.run([
            "convert", str(APP_ICON), "-fx", "(r>0.75 && g>0.55 && b<0.5) ? 1 : 0",
            "-colorspace", "gray", str(tmp / "gold.png"),
        ], check=True)
        subprocess.run([
            "convert", str(tmp / "blob.png"), str(tmp / "gold.png"), "-compose", "lighten",
            "-composite", "-morphology", "close", "disk:2", "-blur", "0x1.2", str(tmp / "mask.png"),
        ], check=True)
        subprocess.run([
            "convert", str(APP_ICON), str(tmp / "mask.png"), "-alpha", "off",
            "-compose", "CopyOpacity", "-composite", "-trim", "+repage", str(tmp / "mascot.png"),
        ], check=True)

        im = make_ios_brand_canvas(3840, 2560)
        mascot = Image.open(tmp / "mascot.png").convert("RGBA")
        mw = int(mascot.width * 0.5)
        mh = int(mascot.height * 0.5)
        mascot = mascot.resize((mw, mh), Image.Resampling.LANCZOS)
        im.alpha_composite(mascot, (880 - mw // 8, 1000 - mh // 2))

        p1 = frame_iphone(SRC_IOS / "02-print-setup-multicolour.png", 680).rotate(6, expand=True, resample=Image.Resampling.BICUBIC)
        p2 = frame_iphone(SRC_IOS / "03-gcode-preview.png", 680).rotate(-6, expand=True, resample=Image.Resampling.BICUBIC)
        im.alpha_composite(p1, (2600 - p1.width // 2, 1480 - p1.height // 2))
        im.alpha_composite(p2, (3180 - p2.width // 2, 1430 - p2.height // 2))

        d = ImageDraw.Draw(im, "RGBA")
        f1 = fit_text(d, line1, FONT_BOLD, 128, 1140, min_size=72)
        f2 = fit_text(d, line2, FONT_BOLD, 128, 1140, min_size=72)
        d.text((800, 1230), line1, font=f1, fill=(43, 36, 32))
        d.text((800, 1420), line2, font=f2, fill=(217, 79, 61))

        out_path.parent.mkdir(parents=True, exist_ok=True)
        im.convert("RGB").save(out_path, "PNG")

def main():
    a_count = 0
    for loc, rows in ANDROID_COPY.items():
        for (fname, solid_end, fade_end), (pill, hl, sub) in zip(ANDROID_SLIDES, rows):
            build_android_slide(SRC_ANDROID / fname, OUT_ANDROID / loc / fname, pill, hl, sub, solid_end, fade_end)
            a_count += 1
    print(f"Generated {a_count} localized Android Play Store phone slides (1080x1920)")

    i_count = 0
    for loc, rows in IOS_COPY.items():
        for fname, (pill, hl, sub) in zip(IOS_SLIDES, rows):
            build_ios_slide(SRC_IOS / fname, OUT_IOS / loc / fname, pill, hl, sub)
            i_count += 1
    print(f"Generated {i_count} localized iOS App Store iPhone 6.9\" slides (1320x2868)")

    c_count = 0
    for loc, (l1, l2) in CREATIVE_COPY.items():
        build_ios_search_creative(loc, l1, l2, OUT_CREATIVE / loc / "search-3840x2560.png")
        c_count += 1
    print(f"Generated {c_count} localized App Store search creative banners (3840x2560)")

if __name__ == "__main__":
    main()
