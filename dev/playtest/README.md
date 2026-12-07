# Playtests

Automated tests in the real game, for every target, started from one command. Two halves:

- **`playtest.py`** (here): starts the game through Gradle (`runServer` / `runClient`), drives it, reads the log and
  writes a report. Python 3.9+, standard library only, Windows / macOS / Linux.
- **The director** (`src/main/java/.../playtest/`): inside the client, runs a script step by step with the real player,
  real key bindings and the integrated server's commands. It does nothing unless `playtest.py` started the game.

```
python dev/playtest/playtest.py list                                   # the targets
python dev/playtest/playtest.py server --target 26.3-fabric            # headless: boot, commands, log checks
python dev/playtest/playtest.py client --target 1.20.1-forge           # real client, scripted, screenshots
python dev/playtest/playtest.py client --target 26.3-fabric --script dev/playtest/client/my_feature.txt
python dev/playtest/playtest.py matrix --tier servers                  # every target, server smoke
python dev/playtest/playtest.py build --target 26.1.2-neoforge         # just build (no --target: ./gradlew dist)
```

`--target` defaults to the active Stonecutter target. The first run of a target downloads and sets up Minecraft
(several minutes); later runs start in well under a minute. Exit code 0 only when everything passed.

## What a run checks

Every run fails on: a build error, a mixin that failed to apply, a crash report, mod loading errors. It also lists
`ERROR` lines and stack traces that mention the mod (`problems` in the report).

- **server**: the dedicated server reaches `Done`, the mod logs `<mod name> loaded on <loader>`, then the script.
- **client**: the director reaches the world, runs the script, `results.json` has no failed check. The client also
  runs a mixin audit (force-loads every mixin target), so a client mixin that can't apply fails here, not in a player's
  game. Client mixins are invisible to the server run: run both.

## Output

`dev/playtest/out/<target>-<mode>-<script>/`:

| file | what |
|---|---|
| `summary.json` | `passed`, every check with its detail, `problems` found in the log |
| `game.log` | the whole Gradle + game output (problems point at its line numbers) |
| `latest.log` | the game's own `logs/latest.log` |
| `results.json` | client: the director's checks |
| `shots/*.png` | client: the `shot` screenshots (1280x720) |

## The test world

A superflat world (`versions/<target>/run/saves/playtest`) made by that target's own dedicated server the first time
a client run needs it (`--fresh` makes a new one): bedrock y -64, dirt, grass at **y -61**, so players stand at **y -60**.
Peaceful, no structures. The client opens it directly (`--quickPlaySingleplayer`); `options.txt` is set up so the game
doesn't pause when its window loses focus, is silent, and skips first-launch screens. The director hides the game
window on its first frame, so a run never takes the keyboard focus or the mouse (it shows for a moment while the game
starts); screenshots come from the game's own framebuffer. `--show` (client, matrix) keeps the window on screen to
watch a run: then leave the mouse alone, the game captures it.

Game runs load the other mods a target lists in `deps.dev_mods`; `--no-dev-mods` (server,
client, matrix) runs without them and writes to `out/<target>-<mode>-<script>-nodevmods/`.

## Client scripts (`dev/playtest/client/*.txt`)

One step per line; `#` comments. The director runs them in order, one tick apart unless a step waits.
Prefix a line with a version predicate to run it only there: `[>=1.21.11] cmd gamerule advance_time false`
(same syntax as the `//? if` comments; space = and).

| step | does |
|---|---|
| `wait <ticks>` | wait (20 ticks = 1 s) |
| `cmd <command>` | run a command on the integrated server, as the server (permission 4). Fails the run if the command reports an error (except "... already set to ...", a no-op that 26.x reports as one) |
| `check <name> <command>` | a check: passes when the command answers and reports no error. Made for `execute if ...` |
| `expect <name> /<regex>/ <command>` | a check: passes when the command's answer matches the regex |
| `java <name> [argument]` | a check written in Java (below), optionally with an argument (the rest of the line) |
| `screen <name> <ClassName\|none>` | a check: the open screen's class (simple or full name), or no screen |
| `logged <name> /<regex>/` | a check: after the run, playtest.py looks for the regex in the game log |
| `press <key>` | click a key binding once: `jump`, `inventory`, `key.forward`, or your mod's `key.sodium_dynamic_lights.foo` |
| `hold <key> <ticks>` | hold a key binding down for that long (the script goes on meanwhile; add a `wait`) |
| `release <key>` | let go early |
| `look <yaw> <pitch>` | turn the player (yaw -90 = east, +x) |
| `slot <1-9>` | select a hotbar slot |
| `camera first\|back\|front` | camera mode |
| `hud on\|off` | show / hide the HUD |
| `shot <name>` | screenshot of the next frame, to `shots/<name>.png` |
| `close` | close the open screen |
| `log <text>` | write `[playtest] <text>` to the log |
| `fail-fast on\|off` | stop at the first failed check |
| `end` | stop here |

Commands run at the world spawn as the server: target the player with `@p` / `@a`, or use
`execute as @p at @s run ...` for positions relative to the player. Gamerule names changed in 1.21.11
(`doDaylightCycle` became `advance_time`): gate those lines by version.

**Java checks**, for what a command can't see (client state, your mod's internals, what was rendered). Register at
client init (`SodiumDynamicLightsClient`), run with `java <name>` or `java <name> <argument>`:

```java
PlaytestChecks.register("lamp_lit", () -> PlaytestChecks.result(MyClientState.lampOn(), "lamp state " + MyClientState.lampOn()));
// java lamps 3
PlaytestChecks.registerWithArgument("lamps", arg -> PlaytestChecks.result(MyClientState.lamps() == Integer.parseInt(arg.trim()), "lamps " + MyClientState.lamps()));
```

## Server scripts (`dev/playtest/server/*.txt`)

Run by playtest.py over RCON once the server is up; same `[predicate]` prefix.

| step | does |
|---|---|
| `wait <seconds>` | wait |
| `cmd <command>` | run a console command; fails on an error reply |
| `check <name> <command>` | passes on a non-empty reply without an error (`Test passed` for `execute if`) |
| `expect <name> /<regex>/ <command>` | passes when the reply matches |
| `logged <name> /<regex>/` | after the run: the server log has a matching line |
| `log <text>` | print |

Chunks are only loaded around players: `cmd forceload add 0 0` before checking blocks with no one online.

## Headless Linux

The client needs OpenGL. On a machine without a display: `--xvfb` (needs `xvfb-run` and Mesa's software renderer,
`apt install xvfb mesa-utils libgl1-mesa-dri`). Slow, but screenshots work.
