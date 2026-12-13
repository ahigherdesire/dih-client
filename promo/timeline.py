"""Shared timing for the DIH Client meme short (seconds). Audio and video both read this.

Story: an admin asks who the new guy is -> "I... am Steve." -> normal clients get roasted ->
DIH Client edit on a phonk beat -> the chest fills with diamonds -> the admin finds out (Dafoe)
-> Tung Tung Tung Sahur is coming at 3AM -> get DIH Client.
"""

FPS = 30
W, H = 1080, 1920
BPM = 130
BEAT = 60 / BPM  # 0.4615 s

CHAT = 0.0          # "<Admin> who is this new guy??" types out in chat
STEVE = 1.5         # vine boom, "him:" + "I... am Steve."
STEVE_AM = 1.15     # seconds into the clip where "am Steve" starts
NORMAL = 4.0        # "normal clients:" bruh, 400 buttons
NORMAL_AURA = 5.0   # FAHH + red -1000 AURA stamp
MEANWHILE = 5.9     # "DIH CLIENT:" riser
DROP = 6.45         # phonk drop, logo slam

FEATURES = [        # (text, Lucide icon in icons/, real command typed in chat)
    ("PACKET CONTROL", "send", ".packet delay on"),
    ("MACRO EDITOR", "workflow", ".macro farm 100"),
    ("#ai PLAYS FOR YOU", "bot", "#ai on"),
    ("SEED MAP", "map", "#seedmap"),
]
FEAT_START = DROP + 2 * BEAT
FEAT_LEN = 2 * BEAT

CHEST = FEAT_START + len(FEATURES) * FEAT_LEN   # "your chest after 5 minutes:" diamonds double each beat
CHEST_STEPS = 6
HOLY = CHEST + CHEST_STEPS * BEAT               # "holy moly"
DAFOE = HOLY + 1.0                              # admin finds out: music cuts, Dafoe looks up
TUNG = DAFOE + 2.9                              # the admin at 3AM: Tung Tung Tung Sahur
CTA = TUNG + 2.3                                # get DIH Client before he gets you
END = CTA + 3.6

# beats that get an edit hit (zoom punch, RGB split, flash, shake)
HITS = [DROP] + [FEAT_START + i * FEAT_LEN for i in range(len(FEATURES))] + \
       [CHEST + i * BEAT for i in range(CHEST_STEPS + 1)] + [CTA]
