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
FEATURES = [        # one hit every 2 beats after the logo: (text, DIH module icon in icons/)
    ("PACKET CONTROL", "Packetlogger"),
    ("MACRO EDITOR", "Macros"),
    ("BARITONE PATHING", "Matchmaking"),
    ("#ai PLAYS FOR YOU", "Scripts"),
    ("SEED MAP", "Serverinfo"),
    ("ADDONS", "Addons"),
]
FEAT_SOUND = [      # (sfx clip, start second) under each hit
    ("holy_moly", 0.0),
    ("crafting_table", 0.0),     # Minecraft movie
    ("ender_pearl", 0.0),        # Minecraft movie
    ("iron_golem", 0.0),         # Minecraft movie
    ("woodland_mansion", 0.0),   # Minecraft movie
    ("pluh", 0.0),
]
FEAT_START = DROP + 2 * BEAT
FEAT_LEN = 2 * BEAT
SLEEP = FEAT_START + len(FEATURES) * FEAT_LEN   # ~12.79 "turned on #ai and went to sleep"
PIPE = SLEEP + 1.35                              # wake-up: Dafoe looking up + heavenly choir
ADMIN = PIPE + 1.25                              # "admin: how is he doing that??"
MOAI_BOOM = ADMIN + 1.3                          # "him:" vine boom + "I... am Steve."
SIXSEVEN = MOAI_BOOM + 2.8                      # rate it /10 -> 6 7
CTA = SIXSEVEN + 1.7                             # logo + link, phonk back
END = CTA + 3.6
