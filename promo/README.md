# DIH Client meme short

`out/dih_client_short.mp4`: a 24-second vertical (1080x1920, 30 fps) short for TikTok, Reels and Shorts. `out/cover.jpg` is a cover frame.

Real meme audio is in `sfx/`:
- the vine boom ([KabelNJ/vineboom](https://github.com/KabelNJ/vineboom))
- "bruh" and "fahh" (from the `memer-cli` npm package)
- "holy moly" ([infofbnr/brainrot-soundboard](https://github.com/infofbnr/brainrot-soundboard))
- the Tung Tung Tung Sahur chant ([AkayStudio/brainrot](https://github.com/AkayStudio/brainrot))
- "I... am Steve" from the Minecraft movie ([n3ong/ChickenJockeyMod](https://github.com/n3ong/ChickenJockeyMod))

`audio.py` adds a synthesized 130 BPM phonk cowbell beat, edit impacts and whooshes, keyboard clicks, a riser, a tape stop, a choir swell and a sad trombone.

Images: Tung Tung Tung Sahur and `dafoe_looking_up.png` (supplied by hand) in `memes/`; feature icons from [Lucide](https://lucide.dev) (ISC, licence in `icons/LICENSE-lucide`), recoloured blue, in `icons/`; the DIH icon with its corner square recoloured light blue; an original pixel diamond drawn in `video.py`; backgrounds from DIH's pixel-block art in `website/assets/og.png`.

## Story

| Time | Beat |
|---|---|
| 0.0 | "POV: you join a minecraft server with DIH CLIENT". Chat types out: `<Admin> who is this new guy??` |
| 1.5 | Vine boom, "him:" on the DIH icon: **"I... AM STEVE."** |
| 4.0 | "bruh", "normal clients: 400 random buttons nobody uses", sad trombone, **FAHH** on the red -1000 AURA stamp |
| 5.9 | "meanwhile DIH CLIENT:" riser |
| 6.5 | The edit: phonk drop, logo slam with speed lines, then packet control, macro editor, `#ai`, seed map on every second beat. Zoom punches, RGB split, flashes, shake, the real command typed in chat, aura counter |
| 10.2 | "your chest after 5 minutes:" diamonds double on every beat up to x999,999, **HOLY MOLY** |
| 14.0 | Tape stop, music cuts. Willem Dafoe looking up with a choir: "the server admin finding out how many diamonds you have:" |
| 16.9 | Vine boom, Tung Tung Tung Sahur with his chant: "the server admin at 3AM:" |
| 19.2 | Phonk back, logo, "get it before he gets you", LINK IN BIO, github link |

## Post caption

```
the admin is not ready 💀 #minecraft #minecraftmods #iamsteve #minecraftmovie #fyp
```

## Rebuild

Needs ffmpeg, fonts-montserrat, fonts-bebas-neue, and Python with numpy, scipy and Pillow.

```
python3 promo/audio.py
python3 promo/video.py
```

`python3 promo/video.py 1.4 9.6` writes preview PNGs at those times instead. Timing lives in `timeline.py`.
