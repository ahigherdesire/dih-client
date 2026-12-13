"""Shared timing for the DIH Client meme short (seconds). Audio and video both read this."""

FPS = 30
W, H = 1080, 1920
BPM = 130
BEAT = 60 / BPM  # 0.4615 s

HOOK = 0.0          # "POV: you join a minecraft server with DIH CLIENT"
HOOK_BOOM = 1.1     # vine boom + Tung Tung Tung Sahur
NORMAL = 2.3        # "normal clients:" 400 buttons
NORMAL_AURA = 3.7   # -1000 aura stamp
MEANWHILE = 4.7     # riser
DROP = 5.25         # phonk drop + logo slam
FEATURES = [        # one hit every 2 beats after the logo: (text, brainrot image)
    ("PACKET CONTROL", "BombardinoCrocodilo"),
    ("MACRO EDITOR", "BallerinaCappucina"),
    ("BARITONE PATHING", "TralaleroTralala"),
    ("#ai PLAYS FOR YOU", "ChimpanziniBananini"),
    ("SEED MAP", "LavacaSaturnoSaturnitaLirilli"),
    ("ADDONS", "CappucinoAssassino"),
]
FEAT_SOUND = [      # (sfx clip, start second): each character's own audio under its hit
    ("BombardinoCrocodilo", 0.0),
    ("BallerinaCappucina", 0.0),
    ("TralaleroTralala", 0.0),
    ("ChimpanziniBananini", 0.0),
    ("LavacaSaturnoSaturnitaLirilli", 0.0),
    ("CappucinoAssassino", 0.75),
]
FEAT_START = DROP + 2 * BEAT
FEAT_LEN = 2 * BEAT
SLEEP = FEAT_START + len(FEATURES) * FEAT_LEN   # ~12.79 "turned on #ai and went to sleep"
PIPE = SLEEP + 1.35                              # wake-up: Dafoe looking up + heavenly choir
ADMIN = PIPE + 1.25                              # "admin: how is he doing that??"
MOAI_BOOM = ADMIN + 1.3                          # "him:" U Din Din Din Dun + vine boom
SIXSEVEN = MOAI_BOOM + 1.35                      # rate it /10 -> 6 7
CTA = SIXSEVEN + 1.7                             # logo + link, phonk back
END = CTA + 3.6
