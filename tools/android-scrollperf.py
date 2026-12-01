#!/usr/bin/env python3
"""Measures the Android app's scrolling frame times on a connected emulator or phone.

Usage (from the repository root, with the test server around it):

  tools/testserver.sh -- /usr/bin/python3 -I tools/android-scrollperf.py [options]

It needs TOGETHERTUNES_TEST_BASE_URL and TOGETHERTUNES_TEST_MANIFEST (set by tools/testserver.sh) and one
device in `adb devices` (ANDROID_SERIAL picks one of several). It:

  1. makes long lists on the server as fixture user A (alice): a playlist "Long Playlist" with --entries
     entries (the fixture's audio and video items, again and again) and --rooms public rooms;
  2. installs the app (--apk, else the build type's APK under androidApp/build), clears its data, starts it,
     adds the server (through `adb reverse`) and signs in with a code, approved as alice;
  3. for each list (the library's All My Songs (the fixture's few songs fit on a phone's screen, so it
     doesn't scroll and renders no frames), the long playlist, the Rooms list and, while playing, the queue)
     resets `dumpsys gfxinfo`, flings it down and up --flings times and reads the frame statistics;
  4. starts the long playlist playing (Add All: In Order, alone) and measures the same lists again.

The numbers go to stdout and, with --out, to a JSON file. The app is left installed and signed in.

Options:
  --build-type debug|profile   which build to install (default profile)
  --apk FILE                   install this APK instead
  --no-install                 use the app as installed (still clears its data and signs in)
  --entries N                  the long playlist's length (default 300)
  --rooms N                    make public rooms until the room list has N (default 40)
  --flings N                   flings down, then up, per list (default 8)
  --only idle|playing          measure only without or only with something playing
  --compile profile|none       after installing, compile the app with its baseline profile (profileinstaller,
                               then speed-profile) or drop all ahead-of-time code (verify only), to measure
                               with and without the profile (default: leave it as the install left it)
  --lists-only                 only make the long lists on the server (step 1), then stop
  --out FILE                   also write the results as JSON
  --shots DIR                  a screenshot of each list before it is measured
"""

import argparse
import json
import os
import re
import subprocess
import sys
import time
import urllib.error
import urllib.parse
import urllib.request
import xml.etree.ElementTree as ET

APP_ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
PACKAGE = "io.siggi.togethertunes"
LONG_PLAYLIST = "Long Playlist"


def log(msg):
    print("scrollperf: " + msg, file=sys.stderr, flush=True)


def die(msg):
    log(msg)
    sys.exit(1)


# ---- The server ---------------------------------------------------------------------------------

class Server:
    def __init__(self, base, manifest):
        self.base = base.rstrip("/")
        self.manifest = manifest
        self.token = None

    def call(self, method, path, body=None, headers=None):
        data = None if body is None else json.dumps(body).encode()
        req = urllib.request.Request(self.base + path, data=data, method=method)
        if body is not None:
            req.add_header("Content-Type", "application/json")
        if self.token:
            req.add_header("Authorization", "Bearer " + self.token)
        for k, v in (headers or {}).items():
            req.add_header(k, v)
        try:
            with urllib.request.urlopen(req, timeout=30) as r:
                text = r.read().decode()
                return r.status, (json.loads(text) if text else None), r.headers
        except urllib.error.HTTPError as e:
            text = e.read().decode()
            try:
                return e.code, json.loads(text), e.headers
            except ValueError:
                return e.code, text, e.headers

    def sign_in(self):
        user = self.manifest["users"]["A"]
        status, body, _ = self.call("POST", "/api/auth/token", {"username": user["username"], "password": user["password"]})
        if status not in (200, 201):
            die("token for alice: HTTP %s %s" % (status, body))
        self.token = body["token"]

    def origin(self):
        u = urllib.parse.urlparse(self.base)
        return "%s://%s" % (u.scheme, u.netloc)

    def approve(self, user_code):
        """The /link page's Allow, by a cookie session of alice."""
        user = self.manifest["users"]["A"]
        token, self.token = self.token, None
        try:
            status, body, headers = self.call("POST", "/api/auth/login", {"username": user["username"], "password": user["password"]},
                                              {"Origin": self.origin()})
            if status != 200:
                die("cookie login: HTTP %s %s" % (status, body))
            cookie = [c.split(";")[0] for c in headers.get_all("Set-Cookie") or [] if c.startswith("sid=")]
            status, body, _ = self.call("POST", "/api/oauth/device/approve", {"user_code": user_code, "decision": "allow"},
                                        {"Origin": self.origin(), "Cookie": cookie[0]})
            if status != 200:
                die("approve: HTTP %s %s" % (status, body))
        finally:
            self.token = token

    def make_lists(self, entries, rooms):
        status, body, _ = self.call("GET", "/api/playlists")
        playlists = body.get("items", []) if isinstance(body, dict) else []
        if not any(p.get("name") == LONG_PLAYLIST for p in playlists):
            status, pl, _ = self.call("POST", "/api/playlists", {"name": LONG_PLAYLIST})
            if status not in (200, 201):
                die("create playlist: HTTP %s %s" % (status, pl))
            pl = pl.get("playlist", pl)
            ids = [it["id"] for it in self.manifest["items"].values() if it.get("mediaType") in ("audio", "music_video")]
            for i in range(entries):
                status, body, _ = self.call("POST", "/api/playlists/%s/entries" % pl["id"], {"itemId": ids[i % len(ids)]})
                if status not in (200, 201):
                    die("add entry: HTTP %s %s" % (status, body))
            log("made %s with %d entries" % (LONG_PLAYLIST, entries))
        status, body, _ = self.call("GET", "/api/rooms")
        have = len(body.get("rooms", body.get("items", []))) if isinstance(body, dict) else 0
        for i in range(max(0, rooms - have)):
            status, body, _ = self.call("POST", "/api/rooms", {"name": "Scroll Room %02d" % (i + 1), "visibility": "public"})
            if status not in (200, 201) and not (status == 409):
                die("create room: HTTP %s %s" % (status, body))
        log("made %d public rooms" % rooms)


# ---- The device ---------------------------------------------------------------------------------

def adb(*args, check=True, capture=True):
    r = subprocess.run(["adb"] + list(args), capture_output=capture, text=True)
    if check and r.returncode != 0:
        die("adb %s failed: %s" % (" ".join(args), (r.stderr or "").strip()))
    return r.stdout if capture else ""


class Screen:
    """The app's UI through `uiautomator dump` (Compose test tags are resource ids in this app)."""

    def __init__(self):
        size = re.search(r"(\d+)x(\d+)", adb("shell", "wm", "size").splitlines()[-1])
        self.width, self.height = int(size.group(1)), int(size.group(2))

    def nodes(self):
        for _ in range(5):
            out = adb("exec-out", "uiautomator", "dump", "/dev/tty", check=False)
            start = out.find("<?xml")
            end = out.rfind("</hierarchy>")
            if start >= 0 and end > start:
                nodes = list(ET.fromstring(out[start:end + len("</hierarchy>")]).iter("node"))
                # A just-booted emulator's "System UI isn't responding": Wait.
                wait = [n for n in nodes if n.get("resource-id") == "android:id/aerr_wait"]
                if wait:
                    x, y = self.center(wait[0])
                    adb("shell", "input", "tap", str(x), str(y))
                    time.sleep(1)
                    continue
                return nodes
            time.sleep(0.5)
        die("uiautomator dump failed")

    @staticmethod
    def center(node):
        x1, y1, x2, y2 = map(int, re.findall(r"\d+", node.get("bounds")))
        return (x1 + x2) // 2, (y1 + y2) // 2

    def find(self, tag=None, text=None, timeout=20.0):
        deadline = time.time() + timeout
        while True:
            for n in self.nodes():
                if tag is not None and n.get("resource-id") == tag:
                    return n
                if text is not None and (n.get("text") == text or n.get("content-desc") == text):
                    return n
            if time.time() > deadline:
                return None
            time.sleep(0.5)

    def need(self, tag=None, text=None, timeout=20.0):
        n = self.find(tag, text, timeout)
        if n is None:
            die("not on screen: %s" % (tag or text))
        return n

    def tap(self, tag=None, text=None, timeout=20.0):
        x, y = self.center(self.need(tag, text, timeout))
        adb("shell", "input", "tap", str(x), str(y))
        time.sleep(0.8)

    def fling(self, down):
        x = self.width // 2
        top, bottom = int(self.height * 0.35), int(self.height * 0.75)
        a, b = (bottom, top) if down else (top, bottom)
        adb("shell", "input", "swipe", str(x), str(a), str(x), str(b), "80")


def gfx_reset():
    adb("shell", "dumpsys", "gfxinfo", PACKAGE, "reset")


def gfx_read():
    out = adb("shell", "dumpsys", "gfxinfo", PACKAGE)
    # The app's own numbers come first; stop at the per-window sections.
    def num(pattern, cast=float):
        m = re.search(pattern, out)
        return cast(m.group(1)) if m else None
    return {
        "frames": num(r"Total frames rendered: (\d+)", int),
        "janky": num(r"Janky frames: (\d+)", int),
        "jankyPercent": num(r"Janky frames: \d+ \(([\d.]+)%\)"),
        "p50": num(r"50th percentile: (\d+)ms", int),
        "p90": num(r"90th percentile: (\d+)ms", int),
        "p95": num(r"95th percentile: (\d+)ms", int),
        "p99": num(r"99th percentile: (\d+)ms", int),
        "slowUiThread": num(r"Number Slow UI thread: (\d+)", int),
        "slowDraw": num(r"Number Slow issue draw commands: (\d+)", int),
        "gpuP50": num(r"50th gpu percentile: (\d+)ms", int),
        "gpuP90": num(r"90th gpu percentile: (\d+)ms", int),
    }


SHOTS = None


def measure(screen, flings, name):
    time.sleep(1.5)
    if SHOTS:
        with open(os.path.join(SHOTS, name + ".png"), "wb") as f:
            f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)
    gfx_reset()
    frames = {}
    for down in (True, False):
        for _ in range(flings):
            screen.fling(down)
            time.sleep(0.9)
            frames.update(framestats())
    time.sleep(1.0)
    frames.update(framestats())
    result = gfx_read()
    result.update(frame_work(frames.values()))
    return result


def framestats():
    """The last frames' timings (`gfxinfo framestats` keeps about 120), by their intended vsync."""
    out = adb("shell", "dumpsys", "gfxinfo", PACKAGE, "framestats")
    frames = {}
    header = None
    for line in out.splitlines():
        line = line.strip().rstrip(",")
        if line.startswith("Flags,"):
            header = line.split(",")
            continue
        if header is None or not line or not line[0].isdigit():
            if line.startswith("---PROFILEDATA---") and header is not None and frames:
                header = None
            continue
        cols = line.split(",")
        if len(cols) < len(header):
            continue
        f = dict(zip(header, (int(c) for c in cols)))
        if f["Flags"] != 0:
            continue  # the first frame of a window, or one the render thread skipped
        frames[f["IntendedVsync"]] = f
    return frames


def percentile(values, p):
    if not values:
        return None
    v = sorted(values)
    return round(v[min(len(v) - 1, int(len(v) * p / 100))], 2)


def frame_work(frames):
    """The work per frame in ms: on the UI thread (input, animation, measure, layout, record; HandleInputStart
    to SyncQueued) and until the render thread handed the frame to the GPU (to SwapBuffers). The display's
    refresh doesn't cap these, so they compare builds better than the frame times on a 60 Hz emulator."""
    frames = list(frames)
    ui = [(f["SyncQueued"] - f["HandleInputStart"]) / 1e6 for f in frames]
    cpu = [(f["SwapBuffers"] - f["HandleInputStart"]) / 1e6 for f in frames]
    out = {"framestats": len(frames)}
    for name, values in (("ui", ui), ("cpu", cpu)):
        for p in (50, 90, 99):
            out["%sP%d" % (name, p)] = percentile(values, p)
    return out


# ---- The app ------------------------------------------------------------------------------------

def compile_app(mode):
    """With the baseline profile (as a store install would: profileinstaller writes it, then the app is
    compiled speed-profile) or without any ahead-of-time code."""
    if mode == "profile":
        adb("shell", "am", "start", "-W", "-n", PACKAGE + "/.android.MainActivity")
        time.sleep(2)
        out = adb("shell", "am", "broadcast", "-a", "androidx.profileinstaller.action.INSTALL_PROFILE",
                  "-n", PACKAGE + "/androidx.profileinstaller.ProfileInstallReceiver")
        log("profileinstaller: " + out.strip().splitlines()[-1])
        adb("shell", "am", "force-stop", PACKAGE)
        log(adb("shell", "cmd", "package", "compile", "-f", "-m", "speed-profile", PACKAGE).strip())
    else:
        log(adb("shell", "cmd", "package", "compile", "-f", "-m", "verify", PACKAGE).strip())


def apk_for(build_type):
    d = os.path.join(APP_ROOT, "androidApp", "build", "outputs", "apk", build_type)
    if os.path.isdir(d):
        for f in sorted(os.listdir(d)):
            if f.endswith(".apk"):
                return os.path.join(d, f)
    die("no %s APK under %s: run ./gradlew :androidApp:assemble%s first" % (build_type, d, build_type.capitalize()))


def sign_in(screen, server, device_base):
    adb("shell", "pm", "clear", PACKAGE)
    adb("shell", "am", "start", "-W", "-n", PACKAGE + "/.android.MainActivity")
    screen.tap(tag="debug.address", timeout=30)
    adb("shell", "input", "text", device_base.replace(":", "\\:"))
    adb("shell", "input", "keyevent", "KEYCODE_ESCAPE")
    time.sleep(0.5)
    screen.tap(tag="debug.add")
    screen.tap(tag="signIn.secondary", timeout=30)
    code = screen.need(tag="deviceLogin.userCode", timeout=30)
    user_code = code.get("text") or ""
    if not user_code:
        for n in screen.nodes():
            if re.fullmatch(r"[A-Z0-9]{4}-[A-Z0-9]{4}", n.get("text") or ""):
                user_code = n.get("text")
    if not user_code:
        die("no user code on screen")
    server.approve(user_code)
    screen.need(tag="narrow.tabs", timeout=60)
    log("signed in")


def loaded(screen):
    """A list that couldn't load (e.g. a stale keep-alive connection's 408): Try again."""
    for _ in range(3):
        if screen.find(tag="list.retry", timeout=2) is None:
            return
        screen.tap(tag="list.retry")
        time.sleep(1.5)


def open_library(screen):
    screen.tap(tag="narrow.tab.LIBRARY")
    # Back to the Library pane's top when a list is open.
    for _ in range(4):
        if screen.find(tag="narrow.back", timeout=1) is None:
            break
        screen.tap(tag="narrow.back")


def scenarios(screen, playing):
    results = {}
    mode = "idle" if playing is None else "playing"

    open_library(screen)
    screen.tap(tag="narrow.lib./songs")
    screen.need(tag="narrow.list")
    loaded(screen)
    results["songs"] = measure(screen, 2, mode + "-songs")

    open_library(screen)
    screen.tap(text=LONG_PLAYLIST)
    screen.need(tag="narrow.list")
    loaded(screen)
    if playing is not None:
        playing()
    results["playlist"] = measure(screen, FLINGS, mode + "-playlist")

    screen.tap(tag="narrow.tab.ROOM")
    screen.tap(tag="narrow.subtab.ROOMS")
    results["rooms"] = measure(screen, max(2, FLINGS // 2), mode + "-rooms")

    if playing is not None:
        screen.tap(tag="narrow.subtab.THIS_ROOM")
        results["queue"] = measure(screen, FLINGS, mode + "-queue")
    return results


FLINGS = 8


def main():
    global FLINGS
    p = argparse.ArgumentParser(add_help=True)
    p.add_argument("--build-type", default="profile", choices=["debug", "profile"])
    p.add_argument("--apk")
    p.add_argument("--no-install", action="store_true")
    p.add_argument("--entries", type=int, default=300)
    p.add_argument("--rooms", type=int, default=40)
    p.add_argument("--flings", type=int, default=8)
    p.add_argument("--only", choices=["idle", "playing"])
    p.add_argument("--out")
    p.add_argument("--shots")
    p.add_argument("--compile", choices=["profile", "none"])
    p.add_argument("--lists-only", action="store_true")
    a = p.parse_args()
    FLINGS = a.flings
    global SHOTS
    SHOTS = a.shots

    base = os.environ.get("TOGETHERTUNES_TEST_BASE_URL")
    manifest_path = os.environ.get("TOGETHERTUNES_TEST_MANIFEST")
    if not base or not manifest_path:
        die("run it through tools/testserver.sh -- (TOGETHERTUNES_TEST_BASE_URL / _MANIFEST are missing)")
    with open(manifest_path) as f:
        server = Server(base, json.load(f))
    server.sign_in()
    server.make_lists(a.entries, a.rooms)
    if a.lists_only:
        return

    port = urllib.parse.urlparse(base).port
    adb("reverse", "tcp:%d" % port, "tcp:%d" % port)
    device_base = "http://127.0.0.1:%d" % port

    if not a.no_install:
        apk = a.apk or apk_for(a.build_type)
        log("installing " + os.path.basename(apk))
        adb("install", "-r", "-d", apk)
    if a.compile:
        compile_app(a.compile)
    screen = Screen()
    sign_in(screen, server, device_base)

    out = {"buildType": a.build_type, "compile": a.compile, "device": adb("shell", "getprop", "ro.product.model").strip(), "results": {}}
    if a.only != "playing":
        out["results"]["idle"] = scenarios(screen, None)

    def start_playing():
        screen.tap(tag="list.addAll.inOrder")
        time.sleep(3)

    if a.only != "idle":
        out["results"]["playing"] = scenarios(screen, start_playing)
        if screen.find(tag="mini.title", timeout=5) is None:
            log("warning: nothing seems to play (no mini player title)")

    for mode, res in out["results"].items():
        for name, r in res.items():
            print("%-8s %-9s frames %5s  janky %5s (%5s%%)  p50 %3sms  p90 %3sms  p99 %3sms | UI thread p50 %s p90 %s p99 %s"
                  " | to GPU p50 %s p90 %s p99 %s ms" % (
                      mode, name, r["frames"], r["janky"], r["jankyPercent"], r["p50"], r["p90"], r["p99"],
                      r["uiP50"], r["uiP90"], r["uiP99"], r["cpuP50"], r["cpuP90"], r["cpuP99"]))
    if a.out:
        with open(a.out, "w") as f:
            json.dump(out, f, indent=1)
    adb("reverse", "--remove", "tcp:%d" % port, check=False)


if __name__ == "__main__":
    main()
