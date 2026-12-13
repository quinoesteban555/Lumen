"""ADB driver for an Android handheld: connection checks, Lumen launch, controller input, power, logcat helpers.

Everything goes through `adb -s SERIAL`. Binary output (screencap, files) uses `exec-out` or pull, never `shell`
(Windows corrupts binary data piped through `adb shell`).

Safety rails (see docs/qa/DEVICE_PROCEDURES.md):
  * `force_stop()` refuses Lumen's own package: Android then removes its accessibility service.
  * No reboot, no settings writes except `restore_accessibility()` (the documented recovery) and nothing irreversible.
"""
from __future__ import annotations

import os
import re
import shutil
import subprocess
import time
from dataclasses import dataclass, field

# Your device's adb serial (e.g. <device-ip>:5555) can live in tools/qa/serial.txt (git-ignored); empty means
# adb's only connected device.
_SERIAL_FILE = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "serial.txt")
DEFAULT_SERIAL = open(_SERIAL_FILE, encoding="utf-8").read().strip() if os.path.exists(_SERIAL_FILE) else ""
LUMEN_PKG = os.environ.get("LUMEN_QA_PKG", "dev.odinportal.lumen.home")
LUMEN_ACTIVITY = "dev.odinportal.lumen.home.MainActivity"
LUMEN_COMPONENT = f"{LUMEN_PKG}/{LUMEN_ACTIVITY}"
A11Y_SERVICES = (
    "com.odin.gameassistant/com.ro.gameassistant.service.ForegroundAppMonitorV4Service:"
    f"{LUMEN_PKG}/dev.odinportal.lumen.home.launch.GameScreenService"
)
LUMEN_A11Y = f"{LUMEN_PKG}/dev.odinportal.lumen.home.launch.GameScreenService"
SCREEN_TIMEOUT_MS = "60000"

# Friendly controller names -> Android keycodes (for `input keyevent`).
KEYCODES = {
    "A": "KEYCODE_BUTTON_A", "B": "KEYCODE_BUTTON_B", "X": "KEYCODE_BUTTON_X", "Y": "KEYCODE_BUTTON_Y",
    "L1": "KEYCODE_BUTTON_L1", "R1": "KEYCODE_BUTTON_R1", "L2": "KEYCODE_BUTTON_L2", "R2": "KEYCODE_BUTTON_R2",
    "L3": "KEYCODE_BUTTON_THUMBL", "R3": "KEYCODE_BUTTON_THUMBR",
    "START": "KEYCODE_BUTTON_START", "SELECT": "KEYCODE_BUTTON_SELECT", "VIEW": "KEYCODE_BUTTON_SELECT",
    "GUIDE": "KEYCODE_BUTTON_MODE", "MODE": "KEYCODE_BUTTON_MODE",
    "UP": "KEYCODE_DPAD_UP", "DOWN": "KEYCODE_DPAD_DOWN", "LEFT": "KEYCODE_DPAD_LEFT", "RIGHT": "KEYCODE_DPAD_RIGHT",
    "BACK": "KEYCODE_BACK", "WAKEUP": "KEYCODE_WAKEUP", "SLEEP": "KEYCODE_SLEEP",
}

# Friendly names -> Linux evdev codes on the built-in controller (Vendor_2020_Product_0112.kl), for real held keys.
EVDEV_CODES = {
    "A": 0x130, "B": 0x131, "X": 0x133, "Y": 0x134, "L1": 0x136, "R1": 0x137, "L2": 0x138, "R2": 0x139,
    "SELECT": 0x13A, "VIEW": 0x13A, "START": 0x13B, "GUIDE": 0x13C, "MODE": 0x13C, "L3": 0x13D, "R3": 0x13E,
    "UP": 0x220, "DOWN": 0x221, "LEFT": 0x222, "RIGHT": 0x223, "HOME": 0x66, "BACK": 0x9E,
}
TRIGGER_AXES = {"L2": 0x0A, "R2": 0x09}  # ABS_BRAKE -> AXIS_LTRIGGER, ABS_GAS -> AXIS_RTRIGGER (the .kl)
HAT = {"LEFT": (0x10, -1), "RIGHT": (0x10, 1), "UP": (0x11, -1), "DOWN": (0x11, 1)}  # ABS_HAT0X / ABS_HAT0Y
CONTROLLER_NAME = "Xbox Wireless Controller"


class DeviceError(RuntimeError):
    pass


def adb_path() -> str:
    return os.environ.get("ADB") or shutil.which("adb") or "adb"


@dataclass
class Device:
    serial: str = field(default_factory=lambda: os.environ.get("LUMEN_QA_SERIAL") or os.environ.get("ANDROID_SERIAL") or DEFAULT_SERIAL)
    verbose: bool = False
    _event_node: str | None = None

    # ---------------------------------------------------------------- raw adb
    def adb(self, *args: str, timeout: float = 60, check: bool = True, binary: bool = False):
        cmd = [adb_path(), *self._target(), *args]
        if self.verbose:
            print("+", " ".join(cmd))
        env = dict(os.environ, MSYS_NO_PATHCONV="1")
        p = subprocess.run(cmd, capture_output=True, timeout=timeout, env=env)
        if check and p.returncode != 0:
            raise DeviceError(f"{' '.join(cmd)} -> {p.returncode}: {p.stderr.decode(errors='replace').strip()}")
        return p.stdout if binary else p.stdout.decode(errors="replace").replace("\r\n", "\n")

    def shell(self, command: str, timeout: float = 60, check: bool = False) -> str:
        return self.adb("shell", command, timeout=timeout, check=check)

    def exec_out(self, command: str, timeout: float = 60) -> bytes:
        return self.adb("exec-out", command, timeout=timeout, binary=True)

    def popen(self, *args: str, stdout=subprocess.PIPE) -> subprocess.Popen:
        env = dict(os.environ, MSYS_NO_PATHCONV="1")
        return subprocess.Popen([adb_path(), *self._target(), *args], stdout=stdout, stderr=subprocess.STDOUT, env=env)

    def _target(self) -> list[str]:
        return ["-s", self.serial] if self.serial else []

    # ---------------------------------------------------------------- state
    def connect(self) -> bool:
        if ":" in self.serial:
            subprocess.run([adb_path(), "connect", self.serial], capture_output=True, timeout=20)
        return self.adb("get-state", check=False, timeout=20).strip() == "device"

    def top_activity(self) -> str:
        out = self.shell("dumpsys activity activities | grep -m1 topResumedActivity")
        m = re.search(r"u0 ([\w.]+/[\w.$]+)", out)
        return m.group(1) if m else ""

    def top_package(self) -> str:
        return self.top_activity().split("/")[0]

    def lumen_on_top(self) -> bool:
        return self.top_package() == LUMEN_PKG

    def wakefulness(self) -> str:
        m = re.search(r"mWakefulness=(\w+)", self.shell("dumpsys power | grep mWakefulness="))
        return m.group(1) if m else "?"

    def is_awake(self) -> bool:
        return self.wakefulness() == "Awake"

    def pidof(self, pkg: str = LUMEN_PKG) -> list[str]:
        return self.shell(f"pidof {pkg}").split()

    def battery(self) -> dict:
        out = self.shell("dumpsys battery")
        get = lambda k: (re.search(rf"{k}: (\S+)", out) or [None, None])[1]
        return {"level": get("level"), "ac": get("AC powered"), "usb": get("USB powered"),
                "temp_c": int(get("temperature") or 0) / 10, "status": get("status")}

    def refresh_rate(self) -> str:
        m = re.search(r"mActiveRenderFrameRate=([\d.]+)", self.shell("dumpsys display | grep -m1 mActiveRenderFrameRate"))
        return m.group(1) if m else "?"

    def accessibility_ok(self) -> bool:
        return LUMEN_A11Y in self.shell("settings get secure enabled_accessibility_services")

    def restore_accessibility(self) -> None:
        """The documented recovery after Android drops Lumen's service (it happens on a force-stop of Lumen)."""
        self.shell(f"settings put secure enabled_accessibility_services {A11Y_SERVICES}")
        self.shell("settings put secure accessibility_enabled 1")

    def check(self) -> dict:
        """Connection plus the invariants every run must keep (timeout 60 s, accessibility service on)."""
        ok = self.connect()
        if not ok:
            raise DeviceError(f"{self.serial} not reachable over adb")
        info = {
            "serial": self.serial,
            "android": self.shell("getprop ro.build.version.release").strip(),
            "wakefulness": self.wakefulness(),
            "top": self.top_activity(),
            "screen_off_timeout": self.shell("settings get system screen_off_timeout").strip(),
            "accessibility_ok": self.accessibility_ok(),
            "lumen_pids": self.pidof(),
            "refresh_hz": self.refresh_rate(),
            **{f"battery_{k}": v for k, v in self.battery().items()},
        }
        return info

    # ---------------------------------------------------------------- power
    def wake(self) -> None:
        if not self.is_awake():
            self.shell("input keyevent KEYCODE_WAKEUP")
            time.sleep(0.8)

    def sleep_screen(self) -> None:
        self.shell("input keyevent KEYCODE_SLEEP")

    # ---------------------------------------------------------------- apps
    def launch_lumen(self, wait: bool = True) -> dict:
        """`am start -W` on Lumen's activity (singleTask: brings the existing task forward). Returns the timing lines."""
        out = self.shell(f"am start {'-W ' if wait else ''}-n {LUMEN_COMPONENT}", timeout=30)
        res = {k: v for k, v in re.findall(r"(\w+): (\S+)", out)}
        return res

    def force_stop(self, pkg: str) -> None:
        if pkg.startswith("dev.odinportal.lumen"):
            raise DeviceError("refusing to force-stop Lumen: Android would remove its accessibility service")
        self.shell(f"am force-stop {pkg}")

    def ensure_lumen(self) -> None:
        self.wake()
        if not self.lumen_on_top():
            self.launch_lumen()
            time.sleep(2.5)

    # ---------------------------------------------------------------- input
    def key(self, name: str, delay: float = 0.35) -> None:
        code = KEYCODES.get(name.upper(), name if name.startswith("KEYCODE_") else f"KEYCODE_{name.upper()}")
        self.shell(f"input keyevent {code}")
        if delay:
            time.sleep(delay)

    def keys(self, names, delay: float = 0.35) -> None:
        """Several keys; one `input` per key. For tight bursts use `burst()`."""
        for n in names:
            self.key(n, delay)

    def burst(self, names, gap: float = 0.0) -> None:
        """Keys in one adb shell call (no adb round trip between them), `gap` seconds apart on the device."""
        cmds = []
        for n in names:
            if n.startswith("sleep:"):
                cmds.append(f"sleep {n[6:]}")
                continue
            cmds.append(f"input keyevent {KEYCODES.get(n.upper(), n)}")
            if gap:
                cmds.append(f"sleep {gap}")
        self.shell("; ".join(cmds), timeout=120)

    def long_press(self, name: str) -> None:
        self.shell(f"input keyevent --longpress {KEYCODES[name.upper()]}")

    def event_node(self) -> str:
        """The built-in controller's /dev/input node (found by name, not assumed)."""
        if self._event_node:
            return self._event_node
        out = self.shell("getevent -pl 2>/dev/null")
        node = None
        for line in out.splitlines():
            m = re.match(r"add device \d+: (\S+)", line)
            if m:
                node = m.group(1)
            elif node and CONTROLLER_NAME in line:
                self._event_node = node
                return node
        raise DeviceError(f"controller '{CONTROLLER_NAME}' not found in getevent -pl")

    def _ev(self, code: int, value: int, etype: int = 1) -> str:
        n = self.event_node()
        return f"sendevent {n} {etype} {code} {value}; sendevent {n} 0 0 0"

    def hold(self, name: str, seconds: float) -> None:
        """A real held key on the controller node (KEY down, wait, KEY up), so Lumen's own repeat runs."""
        code = EVDEV_CODES[name.upper()]
        self.shell(f"{self._ev(code, 1)}; sleep {seconds}; {self._ev(code, 0)}", timeout=seconds + 30)

    def press_raw(self, name: str, times: int = 1, gap: float = 0.15) -> None:
        """Real controller press(es) through sendevent (KEY_HOME for HOME, BTN_MODE for GUIDE...)."""
        code = EVDEV_CODES[name.upper()]
        one = f"{self._ev(code, 1)}; {self._ev(code, 0)}"
        self.shell(f"; sleep {gap}; ".join([one] * times))

    def raw_burst(self, names, gap: float = 0.12, hold: float = 0.04) -> None:
        """A fast real-controller sequence in one adb call: each key down `hold` s, `gap` s between keys.
        Items 'sleep:S' pause. Much faster than `input keyevent` (about 150 ms per call), so it reproduces
        quick thumbs (L2 then D-pad within 100 ms)."""
        parts = []
        for n in names:
            if n.startswith("sleep:"):
                parts.append(f"sleep {n[6:]}")
                continue
            code = EVDEV_CODES[n.upper()]
            parts.append(f"{self._ev(code, 1)}; sleep {hold}; {self._ev(code, 0)}; sleep {gap}")
        self.shell("; ".join(parts), timeout=300)

    def trigger_cmd(self, name: str, hold: float = 0.06) -> str:
        """Shell for a physical-like L2/R2 pull: the analog axis ramps up, the button goes down, then both release
        (AYN handhelds report one pull as BTN_TL2/TR2 *and* ABS_BRAKE/ABS_GAS)."""
        key = EVDEV_CODES[name.upper()]
        axis = TRIGGER_AXES[name.upper()]
        n = self.event_node()
        a = lambda v: f"sendevent {n} 3 {axis} {v}; sendevent {n} 0 0 0"
        return "; ".join([a(9000), a(22000), f"sendevent {n} 1 {key} 1; " + a(32767), f"sleep {hold}",
                          a(20000), f"sendevent {n} 1 {key} 0; " + a(6000), a(0)])

    def hat_cmd(self, direction: str, hold: float = 0.06) -> str:
        axis, val = HAT[direction.upper()]
        return f"{self._ev(axis, val, 3)}; sleep {hold}; {self._ev(axis, 0, 3)}"

    def physical_burst(self, items, gap: float = 0.1) -> None:
        """Physical-like sequence in one adb call: 'L2'/'R2' = trigger pull (button + axis), 'H:RIGHT' = hat D-pad,
        'K:RIGHT' = D-pad key code, other names = evdev button press, 'sleep:S' = pause."""
        parts = []
        for it in items:
            if it.startswith("sleep:"):
                parts.append(f"sleep {it[6:]}")
                continue
            if it.upper() in TRIGGER_AXES:
                parts.append(self.trigger_cmd(it))
            elif it.startswith("H:"):
                parts.append(self.hat_cmd(it[2:]))
            else:
                code = EVDEV_CODES[it[2:].upper() if it.startswith("K:") else it.upper()]
                parts.append(f"{self._ev(code, 1)}; sleep 0.04; {self._ev(code, 0)}")
            parts.append(f"sleep {gap}")
        self.shell("; ".join(parts), timeout=300)

    def home(self, times: int = 1) -> None:
        self.press_raw("HOME", times)

    def hat(self, direction: str, seconds: float = 0.08) -> None:
        """A D-pad press through the hat axis (how a physical D-pad usually reports), held `seconds`."""
        axis, val = HAT[direction.upper()]
        self.shell(f"{self._ev(axis, val, 3)}; sleep {seconds}; {self._ev(axis, 0, 3)}", timeout=seconds + 30)

    # ---------------------------------------------------------------- logcat
    def device_time(self) -> str:
        """Device clock in logcat `-T` format, to dump only lines after a point without clearing the buffer."""
        return self.shell("date '+%m-%d %H:%M:%S.000'").strip()

    def logcat_since(self, since: str, buffers: str = "main,system,crash,events") -> str:
        return self.adb("logcat", "-d", "-b", buffers, "-v", "threadtime", "-T", since, timeout=60, check=False)
