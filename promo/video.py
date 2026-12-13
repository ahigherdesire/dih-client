"""Renders the DIH Client meme short frame by frame and muxes it with out/mix.wav."""
import io
import math
import os
import random
import subprocess

from PIL import Image, ImageDraw, ImageEnhance, ImageFilter, ImageFont, ImageOps

from timeline import *

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
OUT = os.path.join(HERE, "out")
TEX = os.path.join(ROOT, "src/main/resources/assets/dihclient/textures/gui/title")

BLACK_F = "/usr/share/fonts/opentype/montserrat/Montserrat-Black.otf"
BEBAS_F = "/usr/share/fonts/opentype/bebas-neue/BebasNeue-Bold.otf"
BLUE = (61, 111, 255)
CYAN = (90, 200, 255)
RED = (235, 33, 46)  # only for the -1000 AURA stamp
NAVY = (8, 18, 60)
GOLD = (255, 204, 0)
BG = (11, 12, 16)

_font_cache = {}


def font(path, size):
    k = (path, size)
    if k not in _font_cache:
        _font_cache[k] = ImageFont.truetype(path, size)
    return _font_cache[k]


# ---------- assets ----------
LOGO = Image.open(os.path.join(TEX, "loading_logo.png")).convert("RGBA")
def _blue_icon():
    """The DIH icon with its red corner square recoloured light blue, so the whole video stays blue."""
    import numpy as np
    im = Image.open(os.path.join(ROOT, "src/main/resources/assets/dihclient/icon.png")).convert("RGBA").resize((420, 420), Image.LANCZOS)
    a = np.array(im)
    r, g, b = a[..., 0].astype(int), a[..., 1].astype(int), a[..., 2].astype(int)
    red = (r > 120) & (r > g + 60) & (r > b + 60)
    a[red, 0], a[red, 1], a[red, 2] = 90, 200, 255
    return Image.fromarray(a, "RGBA")


ICON = _blue_icon()
OG = Image.open(os.path.join(ROOT, "website/assets/og.png")).convert("RGB")
PIXELS = OG.crop((660, 0, 1040, 470)).resize((1700, 1984), Image.NEAREST)


def cover(im, zoom=1.0, rot=0.0, cx=0.5, cy=0.5):
    """Scale `im` to cover the frame at `zoom`, optional rotation, centered on (cx, cy)."""
    s = max(W / im.width, H / im.height) * zoom
    r = im.resize((int(im.width * s) + 1, int(im.height * s) + 1), Image.BILINEAR)
    if rot:
        r = r.rotate(rot, Image.BILINEAR, expand=False)
    x = int((r.width - W) * cx)
    y = int((r.height - H) * cy)
    return r.crop((x, y, x + W, y + H))


def paste_c(dst, src, cx, cy, scale=1.0, rot=0.0):
    if scale != 1.0:
        src = src.resize((max(1, int(src.width * scale)), max(1, int(src.height * scale))), Image.LANCZOS)
    if rot:
        src = src.rotate(rot, Image.BICUBIC, expand=True)
    dst.alpha_composite(src, (int(cx - src.width / 2), int(cy - src.height / 2))) if dst.mode == "RGBA" else \
        dst.paste(src, (int(cx - src.width / 2), int(cy - src.height / 2)), src)


def wrap(text, f, maxw, draw):
    words, lines, cur = text.split(), [], ""
    for w_ in words:
        test = (cur + " " + w_).strip()
        if draw.textlength(test, font=f) <= maxw or not cur:
            cur = test
        else:
            lines.append(cur)
            cur = w_
    lines.append(cur)
    return lines


def caption(img, text, y, size=78, fill=(255, 255, 255), path=BLACK_F, stroke=10, maxw=960, scale=1.0, highlight=None):
    """TikTok-style caption: centered, heavy black outline. `highlight` words get colored."""
    d = ImageDraw.Draw(img)
    f = font(path, int(size * scale))
    lines = wrap(text, f, maxw, d)
    lh = int(size * scale * 1.12)
    top = y - lh * len(lines) / 2
    for i, line in enumerate(lines):
        words = line.split(" ")
        total = d.textlength(line, font=f)
        x = W / 2 - total / 2
        for wd in words:
            col = fill
            if highlight and wd.strip(":?!,.'\"").upper() in highlight:
                col = highlight[wd.strip(":?!,.'\"").upper()]
            d.text((x, top + i * lh), wd, font=f, fill=col, stroke_width=int(stroke * scale), stroke_fill=(0, 0, 0))
            x += d.textlength(wd + " ", font=f)


def deep_fry(img, amount=1.0):
    im = img.convert("RGB")
    im = ImageEnhance.Contrast(im).enhance(1 + 1.2 * amount)
    im = ImageEnhance.Color(im).enhance(1 + 2.5 * amount)
    im = ImageEnhance.Sharpness(im).enhance(1 + 6 * amount)
    buf = io.BytesIO()
    im.save(buf, "JPEG", quality=max(4, int(30 - 26 * amount)))
    return Image.open(io.BytesIO(buf.getvalue())).convert("RGBA")


def shake_offset(t, t0, power=40, decay=7):
    if t < t0:
        return 0, 0
    a = power * math.exp(-(t - t0) * decay)
    r = random.Random(int(t * 1000))
    return int(r.uniform(-a, a)), int(r.uniform(-a, a))


def flash(img, t, t0, col=(255, 255, 255), dur=0.12):
    if t0 <= t < t0 + dur:
        a = int(255 * (1 - (t - t0) / dur))
        ov = Image.new("RGBA", img.size, col + (a,))
        img.alpha_composite(ov)


_VIG = {}


def vig(img, glow=False):
    """Darken (or glow blue) the edges; the center stays clean."""
    if glow not in _VIG:
        import numpy as np
        y, x = np.mgrid[0:H, 0:W]
        r = np.sqrt(((x - W / 2) / (W * 0.62)) ** 2 + ((y - H / 2) / (H * 0.62)) ** 2)
        a = np.clip((r - 0.45) / 0.55, 0, 1) ** 1.6 * (235 if glow else 215)
        o = Image.new("RGBA", (W, H), ((20, 70, 255) if glow else (0, 0, 0)) + (0,))
        o.putalpha(Image.fromarray(a.astype("uint8"), "L"))
        _VIG[glow] = o
    img.alpha_composite(_VIG[glow])


def ease_out(x):
    x = min(max(x, 0), 1)
    return 1 - (1 - x) ** 3


def pop(t, t0, dur=0.18, over=1.25):
    """Scale for a 'pop in': starts big, settles to 1."""
    if t < t0:
        return 0
    x = min((t - t0) / dur, 1)
    return over - (over - 1) * ease_out(x)


def beat_pulse(t, t0):
    if t < t0:
        return 0
    ph = ((t - t0) / BEAT) % 1
    return math.exp(-ph * 6)


def chat_line(img, text, y, t, t0):
    """Minecraft-style chat line that types itself out."""
    n = int(max(0, t - t0) * 40)
    shown = text[:n]
    if not shown:
        return
    d = ImageDraw.Draw(img)
    f = font("/usr/share/fonts/truetype/dejavu/DejaVuSansMono-Bold.ttf", 46)
    tw = d.textlength(text, font=f)
    x0 = W / 2 - tw / 2 - 24
    d.rectangle((x0, y - 12, x0 + tw + 48, y + 62), fill=(0, 0, 0, 170))
    d.text((x0 + 24, y), shown + ("_" if int(t * 4) % 2 == 0 else ""), font=f, fill=(255, 255, 255))


# ---------- memes ----------
MEMES = os.path.join(HERE, "memes")
_meme_cache = {}


def meme(name, crop=None):
    """Load a meme from promo/memes, optionally cropped by fractions (l, t, r, b)."""
    k = (name, crop)
    if k not in _meme_cache:
        f = [x for x in os.listdir(MEMES) if x.rsplit(".", 1)[0] == name][0]
        im = Image.open(os.path.join(MEMES, f)).convert("RGBA")
        if crop:
            l, t_, r, b_ = crop
            im = im.crop((int(l * im.width), int(t_ * im.height), int(r * im.width), int(b_ * im.height)))
        _meme_cache[k] = im
    return _meme_cache[k]


def meme_card(img, m, cx, cy, width, scale=1.0, rot=0.0, border=8):
    w = int(width * scale)
    h = int(m.height * w / m.width)
    card = Image.new("RGBA", (w + 2 * border, h + 2 * border), (0, 0, 0, 255))
    card.paste(m.resize((w, h), Image.LANCZOS), (border, border))
    paste_c(img, card, cx, cy, 1.0, rot)


def make_icon(name, size=440):
    """Feature icon from icons/ (Lucide, ISC), recoloured brand blue with a black outline so it reads on any background."""
    im = Image.open(os.path.join(HERE, "icons", name + ".png")).convert("RGBA")
    im.thumbnail((size, size), Image.LANCZOS)
    blue = Image.new("RGBA", im.size, BLUE + (255,))
    blue.putalpha(im.getchannel("A"))
    im = blue
    pad = 24
    out = Image.new("RGBA", (im.width + 2 * pad, im.height + 2 * pad), (0, 0, 0, 0))
    a = im.getchannel("A")
    shadow = Image.new("RGBA", out.size, (0, 0, 0, 0))
    shadow.paste((0, 0, 0, 255), (pad, pad), a)
    shadow = shadow.filter(ImageFilter.MaxFilter(17))
    out.alpha_composite(shadow)
    out.alpha_composite(im, (pad, pad))
    return out


ICONS = {f[1]: make_icon(f[1]) for f in FEATURES}


# ---------- fake "normal client" clutter ----------

def make_clutter():
    r = random.Random(400)
    im = Image.new("RGBA", (W, H), (40, 40, 46, 255))
    d = ImageDraw.Draw(im)
    f = font("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", 18)
    names = ["AutoThing", "Module", "Toggle", "Spammer", "NoClue", "Useless", "Button", "KillAura?", "Mode 2",
             "Setting", "Unused", "Legacy", "TestMod", "AutoAuto", "Thing", "Option", "Feature", "WIP"]
    cw, ch = 135, 40
    for y in range(0, H, ch + 6):
        for x in range(0, W, cw + 6):
            col = (r.randint(50, 140), r.randint(50, 140), r.randint(50, 140), 255)
            d.rectangle((x, y, x + cw, y + ch), fill=col, outline=(0, 0, 0))
            d.text((x + 6, y + 10), f"{r.choice(names)} {r.randint(1, 400)}", font=f, fill=(230, 230, 230))
    return im


CLUTTER = ImageEnhance.Color(make_clutter().convert("RGB")).enhance(0.3).convert("RGBA")
CLUTTER.alpha_composite(Image.new("RGBA", (W, H), (0, 0, 0, 120)))


# ---------- edit effects ----------

def rgb_split(img, px):
    """Chromatic aberration: red shifted right, blue shifted left."""
    if px < 1:
        return img
    r, g, b, a = img.split()
    r = r.transform(img.size, Image.AFFINE, (1, 0, -px, 0, 1, 0))
    b = b.transform(img.size, Image.AFFINE, (1, 0, px, 0, 1, 0))
    return Image.merge("RGBA", (r, g, b, a))


def speed_lines(img, t, t0, dur=0.5, n=70):
    """Anime speed lines bursting from the center after a hit."""
    if not (t0 <= t < t0 + dur):
        return
    k = (t - t0) / dur
    ov = Image.new("RGBA", (W, H), (0, 0, 0, 0))
    d = ImageDraw.Draw(ov)
    r = random.Random(int(t0 * 100))
    for _ in range(n):
        ang = r.uniform(0, 2 * math.pi)
        r0 = r.uniform(380, 700) + 500 * k
        r1 = r0 + r.uniform(250, 700)
        w_ = r.randint(3, 10)
        d.line((W / 2 + r0 * math.cos(ang), H / 2 + r0 * math.sin(ang),
                W / 2 + r1 * math.cos(ang), H / 2 + r1 * math.sin(ang)), fill=(255, 255, 255, int(200 * (1 - k))), width=w_)
    img.alpha_composite(ov)


def hit_amount(t):
    """1.0 right on an edit hit, decaying over ~0.2 s."""
    best = 0.0
    for h in HITS:
        if h <= t < h + 0.4:
            best = max(best, math.exp(-(t - h) * 14))
    return best


def grain(img, t, amount=14):
    n = Image.effect_noise((W // 4, H // 4), amount).resize((W, H), Image.NEAREST)
    n = Image.merge("RGBA", (n, n, n, Image.new("L", (W, H), 22)))
    img.alpha_composite(n)


def blue_grade(img, amount=0.35):
    """Pull an image toward the DIH blue scheme."""
    tint = Image.new("RGBA", img.size, (30, 60, 160, int(255 * amount)))
    out = img.copy()
    out.alpha_composite(tint)
    return out


# ---------- original pixel diamond (drawn here, not a Minecraft texture) ----------
_GEM = ["..111111..",
        ".13332221.",
        "1343322221",
        "1333222221",
        ".13322221.",
        "..132221..",
        "...1221...",
        "....11...."]
_GEM_COL = {"1": (12, 40, 110, 255), "2": (40, 130, 235, 255), "3": (120, 205, 255, 255), "4": (255, 255, 255, 255)}


def make_gem(px=14):
    g = Image.new("RGBA", (10 * px, 8 * px), (0, 0, 0, 0))
    d = ImageDraw.Draw(g)
    for y, row in enumerate(_GEM):
        for x, c in enumerate(row):
            if c in _GEM_COL:
                d.rectangle((x * px, y * px, x * px + px - 1, y * px + px - 1), fill=_GEM_COL[c])
    return g


GEM = make_gem()


# ---------- scenes ----------

def mc_chat(img, name, msg, y, t, t0, cps=26):
    """One Minecraft-style chat line, big enough to read on a phone, typing out."""
    d = ImageDraw.Draw(img)
    f = font("/usr/share/fonts/truetype/dejavu/DejaVuSansMono-Bold.ttf", 54)
    tag = f"<{name}> "
    n = int(max(0, t - t0) * cps)
    shown = msg[:n]
    full_w = d.textlength(tag + msg, font=f)
    x0 = W / 2 - full_w / 2
    d.rectangle((x0 - 26, y - 18, x0 + full_w + 26, y + 78), fill=(0, 0, 0, 175))
    d.text((x0, y), tag, font=f, fill=GOLD)
    cur = "_" if int(t * 4) % 2 == 0 and n < len(msg) + 8 else ""
    d.text((x0 + d.textlength(tag, font=f), y), shown + cur, font=f, fill=(255, 255, 255))


def scene_chat(t):
    img = cover(PIXELS, 1.05 + 0.04 * t).convert("RGBA")
    img.alpha_composite(Image.new("RGBA", (W, H), BG + (190,)))
    vig(img)
    caption(img, "POV: you join a minecraft server with", 560, 80)
    lg = LOGO.resize((900, int(900 * LOGO.height / LOGO.width)), Image.LANCZOS)
    paste_c(img, lg, W / 2, 740, pop(t, 0.2, 0.2, 1.3) or 1)
    mc_chat(img, "Admin", "who is this new guy??", 1150, t, CHAT + 0.15)
    return img


def scene_steve(t):
    lt = t - STEVE
    img = Image.new("RGBA", (W, H), (0, 0, 0, 255))
    paste_c(img, ICON, W / 2, 960, 1.55 * (1 + 0.12 * lt))
    img = deep_fry(img, 0.3)
    vig(img, glow=True)
    caption(img, "him:", 330, 130)
    if lt > 0.05:
        caption(img, "\"I...", 1460, 130, path=BEBAS_F, stroke=10)
    if lt > STEVE_AM:
        caption(img, "AM STEVE.\"", 1610, 150, path=BEBAS_F, stroke=10, fill=CYAN, scale=pop(t, STEVE + STEVE_AM, 0.1, 1.4))
    flash(img, t, STEVE, (255, 255, 255), 0.1)
    return img


def scene_normal(t):
    lt = t - NORMAL
    img = CLUTTER.copy()
    caption(img, "normal clients:", 330, 110)
    caption(img, "400 random buttons nobody uses", 820, 84, scale=1 + 0.03 * lt)
    if t >= NORMAL_AURA:
        s = pop(t, NORMAL_AURA, 0.12, 2.2)
        st = Image.new("RGBA", (900, 260), (0, 0, 0, 0))
        d = ImageDraw.Draw(st)
        d.rounded_rectangle((10, 10, 890, 250), 30, outline=RED, width=18)
        d.text((450, 135), "-1000 AURA", font=font(BEBAS_F, 165), fill=RED, anchor="mm")
        paste_c(img, st, W / 2, 1250, s, rot=-12)
    return img


def scene_meanwhile(t):
    lt = (t - MEANWHILE) / (DROP - MEANWHILE)
    img = Image.new("RGBA", (W, H), (0, 0, 0, 255))
    caption(img, "meanwhile", 760, 90, fill=(200, 200, 200))
    caption(img, "DIH CLIENT:", 960, 150, path=BEBAS_F, fill=BLUE, scale=1 + 0.6 * lt ** 2, stroke=8)
    return img


TINTS = [(10, 20, 70, 150), (0, 40, 120, 140), (0, 50, 70, 150), (20, 10, 90, 150)]


def bg_drop(t):
    """DIH's own pixel-block look (from the site's og image), punching in on every beat."""
    i = int((t - DROP) / (BEAT * 2)) % len(TINTS)
    z = 1.05 + 0.1 * beat_pulse(t, DROP)
    img = cover(PIXELS, z, cx=0.5 + 0.3 * math.sin((t - DROP) * 0.7), cy=0.5).convert("RGBA")
    img.alpha_composite(Image.new("RGBA", (W, H), TINTS[i]))
    vig(img)
    return img


def aura_counter(img, n, t, t_hit):
    s = 1 + 0.35 * math.exp(-max(0, t - t_hit) * 10) if t >= t_hit else 1
    d = ImageDraw.Draw(img)
    f = font(BEBAS_F, int(86 * s))
    d.text((W / 2, 230), f"AURA: +{n:,}", font=f, fill=GOLD, anchor="mm", stroke_width=8, stroke_fill=(0, 0, 0))


def scene_drop(t):
    img = bg_drop(t)
    speed_lines(img, t, DROP, 0.9)
    lg = LOGO.resize((980, int(980 * LOGO.height / LOGO.width)), Image.LANCZOS)
    s = pop(t, DROP, 0.15, 1.8) * (1 + 0.06 * beat_pulse(t, DROP))
    paste_c(img, ICON, W / 2, 760, 0.9 * s)
    paste_c(img, lg, W / 2, 1120, s)
    caption(img, "the client that doesn't think you're stupid", 1370, 56, maxw=900)
    flash(img, t, DROP, (255, 255, 255), 0.15)
    return img


def scene_feature(t):
    i = min(int((t - FEAT_START) / FEAT_LEN), len(FEATURES) - 1)
    t0 = FEAT_START + i * FEAT_LEN
    name, icon, cmd = FEATURES[i]
    img = bg_drop(t)
    speed_lines(img, t, t0, 0.35, 40)
    p = beat_pulse(t, DROP)
    paste_c(img, ICONS[icon], W / 2, 740 - 20 * p, pop(t, t0, 0.15, 1.6) * (1 + 0.06 * p),
            rot=(-1) ** i * 10 * math.exp(-(t - t0) * 6))
    caption(img, name, 1260, 150, path=BEBAS_F, stroke=9, scale=pop(t, t0, 0.12, 1.3), highlight={"#AI": CYAN})
    chat_line(img, cmd, 1470, t, t0 + 0.12)
    aura_counter(img, 1000 * (i + 1), t, t0)
    flash(img, t, t0, (255, 255, 255) if i % 2 == 0 else BLUE, 0.08)
    return img


CHEST_COUNTS = [64, 512, 4096, 32768, 262144, 999999]


def scene_chest(t):
    k = min(int((t - CHEST) / BEAT), CHEST_STEPS - 1)
    tk = CHEST + k * BEAT
    img = bg_drop(t)
    caption(img, "your chest after 5 minutes:", 300, 84)
    # the stack: 2^k gems, more and smaller each beat
    n = 2 ** k
    cols = max(1, int(math.ceil(math.sqrt(n * 1.4))))
    rows = int(math.ceil(n / cols))
    size = min(820 / cols, 800 / rows / 0.8)
    g = GEM.resize((max(4, int(size * 0.92)), max(3, int(size * 0.92 * 0.8))), Image.NEAREST)
    top = 980 - rows * size * 0.8 / 2
    left = W / 2 - cols * size / 2
    s = pop(t, tk, 0.12, 1.25)
    for j in range(n):
        cx = left + (j % cols + 0.5) * size
        cy = top + (j // cols + 0.5) * size * 0.8
        paste_c(img, g, W / 2 + (cx - W / 2) * s, 980 + (cy - 980) * s, s)
    d = ImageDraw.Draw(img)
    f = font(BEBAS_F, int(190 * pop(t, tk, 0.12, 1.35)))
    d.text((W / 2, 1560), f"x{CHEST_COUNTS[k]:,}", font=f, fill=CYAN, anchor="mm", stroke_width=12, stroke_fill=(0, 0, 0))
    if t >= HOLY:
        caption(img, "HOLY MOLY", 1760, 120, path=BEBAS_F, fill=GOLD, stroke=10, scale=pop(t, HOLY, 0.1, 1.6))
        flash(img, t, HOLY, (255, 255, 255), 0.12)
    flash(img, t, tk, (255, 255, 255), 0.06)
    return img


def scene_dafoe(t):
    lt = t - DAFOE
    img = Image.new("RGBA", (W, H), (0, 0, 0, 255))
    meme_card(img, meme("dafoe_looking_up"), W / 2, 1080, 1080, 1 + 0.07 * lt, border=0)
    img = blue_grade(img, 0.18)
    vig(img)
    caption(img, "the server admin finding out how many diamonds you have:", 330, 76, maxw=980)
    return img


def scene_tung(t):
    lt = t - TUNG
    img = Image.new("RGBA", (W, H), (0, 0, 0, 255))
    wob = 6 * math.sin(lt * 18) * math.exp(-lt * 1.5)
    meme_card(img, meme("TungTungTung"), W / 2, 1080, 820, 1 + 0.18 * lt, rot=wob, border=0)
    img = deep_fry(img, 0.35)
    vig(img, glow=True)
    caption(img, "the server admin at 3AM:", 300, 96)
    flash(img, t, TUNG, (255, 255, 255), 0.1)
    return img


def scene_cta(t):
    lt = t - CTA
    img = bg_drop(t)
    speed_lines(img, t, CTA, 0.7)
    p = beat_pulse(t, CTA)
    paste_c(img, ICON, W / 2, 520, 0.85 * pop(t, CTA, 0.15, 1.6) * (1 + 0.05 * p))
    lg = LOGO.resize((960, int(960 * LOGO.height / LOGO.width)), Image.LANCZOS)
    paste_c(img, lg, W / 2, 860, pop(t, CTA, 0.15, 1.6))
    caption(img, "FREE • FABRIC • MC 26.2", 1010, 60, fill=(220, 220, 220), stroke=7)
    if lt > 0.45:
        caption(img, "get it before he gets you", 1200, 80, stroke=9, scale=pop(t, CTA + 0.45, 0.12, 1.3))
    if lt > 1.2:
        caption(img, "LINK IN BIO", 1420, 150, path=BEBAS_F, fill=GOLD, stroke=10,
                scale=pop(t, CTA + 1.2, 0.12, 1.5) * (1 + 0.05 * p))
    if lt > 1.8:
        caption(img, "github.com/ahigherdesire/dih-client", 1610, 48, stroke=7, scale=pop(t, CTA + 1.8, 0.12, 1.3))
    flash(img, t, CTA, (255, 255, 255), 0.15)
    return img


SCENES = [
    (CHAT, scene_chat), (STEVE, scene_steve), (NORMAL, scene_normal), (MEANWHILE, scene_meanwhile),
    (DROP, scene_drop), (FEAT_START, scene_feature), (CHEST, scene_chest), (DAFOE, scene_dafoe),
    (TUNG, scene_tung), (CTA, scene_cta),
]
SHAKES = [(STEVE, 45), (NORMAL_AURA, 40), (DROP, 45), (HOLY, 35), (TUNG, 50), (CTA, 35)] + \
         [(h, 20) for h in HITS]


def render(t):
    fn = [f for s, f in SCENES if t >= s][-1]
    img = fn(t)
    # edit hits: zoom punch + RGB split
    h = hit_amount(t)
    if h > 0.02:
        z = 1 + 0.06 * h
        zi = img.resize((int(W * z), int(H * z)), Image.BILINEAR)
        ox, oy = (zi.width - W) // 2, (zi.height - H) // 2
        img = rgb_split(zi.crop((ox, oy, ox + W, oy + H)), 22 * h)
    dx = dy = 0
    for t0, pw in SHAKES:
        if t0 <= t < t0 + 0.6:
            ox, oy = shake_offset(t, t0, pw)
            dx += ox
            dy += oy
    if dx or dy:
        z = img.resize((int(W * 1.08), int(H * 1.08)), Image.BILINEAR)
        img = z.crop((int(W * 0.04) + dx, int(H * 0.04) + dy, int(W * 0.04) + dx + W, int(H * 0.04) + dy + H))
    grain(img, t)
    return img.convert("RGB")


def main(preview=None):
    os.makedirs(OUT, exist_ok=True)
    if preview is not None:
        for tt in preview:
            render(tt).save(os.path.join(OUT, f"preview_{tt:05.2f}.png"))
        return
    n = int(END * FPS)
    out = os.path.join(OUT, "dih_client_short.mp4")
    ff = subprocess.Popen([
        "ffmpeg", "-y", "-loglevel", "error", "-f", "rawvideo", "-pix_fmt", "rgb24", "-s", f"{W}x{H}", "-r", str(FPS),
        "-i", "-", "-i", os.path.join(OUT, "mix.wav"), "-map", "0:v", "-map", "1:a",
        "-c:v", "libx264", "-preset", "medium", "-crf", "19", "-pix_fmt", "yuv420p",
        "-c:a", "aac", "-b:a", "192k", "-af", "apad", "-shortest", "-movflags", "+faststart", out,
    ], stdin=subprocess.PIPE)
    for i in range(n):
        ff.stdin.write(render(i / FPS).tobytes())
        if i % 60 == 0:
            print(f"frame {i}/{n}", flush=True)
    ff.stdin.close()
    ff.wait()
    print("wrote", out)


if __name__ == "__main__":
    import sys
    if len(sys.argv) > 1:
        main([float(x) for x in sys.argv[1:]])
    else:
        main()
