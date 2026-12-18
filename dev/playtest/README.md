# Playtests

Automated tests in the real game, for every target, started from one command. Two halves:

- **`playtest.py`** (here): has Gradle build the targets and write down how each game is started (one Gradle call
  for all of them), starts the games itself, several at once in a matrix, drives them, reads the logs and writes a
  report. Python 3.9+, standard library only, Windows / macOS / Linux.
- **Comparator**, the playtest harness mod: inside the client, its director runs a script step by step with the real
  player, real key bindings and the integrated server's commands. It is only in dev runs (`deps.comparator` in
  `gradle.properties`), never in a release, and does nothing unless `playtest.py` started the game.
- **This mod's checks** (`src/playtest/java`): Java checks a script can run. That source set sees all of the mod's
  code, is part of dev runs only, and is never in the release jar.

Comparator comes from the local Maven repository. On a new machine, or after changing it, publish it once from its
own project: `./gradlew publishToMavenLocal` in `comparator/` (all targets).

```
python dev/playtest/playtest.py list                                   # the targets
python dev/playtest/playtest.py server --target 26.4.1-fabric            # headless: boot, commands, log checks
python dev/playtest/playtest.py client --target 1.20.1-forge           # real client, scripted, screenshots
python dev/playtest/playtest.py client --target 26.4.1-fabric --script dev/playtest/client/my_feature.txt
python dev/playtest/playtest.py matrix --tier servers                  # every target, server smoke, 8 games at a time
python dev/playtest/playtest.py matrix --tier full --jobs 4            # fewer at once (--jobs 1: one after another)
python dev/playtest/playtest.py matrix --tier full --only 26.4.1         # only some targets of a tier (names or prefixes, comma separated)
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
| `game.log` | the whole game output (problems point at its line numbers); the build's output is `out/prepare.log` |
| `latest.log` | the game's own `logs/latest.log` |
| `results.json` | client: the director's checks |
| `shots/*.png` | client: the `shot` screenshots (1280x720) |

## The test world

A superflat world (`versions/<target>/run/saves/playtest`) made by that target's own dedicated server the first time
a client run needs it (`--fresh` makes a new one, `"fresh": true` in a matrix job does it every time: for a script that leaves something behind which its next run would trip over): bedrock y -64, dirt, grass at **y -61**, so players stand at **y -60**.
Peaceful, no structures. The client opens it directly (`--quickPlaySingleplayer`); `options.txt` is set up so the game
doesn't pause when its window loses focus, is silent, and skips first-launch screens.

**The window.** The game window is shown, so a run can be watched (its title shows the step the script is at), but it
opens without the keyboard focus and the game never captures the mouse cursor, also when the window is clicked. The
loader's early loading window is switched off for these runs (`earlyWindowControl = false` in the run folder's
`config/fml.toml`), because it would open before anything can stop it from taking the focus. `--hide` (client,
matrix) keeps the window off the screen; `--mouse` lets the game capture the cursor again, to play along in a run.
Screenshots come from the game's own framebuffer either way.

Game runs load the other mods a target lists in `deps.dev_mods`; `--no-dev-mods` (server,
client, matrix) runs without them and writes to `out/<target>-<mode>-<script>-nodevmods/`.

## Client scripts (`dev/playtest/client/*.txt`)

One step per line; `#` comments. The director runs them in order, one tick apart unless a step waits.
Prefix a line with a version predicate to run it only there: `[>=1.21.11] cmd gamerule advance_time false`
(same syntax as the `//? if` comments; space = and).

| step | does |
|---|---|
| `wait <ticks>` | wait (20 ticks = 1 s) |
| `cmd <command>` | run a command on the integrated server, as the server (permission 4). Fails the run if the command reports an error (except one that says "already": a no-op such as a game rule that is already set or an advancement the player already has, which a second run in the same world hits) |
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

**Java checks**, for what a command can't see (client state, your mod's internals, what was rendered). They live in
`src/playtest/java/<package>/playtest/Checks.java`, a `CheckSet` that Comparator loads when the test world is up (name
other or more classes with `playtest.checks=<class>,<class>` in `gradle.properties`). Run them with `java <name>` or
`java <name> <argument>`. Version-specific code works there like in `src/main` (`//? if`, `dev/renames.json`).

```java
public final class Checks implements CheckSet {
    @Override
    public void register() {
        Checks.register("lamp_lit", () -> Checks.result(MyClientState.lampOn(), "lamp state " + MyClientState.lampOn()));
        // java lamps 3
        Checks.registerWithArgument("lamps", arg -> Checks.equal("lamps", Integer.parseInt(arg.trim()), MyClientState.lamps()));
    }
}
```
(`Checks` in the calls is `ol1v3.comparator.api.Checks`: write it out in full, or name your class differently.)
Built in: `java mod_loaded` (this mod is loaded), `java mod_present <id>` and `java mod_absent <id>` (another mod).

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
