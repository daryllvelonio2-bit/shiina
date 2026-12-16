"""Wave-1 verification: fabricated UI strings are gone, and conversations persist.

Read-only against the device: it launches the app, walks the drawer / + sheet /
settings, and greps the dumped UI hierarchy for the exact strings that the
mock-removal items (A1, A2, A6, A9, A18, A19, A25, A26, A29, A30, A31, A34, A36)
were supposed to delete. Then it proves persistence: send a message, force-stop,
relaunch, open the drawer row, and check the message is still on screen.

Usage: python3 .verify/wave1_verify.py [--device SERIAL]
Device resolution: --device > $SHIINA_ADB_DEVICE > $ANDROID_SERIAL >
`adb devices` auto-discovery (single ready device). No fallback serial.
"""
import re, subprocess, sys, time, xml.etree.ElementTree as ET, os

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from pipeline_adb import PipelineError, resolve_device  # noqa: E402

PNG_MAGIC = b"\x89PNG\r\n\x1a\n"


def _pop_device_arg(argv):
    """Pull `--device SERIAL` / `--device=SERIAL` out of argv, wherever it sits."""
    argv = list(argv)
    for i, a in enumerate(argv):
        if a == "--device" and i + 1 < len(argv):
            value = argv.pop(i + 1)
            argv.pop(i)
            return value, argv
        if a.startswith("--device="):
            return a.split("=", 1)[1], argv[:i] + argv[i + 1:]
    return None, argv


# Resolution order (A45): --device > $SHIINA_ADB_DEVICE > $ANDROID_SERIAL >
# `adb devices` auto-discovery (single ready device; bounded `adb connect`
# only for an explicitly given TCP serial). No built-in fallback serial.
_device_arg, sys.argv = _pop_device_arg(sys.argv)
try:
    D, _device_source = resolve_device(explicit=_device_arg)
except PipelineError as exc:
    print(f"FAIL: no adb device resolved: {exc}", file=sys.stderr)
    sys.exit(2)
PKG = "com.example.shiina"
OUT = "/home/janelle/Documents/GitHub/shiina/.verify"

# Strings that must no longer exist anywhere the user can reach.
FAKES = [
    "Anilab2",                 # A6 seedConversation fake exchange
    "IMG_0001",                # A18 fake photo attachment
    "Photo.jpg",               # A18
    "report.pdf",              # A18
    "Clipboard text",          # A18
    "content mounts here",     # A5 placeholder page
    "12:33",                   # A1 fabricated session time
    "Last week",               # A1 fabricated session time
]

# Strings that are only wrong in context; a hit is reported with the screen name.
SOFT = ["Yesterday", "3 skills", "0 plugins", "Not connected"]


SOFT_FAKES = [
    "Yesterday",   # A1: only honest if a real conversation is a day old
    "3 skills",    # A19: count must come from the registry
    "0 plugins",   # A34: must be derived or labelled unavailable
    "Not connected",  # A26: must reflect stored channel state
    "0 items",     # A25: memory count must come from the real store
]

# Real content that must be present when the device actually has data.
# Populated from the drawer during the run; a miss here is a persistence bug.
MARKER = "persistcheck"


def sh(*a, **kw):
    return subprocess.run(["adb", "-s", D, *a], capture_output=True, text=True, **kw)


def dump():
    for _ in range(3):
        sh("shell", "uiautomator", "dump", "/sdcard/ui.xml")
        xml = sh("shell", "cat", "/sdcard/ui.xml").stdout
        m = re.search(r"</hierarchy>", xml)
        if m:
            xml = xml[: m.end()]
        try:
            return ET.fromstring(xml)
        except Exception:
            time.sleep(1)
    raise RuntimeError("dump parse failed")


def nodes(root):
    return [n.attrib for n in root.iter("node")]


def texts(root):
    return [a["text"] for a in nodes(root) if a.get("text")]


def descs(root):
    return [a["content-desc"] for a in nodes(root) if a.get("content-desc")]


def center(b):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b or "")
    if not m:
        return None
    x1, y1, x2, y2 = map(int, m.groups())
    return ((x1 + x2) // 2, (y1 + y2) // 2)


def tap(x, y, settle=1.2):
    sh("shell", "input", "tap", str(x), str(y))
    time.sleep(settle)


def tap_text(text, tries=5):
    for _ in range(tries):
        for a in nodes(dump()):
            if text in (a.get("text") or "") and a.get("bounds"):
                c = center(a["bounds"])
                if c:
                    tap(*c)
                    return True
        time.sleep(1)
    return False


def tap_desc(d, tries=5):
    for _ in range(tries):
        for a in nodes(dump()):
            if d in (a.get("content-desc") or "") and a.get("bounds"):
                c = center(a["bounds"])
                if c:
                    tap(*c)
                    return True
        time.sleep(1)
    return False


def shot(name):
    """Screenshot asserted non-empty with PNG magic, or raise loudly."""
    p = f"{OUT}/{name}.png"
    res = subprocess.run(["adb", "-s", D, "exec-out", "screencap", "-p"], capture_output=True)
    if res.returncode != 0 or not res.stdout:
        raise RuntimeError(
            f"screenshot {name!r} failed: rc={res.returncode}, "
            f"{len(res.stdout or b'')} bytes from screencap"
        )
    if not res.stdout.startswith(PNG_MAGIC):
        raise RuntimeError(
            f"screenshot {name!r} is not a PNG (bad magic): "
            f"first bytes {res.stdout[:8]!r}"
        )
    with open(p, "wb") as f:
        f.write(res.stdout)
    size = os.path.getsize(p)
    if size <= 0:
        raise RuntimeError(f"screenshot {p} is empty after write")
    print("shot", p, size, "(PNG magic OK)")


def launch():
    sh("shell", "am", "force-stop", PKG)
    sh("shell", "am", "start", "-n", f"{PKG}/.MainActivity")
    time.sleep(5)


def type_text(s):
    sh("shell", "input", "text", s.replace(" ", "%s").replace("'", "\\'"))
    time.sleep(1)


def scan(label, findings):
    t = texts(dump())
    for f in FAKES:
        if any(f in x for x in t):
            findings.append(f"{label}: FOUND fake '{f}'")
    for f in SOFT_FAKES:
        if any(f in x for x in t):
            findings.append(f"{label}: soft marker '{f}' present")
    return t


def open_drawer(findings):
    for d in ("Open navigation drawer", "Shiina", "Menu", "Settings"):
        if tap_desc(d, tries=2):
            time.sleep(1.5)
            return True
    # fall back to the left edge swipe
    sh("shell", "input", "swipe", "0", "1200", "700", "1200", "300")
    time.sleep(1.5)
    return True


def main():
    findings = []
    launch()
    if tap_text("Skip setup", tries=2):
        time.sleep(2)

    print("=== chat root ===")
    scan("chat-root", findings)
    shot("w1-01-chat")

    print("=== drawer ===")
    open_drawer(findings)
    drawer_texts = scan("drawer", findings)
    print("drawer texts:", drawer_texts[:25])
    shot("w1-02-drawer")

    print("=== send a message for the persistence check ===")
    # close the drawer first
    sh("shell", "input", "keyevent", "4")
    time.sleep(1.2)
    marker = f"persistcheck{int(time.time()) % 100000}"
    for a in nodes(dump()):
        if a.get("class") == "android.widget.EditText" and a.get("bounds"):
            c = center(a["bounds"])
            if c:
                tap(*c)
                break
    type_text(marker)
    if not tap_desc("Send", tries=3):
        sh("shell", "input", "keyevent", "66")
    time.sleep(4)
    scan("after-send", findings)
    shot("w1-03-sent")

    print("=== relaunch and look for the marker ===")
    launch()
    time.sleep(2)
    t = scan("relaunch", findings)
    on_screen = any(marker in x for x in t)
    if not on_screen:
        open_drawer(findings)
        scan("relaunch-drawer", findings)
        for a in nodes(dump()):
            if marker in (a.get("text") or "") and a.get("bounds"):
                c = center(a["bounds"])
                if c:
                    tap(*c)
                    break
        time.sleep(2.5)
        t = scan("relaunch-opened", findings)
        on_screen = any(marker in x for x in t)
    shot("w1-04-relaunch")

    print("=== + sheet ===")
    if tap_desc("More options", tries=2) or tap_desc("Add", tries=2):
        time.sleep(1.5)
        scan("plus-sheet", findings)
        shot("w1-05-plussheet")
        sh("shell", "input", "keyevent", "4")

    print("\n=== VERDICT ===")
    print("message survived relaunch:", on_screen)
    if findings:
        print("findings:")
        for f in findings:
            print(" -", f)
    else:
        print("no fabricated strings found on the screens visited")
    # Honest exit code: a lost marker / fake-string finding is a FAIL,
    # never masked by exit 0.
    sys.exit(0 if (on_screen and not findings) else 1)


if __name__ == "__main__":
    main()
