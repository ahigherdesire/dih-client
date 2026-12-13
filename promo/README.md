# DIH Client meme short

`out/dih_client_short.mp4`: a 24-second vertical (1080x1920, 30 fps) short for TikTok, Reels and Shorts. `out/cover.jpg` is a cover frame.

Real meme audio is in `sfx/`:
- the vine boom ([KabelNJ/vineboom](https://github.com/KabelNJ/vineboom))
- "bruh" and "fahh" (from the `memer-cli` npm package)
- "pluh" and "holy moly" ([infofbnr/brainrot-soundboard](https://github.com/infofbnr/brainrot-soundboard))
- the Tung Tung Tung Sahur chant ([AkayStudio/brainrot](https://github.com/AkayStudio/brainrot))
- Minecraft movie lines: "I... am Steve", "crafting table", "ender pearl", "iron golem", "woodland mansion" ([n3ong/ChickenJockeyMod](https://github.com/n3ong/ChickenJockeyMod))

`audio.py` adds a synthesized 130 BPM phonk cowbell beat, a riser, a choir swell and a sad trombone. Voice lines use espeak-ng.

Images: Tung Tung Tung Sahur and `dafoe_looking_up.png` (supplied by hand) in `memes/`; feature icons from [Lucide](https://lucide.dev) (ISC, licence in `icons/LICENSE-lucide`), recoloured blue, in `icons/`; the DIH icon with its corner square recoloured light blue; backgrounds from DIH's pixel-block art in `website/assets/og.png`.

## Beats

| Time | Meme |
|---|---|
| 0.0 | Hook: "POV: you join a minecraft server with DIH CLIENT" |
| 1.1 | Vine boom, deep-fried Tung Tung Tung Sahur with his chant: "the server admin:" |
| 2.3 | "bruh", "normal clients: 400 random buttons nobody uses", sad trombone, **FAHH** on the -1000 AURA stamp |
| 4.7 | "meanwhile DIH CLIENT:" riser |
| 5.3 | Phonk drop, logo slam, then a feature on every second beat with its icon, the real command typed in chat, an aura counter, and a meme line: holy moly (packets), "CRAFTING TABLE" (macros), "ENDER PEARL" (Baritone), "IRON GOLEM" (`#ai`), "WOODLAND MANSION" (seed map), pluh (addons) |
| 11.7 | "bro turned on #ai and went to sleep", then Willem Dafoe looking up with a choir: "him waking up to what #ai farmed overnight" |
| 14.3 | Tung Tung Tung Sahur again: "server admin: HOW IS HE DOING THAT??", then vine boom on the DIH logo: "him:" "I... AM STEVE." |
| 18.4 | "rate DIH CLIENT out of 10:" **6 7** |
| 20.1 | Logo, github link, LINK IN BIO, "follow or Tung Tung Tung Sahur visits you tonight" with his chant |

## Post caption

```
I... am DIH CLIENT 💀 #minecraft #minecraftmods #minecraftmovie #iamsteve #67 #fyp
```

## Rebuild

Needs ffmpeg, espeak-ng, fonts-montserrat, fonts-bebas-neue, and Python with numpy, scipy and Pillow.

```
python3 promo/audio.py
python3 promo/video.py
```

`python3 promo/video.py 1.4 9.6` writes preview PNGs at those times instead. Timing lives in `timeline.py`.
