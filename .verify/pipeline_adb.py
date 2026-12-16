"""Pipeline helper: adb command execution + device discovery for desk_test.py.

Discovery order (first hit wins):
  1. ``--device`` / constructor argument (explicit serial)
  2. ``$SHIINA_ADB_DEVICE``
  3. ``$ANDROID_SERIAL``
  4. ``adb devices`` auto-discovery: succeeds only when exactly one
     device/emulator is in state ``device``. Zero ready devices, or
     several (ambiguous which one to drive), fails loudly.

A bounded ``adb connect`` (``timeout`` seconds) is attempted only when
the winning serial came explicitly from step 1-3 *and* looks like a TCP
serial (``host:port``); discovery never guesses a host to connect to.

No serial is hardcoded and there is no built-in fallback serial. Every
subprocess call is time-bounded so a hung adb server / device cannot
hang the pipeline forever.
"""
import os
import subprocess


class PipelineError(RuntimeError):
    pass


def _run(argv, timeout, binary=False, **kw):
    try:
        return subprocess.run(
            argv,
            capture_output=not binary,
            text=not binary,
            timeout=timeout,
            **kw,
        )
    except FileNotFoundError as exc:
        raise PipelineError(f"adb not found on PATH (argv[0]={argv[0]!r}): {exc}") from exc
    except subprocess.TimeoutExpired as exc:
        raise PipelineError(
            f"command timed out after {timeout}s: {' '.join(map(str, argv))}"
        ) from exc


class Adb:
    """One adb client bound to one resolved device serial."""

    def __init__(self, serial, adb="adb", cmd_timeout=30):
        self.serial = serial
        self.adb = adb
        self.cmd_timeout = cmd_timeout

    def _argv(self, *args):
        argv = [self.adb]
        if self.serial:
            argv += ["-s", self.serial]
        return argv + [str(a) for a in args]

    def run(self, *args, timeout=None, check=False):
        """Run one adb command (no shell on the host side). Returns CompletedProcess."""
        result = _run(
            self._argv(*args),
            timeout=self.cmd_timeout if timeout is None else timeout,
        )
        if check and result.returncode != 0:
            raise PipelineError(
                f"adb {' '.join(self._argv(*args))} -> {result.returncode}: "
                f"{(result.stderr or result.stdout or '').strip()[:400]}"
            )
        return result

    def shell(self, *args, timeout=None, check=False):
        return self.run("shell", *args, timeout=timeout, check=check)

    def exec_out(self, *args, timeout=None):
        """Binary stdout (screencap); bounded like every other call."""
        return _run(
            self._argv("exec-out", *args),
            timeout=self.cmd_timeout if timeout is None else timeout,
            binary=True,
        )

    def package_path(self, pkg):
        """First path line from `pm path`, or '' when the package is absent."""
        res = self.shell("pm", "path", pkg)
        for line in (res.stdout or "").splitlines():
            line = line.strip()
            if line.startswith("package:"):
                return line[len("package:"):]
        return ""


def discover_devices(adb="adb", timeout=15):
    """Parse `adb devices` -> list of (serial, state). Never raises on bad lines."""
    res = _run([adb, "devices"], timeout=timeout)
    if res.returncode != 0:
        raise PipelineError(
            f"`adb devices` failed ({res.returncode}): {(res.stderr or '').strip()[:400]}"
        )
    out = []
    for line in (res.stdout or "").splitlines()[1:]:  # skip "List of devices attached"
        parts = line.split()
        if len(parts) >= 2 and parts[0] not in ("", "*"):
            out.append((parts[0], parts[1]))
    return out


def _is_tcp_serial(serial):
    """True for ``host:port`` serials (the only kind `adb connect` applies to)."""
    host, sep, port = (serial or "").rpartition(":")
    return bool(sep and host and port.isdigit())


def _bounded_connect(adb, serial, timeout=15, log=print):
    """One bounded `adb connect` attempt; logs the outcome, never raises."""
    try:
        res = _run([adb, "connect", serial], timeout=timeout)
    except PipelineError as exc:
        log(f"adb connect {serial} failed: {exc}")
        return False
    log(f"adb connect {serial}: rc={res.returncode} "
        f"{(res.stdout or res.stderr or '').strip()[:200]}")
    return res.returncode == 0


RESOLUTION_ORDER = (
    "--device > $SHIINA_ADB_DEVICE > $ANDROID_SERIAL > "
    "`adb devices` auto-discovery (single ready device)"
)


def resolve_device(explicit=None, adb="adb", timeout=15, log=print):
    """Return (serial, source) or raise PipelineError with a clear message.

    Priority: explicit arg > $SHIINA_ADB_DEVICE > $ANDROID_SERIAL >
    `adb devices` auto-discovery (exactly one ready device). An explicit
    TCP serial (steps 1-3) first gets one bounded `adb connect` attempt.
    There is no built-in fallback serial: when nothing resolves, raise.
    """
    for source, value in (
        ("argument", explicit),
        ("$SHIINA_ADB_DEVICE", os.environ.get("SHIINA_ADB_DEVICE", "").strip() or None),
        ("$ANDROID_SERIAL", os.environ.get("ANDROID_SERIAL", "").strip() or None),
    ):
        if value:
            if _is_tcp_serial(value):
                _bounded_connect(adb, value, timeout=timeout, log=log)
            return value, source

    devices = discover_devices(adb=adb, timeout=timeout)
    ready = [serial for serial, state in devices if state == "device"]
    if not ready:
        detail = ", ".join(f"{s}={st}" for s, st in devices) or "no devices listed"
        raise PipelineError(
            "no usable adb device found. Resolution order: "
            f"{RESOLUTION_ORDER}. `adb connect` is only attempted for a "
            "TCP serial explicitly given via --device / SHIINA_ADB_DEVICE / "
            f"ANDROID_SERIAL. `adb devices` reported: {detail}. "
            "Connect a device/emulator, or pass --device / set SHIINA_ADB_DEVICE."
        )
    if len(ready) > 1:
        raise PipelineError(
            "multiple ready adb devices found; auto-discovery requires a "
            f"single ready device. Resolution order: {RESOLUTION_ORDER}. "
            f"Ready devices: {ready}. Pin one with --device or "
            "SHIINA_ADB_DEVICE instead of guessing which to drive."
        )
    return ready[0], "adb devices discovery"
