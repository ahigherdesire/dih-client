"""Builds the soundtrack: real meme clips from sfx/ plus a synthesized phonk beat, edit hits, riser, choir and trombone. Writes out/mix.wav."""
import os
import subprocess
import wave

import numpy as np
from scipy.signal import butter, sosfilt, fftconvolve

from timeline import *

SR = 44100
OUT = os.path.join(os.path.dirname(__file__), "out")
os.makedirs(OUT, exist_ok=True)
rng = np.random.default_rng(67)


def t(d):
    return np.arange(int(d * SR)) / SR


def bp(x, lo, hi, order=2):
    return sosfilt(butter(order, [lo, hi], "bandpass", fs=SR, output="sos"), x)


def hp(x, f):
    return sosfilt(butter(2, f, "highpass", fs=SR, output="sos"), x)


def lp(x, f):
    return sosfilt(butter(2, f, "lowpass", fs=SR, output="sos"), x)


def reverb(x, secs=1.2, wet=0.35):
    n = int(secs * SR)
    ir = rng.standard_normal(n) * np.exp(-np.linspace(0, 7, n))
    ir = lp(ir, 5000)
    y = fftconvolve(x, ir)
    y = np.pad(y, (0, len(x) + n - len(y)))[: len(x) + n]
    y /= np.max(np.abs(y)) + 1e-9
    dry = np.concatenate([x / (np.max(np.abs(x)) + 1e-9), np.zeros(n)])
    return dry * (1 - wet) + y * wet


def norm(x, peak=0.9):
    return x / (np.max(np.abs(x)) + 1e-9) * peak


# ---------- one-shot SFX ----------

def sad_trombone():
    notes = [(293.7, 0.32), (277.2, 0.32), (261.6, 0.32), (246.9, 1.0)]
    out = []
    for i, (f, d) in enumerate(notes):
        tt = t(d)
        vib = 1 + (0.018 * np.sin(2 * np.pi * 6 * tt) * (tt > 0.15) if i == 3 else 0)
        ph = 2 * np.pi * np.cumsum(f * vib) / SR
        saw = sum(np.sin(k * ph) / k for k in range(1, 14))
        env = np.minimum(tt / 0.03, 1) * np.minimum((d - tt) / 0.06, 1)
        out.append(lp(saw * env, 1800))
    return norm(reverb(np.concatenate(out), 0.5, 0.15), 0.7)


def whoosh_riser(d):
    tt = t(d)
    n = rng.standard_normal(len(tt))
    y = np.zeros_like(n)
    for i, f in enumerate(np.geomspace(300, 9000, 12)):
        seg = slice(int(i * len(n) / 12), int((i + 1) * len(n) / 12))
        y[seg] = bp(n, f * 0.7, min(f * 1.4, 20000))[seg]
    sweep = np.sin(2 * np.pi * np.cumsum(np.geomspace(80, 900, len(tt))) / SR) * 0.4
    return norm((y + sweep) * (tt / d) ** 2, 0.7)


def heavenly():
    """Choir-ish 'aaah' swell for the Dafoe looking-up shot."""
    d = 2.4
    tt = t(d)
    x = np.zeros_like(tt)
    for f in (261.6, 329.6, 392.0, 523.3, 659.3):
        for det in (-0.006, 0, 0.006):
            ph = 2 * np.pi * np.cumsum(f * (1 + det) * (1 + 0.004 * np.sin(2 * np.pi * 5.5 * tt))) / SR
            x += sum(np.sin(k * ph) / k ** 1.5 for k in range(1, 8))
    x = bp(x, 300, 3200)
    env = np.minimum(tt / 0.25, 1) * np.minimum((d - tt) / 0.9, 1)
    return norm(reverb(x * env, 2.0, 0.5), 0.6)


# ---------- phonk ----------

def cowbell(freq_ratio, d=0.22):
    tt = t(d)
    sq = lambda f: np.sign(np.sin(2 * np.pi * f * freq_ratio * tt))
    x = bp(sq(587) + sq(845), 500 * freq_ratio, 3500)
    env = np.exp(-tt * 14) + 0.25 * np.exp(-tt * 3)
    return x * env


def bass808(f, d):
    tt = t(d)
    fr = f * (1 + 1.5 * np.exp(-tt * 40))
    x = np.sin(2 * np.pi * np.cumsum(fr) / SR) * np.exp(-tt * 1.6)
    return np.tanh(3 * x)


def kick():
    tt = t(0.3)
    fr = 50 + 160 * np.exp(-tt * 35)
    return np.tanh(2 * np.sin(2 * np.pi * np.cumsum(fr) / SR) * np.exp(-tt * 9))


def clap():
    tt = t(0.25)
    env = sum(np.exp(-np.clip(tt - o, 0, None) * 120) * (tt >= o) for o in (0, 0.011, 0.022)) + np.exp(-tt * 18) * 0.6
    return bp(rng.standard_normal(len(tt)) * env, 900, 5000)


def hat():
    tt = t(0.06)
    return hp(rng.standard_normal(len(tt)), 7000) * np.exp(-tt * 70)


def phonk(bars):
    step = BEAT / 4
    total = int(bars * 16 * step * SR) + SR * 2
    x = np.zeros(total)
    bass = np.zeros(total)
    st = lambda f: 2 ** (f / 12)
    # 2-bar drift-phonk cowbell riff in C# minor (semitones from base, None = rest)
    riff = [0, None, 0, 3, None, 0, 7, None, 5, None, 3, None, 0, None, 3, 5,
            0, None, 0, 3, None, 0, 7, None, 8, None, 7, None, 5, 3, None, 2]
    bassline = {0: 37, 6: 37, 10: 40, 16: 37, 22: 37, 26: 44, 28: 42}

    def put(buf, s, i, g=1.0):
        a = int(i * step * SR)
        buf[a:a + len(s)] += s[: len(buf) - a] * g

    for b in range(bars):
        for k in range(16):
            i = b * 16 + k
            note = riff[i % 32]
            if note is not None:
                put(x, cowbell(st(note)), i, 0.55)
            if k % 2 == 0:
                put(x, hat(), i, 0.12 + 0.06 * (k % 4 == 0))
            if k in (4, 12):
                put(x, clap(), i, 0.5)
            if k in (0, 7, 10):
                put(x, kick(), i, 0.8)
            if (i % 32) in bassline:
                midi = bassline[i % 32]
                put(bass, bass808(440 * 2 ** ((midi - 69) / 12), step * 6), i, 1.0)
    return norm(x + 0.85 * bass, 0.85)


# ---------- real clips ----------
SFX = os.path.join(os.path.dirname(os.path.abspath(__file__)), "sfx")


def clip(name, start=0.0, dur=None, fade=0.04, peak=0.9):
    """Decode sfx/<name>.(mp3|wav) to mono float at SR, cut [start, start+dur], short fades, normalized."""
    path = next(os.path.join(SFX, f) for f in os.listdir(SFX) if f.rsplit(".", 1)[0] == name)
    cmd = ["ffmpeg", "-v", "error", "-ss", str(start), "-i", path]
    if dur:
        cmd += ["-t", str(dur)]
    raw = subprocess.run(cmd + ["-ac", "1", "-ar", str(SR), "-f", "s16le", "-"], capture_output=True, check=True).stdout
    x = np.frombuffer(raw, np.int16).astype(float) / 32768
    n = int(fade * SR)
    if len(x) > 2 * n:
        x[:n] *= np.linspace(0, 1, n)
        x[-n:] *= np.linspace(1, 0, n)
    return norm(x, peak)


# ---------- edit sounds ----------

def impact(depth=1.0):
    """Cinematic hit: sub drop plus a noise crack, for edit cuts."""
    tt = t(1.2)
    f = 35 + 120 * np.exp(-tt * 14)
    sub = np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-tt * 3.5)
    crack = lp(rng.standard_normal(len(tt)), 6000) * np.exp(-tt * 25)
    return norm(reverb(np.tanh(2 * depth * sub) + 0.5 * crack, 1.0, 0.25), 0.9)


def whoosh(d=0.35):
    tt = t(d)
    n = rng.standard_normal(len(tt))
    y = np.zeros_like(n)
    for i, f in enumerate(np.geomspace(500, 7000, 8)):
        seg = slice(int(i * len(n) / 8), int((i + 1) * len(n) / 8))
        y[seg] = bp(n, f * 0.7, min(f * 1.4, 20000))[seg]
    return norm(y * np.sin(np.pi * tt / d) ** 2, 0.6)


def pop_sfx(step):
    """Rising 'pop' for each doubling of the diamond stack."""
    tt = t(0.25)
    f = 500 * 2 ** (step / 6) * (1 + 0.6 * np.exp(-tt * 40))
    return norm(np.sin(2 * np.pi * np.cumsum(f) / SR) * np.exp(-tt * 14), 0.5)


def typing(d, rate=14):
    """Keyboard clicks while the chat line types out."""
    x = np.zeros(int(d * SR))
    for i in range(int(d * rate)):
        a = int((i / rate + rng.uniform(0, 0.02)) * SR)
        c = bp(rng.standard_normal(int(0.02 * SR)), 1500, 6000) * np.exp(-np.arange(int(0.02 * SR)) / SR * 300)
        x[a:a + len(c)] += c[: len(x) - a] * rng.uniform(0.6, 1)
    return norm(x, 0.35)


def tape_stop(x, d=0.6):
    """Slow the last `d` seconds of x down to a stop, like a turntable losing power."""
    n = int(d * SR)
    head, tail = x[:-n], x[-n:]
    speed = np.linspace(1, 0, n) ** 1.3
    pos = np.cumsum(speed)
    pos = pos[pos < len(tail) - 1]
    slowed = np.interp(pos, np.arange(len(tail)), tail)
    return np.concatenate([head, slowed * np.linspace(1, 0.3, len(slowed))])


# ---------- mix ----------

def main():
    mix = np.zeros(int((END + 1.5) * SR))

    def place(s, at, g=1.0):
        a = int(at * SR)
        n = min(len(s), len(mix) - a)
        mix[a:a + n] += s[:n] * g

    boom = clip("vine-boom")
    hit = impact()

    # 1. admin asks in chat, vine boom, "I... am Steve."
    place(typing(1.1), CHAT + 0.15, 0.8)
    place(boom, STEVE, 1.0)
    place(clip("i_am_steve"), STEVE + 0.05, 1.0)

    # 2. normal clients
    place(clip("bruh"), NORMAL, 0.8)
    place(sad_trombone(), NORMAL + 0.35, 0.45)
    place(clip("fahh", peak=1.0), NORMAL_AURA, 1.0)
    place(whoosh_riser(DROP - MEANWHILE), MEANWHILE, 0.8)

    # 3. the edit: phonk from the drop to the admin finding out, tape-stopped at the end
    p = phonk(12)[: int((DAFOE - DROP) * SR)]
    place(tape_stop(p, 0.7), DROP, 0.75)
    place(hit, DROP, 1.0)
    for i in range(len(FEATURES)):
        h = FEAT_START + i * FEAT_LEN
        place(whoosh(), h - 0.3, 0.5)
        place(impact(0.6), h, 0.45)

    # 4. diamonds double on every beat, then "holy moly"
    for k in range(CHEST_STEPS):
        place(pop_sfx(k), CHEST + k * BEAT, 0.6)
    place(clip("holy_moly"), HOLY, 1.0)

    # 5. the admin finds out: silence, then the choir
    place(heavenly(), DAFOE + 0.1, 0.9)

    # 6. the admin at 3AM
    place(boom, TUNG, 1.0)
    place(clip("tungtungtungsahurr", 0.0, CTA - TUNG - 0.05, fade=0.1), TUNG + 0.1, 0.7)

    # 7. outro
    p2 = phonk(4)[: int((END - CTA + 1.0) * SR)]
    p2[-int(0.8 * SR):] *= np.linspace(1, 0, int(0.8 * SR))
    place(p2, CTA, 0.75)
    place(boom, CTA, 0.9)

    mix = np.tanh(1.3 * mix) / np.tanh(1.3)
    mix = norm(mix, 0.95)
    with wave.open(os.path.join(OUT, "mix.wav"), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes((mix * 32767).astype(np.int16).tobytes())
    print("audio ok", len(mix) / SR, "s")


if __name__ == "__main__":
    main()
