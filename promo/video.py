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
EMOJI_F = "/usr/share/fonts/truetype/noto/NotoColorEmoji.ttf"
BLUE = (61, 111, 255)
RED = (235, 33, 46)
GOLD = (255, 204, 0)
BG = (11, 12, 16)

_font_cache = {}


def font(path, size):
    k = (path, size)
    if k not in _font_cache:
        _font_cache[k] = ImageFont.truetype(path, size)
    return _font_cache[k]


_emoji_cache = {}


def emoji(ch, size):
    k = (ch, size)
    if k not in _emoji_cache:
        f = ImageFont.truetype(EMOJI_F, 109)
        im = Image.new("RGBA", (160, 160), (0, 0, 0, 0))
        ImageDraw.Draw(im).text((80, 80), ch, font=f, embedded_color=True, anchor="mm")
        im = im.crop(im.getbbox())
        s = size / max(im.size)
        _emoji_cache[k] = im.resize((max(1, int(im.width * s)), max(1, int(im.height * s))), Image.LANCZOS)
    return _emoji_cache[k]


# ---------- assets ----------
LOGO = Image.open(os.path.join(TEX, "loading_logo.png")).convert("RGBA")
ICON = Image.open(os.path.join(ROOT, "src/main/resources/assets/dihclient/icon.png")).convert("RGBA").resize((420, 420), Image.LANCZOS)
PANO = [Image.open(os.path.join(TEX, f"background/panorama_{i}.png")).convert("RGB").resize((1400, 1400)) for i in range(4)]
OG = Image.open(os.path.join(ROOT, "website/assets/og.png")).convert("RGB")
PIXELS = OG.crop((660, 0, 1200, 630)).resize((1700, 1984), Image.NEAREST)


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


def vig(img, red=False):
    """Darken (or redden) the edges; the center stays clean."""
    if red not in _VIG:
        import numpy as np
        y, x = np.mgrid[0:H, 0:W]
        r = np.sqrt(((x - W / 2) / (W * 0.62)) ** 2 + ((y - H / 2) / (H * 0.62)) ** 2)
        a = np.clip((r - 0.45) / 0.55, 0, 1) ** 1.6 * (235 if red else 215)
        o = Image.new("RGBA", (W, H), ((210, 0, 0) if red else (0, 0, 0)) + (0,))
        o.putalpha(Image.fromarray(a.astype("uint8"), "L"))
        _VIG[red] = o
    img.alpha_composite(_VIG[red])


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


CLUTTER = make_clutter()


# ---------- scenes ----------

def scene_hook(t):
    img = cover(PIXELS, 1.05 + 0.05 * t / HOOK_BOOM).convert("RGBA")
    img.alpha_composite(Image.new("RGBA", (W, H), BG + (200,)))
    vig(img)
    caption(img, "minecraft servers when someone joins with", 640, 84)
    s = pop(t, 0.35, 0.2, 1.4)
    if s:
        lg = LOGO.resize((960, int(960 * LOGO.height / LOGO.width)), Image.LANCZOS)
        paste_c(img, lg, W / 2, 900, s)
    return img


def scene_boom(t):
    lt = t - HOOK_BOOM
    img = Image.new("RGBA", (W, H), (25, 0, 0, 255))
    face = emoji("😨", 900)
    paste_c(img, face, W / 2, H / 2 + 60, 1.0 + 0.35 * lt)
    img = deep_fry(img, 0.55)
    vig(img, red=True)
    caption(img, "the server:", 300, 96)
    flash(img, t, HOOK_BOOM, (255, 255, 255), 0.08)
    return img


def scene_normal(t):
    lt = t - NORMAL
    img = CLUTTER.copy()
    img = ImageEnhance.Color(img.convert("RGB")).enhance(0.3).convert("RGBA")
    img.alpha_composite(Image.new("RGBA", (W, H), (0, 0, 0, 90)))
    caption(img, "normal clients:", 330, 100, highlight=None)
    caption(img, "400 random buttons nobody uses", 1500, 72)
    paste_c(img, emoji("😐", 380), W / 2, 900, 1 + 0.03 * math.sin(lt * 8))
    if t >= NORMAL_AURA:
        s = pop(t, NORMAL_AURA, 0.12, 2.2)
        st = Image.new("RGBA", (900, 260), (0, 0, 0, 0))
        d = ImageDraw.Draw(st)
        d.rounded_rectangle((10, 10, 890, 250), 30, outline=RED, width=18)
        d.text((450, 135), "-1000 AURA", font=font(BEBAS_F, 165), fill=RED, anchor="mm")
        paste_c(img, st, W / 2, 1180, s, rot=-12)
    return img


def scene_meanwhile(t):
    lt = (t - MEANWHILE) / (DROP - MEANWHILE)
    img = Image.new("RGBA", (W, H), (0, 0, 0, 255))
    caption(img, "meanwhile", 700, 90, fill=(200, 200, 200))
    caption(img, "DIH CLIENT:", 960, 150, path=BEBAS_F, fill=BLUE, scale=1 + 0.5 * lt ** 2, stroke=8)
    return img


def bg_drop(t, hue_shift=0):
    i = int((t - DROP) / (BEAT * 2)) % 4
    z = 1.05 + 0.08 * beat_pulse(t, DROP)
    img = cover(PANO[i], z, rot=(t - DROP) * 6).convert("RGBA")
    img.alpha_composite(Image.new("RGBA", (W, H), (10, 20, 60, 110)))
    return img


def aura_counter(img, n, t, t_hit):
    s = 1 + 0.35 * math.exp(-max(0, t - t_hit) * 10) if t >= t_hit else 1
    d = ImageDraw.Draw(img)
    f = font(BEBAS_F, int(86 * s))
    txt = f"AURA: +{n:,}"
    d.text((W / 2, 230), txt, font=f, fill=GOLD, anchor="mm", stroke_width=8, stroke_fill=(0, 0, 0))


def scene_drop(t):
    img = bg_drop(t)
    lg = LOGO.resize((980, int(980 * LOGO.height / LOGO.width)), Image.LANCZOS)
    s = pop(t, DROP, 0.15, 1.8) * (1 + 0.06 * beat_pulse(t, DROP))
    paste_c(img, ICON, W / 2, 760, 0.9 * s)
    paste_c(img, lg, W / 2, 1120, s)
    caption(img, "the client that doesn't think you're stupid", 1370, 56, maxw=900)
    flash(img, t, DROP, (255, 255, 255), 0.15)
    return img


FEAT_CMD = [".packet delay on", ".macro farm 100", "#goto 1000 64 -420", "#ai on", "#seedmap", ".addons"]


def scene_feature(t):
    i = min(int((t - FEAT_START) / FEAT_LEN), len(FEATURES) - 1)
    t0 = FEAT_START + i * FEAT_LEN
    name, emo = FEATURES[i]
    img = bg_drop(t)
    if i % 2:
        img.alpha_composite(Image.new("RGBA", (W, H), (120, 0, 10, 70)))
    p = beat_pulse(t, DROP)
    paste_c(img, emoji(emo, 420), W / 2, 760 - 30 * p, pop(t, t0, 0.15, 1.5) * (1 + 0.05 * p),
            rot=8 * math.sin((t - t0) * 9))
    caption(img, name, 1170, 150, path=BEBAS_F, stroke=9, scale=pop(t, t0, 0.12, 1.3),
            highlight={"#AI": BLUE})
    chat_line(img, FEAT_CMD[i], 1400, t, t0 + 0.12)
    aura_counter(img, 1000 * (i + 1), t, t0)
    flash(img, t, t0, (255, 255, 255) if i % 2 == 0 else (61, 111, 255), 0.08)
    return img


def scene_sleep(t):
    lt = t - SLEEP
    if t < PIPE:
        img = Image.new("RGBA", (W, H), (8, 8, 20, 255))
        caption(img, "bro turned on #ai and went to sleep", 520, 82, highlight={"#AI": BLUE})
        paste_c(img, emoji("😴", 460), W / 2, 1050 + 12 * math.sin(lt * 3))
        for k in range(3):
            a = (lt * 1.2 + k / 3) % 1
            caption(img, "z", 900 - a * 300, 60 + 40 * a, fill=(200, 200, 255), stroke=6)
        return img
    lt = t - PIPE
    img = cover(PANO[2], 1.2 + 0.1 * lt).convert("RGBA")
    caption(img, "#ai at 3AM:", 330, 110, highlight={"#AI": BLUE})
    paste_c(img, emoji("🤖", 520), W / 2 - 60, 980, 1 + 0.03 * math.sin(lt * 20))
    paste_c(img, emoji("⛏", 300), W / 2 + 230, 900, rot=40 * math.sin(lt * 14))
    caption(img, "still grinding", 1450, 80)
    img = deep_fry(img, 0.7)
    flash(img, t, PIPE, (255, 255, 255), 0.1)
    return img


def scene_admin(t):
    lt = t - ADMIN
    img = cover(PIXELS, 1.1).convert("RGBA")
    img.alpha_composite(Image.new("RGBA", (W, H), (0, 0, 0, 170)))
    caption(img, "server admin:", 420, 90, fill=(255, 85, 85))
    caption(img, "\"how is he doing that??\"", 560, 80)
    paste_c(img, emoji("🤨", 520), W / 2, 1100, 1 + 0.12 * ease_out(lt / 1.2))
    return img


def scene_moai(t):
    lt = t - MOAI_BOOM
    img = Image.new("RGBA", (W, H), (0, 0, 0, 255))
    paste_c(img, emoji("🗿", 820), W / 2, 980, 1 + 0.25 * lt)
    img = ImageOps.grayscale(deep_fry(img, 0.6).convert("RGB")).convert("RGBA")
    vig(img)
    caption(img, "him:", 300, 110)
    paste_c(img, emoji("🤫", 220), W / 2 - 140, 1600, pop(t, MOAI_BOOM + 0.25, 0.12, 1.5))
    paste_c(img, emoji("🧏", 220), W / 2 + 140, 1600, pop(t, MOAI_BOOM + 0.4, 0.12, 1.5))
    flash(img, t, MOAI_BOOM, (255, 255, 255), 0.08)
    return img


def scene_67(t):
    lt = t - SIXSEVEN
    img = Image.new("RGBA", (W, H), (255, 230, 0, 255))
    caption(img, "rate DIH CLIENT out of 10:", 420, 92, maxw=700, highlight={"DIH": BLUE, "CLIENT": BLUE})
    if lt > 0.75:
        k = lt - 0.75
        bob = math.sin(k * 16)
        d = ImageDraw.Draw(img)
        f = font(BEBAS_F, int(520 * pop(t, SIXSEVEN + 0.75, 0.12, 1.4)))
        d.text((W / 2 - 170, 1000 - 70 * bob), "6", font=f, fill=RED, anchor="mm", stroke_width=14, stroke_fill=(0, 0, 0))
        d.text((W / 2 + 170, 1000 + 70 * bob), "7", font=f, fill=RED, anchor="mm", stroke_width=14, stroke_fill=(0, 0, 0))
        paste_c(img, emoji("🤷", 300), W / 2, 1500, rot=15 * bob)
    return img


def scene_cta(t):
    lt = t - CTA
    img = bg_drop(t)
    p = beat_pulse(t, CTA)
    paste_c(img, ICON, W / 2, 560, 0.8 * pop(t, CTA, 0.15, 1.6) * (1 + 0.05 * p))
    lg = LOGO.resize((960, int(960 * LOGO.height / LOGO.width)), Image.LANCZOS)
    paste_c(img, lg, W / 2, 880, pop(t, CTA, 0.15, 1.6))
    caption(img, "FREE • FABRIC • MC 26.2", 1030, 60, fill=(220, 220, 220), stroke=7)
    if lt > 0.5:
        caption(img, "github.com/ahigherdesire/dih-client", 1230, 50, stroke=7, scale=pop(t, CTA + 0.5, 0.12, 1.3))
    if lt > 1.4:
        caption(img, "LINK IN BIO", 1400, 130, path=BEBAS_F, fill=GOLD, stroke=10,
                scale=pop(t, CTA + 1.4, 0.12, 1.5) * (1 + 0.05 * p))
    if lt > 2.2:
        caption(img, "follow or -10,000 aura", 1610, 64, fill=(255, 255, 255), stroke=8, scale=pop(t, CTA + 2.2, 0.12, 1.3))
        paste_c(img, emoji("🗿", 150), W / 2, 1760)
    flash(img, t, CTA, (255, 255, 255), 0.15)
    return img


SCENES = [
    (HOOK, scene_hook), (HOOK_BOOM, scene_boom), (NORMAL, scene_normal), (MEANWHILE, scene_meanwhile),
    (DROP, scene_drop), (FEAT_START, scene_feature), (SLEEP, scene_sleep), (ADMIN, scene_admin),
    (MOAI_BOOM, scene_moai), (SIXSEVEN, scene_67), (CTA, scene_cta),
]
SHAKES = [(HOOK_BOOM, 45), (NORMAL_AURA, 25), (DROP, 40), (PIPE, 55), (MOAI_BOOM, 45), (SIXSEVEN + 0.75, 25), (CTA, 30)] + \
         [(FEAT_START + i * FEAT_LEN, 18) for i in range(len(FEATURES))]


def render(t):
    fn = [f for s, f in SCENES if t >= s][-1]
    img = fn(t)
    dx = dy = 0
    for t0, pw in SHAKES:
        if t0 <= t < t0 + 0.6:
            ox, oy = shake_offset(t, t0, pw)
            dx += ox
            dy += oy
    if dx or dy:
        z = img.resize((int(W * 1.08), int(H * 1.08)), Image.BILINEAR)
        img = z.crop((int(W * 0.04) + dx, int(H * 0.04) + dy, int(W * 0.04) + dx + W, int(H * 0.04) + dy + H))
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
