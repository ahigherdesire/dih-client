"""Shared timing for the DIH Client meme short (seconds). Audio and video both read this."""

FPS = 30
W, H = 1080, 1920
BPM = 130
BEAT = 60 / BPM  # 0.4615 s

HOOK = 0.0          # "servers when someone joins with DIH CLIENT:"
HOOK_BOOM = 1.1     # vine boom + deep-fried face
NORMAL = 2.3        # "normal clients:" 400 buttons
NORMAL_AURA = 3.7   # -1000 aura stamp
MEANWHILE = 4.7     # riser
DROP = 5.25         # phonk drop + logo slam
FEATURES = [        # one hit every 2 beats after the logo
    ("PACKET CONTROL",),
    ("MACRO EDITOR",),
    ("BARITONE PATHING",),
    ("#ai PLAYS FOR YOU",),
    ("SEED MAP",),
    ("ADDONS",),
]
FEAT_START = DROP + 2 * BEAT
FEAT_LEN = 2 * BEAT
SLEEP = FEAT_START + len(FEATURES) * FEAT_LEN   # ~12.79 "turned on #ai and went to sleep"
PIPE = SLEEP + 1.35                              # wake-up: Dafoe looking up + heavenly choir
ADMIN = PIPE + 1.25                              # "admin: how is he doing that??"
MOAI_BOOM = ADMIN + 1.3                          # "him:" smug cat + vine boom
SIXSEVEN = MOAI_BOOM + 1.35                      # rate it /10 -> 6 7
CTA = SIXSEVEN + 1.7                             # logo + link, phonk back
END = CTA + 3.6
