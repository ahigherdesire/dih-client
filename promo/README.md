# DIH Client meme short

`out/dih_client_short.mp4`: a 22-second vertical (1080x1920, 30 fps) short for TikTok, Reels and Shorts. `out/cover.jpg` is a cover frame.

Every sound is synthesized in `audio.py` (no downloaded clips): the vine boom, the metal pipe, the heavenly choir, the sad trombone, the record scratch and a 130 BPM phonk cowbell beat. Voice lines use espeak-ng.

The meme images are in `memes/`. `dafoe_looking_up.png` was supplied by hand; the rest are the templates from [jacebrowning/memegen](https://github.com/jacebrowning/memegen/tree/main/templates). The backgrounds are DIH's own pixel-block art from `website/assets/og.png`.

## Beats

| Time | Meme |
|---|---|
| 0.0 | Hook: "minecraft servers when someone joins with DIH CLIENT" |
| 1.1 | Vine boom, deep-fried Michael Scott "NO", "the server:" |
| 2.3 | "normal clients:" Hide the Pain Harold over 400 buttons, sad trombone, metal pipe on the **-1000 AURA** stamp |
| 4.7 | "meanwhile DIH CLIENT:" riser |
| 5.3 | Phonk drop, logo slam, then a feature on every second beat with its real command typed in chat and an aura counter (+1,000 to +6,000): Roll Safe (packets), Khaby Lame (macros), Leo strutting (Baritone), "I have no idea what I'm doing" dog (`#ai`), Keanu whoa (seed map), Salt Bae (addons) |
| 11.7 | "bro turned on #ai and went to sleep", then Willem Dafoe looking up with a choir: "him waking up to what #ai farmed overnight" |
| 14.3 | Woman yelling: "server admin: HOW IS HE DOING THAT??", then vine boom on the cat: "him:" |
| 17.0 | "rate DIH CLIENT out of 10:" **6 7** |
| 18.6 | Stonks, logo, github link, LINK IN BIO, "follow or -10,000 aura" |

## Post caption

```
servers hate this one mod 🗿 #minecraft #minecraftmods #fabric #67 #aura #fyp
```

## Rebuild

Needs ffmpeg, espeak-ng, fonts-montserrat, fonts-bebas-neue, and Python with numpy, scipy and Pillow.

```
python3 promo/audio.py
python3 promo/video.py
```

`python3 promo/video.py 1.4 9.6` writes preview PNGs at those times instead. Timing lives in `timeline.py`.
