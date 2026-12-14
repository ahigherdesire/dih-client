# Dupe test scripts (DihScript)

Scripts for testing **your own** server for item/economy dupes. They drive the client's documented
dupe primitives (`.gui`, `.packet`, `.gate`, and the dupe macros from `DUPE_TESTING.md`) from
DihScript. Scripts keep running while a chest or plugin menu is open, so unlike macros you do **not**
need key binds — just start the script and follow its chat prompts.

## Install

1. Copy the `.dscript` files into `config/dih/scripts/` (`.scripts folder` prints the path).
2. In game: `.scripts run <name>` to start, `.scripts stop <name>` to stop.
3. Open the editor with `.scripts edit <name>` to tweak the `const` block at the top of each file.

## How to read a result

A script can't see whether the server kept a second copy, so for every test:

1. Note the **baseline** the script prints.
2. Let the script run its attempt.
3. **Relog** (or reload the chunk / hop servers — whatever severs and restores state).
4. Recount the item (and your balance, for economy tests).
   - total went **up** → **VULNERABLE** on that path
   - total **unchanged** → that path is **patched**

Use a countable, disposable test item (e.g. one full stack) and re-note the baseline before each run.

## The scripts

| Script | Target | Path it exercises |
|---|---|---|
| `dupe_desync` | any chest / plugin storage GUI | close-packet desync → extract → close with no packet |
| `dupe_burst` | any container | packet-delay queue: clicks released in one same-tick burst |
| `dupe_gate` | any container | gate the close packet so a stray close can't resync mid-pull |
| `dupe_lagkick` | any chest | builds + runs the `KICK_DUPE` macro (lag → extract → kick) |
| `dupe_xcarry` | crafting grid on disconnect | builds + runs the `XCARRY` + disconnect macro |
| `dupe_ess_sell` | EssentialsX `/sell` | sell + stash the same stack in one flushed burst |
| `dupe_ess_ec` | EssentialsX ender chest (`/ec`) | ender-chest desync + relog |
| `dupe_vault` | player vault (`/vault` → click chest) | vault storage desync + save-timing relog race |
| `dupe_coinflip` | CoinFlip (`/cf`) | create/cancel refund race on your own flip |
| `dupe_ah` | AuctionHouse (`/ah`) | list + cancel/collect refund race, and GUI double-collect |

## Settings

Every script begins with a `const` block. Edit it to match your server's commands, item ids, slot
numbers and the chat strings your plugins print. Defaults are placeholders — the plugin-economy
scripts in particular need their commands and message text set to your config before they mean
anything.

## Timing helpers these scripts use

- `.packet delay on` / `.packet flush` — queue outgoing clicks and command packets, then release them
  as one burst (tightest same-tick timing you can get from chat).
- `.gate cancel ServerboundContainerClosePacket` / `.gate end` — stop a stray close packet from
  resyncing you mid-pull.
- `.gui save` / `.gui desync` / `.gui close nopacket` / `.gui load` — the container-desync primitives.

## If a test comes back positive

The fix is server-side (see the end of `DUPE_TESTING.md`): reject container clicks whose window/state
id no longer matches an open handler; persist container/chunk state atomically with inventory on
disconnect; make cross-server and ender-chest save/load atomic; clear crafting/armor/offhand on
disconnect before returning items; and validate economy commands against the item actually consumed.
For AuctionHouse/CoinFlip, remove-then-refund must be atomic (lock the listing/stake before
returning the item or crediting the win) so a cancel/collect can't fire twice.

## About your other plugins

On your stack (`CoinFlip /cf`, `AuctionHouse /ah`, `EssentialsX`, a player-vault plugin `/pv`,
`mcMMO`, `PlotSquared`):

- **CoinFlip, AuctionHouse, EssentialsX** are the item/economy-dupe surfaces — covered above.
- **Player vault (`/vault`)** is command-opened storage saved on the plugin's own schedule, so it's a
  storage-desync + save-timing surface like the ender chest. `dupe_vault` opens `/vault`, clicks the
  chest to enter the storage, then runs the desync/relog test. The generic container scripts
  (`dupe_desync`, `dupe_burst`, `dupe_gate`) also work once you're inside the vault storage.
- **mcMMO** and **PlotSquared** aren't item-duplication vectors this toolkit tests (skills/XP and
  plot management don't duplicate stacks via these client paths), so there are no scripts for them.
