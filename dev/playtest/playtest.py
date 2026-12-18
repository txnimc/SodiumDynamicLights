#!/usr/bin/env python3
"""Playtest runner: builds a target, starts the real game through Gradle, drives it, and reports.

  python dev/playtest/playtest.py list
  python dev/playtest/playtest.py build  [--target 26.4.1-fabric ...]
  python dev/playtest/playtest.py server --target 26.4.1-fabric [--script dev/playtest/server/smoke.txt]
  python dev/playtest/playtest.py client --target 26.4.1-fabric [--script dev/playtest/client/smoke.txt] [--xvfb]
  python dev/playtest/playtest.py matrix [--tier quick]

server, client and matrix take --no-dev-mods: the game runs load the other mods a target lists in deps.dev_mods
(versions/<target>/gradle.properties), this runs them without (the out folders get a -nodevmods suffix).

server  Boots the dedicated server (runServer) in a flat world, waits for "Done", runs the script's commands over
        RCON, stops it, and checks the log for mixin failures, crashes and errors from the mod. Headless: runs
        anywhere Java runs. This is the boot-to-Done gate that catches broken common mixins and registration.
client  Starts the real client (runClient) straight into the flat world (the server mode makes it the first time).
        Comparator (the playtest harness mod, in dev runs only) runs the script in game: real key presses,
        commands, Java checks (src/playtest/java), screenshots. Needs a display: a desktop, or --xvfb on a headless
        Linux box. The game window is shown so you can watch, with the progress in its title, but it never takes
        the keyboard focus or the mouse cursor. --hide keeps it off the screen; --mouse lets the game capture the
        cursor when you click into it.
matrix  Runs the jobs of a tier in dev/playtest/matrix.json, several games at once: --jobs N (default 8; 1 is one
        after another). Two jobs of the same target never overlap. The client windows are laid out in a grid on the
        screen, so with 8 of them each is smaller than the usual 1280x720 and so are its screenshots (--no-tile, or
        --jobs 1, for full-size ones).

One Gradle call builds everything first and writes each target's launch command
(versions/<target>/build/playtest/<mode>.launch.json, out/prepare.log); the games are then started from those files,
without Gradle, so a matrix does not pay Gradle's start-up for every game and the games can run side by side.

Each run writes dev/playtest/out/<target>-<mode>-<script>/: summary.json (what passed and failed), game.log (the full
Gradle and game output), results.json and shots/*.png (client). Exit code 0 only when everything passed.
Python 3.9+, standard library only. Set PLAYTEST_GRADLE to use another Gradle command than ./gradlew.
"""
from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import signal
import socket
import struct
import subprocess
import sys
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
HERE = Path(__file__).resolve().parent
OUT = HERE / "out"
WIN = os.name == "nt"
WORLD = "playtest"
# extra Gradle properties for every game run, and a suffix for the out/ folders (--no-dev-mods)
EXTRA_PROPS: dict[str, str] = {}
OUT_SUFFIX = ""

# ---------------------------------------------------------------------------------------------------------------------
# project facts


def gradle_properties() -> dict[str, str]:
    props = {}
    for line in (ROOT / "gradle.properties").read_text(encoding="utf-8").splitlines():
        line = line.strip()
        if line and not line.startswith("#") and "=" in line:
            k, v = line.split("=", 1)
            props[k.strip()] = v.strip()
    return props


def targets() -> list[str]:
    text = (ROOT / "settings.gradle.kts").read_text(encoding="utf-8")
    m = re.search(r"val\s+targets\s*=\s*listOf\((.*?)\)", text, re.S)
    if not m:
        sys.exit("cannot find `val targets = listOf(...)` in settings.gradle.kts")
    body = re.sub(r"//[^\n]*", "", m.group(1))
    return re.findall(r'"([^"]+)"', body)


def active_target() -> str | None:
    m = re.search(r'stonecutter\s+active\s+"([^"]+)"', (ROOT / "stonecutter.gradle.kts").read_text(encoding="utf-8"))
    return m.group(1) if m else None


def mc_of(target: str) -> str:
    return target.rsplit("-", 1)[0]


def check_target(target: str) -> str:
    known = targets()
    if target not in known:
        sys.exit(f"unknown target {target!r}; settings.gradle.kts has: {', '.join(known)}")
    return target


# ---------------------------------------------------------------------------------------------------------------------
# version predicates, the same syntax as the `//? if` comments and McVersion.java


def _parts(v: str) -> list[int]:
    core = re.split(r"[-+]", v.strip(), maxsplit=1)[0]
    return [int(p) if p.isdigit() else 0 for p in core.split(".")]


def compare(a: str, b: str) -> int:
    x, y = _parts(a), _parts(b)
    for i in range(max(len(x), len(y))):
        c = (x[i] if i < len(x) else 0) - (y[i] if i < len(y) else 0)
        if c:
            return 1 if c > 0 else -1
    return 0


def matches(version: str, predicate: str) -> bool:
    for token in predicate.split():
        op = next((o for o in (">=", "<=", ">", "<", "=") if token.startswith(o)), "")
        c = compare(version, token[len(op):])
        ok = {">=": c >= 0, "<=": c <= 0, ">": c > 0, "<": c < 0}.get(op, c == 0)
        if not ok:
            return False
    return True


# ---------------------------------------------------------------------------------------------------------------------
# scripts


class ScriptError(Exception):
    pass


SERVER_OPS = {"wait", "cmd", "check", "expect", "logged", "log"}
GATE = re.compile(r"^\[([^\]]*)\]\s*(.*)$")
EXPECT = re.compile(r"^(\S+)\s+/(.*)/\s+(.+)$")
LOGGED = re.compile(r"^(\S+)\s+/(.*)/$")


def parse_script(path: Path, mc: str, ops: set[str] | None) -> list[tuple[int, str, str]]:
    """(line, op, arg) for the lines that apply to `mc`; ops=None accepts any op (client scripts, parsed in game)."""
    steps = []
    for n, raw in enumerate(path.read_text(encoding="utf-8").splitlines(), 1):
        line = raw.strip()
        if not line or line.startswith("#"):
            continue
        g = GATE.match(line)
        if g:
            if not matches(mc, g.group(1)):
                continue
            line = g.group(2).strip()
        op, _, arg = line.partition(" ")
        op, arg = op.lower(), arg.strip()
        if ops is not None and op not in ops:
            raise ScriptError(f"{path.name} line {n}: unknown server step {op!r} (one of {', '.join(sorted(ops))})")
        if op == "expect" and not EXPECT.match(arg):
            raise ScriptError(f"{path.name} line {n}: usage: expect <name> /<regex>/ <command>")
        if op == "logged" and not LOGGED.match(arg):
            raise ScriptError(f"{path.name} line {n}: usage: logged <name> /<regex>/")
        if op == "check" and len(arg.split(None, 1)) < 2:
            raise ScriptError(f"{path.name} line {n}: usage: check <name> <command>")
        if op == "wait":
            try:
                float(arg)
            except ValueError:
                raise ScriptError(f"{path.name} line {n}: usage: wait <seconds>") from None
        steps.append((n, op, arg))
    return steps


# ---------------------------------------------------------------------------------------------------------------------
# RCON (the Source RCON protocol Minecraft speaks)


class Rcon:
    def __init__(self, port: int, password: str, timeout: float = 15):
        self.sock = socket.create_connection(("127.0.0.1", port), timeout=timeout)
        self.next_id = 1
        if self._request(3, password)[0] == -1:
            raise ConnectionError("RCON password rejected")

    def _send(self, kind: int, body: str) -> int:
        rid = self.next_id
        self.next_id += 1
        data = body.encode("utf-8") + b"\x00\x00"
        self.sock.sendall(struct.pack("<iii", len(data) + 8, rid, kind) + data)
        return rid

    def _read(self) -> tuple[int, str]:
        size = struct.unpack("<i", self._exact(4))[0]
        payload = self._exact(size)
        rid = struct.unpack("<i", payload[:4])[0]
        return rid, payload[8:-2].decode("utf-8", "replace")

    def _exact(self, n: int) -> bytes:
        buf = b""
        while len(buf) < n:
            chunk = self.sock.recv(n - len(buf))
            if not chunk:
                raise ConnectionError("RCON connection closed")
            buf += chunk
        return buf

    def _request(self, kind: int, body: str) -> tuple[int, str]:
        self._send(kind, body)
        return self._read()

    def command(self, command: str) -> str:
        rid = self._send(2, command.lstrip("/"))
        # The server reads one socket chunk per packet and drops the connection when a chunk holds more than one
        # packet, so never send two packets before it has answered the first: wait for the first answer packet.
        got, text = self._read()
        out = [text] if got == rid else []
        # long answers come in several packets: an empty marker command tells where this one ends (the server sends
        # the whole answer before it reads the marker)
        marker = self._send(2, "")
        while True:
            got, text = self._read()
            if got == marker:
                return "".join(out)
            if got == rid:
                out.append(text)

    def close(self):
        try:
            self.sock.close()
        except OSError:
            pass


# ---------------------------------------------------------------------------------------------------------------------
# the game process


def gradle() -> list[str]:
    custom = os.environ.get("PLAYTEST_GRADLE")
    if custom:
        return custom.split()
    if WIN:
        return [str(ROOT / "gradlew.bat")]
    wrapper = ROOT / "gradlew"
    if not os.access(wrapper, os.X_OK):
        wrapper.chmod(wrapper.stat().st_mode | 0o111)
    return [str(wrapper)]


# cells for the game windows of a matrix that runs several clients at once (None: windows open where they like)
TILE_SLOTS = None
TILE_COUNT = 0

MARKERS = {"out": "@OUT@", "script": "@SCRIPT@", "pidfile": "@PID@"}
PRINT_LOCK = threading.Lock()


def say(text: str):
    with PRINT_LOCK:
        print(text, flush=True)


def prepare(wanted: list[tuple[str, str]]) -> None:
    """One Gradle call: builds every (target, mode) in `wanted` and writes its launch file. Targets that fail are
    reported when their game is started (no launch file)."""
    wanted = sorted(set(wanted))
    tasks = []
    for target, mode in wanted:
        launch_file(target, mode).unlink(missing_ok=True)
        tasks.append(f":{target}:playtest{mode.capitalize()}Launch")
    props = {"playtest.world": WORLD, "playtest.audit": "1", **{f"playtest.{k}": v for k, v in MARKERS.items()}, **EXTRA_PROPS}
    cmd = gradle() + tasks + ["--continue", "--console=plain"] + [f"-P{k}={v}" for k, v in props.items()]
    OUT.mkdir(parents=True, exist_ok=True)
    log = OUT / f"prepare{OUT_SUFFIX}.log"
    names = sorted({t for t, _ in wanted})
    say(f"building {len(names)} target(s) with one Gradle call: {', '.join(names)}  (the first time sets up Minecraft: minutes)")
    t0 = time.time()
    with open(log, "w", encoding="utf-8", errors="replace") as f:
        f.write("$ " + " ".join(cmd) + "\n")
        f.flush()
        code = subprocess.call(cmd, cwd=ROOT, stdin=subprocess.DEVNULL, stdout=f, stderr=subprocess.STDOUT)
    missing = sorted({t for t, m in wanted if not launch_file(t, m).is_file()})
    say(f"built in {int(time.time() - t0)} s" + (f", FAILED for {', '.join(missing)} (see {log})" if missing or code else ""))


def launch_file(target: str, mode: str) -> Path:
    return ROOT / "versions" / target / "build" / "playtest" / f"{mode}.launch.json"


def place_mods(workdir: Path, jars: list[str]) -> None:
    """Makes run/mods hold this side's dev mods (client-only mods stay out of a server), the way the devMods Gradle
    tasks do before runClient / runServer: prepare ran both, so the folder is as the last one left it."""
    mods = workdir / "mods"
    placed = mods / ".dev-mods"
    want = {Path(j).name: Path(j) for j in jars}
    if placed.is_file():
        for name in placed.read_text(encoding="utf-8").split("\n"):
            if name.strip() and name not in want:
                (mods / name).unlink(missing_ok=True)
    mods.mkdir(parents=True, exist_ok=True)
    for name, jar in want.items():
        if not (mods / name).is_file() or (mods / name).stat().st_size != jar.stat().st_size:
            shutil.copyfile(jar, mods / name)
    if want:
        placed.write_text("\n".join(want), encoding="utf-8")
    else:
        placed.unlink(missing_ok=True)


class Game:
    """The game, started from the launch file Gradle wrote for a target (prepare); its output is copied to a log file
    and watched line by line."""

    def __init__(self, target: str, mode: str, values: dict[str, str | None], log: Path, xvfb: bool = False,
                 jvm_args: tuple[str, ...] = ()):
        launch = json.loads(launch_file(target, mode).read_text(encoding="utf-8"))
        launch["jvmArgs"] = list(jvm_args) + launch["jvmArgs"]
        self.values = {MARKERS[k]: (Path(v).as_posix() if v else None) for k, v in values.items()}
        self.files = log.parent
        classpath = self.files / f"{mode}.classpath.args"
        joined = os.pathsep.join(launch["classpath"]).replace("\\", "\\\\")
        classpath.write_text(f'-cp\n"{joined}"\n', encoding="utf-8")
        cmd = [launch["java"]] + self._fill(launch["jvmArgs"]) + ["@" + str(classpath), launch["mainClass"]] + self._fill(launch["args"])
        if xvfb:
            if not shutil.which("xvfb-run"):
                sys.exit("--xvfb needs xvfb-run (apt install xvfb)")
            cmd = ["xvfb-run", "-a", "-s", "-screen 0 1920x1080x24"] + cmd
        self.lines: list[str] = []
        self.lock = threading.Lock()
        self.log = open(log, "w", encoding="utf-8", errors="replace")
        self.log.write("$ " + " ".join(cmd) + "\n")
        self.log.flush()
        workdir = Path(launch["workingDir"])
        workdir.mkdir(parents=True, exist_ok=True)
        if launch.get("mods") is not None:
            place_mods(workdir, launch["mods"])
        kw = {"creationflags": subprocess.CREATE_NEW_PROCESS_GROUP} if WIN else {"start_new_session": True}
        self.proc = subprocess.Popen(cmd, cwd=workdir, env={**os.environ, **launch.get("environment", {})},
                                     stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                     text=True, encoding="utf-8", errors="replace", **kw)
        self.reader = threading.Thread(target=self._pump, daemon=True)
        self.reader.start()

    def _fill_line(self, text: str) -> str | None:
        """Puts this run's values in place of the markers; None for an argument whose value this run doesn't have."""
        for marker, value in self.values.items():
            if marker in text:
                if value is None:
                    return None
                text = text.replace(marker, value)
        for marker in MARKERS.values():
            if marker in text:
                return None
        return text

    def _fill(self, args: list[str]) -> list[str]:
        out = []
        for arg in args:
            if arg.startswith("@"):
                # an argument file (ModDevGradle writes them; Loom only makes its own when it starts the game itself)
                source = Path(arg[1:].replace("\\\\", "\\"))
                if not source.is_file():
                    continue
                lines = [self._fill_line(line) for line in source.read_text(encoding="utf-8").splitlines()]
                copy = self.files / source.name
                copy.write_text("\n".join(line for line in lines if line is not None) + "\n", encoding="utf-8")
                out.append("@" + str(copy))
            else:
                filled = self._fill_line(arg)
                if filled is not None:
                    out.append(filled)
        return out

    def _pump(self):
        for line in self.proc.stdout:
            with self.lock:
                self.lines.append(line.rstrip("\n"))
            self.log.write(line)
            self.log.flush()

    def wait_for(self, pattern: str, timeout: float, progress: str = "") -> re.Match | None:
        rx = re.compile(pattern)
        seen = 0
        start = last = time.time()
        while time.time() - start < timeout:
            with self.lock:
                new = self.lines[seen:]
                seen = len(self.lines)
            for line in new:
                m = rx.search(line)
                if m:
                    return m
            if self.proc.poll() is not None and seen == len(self.lines):
                self.reader.join(2)
                with self.lock:
                    rest = self.lines[seen:]
                for line in rest:
                    if rx.search(line):
                        return rx.search(line)
                return None
            if progress and time.time() - last > 60:
                last = time.time()
                print(f"  ... {progress} ({int(last - start)} s)", flush=True)
            time.sleep(0.2)
        return None

    def wait_exit(self, timeout: float) -> bool:
        try:
            self.proc.wait(timeout)
            return True
        except subprocess.TimeoutExpired:
            return False

    def kill(self, pid_file: Path | None = None):
        if pid_file and pid_file.is_file():
            kill_pid(pid_file.read_text().strip())
        if self.proc.poll() is None:
            if WIN:
                subprocess.run(["taskkill", "/T", "/F", "/PID", str(self.proc.pid)], capture_output=True)
            else:
                try:
                    os.killpg(self.proc.pid, signal.SIGKILL)
                except OSError:
                    pass
        self.wait_exit(30)

    def close(self):
        self.reader.join(5)
        self.log.close()

    def text(self) -> str:
        with self.lock:
            return "\n".join(self.lines)


def kill_pid(pid: str):
    if not pid.isdigit():
        return
    try:
        if WIN:
            subprocess.run(["taskkill", "/T", "/F", "/PID", pid], capture_output=True)
        else:
            os.kill(int(pid), signal.SIGKILL)
    except OSError:
        pass


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


def merge_properties(path: Path, values: dict[str, str], sep: str):
    """Sets keys in a key=value (server.properties) or key:value (options.txt) file, keeping the rest."""
    lines = path.read_text(encoding="utf-8").splitlines() if path.is_file() else []
    todo = dict(values)
    out = []
    for line in lines:
        key = line.split(sep, 1)[0]
        if key in todo:
            out.append(f"{key}{sep}{todo.pop(key)}")
        else:
            out.append(line)
    out += [f"{k}{sep}{v}" for k, v in todo.items()]
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("\n".join(out) + "\n", encoding="utf-8")


# ---------------------------------------------------------------------------------------------------------------------
# reading the log

MIXIN = re.compile(r"Mixin apply (?:for mod \S+ )?failed|was not applied|InvalidMixinException|InvalidInjectionException|"
                   r"MixinApplyError|MixinTransformerError|Critical injection failure|could not find any targets matching|"
                   r"@Shadow (?:field|method) .* was not located|InvalidAccessorException")
CRASH = re.compile(r"---- Minecraft Crash Report ----|crash report (?:has been )?saved to|Crash report saved to|"
                   r"Exception in thread \"main\"|Encountered an unexpected exception|Failed to start the minecraft server|"
                   r"Mod loading has failed|ModLoadingException|Incompatible mods found")
BUILD = re.compile(r"BUILD FAILED|FAILURE: Build failed|\.java:\d+: error:|Could not resolve all|Could not determine the dependencies")


def problems(text: str, mod_id: str, group: str) -> list[dict]:
    found = []
    mine = re.compile(re.escape(group) + "|" + re.escape(mod_id))
    lines = text.splitlines()
    for i, line in enumerate(lines):
        kind = None
        if BUILD.search(line):
            kind = "build"
        elif MIXIN.search(line):
            kind = "mixin"
        elif CRASH.search(line):
            kind = "crash"
        elif ("ERROR" in line or "Exception" in line) and mine.search(line):
            kind = "mod_error"
        elif line.lstrip().startswith("at ") and mine.search(line) and i > 0:
            kind = "mod_stacktrace"
        if kind:
            found.append({"kind": kind, "line": i + 1, "text": line.strip()[:400]})
    # one entry per distinct text, first 40 kept
    seen, unique = set(), []
    for p in found:
        key = (p["kind"], p["text"])
        if key not in seen:
            seen.add(key)
            unique.append(p)
    return unique[:40]


def logged_checks(steps, text: str) -> list[dict]:
    out = []
    for n, op, arg in steps:
        if op != "logged":
            continue
        name, rx = LOGGED.match(arg).groups()
        hit = re.search(rx, text, re.M)
        out.append({"name": name, "pass": bool(hit), "detail": ("log has: " + hit.group(0)[:200]) if hit else f"no log line matches /{rx}/"})
    return out


# ---------------------------------------------------------------------------------------------------------------------
# modes

RCON_ERRORS = re.compile(r"Unknown or incomplete command|Incorrect argument|Expected |<--\[HERE\]|Test failed|is not loaded|"
                         r"No entity was found|No player was found|Could not |Invalid |Unknown ")


def out_dir(target: str, mode: str, script: Path | None) -> Path:
    d = OUT / f"{target}-{mode}-{script.stem if script else 'default'}{OUT_SUFFIX}"
    if d.exists():
        shutil.rmtree(d, ignore_errors=True)
    (d / "shots").mkdir(parents=True, exist_ok=True)
    return d


def prepare_server_dir(run: Path, port: int, rcon_port: int):
    run.mkdir(parents=True, exist_ok=True)
    (run / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    merge_properties(run / "server.properties", {
        "online-mode": "false", "server-ip": "127.0.0.1", "server-port": str(port),
        "enable-rcon": "true", "rcon.port": str(rcon_port), "rcon.password": "playtest", "broadcast-rcon-to-ops": "false",
        "level-type": "minecraft\\:flat", "generate-structures": "false", "spawn-protection": "0", "difficulty": "peaceful",
        "view-distance": "6", "simulation-distance": "6", "sync-chunk-writes": "false", "pause-when-empty-seconds": "0",
        "white-list": "false", "enforce-whitelist": "false", "motd": "playtest",
    }, "=")


def run_server(target: str, script: Path | None, fresh: bool, boot_timeout: float, keep_open: float = 0) -> dict:
    props = gradle_properties()
    mc = mc_of(target)
    steps = parse_script(script, mc, SERVER_OPS) if script else []
    out = out_dir(target, "server", script)
    run = ROOT / "versions" / target / "run"
    if fresh:
        shutil.rmtree(run / "saves" / WORLD, ignore_errors=True)
    port, rcon_port = free_port(), free_port()
    prepare_server_dir(run, port, rcon_port)
    pid_file = out / "pid"
    if not launch_file(target, "server").is_file():
        return finish(target, "server", script, out, [not_built(target)], [], time.time())
    say(f"[{target}] server: starting")
    t0 = time.time()
    game = Game(target, "server", {"out": None, "script": None, "pidfile": str(pid_file)}, out / "game.log")
    checks: list[dict] = []
    ok_boot = game.wait_for(r"Done \(\d", boot_timeout, "waiting for the server")
    if ok_boot:
        checks.append({"name": "boot", "pass": True, "detail": f"Done after {int(time.time() - t0)} s"})
        rcon = None
        for _ in range(60):
            try:
                rcon = Rcon(rcon_port, "playtest")
                break
            except OSError:
                time.sleep(0.5)
        if rcon is None:
            checks.append({"name": "rcon", "pass": False, "detail": f"cannot connect to RCON on {rcon_port}"})
        else:
            try:
                for n, op, arg in steps:
                    if op == "wait":
                        time.sleep(float(arg))
                    elif op == "log":
                        say(f"[{target}]   {arg}")
                    elif op == "cmd":
                        reply = rcon.command(arg)
                        say(f"[{target}]   /{arg} -> {reply.strip()[:200]}")
                        if RCON_ERRORS.search(reply):
                            checks.append({"name": f"cmd/{n}", "pass": False, "detail": f"/{arg} -> {reply.strip()}"})
                    elif op == "check":
                        name, command = arg.split(None, 1)
                        reply = rcon.command(command).strip()
                        checks.append({"name": name, "pass": bool(reply) and not RCON_ERRORS.search(reply), "detail": f"/{command} -> {reply or '(no output)'}"})
                    elif op == "expect":
                        name, rx, command = EXPECT.match(arg).groups()
                        reply = rcon.command(command).strip()
                        hit = re.search(rx, reply)
                        checks.append({"name": name, "pass": bool(hit), "detail": f"/{command} -> {reply or '(no output)'}" + ("" if hit else f"  (wanted /{rx}/)")})
                if keep_open:
                    time.sleep(keep_open)
                # the server may close the connection before it answers /stop: don't wait for a reply
                rcon._send(2, "stop")
            except (OSError, ConnectionError) as e:
                checks.append({"name": "rcon", "pass": False, "detail": f"RCON failed: {e}"})
                # still stop the server cleanly (a new connection), instead of waiting out the stop timeout
                try:
                    again = Rcon(rcon_port, "playtest")
                    again._send(2, "stop")
                    again.close()
                except OSError:
                    pass
            finally:
                rcon.close()
        if not game.wait_exit(180):
            checks.append({"name": "stop", "pass": False, "detail": "the server did not stop within 180 s after /stop"})
            game.kill(pid_file)
    else:
        exited = game.proc.poll() is not None
        checks.append({"name": "boot", "pass": False,
                       "detail": "the run ended before the server said Done" if exited else f"no Done within {int(boot_timeout)} s"})
        game.kill(pid_file)
    game.close()
    text = game.text()
    if ok_boot:
        name = props.get("mod.name", "")
        loaded = re.search(re.escape(name) + r" loaded on (\w+)", text)
        checks.append({"name": "mod_loaded", "pass": bool(loaded), "detail": loaded.group(0) if loaded else f"no '{name} loaded on' line in the log"})
    checks += logged_checks(steps, text)
    copy_latest_log(run, out)
    return finish(target, "server", script, out, checks, problems(text, props["mod.id"], props["mod.group"]), t0)


def run_client(target: str, script: Path | None, xvfb: bool, timeout: float, boot_timeout: float, fresh: bool) -> dict:
    props = gradle_properties()
    mc = mc_of(target)
    steps = parse_script(script, mc, None) if script else []
    run = ROOT / "versions" / target / "run"
    if fresh or not (run / "saves" / WORLD / "level.dat").is_file():
        say(f"[{target}] client: making the flat test world with the dedicated server first")
        made = run_server(target, None, fresh=True, boot_timeout=boot_timeout)
        if not (run / "saves" / WORLD / "level.dat").is_file():
            return finish(target, "client", script, out_dir(target, "client", script),
                          [{"name": "world", "pass": False, "detail": "the server could not make the test world (see the server run's game.log)"}],
                          made.get("problems", []), time.time())
    out = out_dir(target, "client", script)
    # no pause menu when the window loses focus, no sound, no first-launch screens
    merge_properties(run / "options.txt", {
        "pauseOnLostFocus": "false", "soundCategory_master": "0.0", "onboardAccessibility": "false", "tutorialStep": "none",
        "skipMultiplayerWarning": "true", "joinedFirstServer": "true", "renderDistance": "6", "simulationDistance": "6",
        "fullscreen": "false", "narrator": "0",
    }, ":")
    if not target.endswith("-fabric"):
        # no loader-made early loading window: it opens before the game can be told not to take the focus
        merge_properties(run / "config" / "fml.toml", {"earlyWindowControl": "false"}, " = ")
    pid_file = out / "pid"
    if not launch_file(target, "client").is_file():
        return finish(target, "client", script, out, [not_built(target)], [], time.time())
    values = {"out": str(out), "script": str(script.resolve()) if script else None, "pidfile": str(pid_file)}
    say(f"[{target}] client: starting the game (the director closes it when the script ends)")
    t0 = time.time()
    slot = TILE_SLOTS.get() if TILE_SLOTS is not None else None
    try:
        tile = (f"-Dcomparator.playtest.tile={slot}/{TILE_COUNT}",) if slot is not None else ()
        game = Game(target, "client", values, out / "game.log", xvfb=xvfb, jvm_args=tile)
        checks: list[dict] = []
        if not game.wait_exit(timeout):
            checks.append({"name": "timeout", "pass": False, "detail": f"the game was still running after {int(timeout)} s: stopped it"})
            game.kill(pid_file)
        game.close()
    finally:
        if slot is not None:
            TILE_SLOTS.put(slot)
    text = game.text()
    res_file = out / "results.json"
    shots = []
    if res_file.is_file():
        res = json.loads(res_file.read_text(encoding="utf-8"))
        checks += res.get("results", [])
        shots = [str(out / "shots" / f"{s}.png") for s in res.get("shots", [])]
    else:
        started = "[playtest] world loaded" in text
        checks.append({"name": "results", "pass": False,
                       "detail": "no results.json: " + ("the game stopped during the script" if started else "the game never reached the world (see game.log)")})
    checks += logged_checks(steps, text)
    copy_latest_log(run, out)
    return finish(target, "client", script, out, checks, problems(text, props["mod.id"], props["mod.group"]), t0, shots)


def not_built(target: str) -> dict:
    return {"name": "build", "pass": False, "detail": f"{target} did not build: see {OUT / ('prepare' + OUT_SUFFIX + '.log')}"}


def copy_latest_log(run: Path, out: Path):
    latest = run / "logs" / "latest.log"
    if latest.is_file():
        shutil.copy(latest, out / "latest.log")


def finish(target, mode, script, out: Path, checks, probs, t0, shots=()) -> dict:
    hard = [p for p in probs if p["kind"] in ("build", "mixin", "crash")]
    passed = bool(checks) and all(c["pass"] for c in checks) and not hard
    summary = {"target": target, "mode": mode, "script": str(script) if script else None, "passed": passed,
               "seconds": int(time.time() - t0), "checks": checks, "problems": probs, "shots": list(shots),
               "log": str(out / "game.log"), "out": str(out)}
    (out / "summary.json").write_text(json.dumps(summary, indent=2), encoding="utf-8")
    lines = [f"\n[{target}] {mode} {'PASSED' if passed else 'FAILED'} in {summary['seconds']} s  ({out})"]
    for c in checks:
        lines.append(f"  {'PASS' if c['pass'] else 'FAIL'}  {c['name']}: {c['detail'][:300]}")
    for p in probs[:15]:
        lines.append(f"  {p['kind'].upper():14} game.log:{p['line']}  {p['text'][:240]}")
    for shot in shots:
        lines.append(f"  shot  {shot}")
    say("\n".join(lines))
    return summary


def build(target_list: list[str]) -> int:
    tasks = [f":{t}:build" for t in target_list] if target_list else ["dist"]
    print("$", " ".join(gradle() + tasks), flush=True)
    return subprocess.call(gradle() + tasks + ["--console=plain"], cwd=ROOT)


def matrix(tier: str, xvfb: bool, parallel: int, tile: bool = True, only: list[str] | None = None) -> int:
    cfg = json.loads((HERE / "matrix.json").read_text(encoding="utf-8"))
    jobs = cfg["tiers"].get(tier)
    if jobs is None:
        sys.exit(f"no tier {tier!r} in matrix.json (has {', '.join(cfg['tiers'])})")
    todo = []
    for job in jobs:
        tlist = targets() if job.get("targets") == "all" else job["targets"]
        for t in tlist:
            # --only 26.4.1 / --only 26.4.1-fabric,1.20.1: just the targets whose name starts with one of these
            if only and not any(t.startswith(o) for o in only):
                continue
            check_target(t)
            todo.append((t, job, HERE / job["script"] if job.get("script") else None))
    if not todo:
        sys.exit(f"tier {tier!r} has no job for {', '.join(only or [])}")
    # a client run may have to make the test world with the server first
    prepare([(t, m) for t, job, _ in todo for m in (("server",) if job["mode"] == "server" else ("server", "client"))])

    # one game per target at a time (they share its run folder), `parallel` games in all
    locks = {t: threading.Lock() for t, _, _ in todo}

    def run(item) -> dict:
        t, job, script = item
        with locks[t]:
            try:
                if job["mode"] == "server":
                    return run_server(t, script, job.get("fresh", False), job.get("boot_timeout", 1800))
                return run_client(t, script, xvfb or job.get("xvfb", False), job.get("timeout", 900), job.get("boot_timeout", 1800), job.get("fresh", False))
            except Exception as e:  # one broken job must not take the others down
                return {"target": t, "mode": job["mode"], "script": str(script) if script else None, "passed": False,
                        "seconds": 0, "checks": [{"name": "runner", "pass": False, "detail": repr(e)}]}

    t0 = time.time()
    clients = min(parallel, sum(1 for _, job, _ in todo if job["mode"] != "server"))
    if tile and clients > 1 and "playtest.hide" not in EXTRA_PROPS:
        # each client window gets its own cell of a grid on the screen, smaller than the usual 1280x720 when needed
        global TILE_SLOTS, TILE_COUNT
        import queue
        TILE_COUNT = clients
        TILE_SLOTS = queue.Queue()
        for i in range(clients):
            TILE_SLOTS.put(i)
    if parallel > 1 and len(todo) > 1:
        from concurrent.futures import ThreadPoolExecutor
        say(f"running {len(todo)} job(s), {min(parallel, len(todo))} at a time")
        with ThreadPoolExecutor(max_workers=parallel) as pool:
            results = list(pool.map(run, todo))
    else:
        results = [run(item) for item in todo]
    print(f"\n=== matrix {tier}  ({int(time.time() - t0)} s for the games)")
    for r in results:
        print(f"  {'PASS' if r['passed'] else 'FAIL'}  {r['target']:22} {r['mode']:6} {Path(r['script']).name if r['script'] else '':24} {r['seconds']:4} s")
        for c in r["checks"]:
            if not c["pass"]:
                print(f"        {c['name']}: {c['detail'][:200]}")
    return 0 if all(r["passed"] for r in results) else 1


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    sub = ap.add_subparsers(dest="mode", required=True)
    sub.add_parser("list", help="list the targets")
    b = sub.add_parser("build", help="build targets (all: the root dist task)")
    b.add_argument("--target", action="append", default=[])
    for name in ("server", "client"):
        p = sub.add_parser(name)
        p.add_argument("--target", default=None, help="e.g. 26.4.1-fabric (default: the active Stonecutter target)")
        p.add_argument("--script", type=Path, default=None, help=f"default: dev/playtest/{name}/smoke.txt")
        p.add_argument("--fresh", action="store_true", help="make a new test world")
        p.add_argument("--boot-timeout", type=float, default=1800, help="seconds for the game to start")
        if name == "client":
            p.add_argument("--timeout", type=float, default=2400, help="seconds for the whole client run")
            p.add_argument("--xvfb", action="store_true", help="run under xvfb-run (headless Linux)")
        else:
            p.add_argument("--keep-open", type=float, default=0, help="seconds to keep the server up after the script")
    m = sub.add_parser("matrix")
    m.add_argument("--tier", default="quick")
    m.add_argument("--xvfb", action="store_true")
    m.add_argument("--jobs", type=int, default=8, help="games running at the same time (default 8; 1: one after another)")
    m.add_argument("--only", default=None, help="only these targets of the tier: names or prefixes, comma separated (26.4.1 or 26.4.1-fabric,1.20.1)")
    m.add_argument("--no-tile", action="store_true", help="don't lay the game windows out in a grid (they keep 1280x720 and overlap)")
    for p in (sub.choices["server"], sub.choices["client"], m):
        p.add_argument("--no-dev-mods", action="store_true", help="run without the deps.dev_mods mods (-Pdev.mods=false; out folders get -nodevmods)")
    for p in (sub.choices["client"], m):
        p.add_argument("--hide", action="store_true", help="keep the game window off the screen (it is shown without focus otherwise)")
        p.add_argument("--mouse", action="store_true", help="let the game capture the mouse cursor when its window is clicked")
        p.add_argument("--show", action="store_true", help=argparse.SUPPRESS)  # the old flag: showing is the default now
    a = ap.parse_args()
    if getattr(a, "hide", False):
        EXTRA_PROPS["playtest.hide"] = "1"
    if getattr(a, "mouse", False):
        EXTRA_PROPS["playtest.mouse"] = "1"
    if getattr(a, "no_dev_mods", False):
        global OUT_SUFFIX
        EXTRA_PROPS["dev.mods"] = "false"
        OUT_SUFFIX = "-nodevmods"

    if a.mode == "list":
        act = active_target()
        for t in targets():
            print(t + ("   (active)" if t == act else ""))
        return 0
    if a.mode == "build":
        return build([check_target(t) for t in a.target])
    if a.mode == "matrix":
        try:
            return matrix(a.tier, a.xvfb, max(1, a.jobs), not a.no_tile,
                          [o.strip() for o in a.only.split(",") if o.strip()] if a.only else None)
        except ScriptError as e:
            sys.exit(str(e))
    target = check_target(a.target or active_target() or targets()[0])
    script = a.script or HERE / a.mode / "smoke.txt"
    script = script if script.is_absolute() else (Path.cwd() / script).resolve()
    if not script.is_file():
        sys.exit(f"no script {script}")
    try:
        prepare([(target, "server")] + ([(target, "client")] if a.mode == "client" else []))
        if a.mode == "server":
            r = run_server(target, script, a.fresh, a.boot_timeout, a.keep_open)
        else:
            r = run_client(target, script, a.xvfb, a.timeout, a.boot_timeout, a.fresh)
    except ScriptError as e:
        sys.exit(str(e))
    return 0 if r["passed"] else 1


if __name__ == "__main__":
    sys.exit(main())
