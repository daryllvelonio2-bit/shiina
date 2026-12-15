import re, subprocess, sys, time, xml.etree.ElementTree as ET, os

D = "192.168.43.1:5555"
OUT = "/home/janelle/Documents/GitHub/shiina/.verify"
os.makedirs(OUT, exist_ok=True)

def sh(*a):
    return subprocess.run(["adb", "-s", D, *a], capture_output=True, text=True)

def dump():
    sh("shell", "uiautomator", "dump", "/sdcard/ui.xml")
    xml = sh("shell", "cat", "/sdcard/ui.xml").stdout
    return ET.fromstring(xml)

def center(b):
    m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", b or "")
    if not m: return None
    x1, y1, x2, y2 = map(int, m.groups())
    return ((x1 + x2) // 2, (y1 + y2) // 2, x2 - x1, y2 - y1, x1, y1, x2, y2)

def shot(name):
    p = os.path.join(OUT, name + ".png")
    with open(p, "wb") as f:
        subprocess.run(["adb", "-s", D, "exec-out", "screencap", "-p"], stdout=f, check=True)
    print("shot", p, os.path.getsize(p))

def bottom_nodes():
    out = []
    for n in dump().iter("node"):
        c = center(n.attrib.get("bounds"))
        if c and c[1] > 1900:
            out.append((c[1], n.attrib.get("class", ""), n.attrib.get("text", ""), n.attrib.get("content-desc", ""), n.attrib.get("clickable"), n.attrib.get("focusable"), n.attrib.get("bounds")))
    return sorted(out)

def report(tag):
    print(f"--- {tag} ---")
    for y, cls, t, d, clk, foc, b in bottom_nodes():
        if t or d or cls.endswith("EditText"):
            print(f"y={y} class={cls.split('.')[-1]} text={t!r} desc={d!r} clickable={clk} focusable={foc} bounds={b}")

def tap(x, y):
    sh("shell", "input", "tap", str(x), str(y)); time.sleep(2)

def kb_state():
    d = sh("shell", "dumpsys", "input_method").stdout
    keep = [l.strip() for l in d.splitlines() if any(k in l for k in ("mInputShown", "mShowRequested", "mCurFocusedWindow"))]
    w = sh("shell", "dumpsys", "window").stdout
    frame = [l.strip() for l in w.splitlines() if "mCurrentFocus" in l]
    return keep, frame

if __name__ == "__main__":
    cmd = sys.argv[1] if len(sys.argv) > 1 else "report"
    if cmd == "report":
        report("bottom nodes")
    elif cmd == "tapcomposer":
        root = dump()
        cands = []
        for n in root.iter("node"):
            a = n.attrib
            c = center(a.get("bounds"))
            if not c: continue
            txt = a.get("text", "")
            cls = a.get("class", "")
            if cls.endswith("EditText") or "say it" in txt.lower() or "gets it done" in txt.lower():
                cands.append((c, txt, cls))
        if not cands:
            print("composer node not found"); sys.exit(1)
        cands.sort(key=lambda t: -t[0][1])
        (x, y, *_rest) = cands[0][0]
        print("tapping composer at", x, y, "text=", repr(cands[0][1]), "class=", cands[0][2], "candidates=", len(cands))
        tap(x, y)
        report("after tap")
        print(kb_state())
        shot("after-tap")
    elif cmd == "kb":
        print(kb_state())
    elif cmd == "shot":
        shot(sys.argv[2])
