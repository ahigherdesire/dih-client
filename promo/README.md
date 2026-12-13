# DIH Client meme short

`out/dih_client_short.mp4`: a 22-second vertical (1080x1920, 30 fps) short for TikTok, Reels and Shorts. `out/cover.jpg` is a cover frame.

Real meme audio is in `sfx/`: the vine boom ([KabelNJ/vineboom](https://github.com/KabelNJ/vineboom)), "bruh" and "fahh" (from the `memer-cli` npm package), and the Italian brainrot character clips ([AkayStudio/brainrot](https://github.com/AkayStudio/brainrot)). `audio.py` adds a synthesized 130 BPM phonk cowbell beat, a riser, a choir swell and a sad trombone. Voice lines use espeak-ng.

The images are in `memes/`: the Italian brainrot cast from the same soundboard, plus `dafoe_looking_up.png`, supplied by hand. The backgrounds are DIH's own pixel-block art from `website/assets/og.png`.

## Beats

| Time | Meme |
|---|---|
| 0.0 | Hook: "POV: you join a minecraft server with DIH CLIENT" |
| 1.1 | Vine boom, deep-fried Tung Tung Tung Sahur with his chant: "the server admin:" |
| 2.3 | "bruh", "normal clients:" Lirili Larila over 400 buttons, sad trombone, **FAHH** on the -1000 AURA stamp |
| 4.7 | "meanwhile DIH CLIENT:" riser |
| 5.3 | Phonk drop, logo slam, then a feature on every second beat, each with a brainrot character shouting its own clip, the real command typed in chat, and an aura counter: Bombardiro Crocodilo (packets), Ballerina Cappuccina (macros), Tralalero Tralala (Baritone), Chimpanzini Bananini (`#ai`), La Vaca Saturno Saturnita (seed map), Cappuccino Assassino (addons) |
| 11.7 | "bro turned on #ai and went to sleep", then Willem Dafoe looking up with a choir: "him waking up to what #ai farmed overnight" |
| 14.3 | Tung Tung Tung Sahur again: "server admin: HOW IS HE DOING THAT??", then vine boom on U Din Din Din Dun: "him:" |
| 17.0 | "rate DIH CLIENT out of 10:" **6 7** |
| 18.6 | Logo, github link, LINK IN BIO, "follow or Tung Tung Tung Sahur visits you tonight" with his chant |

## Post caption

```
tung tung tung sahur is coming for your server 💀 #minecraft #minecraftmods #italianbrainrot #brainrot #67 #fyp
```

## Rebuild

Needs ffmpeg, espeak-ng, fonts-montserrat, fonts-bebas-neue, and Python with numpy, scipy and Pillow.

```
python3 promo/audio.py
python3 promo/video.py
```

`python3 promo/video.py 1.4 9.6` writes preview PNGs at those times instead. Timing lives in `timeline.py`.
