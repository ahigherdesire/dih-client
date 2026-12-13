"""Synthesizes every sound in the short (no downloaded clips) and writes out/mix.wav."""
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

def vine_boom():
    tt = t(1.4)
    f = 38 + 95 * np.exp(-tt * 9)                 # fast pitch drop
    ph = 2 * np.pi * np.cumsum(f) / SR
    body = np.sin(ph) + 0.35 * np.sin(2 * ph) + 0.15 * np.sin(3 * ph)
    env = np.minimum(tt / 0.004, 1) * np.exp(-tt * 3.2)
    click = rng.standard_normal(len(tt)) * np.exp(-tt * 60) * 0.5
    x = np.tanh(2.4 * body * env) + lp(click, 2500)
    return norm(reverb(x, 1.6, 0.45))


def metal_pipe():
    tt = t(2.6)
    x = np.zeros_like(tt)
    partials = [(318, 1.0, 2.2), (877, 0.8, 2.8), (1690, 0.6, 3.6), (2793, 0.45, 4.5),
                (4170, 0.3, 6), (5830, 0.2, 8), (7700, 0.12, 10)]
    for hit_t, amp in [(0.0, 1.0), (0.21, 0.45), (0.34, 0.25), (0.42, 0.12)]:
        tt2 = np.clip(tt - hit_t, 0, None)
        on = (tt >= hit_t).astype(float)
        for f, a, d in partials:
            det = f * (1 + rng.uniform(-0.004, 0.004))
            x += on * amp * a * np.sin(2 * np.pi * det * tt2 + rng.uniform(0, 6)) * np.exp(-tt2 * d)
        x += on * amp * rng.standard_normal(len(tt)) * np.exp(-tt2 * 80) * 0.8
    return norm(reverb(np.tanh(1.6 * x), 1.4, 0.3))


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


def ding(f=1318.5):
    tt = t(0.5)
    x = np.sin(2 * np.pi * f * tt) + 0.4 * np.sin(2 * np.pi * f * 2.01 * tt)
    return norm(x * np.exp(-tt * 9), 0.5)


def record_scratch():
    tt = t(0.45)
    f = 400 + 1600 * np.abs(np.sin(2 * np.pi * 3.2 * tt))
    x = rng.standard_normal(len(tt)) * 0.5 + np.sin(2 * np.pi * np.cumsum(f) / SR)
    return norm(bp(x, 300, 4000) * np.exp(-tt * 3), 0.7)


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


# ---------- TTS ----------

def tts(text, voice="en-us+m3", speed=165, pitch=40):
    path = os.path.join(OUT, "tts_tmp.wav")
    subprocess.run(["espeak-ng", "-v", voice, "-s", str(speed), "-p", str(pitch), "-w", path, text], check=True)
    with wave.open(path) as w:
        sr = w.getframerate()
        d = np.frombuffer(w.readframes(w.getnframes()), dtype=np.int16).astype(float) / 32768
    # resample to SR
    d = np.interp(np.arange(0, len(d) * SR / sr) * sr / SR, np.arange(len(d)), d)
    d = np.tanh(2.5 * d)  # a little crunch, TikTok-voice vibes
    return norm(d, 0.8)


# ---------- mix ----------

def main():
    mix = np.zeros(int((END + 1.5) * SR))

    def place(s, at, g=1.0):
        a = int(at * SR)
        n = min(len(s), len(mix) - a)
        mix[a:a + n] += s[:n] * g

    boom = vine_boom()
    place(boom, HOOK_BOOM, 1.0)
    place(record_scratch(), NORMAL - 0.05, 0.6)
    place(tts("normal clients", speed=170, pitch=30), NORMAL + 0.1, 0.65)
    place(sad_trombone(), NORMAL + 0.35, 0.55)
    place(metal_pipe(), NORMAL_AURA, 0.9)
    place(whoosh_riser(DROP - MEANWHILE), MEANWHILE, 0.8)

    # phonk drop: runs until the sleep gag
    p = phonk(8)
    drop_len = int((SLEEP - DROP) * SR)
    pp = p[:drop_len].copy()
    pp[-int(0.03 * SR):] *= np.linspace(1, 0, int(0.03 * SR))
    place(pp, DROP, 0.9)
    place(boom, DROP, 0.9)
    for i in range(len(FEATURES)):
        place(ding(1318.5 * 2 ** (i / 12)), FEAT_START + i * FEAT_LEN, 0.5)

    place(tts("bro went to sleep", speed=180, pitch=45), SLEEP + 0.05, 0.75)
    place(heavenly(), PIPE, 0.9)
    place(tts("how is he doing that", speed=175, pitch=60, voice="en-us+f3"), ADMIN + 0.1, 0.7)
    place(boom, MOAI_BOOM, 1.0)
    place(tts("rate it out of ten", speed=200, pitch=40), SIXSEVEN + 0.0, 0.7)
    place(tts("six seven", speed=150, pitch=30), SIXSEVEN + 0.75, 0.9)

    p2 = phonk(4)[: int((END - CTA + 1.0) * SR)]
    p2[-int(0.8 * SR):] *= np.linspace(1, 0, int(0.8 * SR))
    place(p2, CTA, 0.85)
    place(boom, CTA, 0.8)
    place(tts("link in bio", speed=170, pitch=35), CTA + 1.5, 0.7)

    mix = np.tanh(1.3 * mix) / np.tanh(1.3)
    mix = norm(mix, 0.95)
    with wave.open(os.path.join(OUT, "mix.wav"), "wb") as w:
        w.setnchannels(1)
        w.setsampwidth(2)
        w.setframerate(SR)
        w.writeframes((mix * 32767).astype(np.int16).tobytes())
    os.remove(os.path.join(OUT, "tts_tmp.wav"))
    print("audio ok", len(mix) / SR, "s")


if __name__ == "__main__":
    main()
