#!/usr/bin/env python3
"""Playtest runner: builds a target, starts the real game through Gradle, drives it, and reports.

  python dev/playtest/playtest.py list
  python dev/playtest/playtest.py build  [--target 26.4.1-fabric ...]
  python dev/playtest/playtest.py server --target 26.4.1-fabric [--script dev/playtest/server/smoke.txt]
  python dev/playtest/playtest.py client --target 26.4.1-fabric [--script dev/playtest/client/smoke.txt] [--xvfb]
  python dev/playtest/playtest.py matrix [--tier quick]
  python dev/playtest/playtest.py live start|run|reload|status|stop [--target 26.4.1-fabric]   (a game that stays open)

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

live    Starts the client once and keeps it open: `live run --script x.txt` or `live run -e "look 0 0; shot a"` runs a script
        in it, `live reload` compiles and swaps the changed classes and resources into it, or says that a restart is
        needed. It closes itself after --idle seconds without a request.

A script with performance windows (`perf start` / `perf stop`) runs alone: it waits for other games on this computer to
close first, and says so when one was started meanwhile. Its numbers are in perf/report.txt.

One Gradle call builds everything first and writes each target's launch command
(versions/<target>/build/playtest/<mode>.launch.json, out/prepare.log); the games are then started from those files,
without Gradle, so a matrix does not pay Gradle's start-up for every game and the games can run side by side.

Each run writes dev/playtest/out/<target>-<mode>-<script>/: summary.json (what passed and failed), game.log (the full
Gradle and game output), results.json and shots/*.png (client). Exit code 0 only when everything passed.
Python 3.9+, standard library only. Set PLAYTEST_GRADLE to use another Gradle command than ./gradlew.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import platform
import re
import shutil
import signal
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
import zipfile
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
            # Java reads \\uXXXX in a properties file as that letter
            props[k.strip()] = re.sub(r"\\u([0-9a-fA-F]{4})", lambda m: chr(int(m[1], 16)), v.strip())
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
# one script for every version: the same rewriting as OldCommands.java in Comparator (client scripts are done there)

NUMBER = re.compile(r"-?\d+(\.\d+)?$")
COORDINATE = re.compile(r"(-?\d+(\.\d+)?|[~^](-?\d*(\.\d+)?))$")


def old_command(command: str, mc: str) -> str:
    """Below 1.18 a flat world has its grass at y 3, not -61: every position moves up by 64. Below 1.17 `item replace`
    is `replaceitem`."""
    if compare(mc, "1.17") < 0:
        command = re.sub(r"\bitem replace (entity \S+ \S+|block \S+ \S+ \S+ \S+) with ", r"replaceitem \1 ", command)
    if compare(mc, "1.18") >= 0:
        return command

    def up(y: str) -> str:
        return str(float(y) + 64) if "." in y else str(int(y) + 64)

    w = re.sub(r"([\[,]y=)(-?\d+(?:\.\d+)?)", lambda m: m[1] + up(m[2]), command).split(" ")
    i, boxes = 0, False
    while i < len(w):
        boxes = boxes or w[i] in ("fill", "clone")
        end = i
        while end < len(w) and COORDINATE.match(w[end]):
            end += 1
        for at in range(i, end - 2, 3):
            if NUMBER.match(w[at + 1]):
                w[at + 1] = up(w[at + 1])
            if not boxes:
                break
        i = max(end, i + 1)
    return " ".join(w)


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
        if op in ("cmd", "check", "expect"):
            arg = old_command(arg, mc)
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
                 jvm_args: tuple[str, ...] = (), stay: bool = False):
        """stay: the game outlives this process (live mode), so it writes the log file itself."""
        launch = json.loads(launch_file(target, mode).read_text(encoding="utf-8"))
        launch["jvmArgs"] = list(jvm_args) + launch["jvmArgs"]
        self.values = {MARKERS[k]: (Path(v).as_posix() if v else None) for k, v in values.items()}
        self.files = log.parent
        if launch.get("javaVersion", 17) < 9:
            # Java 8 (1.16.5) reads no argument files: the class path goes in the environment, which holds 32000 characters
            launch["environment"] = {**launch.get("environment", {}), "CLASSPATH": os.pathsep.join(launch["classpath"])}
            cmd = [launch["java"]] + self._fill(launch["jvmArgs"]) + [launch["mainClass"]] + self._fill(launch["args"])
        else:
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
        if stay:
            kw.update(cwd=workdir, env={**os.environ, **launch.get("environment", {})}, stdin=subprocess.DEVNULL,
                      stdout=self.log, stderr=subprocess.STDOUT)
            if WIN:
                # no console, and out of the job of whoever runs this script, which would end the game with it
                kw["creationflags"] |= subprocess.CREATE_NO_WINDOW
                try:
                    self.proc = subprocess.Popen(cmd, **{**kw, "creationflags": kw["creationflags"] | subprocess.CREATE_BREAKAWAY_FROM_JOB})
                except OSError:
                    self.proc = subprocess.Popen(cmd, **kw)
            else:
                self.proc = subprocess.Popen(cmd, **kw)
            self.log.close()
            return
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


def prepare_server_dir(run: Path, port: int, rcon_port: int, mc: str):
    run.mkdir(parents=True, exist_ok=True)
    (run / "eula.txt").write_text("eula=true\n", encoding="utf-8")
    merge_properties(run / "server.properties", {
        "online-mode": "false", "server-ip": "127.0.0.1", "server-port": str(port),
        "enable-rcon": "true", "rcon.port": str(rcon_port), "rcon.password": "playtest", "broadcast-rcon-to-ops": "false",
        "level-type": "minecraft\\:flat" if compare(mc, "1.19") >= 0 else "flat", "generate-structures": "false", "spawn-protection": "0", "difficulty": "peaceful",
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
    prepare_server_dir(run, port, rcon_port, mc)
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


CRASH_GRACE = 20  # seconds a game that reported a crash or a failed start gets to close by itself


def wait_client(game: "Game", timeout: float, boot_timeout: float) -> dict | None:
    """Waits until the client has closed itself (the director closes it when the script ends). A game that will never
    get there is not waited for: one that reported a crash or a failed start and stayed open (a loader that refuses
    the mods shows an error window and keeps running) is given CRASH_GRACE seconds, one that has not reached the test
    world gets boot_timeout, and the whole run gets timeout. Returns the failed check when the game has to be stopped."""
    start = time.time()
    seen = 0
    loaded = False
    failure = None
    failed_at = 0.0
    while game.proc.poll() is None:
        with game.lock:
            new = game.lines[seen:]
            seen = len(game.lines)
        for line in new:
            if "[playtest] world loaded" in line:
                loaded = True
            if failure is None and CRASH.search(line):
                failure, failed_at = line.strip(), time.time()
        now = time.time()
        if failure is not None and now - failed_at > CRASH_GRACE:
            return {"name": "start" if not loaded else "crash", "pass": False,
                    "detail": f"the game reported a failure and stayed open, stopped it after {CRASH_GRACE} s: {failure[:300]}"}
        if not loaded and now - start > boot_timeout:
            return {"name": "boot", "pass": False, "detail": f"the game had not reached the test world after {int(boot_timeout)} s: stopped it"}
        if now - start > timeout:
            return {"name": "timeout", "pass": False, "detail": f"the game was still running after {int(timeout)} s: stopped it"}
        time.sleep(0.25)
    return None


def client_world(target: str, fresh: bool, boot_timeout: float, world: Path | None) -> list[dict] | None:
    """The test world and the game's settings, before a client starts. None, or the problems when there is no world."""
    run = ROOT / "versions" / target / "run"
    if world:
        # the same world every time: a copy of this folder, so what a run leaves behind never reaches the next one
        shutil.rmtree(run / "saves" / WORLD, ignore_errors=True)
        shutil.copytree(world, run / "saves" / WORLD, ignore=shutil.ignore_patterns("session.lock"))
    if fresh or not (run / "saves" / WORLD / "level.dat").is_file():
        say(f"[{target}] client: making the flat test world with the dedicated server first")
        made = run_server(target, None, fresh=True, boot_timeout=boot_timeout)
        if not (run / "saves" / WORLD / "level.dat").is_file():
            return made.get("problems", [])
    # no pause menu when the window loses focus, no sound, no first-launch screens
    merge_properties(run / "options.txt", {
        "pauseOnLostFocus": "false", "soundCategory_master": "0.0", "onboardAccessibility": "false", "tutorialStep": "none",
        "skipMultiplayerWarning": "true", "joinedFirstServer": "true", "renderDistance": "6", "simulationDistance": "6",
        "fullscreen": "false", "narrator": "0",
    }, ":")
    if not target.endswith("-fabric"):
        # no loader-made early loading window: it opens before the game can be told not to take the focus
        merge_properties(run / "config" / "fml.toml", {"earlyWindowControl": "false", "splashscreen": "false"}, " = ")
    if SHADERS is not None:
        # Iris and Oculus: the pack, or shaders off
        if SHADERS:
            (run / "shaderpacks").mkdir(parents=True, exist_ok=True)
            shutil.copy(SHADERS, run / "shaderpacks")
        for loader in ("iris", "oculus"):
            merge_properties(run / "config" / f"{loader}.properties", {
                "enableShaders": "true" if SHADERS else "false", "shaderPack": Path(SHADERS).name if SHADERS else "", "disableUpdateMessage": "true"}, "=")
    return None


NO_WORLD = {"name": "world", "pass": False, "detail": "the server could not make the test world (see the server run's game.log)"}
# None: Iris is not in the run (--sodium / --shader-pack); "": it is, with shaders off; else the shader pack's file
SHADERS: str | None = None


def run_client(target: str, script: Path | None, xvfb: bool, timeout: float, boot_timeout: float, fresh: bool,
               world: Path | None = None, baseline: bool = True) -> dict:
    mc = mc_of(target)
    steps = parse_script(script, mc, None) if script else []
    if live_game(target):
        return finish(target, "client", script, out_dir(target, "client", script),
                      [{"name": "live", "pass": False, "detail": f"a live game of {target} is open and has the world: playtest.py live stop --target {target}"}], [], time.time())
    bad = client_world(target, fresh, boot_timeout, world)
    if bad is not None:
        return finish(target, "client", script, out_dir(target, "client", script), [NO_WORLD], bad, time.time())
    out = out_dir(target, "client", script)
    run = ROOT / "versions" / target / "run"
    pid_file = out / "pid"
    if not launch_file(target, "client").is_file():
        return finish(target, "client", script, out, [not_built(target)], [], time.time())
    perf = has_perf(steps)
    if not perf:
        wait_for_perf_run()
        return client_game(target, script, steps, xvfb, timeout, boot_timeout, out, run, pid_file, baseline)
    with PerfRun() as alone:
        if alone.refused:
            return finish(target, "client", script, out, [{"name": "perf", "pass": False, "detail": alone.refused}], [], time.time())
        return client_game(target, script, steps, xvfb, timeout, boot_timeout, out, run, pid_file, baseline, alone)


def client_game(target, script, steps, xvfb, timeout, boot_timeout, out: Path, run: Path, pid_file: Path, baseline: bool,
                alone: "PerfRun | None" = None) -> dict:
    props = gradle_properties()
    values = {"out": str(out), "script": str(script.resolve()) if script else None, "pidfile": str(pid_file)}
    say(f"[{target}] client: starting the game (the director closes it when the script ends)")
    t0 = time.time()
    slot = TILE_SLOTS.get() if TILE_SLOTS is not None else None
    try:
        jvm = [f"-Dcomparator.playtest.tile={slot}/{TILE_COUNT}"] if slot is not None and not alone else []
        if alone:
            jvm.append(JFR_STACKS)
        game = Game(target, "client", values, out / "game.log", xvfb=xvfb, jvm_args=tuple(jvm))
        if alone:
            alone.watch(game)
        checks: list[dict] = []
        stopped = wait_client(game, timeout, boot_timeout)
        if stopped:
            checks.append(stopped)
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
        shots += after_game(target, script, steps, res, out, checks, alone.disturbed if alone else [], baseline)
    else:
        started = "[playtest] world loaded" in text
        checks.append({"name": "results", "pass": False,
                       "detail": "no results.json: " + ("the game stopped during the script" if started else "the game never reached the world (see game.log)")})
    checks += logged_checks(steps, text)
    copy_latest_log(run, out)
    return finish(target, "client", script, out, checks, problems(text, props["mod.id"], props["mod.group"]), t0, shots)


# ---------------------------------------------------------------------------------------------------------------------
# performance windows

# the numbers of a window: unit, whether less is better, and what a run may be worse than the baseline before it counts
# as a regression: a share of the baseline, and at least this much. None: shown, never compared by itself (one hiccup
# of the computer decides it). Set from the spread of repeated runs of the same build (dev/playtest/README.md).
METRICS = {
    "fps": ("fps", False, None),
    "frame_avg": ("ms", True, (0.25, 0.15)), "frame_p50": ("ms", True, None), "frame_p95": ("ms", True, None),
    "frame_p99": ("ms", True, (0.60, 1.0)), "frame_max": ("ms", True, None),
    "tick_avg": ("ms", True, (0.40, 1.0)), "tick_p95": ("ms", True, None), "tick_max": ("ms", True, None),
    "alloc_frame": ("KB", True, (0.20, 20.0)), "alloc_tick": ("KB", True, None),
    "gc_count": ("", True, None), "gc_ms": ("ms", True, None),
    "mod_frame": ("ms", True, (0.35, 0.15)), "mod_share": ("%", True, None),
}
JFR_STACKS = "-XX:FlightRecorderOptions=stackdepth=192"  # the default 64 cuts the mod's frames off deep stacks
BUSY = 30  # percent of the processor used by other programs from which a window counts as disturbed


def has_perf(steps) -> bool:
    return any(op == "perf" for _, op, _ in steps)


def java_processes() -> dict[int, str]:
    """Every Java process with its command line."""
    if WIN:
        script = "Get-CimInstance Win32_Process -Filter \"name='java.exe' or name='javaw.exe'\" | ForEach-Object { \"$($_.ProcessId) $($_.CommandLine)\" }"
        cmd = ["powershell", "-NoProfile", "-NonInteractive", "-Command", script]
    else:
        cmd = ["ps", "-eo", "pid,args"]
    try:
        text = subprocess.run(cmd, capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60, stdin=subprocess.DEVNULL).stdout
    except (OSError, subprocess.TimeoutExpired):
        return {}
    found = {}
    for line in text.splitlines():
        pid, _, args = line.strip().partition(" ")
        if pid.isdigit() and "java" in args.lower():
            found[int(pid)] = args
    return found


def is_game(args: str) -> bool:
    low = args.lower()
    # Gradle's own processes have the project's path in them, which may well say minecraft
    if "org.gradle" in low or "gradle-worker" in low or "comparator.tool" in low or "gradle-wrapper" in low:
        return False
    return any(k in low for k in ("net.minecraft", "devlaunchinjector", "knotclient", "knotserver", "bootstraplauncher", "modlauncher",
                                  "neoforged", "minecraftforge", "classpath.args", "--gamedir", "theseus"))


def java_pids() -> set[int]:
    """The process ids of the Java programs, cheap enough to ask every few seconds during a measurement."""
    if not WIN:
        return set(java_processes())
    import ctypes
    from ctypes import wintypes

    class Entry(ctypes.Structure):
        _fields_ = [("dwSize", wintypes.DWORD), ("cntUsage", wintypes.DWORD), ("th32ProcessID", wintypes.DWORD),
                    ("th32DefaultHeapID", ctypes.c_size_t), ("th32ModuleID", wintypes.DWORD), ("cntThreads", wintypes.DWORD),
                    ("th32ParentProcessID", wintypes.DWORD), ("pcPriClassBase", ctypes.c_long), ("dwFlags", wintypes.DWORD),
                    ("szExeFile", ctypes.c_wchar * 260)]

    k = ctypes.WinDLL("kernel32", use_last_error=True)
    k.CreateToolhelp32Snapshot.restype = wintypes.HANDLE
    k.Process32FirstW.argtypes = k.Process32NextW.argtypes = [wintypes.HANDLE, ctypes.POINTER(Entry)]
    k.CloseHandle.argtypes = [wintypes.HANDLE]
    snap = k.CreateToolhelp32Snapshot(2, 0)
    entry = Entry()
    entry.dwSize = ctypes.sizeof(Entry)
    found = set()
    more = k.Process32FirstW(snap, ctypes.byref(entry))
    while more:
        if entry.szExeFile.lower() in ("java.exe", "javaw.exe"):
            found.add(entry.th32ProcessID)
        more = k.Process32NextW(snap, ctypes.byref(entry))
    k.CloseHandle(snap)
    return found


def alive(pid: int) -> bool:
    if WIN:
        return pid in java_pids() or bool(re.search(rf"\b{pid}\b", subprocess.run(["tasklist", "/FI", f"PID eq {pid}", "/NH"], capture_output=True, text=True).stdout))
    try:
        os.kill(pid, 0)
        return True
    except ProcessLookupError:
        return False
    except OSError:
        return True


PERF_LOCK = Path(tempfile.gettempdir()) / "comparator-perf-run.lock"  # who is measuring on this computer
PERF_WAIT = 600  # seconds a measurement waits for other games to close, and other runs for a measurement


def perf_owner() -> int | None:
    try:
        pid = int(PERF_LOCK.read_text())
    except (OSError, ValueError):
        return None
    if pid == os.getpid() or alive(pid):
        return pid
    PERF_LOCK.unlink(missing_ok=True)
    return None


def wait_for_perf_run():
    """A game started next to a measurement would spoil it: every other run waits for its end."""
    start = time.time()
    while (owner := perf_owner()) and owner != os.getpid() and time.time() - start < PERF_WAIT:
        if time.time() - start < 1:
            say("waiting for a performance run on this computer to end")
        time.sleep(1)


class PerfRun:
    """The time in which this computer measures: no other game may run. Waits for the others to close (PERF_WAIT) and
    then refuses, and notes the games that were started during the measurement."""

    def __init__(self, own: set[int] = frozenset()):
        self.own = set(own)
        self.refused = None
        self.disturbed: list[str] = []
        self.over = threading.Event()

    def __enter__(self):
        start = time.time()
        told = False
        while True:
            owner = perf_owner()
            others = {p: c for p, c in java_processes().items() if p not in self.own and is_game(c)}
            if not others and owner is None:
                try:
                    with open(PERF_LOCK, "x") as f:
                        f.write(str(os.getpid()))
                    break
                except FileExistsError:
                    continue
            if not told:
                told = True
                say(f"performance windows: waiting up to {PERF_WAIT} s for " + (f"the performance run of process {owner}" if owner else f"{len(others)} other game(s) to close (process {', '.join(map(str, others))})"))
            if time.time() - start > PERF_WAIT:
                self.refused = "not measured: " + (f"process {owner} is measuring" if owner else f"other games are running (process {', '.join(map(str, others))})") + ", and timings next to them mean nothing"
                break
            time.sleep(5)
        self.known = java_pids()
        return self

    def watch(self, game: "Game | None"):
        def look():
            while not self.over.wait(3):
                new = java_pids() - self.known - self.own
                if game:
                    new.discard(game.proc.pid)
                if new:
                    self.known |= new
                    commands = java_processes()
                    self.disturbed += [f"another game was started during the measurement (process {p})" for p in new if is_game(commands.get(p, ""))]
        threading.Thread(target=look, daemon=True).start()

    def __exit__(self, *_):
        self.over.set()
        if perf_owner() == os.getpid():
            PERF_LOCK.unlink(missing_ok=True)


def comparator_file(target: str, inside: str, into: Path) -> Path | None:
    """A file of the Comparator this target runs with: taken out of its jar, or from its build in Comparator's own project."""
    launch = json.loads(launch_file(target, "client").read_text(encoding="utf-8"))
    for entry in (launch.get("mods") or []) + launch["classpath"]:
        path = Path(entry)
        if path.is_dir() and (path / inside).is_file():
            return path / inside
        if path.suffix == ".jar" and "comparator" in path.name:
            with zipfile.ZipFile(path) as jar:
                if inside in jar.namelist():
                    return Path(jar.extract(inside, into))
    return None


def report_tool(target: str, out: Path, *args: str) -> str | None:
    """Runs ol1v3.comparator.tool.Report with the game's Java. None, or what went wrong."""
    launch = json.loads(launch_file(target, "client").read_text(encoding="utf-8"))
    tool = "ol1v3/comparator/tool/Report.class"
    where = None
    for entry in (launch.get("mods") or []) + launch["classpath"]:
        path = Path(entry)
        if (path / tool).is_file():
            where = path
        elif path.suffix == ".jar" and "comparator" in path.name and tool in zipfile.ZipFile(path).namelist():
            where = path
    if where is None:
        return "this Comparator has no report tool (it needs 0.2.0 or newer)"
    try:
        done = subprocess.run([launch["java"], "-Xmx2G", "-cp", str(where), "ol1v3.comparator.tool.Report", *args], capture_output=True, text=True,
                              encoding="utf-8", errors="replace", timeout=300, stdin=subprocess.DEVNULL)
    except subprocess.TimeoutExpired:
        return "the report tool took longer than 300 s"
    return None if done.returncode == 0 else (done.stderr or done.stdout).strip()[-600:]


def after_game(target: str, script: Path | None, steps, res: dict, out: Path, checks: list[dict], disturbed: list[str], baseline: bool) -> list[str]:
    """Everything worked out from a run's files once the game has written them: performance windows and clips. Adds the
    checks and returns the pictures."""
    pictures = []
    if res.get("windows"):
        perf_checks(target, script, steps, res["windows"], out, checks, disturbed, baseline)
    if res.get("clips"):
        wrong = report_tool(target, out, "clips", str(out), *res["clips"])
        for name in res["clips"]:
            sheet, gif = out / "clips" / f"{name}.png", out / "clips" / f"{name}.gif"
            ok = sheet.is_file() and gif.is_file()
            checks.append({"name": f"clip/{name}", "pass": ok, "detail": f"{len(list((out / 'clips' / name).glob('*.png')))} frames, {sheet.name} and {gif.name}" if ok else f"no pictures: {wrong}"})
            pictures += [str(p) for p in (sheet, gif) if p.is_file()]
            if ok:
                mp4(out / "clips" / name, out / "clips" / f"{name}.mp4", pictures)
    return pictures


def mp4(frames: Path, to: Path, pictures: list[str]):
    """A video next to the GIF, when ffmpeg is installed. Nothing is downloaded for it."""
    ffmpeg = os.environ.get("PLAYTEST_FFMPEG") or shutil.which("ffmpeg")
    if not ffmpeg:
        return
    at = [float(x) for x in (frames / "times.txt").read_text().split()]
    lines = []
    for i, t in enumerate(at):
        lines += [f"file '{i + 1:04d}.png'", f"duration {((at[i + 1] if i + 1 < len(at) else 2 * t - at[i - 1]) - t) / 1000:.4f}"]
    (frames / "frames.txt").write_text("\n".join(lines) + "\n")
    subprocess.run([ffmpeg, "-y", "-f", "concat", "-i", str(frames / "frames.txt"), "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2", "-pix_fmt", "yuv420p", str(to)],
                   capture_output=True, stdin=subprocess.DEVNULL, timeout=120)
    if to.is_file():
        pictures.append(str(to))


def value(windows: dict, window: str, metric: str) -> float | None:
    return windows.get(window, {}).get(metric)


def shown(metric: str, v: float) -> str:
    unit = METRICS[metric][0]
    return (f"{v:.0f}" if abs(v) >= 100 or metric in ("fps", "gc_count") else f"{v:.2f}") + (f" {unit}" if unit and unit != "%" else unit)


def perf_checks(target, script, steps, names: list[str], out: Path, checks: list[dict], disturbed: list[str], baseline: bool):
    props = gradle_properties()
    folder = out / "perf"
    wrong = report_tool(target, out, "perf", str(out), props["mod.id"], props["mod.group"], *names)
    if wrong:
        checks.append({"name": "perf/report", "pass": False, "detail": wrong})
    names = [n for n in names if n != "warmup"]  # it only makes Java compile what the others measure
    windows, costs = {}, {}
    for name in names:
        windows[name] = json.loads((folder / f"{name}.json").read_text(encoding="utf-8"))
        file = folder / f"{name}.costs.json"
        costs[name] = json.loads(file.read_text(encoding="utf-8")) if file.is_file() else {}
        if "mod_share" in costs[name]:
            windows[name]["mod_share"] = costs[name]["mod_share"]
            windows[name]["mod_frame"] = costs[name]["mod_share"] / 100 * windows[name]["frame_avg"]
        if windows[name].get("other_cpu", 0) > BUSY:
            disturbed = disturbed + [f"{name}: other programs used {windows[name]['other_cpu']:.0f}% of the processor"]

    def judge(check: str, ok: bool, text: str):
        # another window's bad luck says nothing about this one
        why = [d for d in disturbed if d.split(":")[0] not in windows or d.split(":")[0] in check.split("/")]
        checks.append({"name": check, "pass": ok, "detail": text + ("" if ok or not why else "  (disturbed, measure again: " + "; ".join(why) + ")")})

    for _, op, arg in steps:
        w = arg.split()
        if op == "budget":
            have, limit = value(windows, w[0], w[1]), float(w[3])
            ok = have is not None and (have <= limit if w[2] == "<=" else have >= limit)
            judge(f"budget/{w[0]}/{w[1]}", ok, f"{shown(w[1], have)}, wanted {w[2]} {shown(w[1], limit)}" if have is not None else "no such number was measured")
        elif op == "compare":
            on, off, limit = value(windows, w[0], w[2]), value(windows, w[1], w[2]), float(w[4][:-1])
            if on is None or not off:
                judge(f"compare/{w[0]}/{w[1]}/{w[2]}", False, "no such number was measured")
                continue
            change = 100 * (on - off) / off
            judge(f"compare/{w[0]}/{w[1]}/{w[2]}", change <= limit if w[3] == "<=" else change >= limit,
                  f"{shown(w[2], on)} with it, {shown(w[2], off)} without: {change:+.0f}%, wanted {w[3]} {limit:+.0f}%")
    stored = load_baseline(target, script)
    against = None
    if stored and baseline:
        against = compare_baseline(stored, windows, judge)
    (folder / "windows.json").write_text(json.dumps({"windows": windows, "disturbed": disturbed}, indent=2), encoding="utf-8")
    text = perf_report(target, script, props, windows, costs, disturbed, stored if against is None else None, against, checks)
    (folder / "report.txt").write_text(text, encoding="utf-8")
    say(text)


def baseline_file(target: str, script: Path | None) -> Path:
    return HERE / "baseline" / f"{target}-{script.stem if script else 'default'}{OUT_SUFFIX}.json"


def machine() -> str:
    return f"{platform.processor() or platform.machine()}, {os.cpu_count()} threads"


def load_baseline(target: str, script: Path | None) -> dict | None:
    file = baseline_file(target, script)
    return json.loads(file.read_text(encoding="utf-8")) if file.is_file() else None


def allowed(metric: str, base: dict) -> float | None:
    """How much worse than the baseline's middle a number may be: the metric's own margin, or twice what the baseline's
    runs spread, whichever is more."""
    rule = METRICS[metric][2]
    if rule is None:
        return None
    return max(rule[0] * base["middle"], rule[1], 2 * (base["high"] - base["low"]))


def compare_baseline(stored: dict, windows: dict, judge) -> str:
    if stored["machine"] != machine():
        return f"baseline from another computer ({stored['machine']}): not compared"
    worse = 0
    for name, metrics in stored["windows"].items():
        if name not in windows:
            continue
        if stored.get("size", {}).get(name) != windows[name].get("size"):
            return "baseline from another window size: not compared"
        for metric, base in metrics.items():
            margin, have = allowed(metric, base), value(windows, name, metric)
            if margin is None or have is None:
                continue
            if have > base["middle"] + margin:
                worse += 1
                judge(f"baseline/{name}/{metric}", False, f"{shown(metric, have)}, was {shown(metric, base['middle'])} in {stored['version']} (at most {shown(metric, base['middle'] + margin)} counts as the same)")
    if not worse:
        judge("baseline", True, f"no window is clearly slower than in {stored['version']} ({stored['runs']} run(s))")
    return f"baseline: {stored['version']}, {stored['runs']} run(s)"


def save_baseline(target: str, script: Path, runs: list[dict]) -> bool:
    measured = [r["perf"] for r in runs if r.get("perf")]
    if not measured:
        say("no baseline saved: no performance windows were measured")
        return False
    good = [p for p in measured if not p["disturbed"]]
    if len(good) < len(measured):
        say(f"{len(measured) - len(good)} disturbed run(s) left out of the baseline: " + "; ".join(t for p in measured for t in p["disturbed"]))
    if len(good) < min(3, len(measured)):
        say("no baseline saved: too few undisturbed runs")
        return False
    windows = {}
    for name in good[0]["windows"]:
        windows[name] = {}
        for metric in METRICS:
            have = sorted(p["windows"][name][metric] for p in good if metric in p["windows"].get(name, {}))
            if have:
                windows[name][metric] = {"middle": round(have[len(have) // 2], 4), "low": round(have[0], 4), "high": round(have[-1], 4)}
    file = baseline_file(target, script)
    file.parent.mkdir(parents=True, exist_ok=True)
    file.write_text(json.dumps({"version": gradle_properties()["mod.version"], "machine": machine(), "runs": len(good),
                                "size": {n: w.get("size") for n, w in good[0]["windows"].items()}, "windows": windows}, indent=1) + "\n", encoding="utf-8")
    say(f"baseline of {len(good)} run(s) saved: {file}")
    return True


def spread_table(runs: list[dict]) -> str:
    good = [r["perf"]["windows"] for r in runs if r.get("perf")]
    if len(good) < 2:
        return "fewer than two runs with performance windows: no spread to show"
    lines = [f"\nspread over {len(good)} runs of the same build (lowest .. highest, as a share of the middle)"]
    for name in good[0]:
        lines.append(f"  {name}")
        for metric in METRICS:
            have = sorted(w[name][metric] for w in good if metric in w.get(name, {}))
            if len(have) == len(good) and have[len(have) // 2]:
                lines.append(f"    {metric:12} {shown(metric, have[0]):>12} .. {shown(metric, have[-1]):>12}   {100 * (have[-1] - have[0]) / have[len(have) // 2]:5.0f}%")
    return "\n".join(lines)


def perf_report(target, script, props, windows, costs, disturbed, stored, against, checks) -> str:
    mod = props["mod.name"].encode("latin-1", "replace").decode("unicode_escape", "replace")
    lines = [f"\nPerformance: {mod} {props['mod.version']} on {target}, {script.name if script else 'default script'}"]
    lines += [f"  DISTURBED: {d}" for d in disturbed]
    if against or stored:
        lines.append("  " + (against or "baseline not compared (asked not to)"))
    head = f"  {'window':18}{'fps':>7}{'frame avg':>11}{'99%':>9}{'worst':>9}{'tick avg':>10}{'per frame':>11}{'GC':>14}{'the mod':>18}"
    lines += ["", head]
    for name, w in windows.items():
        own = f"{w['mod_frame']:.2f} ms ({w['mod_share']:.0f}%)" if "mod_frame" in w else "?"
        lines.append(f"  {name:18}{w['fps']:7.0f}{w['frame_avg']:8.2f} ms{w['frame_p99']:6.2f} ms{w['frame_max']:6.1f} ms{w.get('tick_avg', 0):7.2f} ms"
                     f"{w['alloc_frame']:8.0f} KB{w['gc_count']:5.0f}x {w['gc_ms']:4.0f} ms{own:>18}")
    for name, c in costs.items():
        lines += ["", f"  {name}: where the mod's time on the render thread goes (share of the thread, from {c.get('source', 'nothing')})"]
        if not c.get("mod_methods"):
            lines.append("    nothing of the mod was seen")
        for method, share in c.get("mod_methods", [])[:6]:
            lines.append(f"    {share:5.1f}%  {method}")
        if c.get("mod_running"):
            lines.append("   the code running underneath: " + ", ".join(f"{m.rsplit('.', 2)[-2]}.{m.rsplit('.', 1)[-1]} {s:.1f}%" for m, s in c["mod_running"][:4]))
        if c.get("alloc_mod_share", 0) >= 1:
            lines.append(f"   the mod makes {c['alloc_mod_share']:.0f}% of the garbage: " + ", ".join(f"{m.rsplit('.', 2)[-2]}.{m.rsplit('.', 1)[-1]} {s:.0f}%" for m, s in c["alloc_sites"][:3]))
        server = c.get("threads", {}).get("Server thread")
        if server and server[1] / max(1, server[0]) >= 0.01:
            lines.append(f"   server thread: {100 * server[1] / server[0]:.0f}% of its busy time is the mod, most in " + ", ".join(m for m, _ in c["server_methods"][:2]))
    verdicts = [c for c in checks if c["name"].split("/")[0] in ("budget", "compare", "baseline")]
    if verdicts:
        lines += [""] + [f"  {'PASS' if c['pass'] else 'FAIL'}  {c['name']}: {c['detail']}" for c in verdicts]
    return "\n".join(lines) + "\n"


# ---------------------------------------------------------------------------------------------------------------------
# a game that stays open


def live_dir(target: str) -> Path:
    return OUT / f"live-{target}"


def live_game(target: str) -> dict | None:
    """The open game of a target: its process, port and token. None when there is none (a file left behind is removed)."""
    file = live_dir(target) / "port"
    try:
        port, token, pid = file.read_text(encoding="utf-8").split()
    except (OSError, ValueError):
        return None
    if int(pid) not in java_processes():
        file.unlink(missing_ok=True)
        return None
    return {"port": int(port), "token": token, "pid": int(pid)}


def ask(game: dict, kind: str, text: str = "", timeout: float = 900, progress: bool = False) -> dict:
    """One request to the open game. It sends a sign of life every second, so silence means it died: no long wait."""
    start = last = time.time()
    said = ""
    try:
        with socket.create_connection(("127.0.0.1", game["port"]), timeout=5) as s:
            s.sendall(f"{game['token']}\n{kind}\n{text}".encode("utf-8"))
            s.shutdown(socket.SHUT_WR)
            s.settimeout(10)
            with s.makefile("r", encoding="utf-8") as answer:
                for line in answer:
                    if not line.startswith("#"):
                        return json.loads(line)
                    if progress and line[2:].strip() != said and time.time() - last > 5:
                        last, said = time.time(), line[2:].strip()
                        say(f"  ... {said}")
                    if time.time() - start > timeout:
                        return {"error": f"not done after {int(timeout)} s (it was at: {line[2:].strip()})", "timeout": True}
    except (OSError, ValueError) as e:
        gone = game["pid"] not in java_pids()
        return {"error": "the game has ended" if gone else f"the game does not answer ({e})", "gone": True}
    return {"error": "the game ended while it worked on this", "gone": True}


def hashes(target: str) -> dict[str, str]:
    """Every file this mod compiles to, with its content's hash: what a running game was started with or told of."""
    found = {}
    for folder in map(Path, json.loads(launch_file(target, "client").read_text(encoding="utf-8")).get("outputs", [])):
        for f in sorted(folder.rglob("*")) if folder.is_dir() else ():
            if f.is_file() and not f.name.endswith(".fletching-table.properties"):  # only the build reads those
                found[f"{folder.as_posix()}|{f.relative_to(folder).as_posix()}"] = hashlib.sha256(f.read_bytes()).hexdigest()
    return found


def remember(target: str, files: dict[str, str]):
    """Keeps the hashes, and a copy of the classes to compare the next ones with."""
    d = live_dir(target)
    (d / "running.json").write_text(json.dumps(files), encoding="utf-8")
    copy = d / "classes"
    shutil.rmtree(copy, ignore_errors=True)
    for key in files:
        folder, rel = key.split("|", 1)
        if rel.endswith(".class"):
            (copy / rel).parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(Path(folder) / rel, copy / rel)


def static_start(target: str, file: Path) -> str:
    """What a class's static initializer does (javap, without the constant pool's numbers)."""
    javap = Path(json.loads(launch_file(target, "client").read_text(encoding="utf-8"))["java"]).with_name("javap.exe" if WIN else "javap")
    if not javap.is_file() or not file.is_file():
        return ""
    text = subprocess.run([str(javap), "-c", "-p", "-constants", str(file)], capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60).stdout
    m = re.search(r"static \{\};\n(.*?)(?:\n\n|\n\})", text, re.S)
    return re.sub(r"#\d+(, *\d+)?", "#", m.group(1)) if m else ""


def live_start(target: str, fresh: bool, world: Path | None, idle: int, perf: bool, boot_timeout: float) -> int:
    old = live_game(target)
    if old:
        say(f"[{target}] a live game is already open (process {old['pid']})")
        return 1
    if perf:
        EXTRA_PROPS["playtest.spark"] = "1"
    prepare([(target, "server"), (target, "client")])
    if not launch_file(target, "client").is_file():
        say(not_built(target)["detail"])
        return 1
    wait_for_perf_run()
    if client_world(target, fresh, boot_timeout, world) is not None:
        say(NO_WORLD["detail"])
        return 1
    d = live_dir(target)
    shutil.rmtree(d, ignore_errors=True)
    d.mkdir(parents=True, exist_ok=True)
    jvm = [f"-Dcomparator.playtest.live={(d / 'port').as_posix()}", f"-Dcomparator.playtest.live.idle={idle}", JFR_STACKS]
    agent = comparator_file(target, "comparator-agent.jar", d)
    if agent:
        jvm += [f"-javaagent:{agent}", "-XX:+AllowRedefinitionToAddDeleteMethods"]
    else:
        say("this Comparator has no agent (it needs 0.2.0 or newer): live reload can't swap classes")
    remember(target, hashes(target))
    # what `live reload --restart` starts it with again
    (d / "start.json").write_text(json.dumps({"props": EXTRA_PROPS, "shaders": SHADERS, "suffix": OUT_SUFFIX, "idle": idle, "perf": perf}), encoding="utf-8")
    t0 = time.time()
    say(f"[{target}] live: starting the game")
    game = Game(target, "client", {"out": str(d), "script": None, "pidfile": str(d / "pid")}, d / "game.log", jvm_args=tuple(jvm), stay=True)
    failed_at = None
    why = None
    while not (d / "port").is_file():
        time.sleep(0.25)
        text = (d / "game.log").read_text(encoding="utf-8", errors="replace")
        if game.proc.poll() is not None:
            why = "the game ended before it was ready"
        elif time.time() - t0 > boot_timeout:
            why = f"the game was not ready after {int(boot_timeout)} s"
        elif CRASH.search(text):
            failed_at = failed_at or time.time()
            if time.time() - failed_at > CRASH_GRACE:
                why = "the game reported a failure and stayed open: " + CRASH.search(text).group(0)
        if why:
            game.kill(d / "pid")
            say(f"[{target}] live: {why} (see {d / 'game.log'})")
            return 1
    failures = [l for l in (d / "game.log").read_text(encoding="utf-8", errors="replace").splitlines() if "[playtest] FAIL" in l]
    say(f"[{target}] live: ready after {time.time() - t0:.0f} s (process {live_game(target)['pid']}), closes itself after {idle} s without a request" + "".join("\n  " + f for f in failures))
    return 1 if failures else 0


def live_run(target: str, script: Path | None, text: str | None, timeout: float) -> int:
    game = live_game(target)
    if not game:
        say(f"no live game of {target} is open (playtest.py live start --target {target})")
        return 1
    d = live_dir(target)
    if text is not None:
        script = d / "steps.txt"
        script.write_text("\n".join(p.strip() for p in re.split(r";|\n", text)) + "\n", encoding="utf-8")
    steps = parse_script(script, mc_of(target), None)
    number = 1 + max((int(p.name.split("-")[0]) for p in (d / "runs").glob("*-*")), default=0)
    out = d / "runs" / f"{number:03d}-{script.stem}"
    out.mkdir(parents=True)
    log = d / "game.log"
    offset = log.stat().st_size
    t0 = time.time()

    def go(alone: PerfRun | None) -> int:
        checks: list[dict] = []
        shots: list[str] = []
        if alone:
            alone.watch(None)
        res = ask(game, f"run {out.as_posix()}", script.read_text(encoding="utf-8"), timeout, progress=True)
        if "error" in res:
            if res.get("timeout"):
                kill_pid(str(game["pid"]))  # its state is anyone's guess now
                res["error"] += ": closed the game"
            checks.append({"name": "live", "pass": False, "detail": f"{res['error']} (see {log})"})
        else:
            checks += res["results"]
            shots = [str(out / "shots" / f"{s}.png") for s in res.get("shots", [])]
            shots += after_game(target, script, steps, res, out, checks, alone.disturbed if alone else [], False)
        with open(log, "rb") as f:
            f.seek(offset)
            said = f.read().decode("utf-8", "replace")
        (out / "game.log").write_text(said, encoding="utf-8")
        checks += logged_checks(steps, said)
        if not checks:
            checks.append({"name": "steps", "pass": True, "detail": f"{len(steps)} steps run"})
        props = gradle_properties()
        return 0 if finish(target, "live", script, out, checks, problems(said, props["mod.id"], props["mod.group"]), t0, shots)["passed"] else 1

    if not has_perf(steps):
        return go(None)
    with PerfRun({game["pid"]}) as alone:
        if alone.refused:
            say(alone.refused)
            return 1
        return go(alone)


# files a running game has read for good
STARTUP_FILES = re.compile(r"(^|/)(fabric\.mod\.json|[^/]*\.mixins\.json|[^/]*refmap\.json|[^/]*\.accesswidener|mods\.toml|neoforge\.mods\.toml|accesstransformer\.cfg|MANIFEST\.MF)$|^META-INF/services/")


def live_reload(target: str) -> int:
    """0: the game runs the new code. 1: it could not be done. 3: a restart is needed (nothing was swapped)."""
    game = live_game(target)
    if not game:
        say(f"no live game of {target} is open (playtest.py live start --target {target})")
        return 1
    d = live_dir(target)
    outputs = json.loads(launch_file(target, "client").read_text(encoding="utf-8")).get("outputs", [])
    tasks = [f":{target}:classes"] + ([f":{target}:playtestClasses"] if any("playtest" in Path(o).name for o in outputs) else [])
    t0 = time.time()
    with open(d / "reload.log", "w", encoding="utf-8", errors="replace") as f:
        code = subprocess.call(gradle() + tasks + ["--console=plain"], cwd=ROOT, stdin=subprocess.DEVNULL, stdout=f, stderr=subprocess.STDOUT)
    if code:
        errors = list(dict.fromkeys(l.strip() for l in (d / "reload.log").read_text(encoding="utf-8", errors="replace").splitlines() if ": error:" in l))
        say(f"[{target}] does not compile, the game still runs the old code (see {d / 'reload.log'})" + "".join("\n  " + e for e in errors[:10]))
        return 1
    built = time.time() - t0
    before, now = json.loads((d / "running.json").read_text(encoding="utf-8")), hashes(target)
    changed = [k for k in now if before.get(k) != now[k]]
    gone = [k.split("|", 1)[1] for k in before if k not in now]
    if not changed and not gone:
        say(f"[{target}] nothing changed ({built:.0f} s to compile)")
        return 0
    names = [k.split("|", 1)[1] for k in changed]
    restart = [f"{n}: read when the game starts" for n in names + gone if STARTUP_FILES.search(n)]
    classes = [k for k in changed if k.endswith(".class")]
    notes, swapped = [], []
    if classes:
        listing = d / "swap.txt"
        listing.write_text("".join(f"{k.split('|', 1)[1][:-6].replace('/', '.')}\t{k.replace('|', '/')}\n" for k in classes), encoding="utf-8")
        if restart:
            pass  # a mixin config or the like changed: don't swap half of it
        else:
            res = ask(game, f"swap {listing.as_posix()}", "checks" if any("/playtest/" in k.split("|", 1)[1] for k in classes) else "", 120)
            if "error" in res:
                say(f"[{target}] {res['error']}")
                return 1
            for line in res["swap"].splitlines():
                kind, _, rest = line.partition(" ")
                if kind == "restart":
                    restart.append(rest)
                elif kind == "swapped":
                    swapped.append(rest)
                else:
                    notes.append(f"{rest}: not in use yet, the game reads the new one when it needs it")
    if restart:
        say(f"[{target}] RESTART NEEDED, nothing was swapped and the game still runs the old code:" + "".join("\n  " + x for x in restart)
            + f"\n  playtest.py live reload --restart --target {target}")
        return 3
    for name in swapped:
        rel = name.replace(".", "/") + ".class"
        new = next(k.replace("|", "/") for k in classes if k.endswith("|" + rel))
        if static_start(target, d / "classes" / rel) != static_start(target, Path(new)):
            notes.append(f"{name}: what it sets up when it is first used changed, and that has already run: restart to see that part")
    notes += [f"{g}: deleted, the game may still use the old one" for g in gone if g.endswith(".class")]
    resources = [n for n in names + gone if not n.endswith(".class")]
    if any(n.startswith(("assets/", "pack.mcmeta")) for n in resources):
        res = ask(game, "resources", timeout=120)
        if "error" in res:
            say(f"[{target}] {res['error']}")
            return 1
    if any(n.startswith("data/") for n in resources):
        (d / "data").mkdir(exist_ok=True)
        res = ask(game, f"run {(d / 'data').as_posix()}", "cmd reload\nwait 20\n", 120)
        if "error" in res or not res.get("passed"):
            say(f"[{target}] /reload failed: {res.get('error') or res['results']}")
            return 1
    remember(target, now)
    say(f"[{target}] reloaded in {time.time() - t0:.0f} s ({built:.0f} s of it compiling): {len(swapped)} class(es) swapped, {len(resources)} resource file(s)"
        + "".join("\n  swapped " + n for n in swapped) + "".join("\n  resource " + n for n in resources[:20]) + "".join("\n  note: " + n for n in notes))
    return 0


def live_stop(target: str) -> int:
    game = live_game(target)
    if not game:
        say(f"no live game of {target} is open")
        return 0
    res = ask(game, "stop", timeout=30)
    end = time.time() + 45
    while game["pid"] in java_pids():
        if time.time() > end or "error" in res:
            say(f"[{target}] it did not close by itself ({res.get('error', 'still open after 45 s')}): ended process {game['pid']}")
            kill_pid(str(game["pid"]))
            break
        time.sleep(0.25)
    (live_dir(target) / "port").unlink(missing_ok=True)
    say(f"[{target}] live game closed")
    return 0


def live_command(a, target: str) -> int:
    if a.action == "start":
        return live_start(target, a.fresh, a.world, a.idle, a.perf, a.boot_timeout)
    if a.action == "run":
        if (a.script is None) == (a.steps is None):
            sys.exit("live run needs --script <file> or -e \"<steps>\"")
        script = a.script and (a.script if a.script.is_absolute() else (Path.cwd() / a.script).resolve())
        if script and not script.is_file():
            sys.exit(f"no script {script}")
        return live_run(target, script, a.steps, a.timeout)
    if a.action == "reload":
        code = live_reload(target)
        if code != 3 or not a.restart:
            return code
        args = json.loads((live_dir(target) / "start.json").read_text(encoding="utf-8"))
        live_stop(target)
        EXTRA_PROPS.update(args["props"])
        global SHADERS, OUT_SUFFIX
        SHADERS, OUT_SUFFIX = args["shaders"], args["suffix"]
        return live_start(target, False, None, args["idle"], args["perf"], a.boot_timeout)
    if a.action == "stop":
        return live_stop(target)
    game = live_game(target)
    if not game:
        say(f"no live game of {target} is open")
        return 1
    res = ask(game, "status", timeout=10)
    say(f"[{target}] process {game['pid']}: " + (res.get("error") or ("working on a script" if res["busy"] else f"waiting for {res['idle_s']} s, closes itself at {res['idle_limit_s']}")
                                                    + f", last tick {res['last_tick_ms']} ms ago"))
    return 1 if "error" in res else 0


def not_built(target: str) -> dict:
    return {"name": "build", "pass": False, "detail": f"{target} did not build: see {OUT / ('prepare' + OUT_SUFFIX + '.log')}"}


def copy_latest_log(run: Path, out: Path):
    latest = run / "logs" / "latest.log"
    if latest.is_file():
        shutil.copy(latest, out / "latest.log")


def finish(target, mode, script, out: Path, checks, probs, t0, shots=()) -> dict:
    hard = [p for p in probs if p["kind"] in ("build", "mixin", "crash")]
    passed = bool(checks) and all(c["pass"] for c in checks) and not hard
    perf = json.loads((out / "perf" / "windows.json").read_text(encoding="utf-8")) if (out / "perf" / "windows.json").is_file() else None
    summary = {"target": target, "mode": mode, "script": str(script) if script else None, "passed": passed,
               "seconds": int(time.time() - t0), "checks": checks, "problems": probs, "shots": list(shots),
               "log": str(out / "game.log"), "out": str(out), **({"perf": perf} if perf else {})}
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
    alone = [i for i in todo if i[1]["mode"] != "server" and i[2] and has_perf(parse_script(i[2], mc_of(i[0]), None))]
    if alone:
        EXTRA_PROPS["playtest.spark"] = "1"
    prepare([(t, m) for t, job, _ in todo for m in (("server",) if job["mode"] == "server" else ("server", "client"))])

    # one game per target at a time (they share its run folder), `parallel` games in all
    locks = {t: threading.Lock() for t, _, _ in todo}

    def run(item) -> dict:
        t, job, script = item
        with locks[t]:
            try:
                if job["mode"] == "server":
                    return run_server(t, script, job.get("fresh", False), job.get("boot_timeout", 300))
                return run_client(t, script, xvfb or job.get("xvfb", False), job.get("timeout", 900), job.get("boot_timeout", 300), job.get("fresh", False))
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
        together = [i for i in todo if i not in alone]
        say(f"running {len(together)} job(s), {min(parallel, max(1, len(together)))} at a time"
            + (f", then {len(alone)} with performance windows one after another" if alone else ""))
        with ThreadPoolExecutor(max_workers=parallel) as pool:
            results = list(pool.map(run, together))
        results += [run(item) for item in alone]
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
        p.add_argument("--boot-timeout", type=float, default=300, help="seconds for the server to say Done, or the client to reach the test world")
        if name == "client":
            p.add_argument("--timeout", type=float, default=900, help="seconds for the whole client run")
            p.add_argument("--xvfb", action="store_true", help="run under xvfb-run (headless Linux)")
            p.add_argument("--world", type=Path, default=None, help="a world folder copied over the test world before every run, for the same start each time")
            p.add_argument("--repeat", type=int, default=1, help="run it this often and show how far the performance numbers spread")
            p.add_argument("--save-baseline", action="store_true", help="keep this run's performance numbers (with --repeat: the middle and the spread) in dev/playtest/baseline; later runs fail when they are clearly worse")
            p.add_argument("--no-baseline", action="store_true", help="don't compare with the stored baseline")
        else:
            p.add_argument("--keep-open", type=float, default=0, help="seconds to keep the server up after the script")
    m = sub.add_parser("matrix")
    m.add_argument("--tier", default="quick")
    m.add_argument("--xvfb", action="store_true")
    m.add_argument("--jobs", type=int, default=8, help="games running at the same time (default 8; 1: one after another)")
    m.add_argument("--only", default=None, help="only these targets of the tier: names or prefixes, comma separated (26.4.1 or 26.4.1-fabric,1.20.1)")
    m.add_argument("--no-tile", action="store_true", help="don't lay the game windows out in a grid (they keep 1280x720 and overlap)")
    live = sub.add_parser("live", help="a game that stays open")
    ls = live.add_subparsers(dest="action", required=True)
    for name, text in (("start", "start the game and return when it is ready"), ("run", "run a script or some steps in it"),
                       ("reload", "compile, and swap the changed classes and resources into it"), ("status", "is it there, and what is it doing"),
                       ("stop", "close it")):
        p = ls.add_parser(name, help=text)
        p.add_argument("--target", default=None, help="e.g. 26.4.1-fabric (default: the active Stonecutter target)")
        if name in ("start", "reload"):
            p.add_argument("--boot-timeout", type=float, default=300, help="seconds the game gets to be ready")
        if name == "start":
            p.add_argument("--fresh", action="store_true", help="make a new test world")
            p.add_argument("--world", type=Path, default=None, help="a world folder to copy over the test world first")
            p.add_argument("--idle", type=int, default=900, help="seconds without a request after which the game closes itself")
            p.add_argument("--perf", action="store_true", help="with the Spark profiler, for performance windows")
        if name == "run":
            p.add_argument("--script", type=Path, default=None)
            p.add_argument("-e", "--steps", default=None, help="steps, separated by ; or new lines")
            p.add_argument("--timeout", type=float, default=900, help="seconds for the script")
        if name == "reload":
            p.add_argument("--restart", action="store_true", help="when something can't be swapped, start the game again by itself")
    for p in (sub.choices["server"], sub.choices["client"], m, ls.choices["start"]):
        p.add_argument("--no-dev-mods", action="store_true", help="run without the deps.dev_mods mods (-Pdev.mods=false; out folders get -nodevmods)")
    for p in (sub.choices["client"], m, ls.choices["start"]):
        p.add_argument("--sodium", action="store_true", help="with Sodium and Iris (Embeddium and Oculus on Forge), shaders off; out folders get -sodium")
        p.add_argument("--shader-pack", type=Path, default=None, help="with Sodium, Iris and this shader pack (zip); out folders get -shaders")
        p.add_argument("--hide", action="store_true", help="keep the game window off the screen (it is shown without focus otherwise)")
        p.add_argument("--mouse", action="store_true", help="let the game capture the mouse cursor when its window is clicked")
        p.add_argument("--show", action="store_true", help=argparse.SUPPRESS)  # the old flag: showing is the default now
    a = ap.parse_args()
    for stream in (sys.stdout, sys.stderr):
        stream.reconfigure(encoding="utf-8", errors="replace")  # mod names have letters the Windows code page lacks
    if getattr(a, "hide", False):
        EXTRA_PROPS["playtest.hide"] = "1"
    if getattr(a, "mouse", False):
        EXTRA_PROPS["playtest.mouse"] = "1"
    global OUT_SUFFIX
    if getattr(a, "no_dev_mods", False):
        EXTRA_PROPS["dev.mods"] = "false"
        OUT_SUFFIX = "-nodevmods"

    global SHADERS
    if getattr(a, "sodium", False) or getattr(a, "shader_pack", None):
        if a.shader_pack and not a.shader_pack.is_file():
            sys.exit(f"no shader pack {a.shader_pack}")
        EXTRA_PROPS["playtest.sodium"] = "1"
        SHADERS = str(a.shader_pack.resolve()) if a.shader_pack else ""
        OUT_SUFFIX += "-shaders" if a.shader_pack else "-sodium"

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
    if a.mode == "live":
        try:
            return live_command(a, target)
        except ScriptError as e:
            sys.exit(str(e))
    script = a.script or HERE / a.mode / "smoke.txt"
    script = script if script.is_absolute() else (Path.cwd() / script).resolve()
    if not script.is_file():
        sys.exit(f"no script {script}")
    try:
        if a.mode == "client" and has_perf(parse_script(script, mc_of(target), None)):
            EXTRA_PROPS["playtest.spark"] = "1"
        prepare([(target, "server")] + ([(target, "client")] if a.mode == "client" else []))
        if a.mode == "server":
            wait_for_perf_run()
            r = run_server(target, script, a.fresh, a.boot_timeout, a.keep_open)
        else:
            runs = []
            i, wanted = -1, max(1, a.repeat)
            # for a baseline a disturbed run is made again, twice as many runs at most
            while len([x for x in runs if not (a.save_baseline and (x.get("perf") or {}).get("disturbed"))]) < wanted and i + 1 < 2 * wanted:
                i += 1
                if a.repeat > 1:
                    say(f"run {i + 1} of {a.repeat}" if i < a.repeat else f"run {i + 1}, in place of a disturbed one")
                r = run_client(target, script, a.xvfb, a.timeout, a.boot_timeout, a.fresh and i == 0, a.world, not (a.no_baseline or a.save_baseline))
                runs.append(r)
                if a.repeat > 1 and r.get("perf"):
                    # the next run empties the folder
                    keep = Path(r["out"]).with_name(Path(r["out"]).name + f"-run{i + 1}")
                    shutil.rmtree(keep, ignore_errors=True)
                    shutil.copytree(r["out"], keep)
            r = {"passed": all(x["passed"] for x in runs)}
            if a.repeat > 1:
                say(spread_table(runs))
            if a.save_baseline:
                r["passed"] &= save_baseline(target, script, runs)
    except ScriptError as e:
        sys.exit(str(e))
    return 0 if r["passed"] else 1


if __name__ == "__main__":
    sys.exit(main())
