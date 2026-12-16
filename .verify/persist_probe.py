"""Focused persistence probe: does a sent message survive force-stop + relaunch?

The generic wave1_verify.py taps by hierarchy position, which is unreliable
on this device (the composer is a Compose BasicTextField, not an EditText
node). This probe resolves every element from the live hierarchy by text /
description / class instead of guessed coordinates.

Sequence:
  1. launch, skip onboarding if shown (tap the real "Skip setup" node)
  2. focus the composer (tap the node whose text is the placeholder)
  3. type the marker
  4. tap the send button (content-desc "Send" / "Send message", else ↑ glyph)
  5. read the transcript texts — marker must be on screen
  6. force-stop, relaunch, skip onboarding if shown
  7. marker must be in the transcript again (store round-trip)
  8. open the drawer (hamburger content-desc), marker must be in a row title
     or the row for the conversation must exist with a real time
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


def sh(*a, **kw):
    return subprocess.run(["adb", "-s", D, *a], capture_output=True, text=True, **kw)


def dump():
    for _ in range(4):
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
    return [(a.get("text") or "") for a in nodes(root) if a.get("text")]


def center(b):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b or "")
    if not m:
        return None
    x1, y1, x2, y2 = map(int, m.groups())
    return ((x1 + x2) // 2, (y1 + y2) // 2)


def tap_at(c, pause=1.2):
    sh("shell", "input", "tap", str(c[0]), str(c[1]))
    time.sleep(pause)


def find(root, pred):
    for a in nodes(root):
        if pred(a) and a.get("bounds"):
            c = center(a["bounds"])
            if c:
                return c, a
    return None, None


def tap_pred(pred, tries=5, label=""):
    for _ in range(tries):
        c, a = find(dump(), pred)
        if c:
            print(f"tap {label or pred}: {a.get('text') or a.get('content-desc')} @ {c}")
            tap_at(c)
            return True
        time.sleep(1)
    print(f"NOT FOUND: {label}")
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


def restart():
    sh("shell", "am", "force-stop", PKG)
    sh("shell", "am", "start", "-n", f"{PKG}/.MainActivity")
    time.sleep(6)
    # onboarding returns after force-stop on this build; skip it by node
    tap_pred(lambda a: (a.get("text") or "") == "Skip setup", tries=2, label="Skip setup")
    time.sleep(2)


def main():
    marker = f"persistok{int(time.time()) % 100000}"
    print("marker:", marker)
    restart()

    # 1. focus composer. Compose nodes are android.view.View, not EditText,
    #    and the placeholder is only present while the field is empty — so
    #    target the wide focusable node in the bottom band of the screen.
    ok = tap_pred(
        lambda a: (a.get("class") == "android.widget.EditText")
        or "Type, or hold to talk" in (a.get("text") or "")
        or (a.get("content-desc") or "") == "Message input",
        label="composer",
    )
    if not ok:
        root = dump()
        cands = []
        for a in nodes(root):
            if a.get("clickable") == "true" and a.get("focusable") == "true" and a.get("bounds"):
                c = center(a["bounds"])
                m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", a["bounds"])
                w = int(m.group(3)) - int(m.group(1)) if m else 0
                # the text field is the WIDE node (the ＋ button is narrow)
                if c and c[1] > 1200 and w > 300:
                    cands.append((w, c, a["bounds"]))
        if cands:
            cands.sort(reverse=True)
            print("tap bottom field node:", cands[0][1], cands[0][2])
            tap_at(cands[0][1], pause=1.8)
            ok = True
    if not ok:
        print("composer not found; texts:", texts(dump())[:20])
        return 1
    time.sleep(1.5)  # keyboard/focus settle before typing

    sh("shell", "input", "text", marker.replace(" ", "%s"))
    time.sleep(1.5)
    # verify the text actually reached the field before sending; tapping
    # Send with an empty draft is a silent no-op in the app, which is what
    # made the earlier probes inconclusive
    probe = find(dump(), lambda a: marker in (a.get("text") or ""))
    print("marker visible in field before send:", probe[0] is not None)
    if probe[0] is None:
        print("texts now:", texts(dump())[:15])
        return 3

    sent = tap_pred(
        lambda a: (a.get("content-desc") or "") in ("Send", "Send message")
        or (a.get("text") or "") == "↑",
        tries=4, label="send",
    )
    if not sent:
        # the ↑ button is the bottom-right clickable node once text exists
        root = dump()
        cands = []
        for a in nodes(root):
            if a.get("clickable") == "true" and a.get("bounds"):
                c = center(a["bounds"])
                if c and c[1] > 1300 and c[0] > 550:
                    cands.append((c[0], c))
        if cands:
            cands.sort(reverse=True)
            print("tap send (rightmost bottom node):", cands[0][1])
            tap_at(cands[0][1])
            sent = True
    if not sent:
        sh("shell", "input", "keyevent", "66")
        time.sleep(1)
    time.sleep(3)

    before = texts(dump())
    print("transcript after send:", before)
    print("marker on screen right after send:", any(marker in t for t in before))
    shot("p1sent")

    # 2. kill hard and come back
    restart()
    after = texts(dump())
    print("transcript after relaunch:", after)
    survived = any(marker in t for t in after)
    print("SURVIVED relaunch:", survived)
    shot("p2relaunch")

    if not survived:
        # open the drawer and look at the row title instead
        tap_pred(lambda a: "drawer" in (a.get("content-desc") or "").lower()
                 or "Menu" in (a.get("content-desc") or ""), tries=3, label="drawer")
        time.sleep(2)
        dt = texts(dump())
        print("drawer texts:", dt[:30])
        survived = any(marker in t for t in dt)
        print("marker in drawer row:", survived)
        shot("p3drawer")

    print("VERDICT:", "PERSISTS" if survived else "LOST")
    return 0 if survived else 2


if __name__ == "__main__":
    sys.exit(main())
