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
python dev/playtest/playtest.py live start                             # a game that stays open (see below)
python dev/playtest/playtest.py client --target 26.4.1-fabric --shader-pack <pack.zip>   # with Sodium, Iris and a shader pack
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
| `perf/report.txt` | client, scripts with `perf` steps: the numbers and what they go to (`windows.json`: the same for a program) |
| `perf/<window>.*` | the window's Spark profile, Flight Recorder file and every frame's time |
| `clips/<name>.png`, `.gif` | client: a `clip`'s contact sheet and animation |

A client that cannot finish is not waited for. One that reports a crash or a failed start and stays open (a loader
that refuses the mods shows an error window and keeps running) is stopped after 20 seconds, one that has not reached
the test world after `--boot-timeout` (300 s) is stopped, and the whole run gets `--timeout` (900 s; `"timeout"` and
`"boot_timeout"` in a matrix job). The failed check says which of the three it was.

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

**ModernFix and Ksyxis are in every dev run** (client, server, performance, live), for faster starts: they come along
with Comparator 0.3.1 and newer, with their default settings and nothing to set up. They are never in a release jar or a
mod's metadata. Neither needs Fabric API. What to know when a test acts oddly: Ksyxis keeps the world's spawn chunks from
staying loaded, so a chunk without a player near is only there after `cmd forceload add <x> <z>`, and ModernFix changes
how models, resources and data load.
In a live game on Forge 1.20.1, a texture or other file that is new since the game started may not be found after
`live reload` (changed files are): use `live reload --restart` there.

Game runs load the other mods a target lists in `deps.dev_mods`; `--no-dev-mods` (server,
client, matrix) runs without them and writes to `out/<target>-<mode>-<script>-nodevmods/`.

**Sodium, Iris and shaders.** `--sodium` (client, matrix, live start) adds Sodium and Iris to the run (Embeddium and
Oculus on Forge 1.20.1) with shaders off, `--shader-pack <zip>` with that pack on. The versions are in `PlaytestMods`
(`buildSrc/.../ModBuild.kt`), and a mod that lists its own Sodium or Iris in `deps.dev_mods_client` keeps it.

## Client scripts (`dev/playtest/client/*.txt`)

One step per line; `#` comments. The director runs them in order, one tick apart unless a step waits.
Prefix a line with a version predicate to run it only there: `[>=1.21.11] cmd gamerule advance_time false`
(same syntax as the `//? if` comments; space = and).

| step | does |
|---|---|
| `until <what> [within <ticks>]` | go on as soon as something is ready (below), and fail when it isn't after that long (600 ticks). **Use this instead of `wait`** wherever there is something to wait for |
| `wait <ticks>` | wait (20 ticks = 1 s): for things that take a fixed time, an animation or a cooldown |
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
| `clip <name> <frames> <per second>` | records that many frames while the script goes on (0 per second: every frame), 2 to 200 |
| `perf start <window>`, `perf stop` | a performance window (below) |
| `budget <window> <metric> <=\|>= <number>` | a check on a window's number |
| `compare <window> <other> <metric> <=\|>= <percent>%` | a check on the difference between two windows: with the feature, and without it |
| `close` | close the open screen |
| `log <text>` | write `[playtest] <text>` to the log |
| `fail-fast on\|off` | stop at the first failed check |
| `end` | stop here |

Commands run at the world spawn as the server: target the player with `@p` / `@a`, or use
`execute as @p at @s run ...` for positions relative to the player. Gamerule names changed in 1.21.11
(`doDaylightCycle` became `advance_time`): gate those lines by version.

**`until`** knows these. A script whose first step is an `until` also skips the fixed 3 seconds at the start.

| `until ...` | ready when |
|---|---|
| `chunks` | every chunk around the player has arrived and is built (after a teleport, at the start) |
| `still` | the player has stopped moving (landed) |
| `calm` | the server has caught up: its ticks take 10 ms or less for a second (before a performance window) |
| `screen <ClassName\|none>` | that screen is open, or none |
| `command <command>` | the command succeeds, e.g. `until command execute if entity @e[type=pig]` |
| `java <name> [argument]` | that Java check passes; unlike `await` it is not listed as a check |
| `clip` | the clip is recorded |
| `resources` | no resource reload is running |

A `cmd execute ... run <command>` that fails says nothing (Minecraft swallows the error); the game log then has "nothing
reported" behind it.

**Clips** are for motion, which a screenshot can't show: an animation, an opening screen, something falling.
`clip open 20 20`, the action, `until clip`. The contact sheet has every frame in order with its moment and the time
since the frame before; the GIF plays at the recorded speed. An mp4 is made too when `ffmpeg` is on the PATH (or named in
`PLAYTEST_FFMPEG`). A clip or a `shot` can't be inside a performance window: reading the screen back costs time.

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

## Performance windows

```
until chunks
until calm
perf start closed
wait 200
perf stop
press key.sodium_dynamic_lights.open
until screen MyScreen
perf start open
wait 200
perf stop

budget open frame_p99 <= 8
compare open closed frame_avg <= 50%
```

During a window the frame rate is uncapped (limit, vsync, the lower rate without focus; put back afterwards), and
Comparator records the time of every frame and every server tick, what the render and server threads allocate and the
garbage collections, a **Spark** profile and a Flight Recorder file. Spark is added to such runs by itself (with Fabric
API on Fabric, which it needs); it is never a dependency of the mod, and its profile is saved to a file, never uploaded.
On Windows Spark can't see allocations, so those come from Flight Recorder.

`perf/report.txt` has a line per window and what the mod's own part goes to: its classes, and what its mixins put into
Minecraft's (recognised by the `<mod id>$` in their names, so keep the prefix).

| metric | what |
|---|---|
| `fps`, `frame_avg`, `frame_p50`, `frame_p95`, `frame_p99`, `frame_max` | frames per second; milliseconds of the average, middle, 95%, 99% and worst frame |
| `tick_avg`, `tick_p95`, `tick_max` | the server's ticks, milliseconds |
| `alloc_frame`, `alloc_tick` | KB allocated per frame by the render thread, per tick by the server thread. Hardly varies: the best number for a budget |
| `gc_count`, `gc_ms` | garbage collections in the window |
| `mod_share`, `mod_frame` | the mod's share of the render thread's time (%), and what that is of an average frame (ms) |

- **Warm up first.** Show what the window measures once before it (`until java ...`, `wait 40`, close), or the window
  holds Java compiling and things that are made once. The first window of a game is about 10% slower than the same
  one later, so begin with a window called `warmup` (feature on, `wait 200`): it is not reported or compared.
- **Budgets** are absolute, so leave room for slower computers. `compare` with the feature off is the steadier check.
- **A baseline** remembers how fast a build was: `client --script <perf script> --repeat 4 --save-baseline` stores the
  middle and the spread of four runs in `dev/playtest/baseline/`. Every later run of that script on that target is
  compared with it, and fails when the average frame takes 25% longer, the 99% frame 60%, a server tick 40%, or when a frame
  allocates 20% more or the mod's own part of it takes 35% longer (more when the baseline's own runs varied more). Other numbers are
  shown but never fail by themselves. A baseline only counts on the computer (and window size) it was made on. Save a
  new one when a change is meant to cost more, and say so in the commit.
- **The same start every time:** `--world <folder>` copies that world over the test world before every run.
- **Nothing else may run.** A run with performance windows waits up to 10 minutes for other games on the computer to
  close and refuses otherwise, other playtests wait for it, and a matrix does its performance jobs one after another at
  the end. A game started meanwhile, or other programs using more than 30% of the processor, mark the run as disturbed.
- `--repeat 4` alone shows how far the numbers spread on this computer.

## A game that stays open

Starting the game takes most of a short test's time. `live` starts it once and then runs whatever you send it:

```
python dev/playtest/playtest.py live start --target 26.4.1-fabric       # returns when the world is there
python dev/playtest/playtest.py live run -e "java open_map 0 0 1.5; until java map_painted; shot map"
python dev/playtest/playtest.py live run --script dev/playtest/client/my_feature.txt
python dev/playtest/playtest.py live reload                             # after an edit
python dev/playtest/playtest.py live stop
```

Every `live run` has its own folder (`out/live-<target>/runs/001-steps/`) with the same files as a client run. What an
earlier script left behind (open screens, blocks, the time) is still there, so a test's final run is a normal one.
Performance windows work too (`live start --perf` for the Spark profile).

**`live reload`** compiles, swaps the changed classes into the running game and reloads changed resources (assets with a
resource reload, data with `/reload`). It says which it did, and exits with 0 only when the game runs all of the new
code. **"RESTART NEEDED"** (exit code 3) means that nothing was swapped and the game still runs the old code:

- a **mixin** changed: its code was copied into Minecraft's classes when they loaded;
- the shape of a class changed: a field, a method that isn't private static (or private final), what it extends. Changing
  what is *inside* methods always works, and so do most new lambdas;
- a file the loader reads at the start changed (`fabric.mod.json`, a mixin config, an access widener).

`live reload --restart` then starts it again by itself. Swapped code runs from the next call on; what has already run
(registration at startup, a class's static fields) does not run again, and `live reload` says so when a static
initializer changed. The JetBrains Runtime (a JDK with "enhanced class redefinition") could also take new fields and
methods, but no JDK takes a changed mixin; it is not used here.

The game listens on this computer only, wants a random token from `out/live-<target>/port`, and does nothing of this
unless `playtest.py` started it. It closes itself after 15 minutes without a request (`--idle <seconds>`), and ends when
its main thread hangs for 2 minutes. When it dies, the command that was waiting for it says so within seconds.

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
