"""Shiina desk pipeline check (A45) — live-run verification, no mocks.

Drives the real app on a real device and asserts on the *persisted* record
of a finished exchange, not on any single word the model happens to say:

  1. discover the device (--device arg > $SHIINA_ADB_DEVICE >
     $ANDROID_SERIAL > `adb devices` auto-discovery of a single ready
     device; a bounded `adb connect` is attempted only for a TCP serial
     explicitly given via arg/env; clear failure when none resolves —
     there is no built-in fallback serial)
  2. assert com.example.shiina is installed (`pm path`), then launch it,
     assert it is foreground (resumed activity in `dumpsys`), and skip
     onboarding if it is shown
  3. send one message carrying a unique per-run marker token
  4. wait (bounded) for the UI to settle, screenshot per stage —
     screenshots are asserted non-empty with PNG magic when the device
     can capture at all; devices whose screencap returns empty output
     (verified: Huawei EMUI 12) get a loud warning + UI-text-dump
     fallback per stage, and the verdict rests on step 5
  5. poll the app-private store file
     (`files/conversations/shiina-chat.json`, written by ConversationStore)
     until a *completed* turn for our marker appears: status "desk",
     runId "desk:…", non-blank outcome, atMs >= run start. That triple is
     "a real persisted message/run record" — the pending row written at
     send() time (runId null, outcome "") does not satisfy it.
  6. screenshot per stage into .verify/shots-<timestamp>/ and print a
     PASS/FAIL verdict; exit 0 only when the persisted record is found.

Why the store file and not `runs/records.json`: the conversation store is
the record the app writes on every finished exchange
(ChatModels.answerDesk -> persist -> ConversationStore.appendTurn);
RunRecordStore.recordRun (runrecords/, P238) is also wired from
ChatLoopRunner now, but the conversation record is the user-visible
pipeline truth this check exists for.

Device access to app-private files uses `run-as` (debug builds). If the
device/build refuses it, the pipeline fails loudly instead of falling
back to guessing at UI text.

Usage:
  python3 .verify/desk_test.py [--device SERIAL] [--adb PATH]
                               [--timeout SECONDS] [--keep-open]
Env: SHIINA_ADB_DEVICE, ANDROID_SERIAL (see pipeline_adb.resolve_device).
Resolution order: --device > $SHIINA_ADB_DEVICE > $ANDROID_SERIAL >
`adb devices` auto-discovery (single ready device). Nothing found ->
loud FAIL exit 1; no serial is ever silently defaulted.

This script was written code-only (wave 8D) and has NOT been executed
against a device yet; treat first run as a smoke test. See PIPELINE.md.
"""
import argparse
import json
import os
import re
import sys
import time
import xml.etree.ElementTree as ET
from datetime import datetime

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from pipeline_adb import Adb, PipelineError, resolve_device  # noqa: E402

PKG = "com.example.shiina"
ACTIVITY = f"{PKG}/.MainActivity"
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
VERIFY_DIR = os.path.dirname(os.path.abspath(__file__))
STORE_REL = "files/conversations/shiina-chat.json"  # ConversationStore DIR/FILE

DESK_STATUS = "desk"          # DeskTurn.STATUS
DESK_RUN_PREFIX = "desk:"     # DeskTurn.RUN_PREFIX (completed turns only)

# Bounded waits (seconds). No wait in this file is unbounded.
CMD_TIMEOUT = 30        # any single adb invocation
DUMP_TRIES = 3          # uiautomator dump -> parse attempts per snapshot
LAUNCH_SETTLE = 6       # app start -> first snapshot
TAP_SETTLE = 1.2        # input tap -> next snapshot
TYPE_SETTLE = 1.0       # composer text -> snapshot
SKIP_TRIES = 2          # "Skip setup" probes during launch
FIND_TRIES = 5          # tap-by-text/desc probes (each with settle sleeps)
SURFACE_POLL = 2.0      # delay between UI snapshots while waiting to settle
STORE_POLL = 3.0        # delay between store-file polls
UI_SETTLE_TIMEOUT = 180  # model reply still streaming -> give up, report
STORE_TIMEOUT = 60      # reply persisted locally but file lags -> give up
SETTLE_STREAK = 3       # consecutive identical snapshots == settled
FOREGROUND_TRIES = 3    # dumpsys resumed-activity probes after launch


class Desk:
    def __init__(self, adb, out_dir, deadline_s):
        self.adb = adb
        self.out_dir = out_dir
        self.deadline = time.time() + deadline_s
        self.deadline_s = deadline_s
        self.shot_failures = 0
        os.makedirs(out_dir, exist_ok=True)

    # -- time ---------------------------------------------------------
    def remaining(self):
        return self.deadline - time.time()

    def bounded_sleep(self, seconds, stage):
        if self.remaining() <= 0:
            raise PipelineError(
                f"pipeline deadline ({self.deadline_s}s) exceeded at stage '{stage}'"
            )
        time.sleep(min(seconds, max(0.0, self.remaining())))

    # -- screenshots ----------------------------------------------------
    def shot(self, stage, required=False):
        """Screenshot to `path`, asserted non-empty with PNG magic.

        Stage evidence shots are best-effort by default (required=False):
        some devices (verified 2026-12-16: Huawei EMUI 12 JNY-L21)
        return 0-byte screencap output on every capture path while
        uiautomator dumps still work. A failed capture is counted in
        `shot_failures`, loudly warned, and a flattened UI-text dump is
        saved as fallback evidence instead of aborting the run; the
        verdict rests on the persisted-record assertion, never on
        screenshots. required=True keeps the old fail-loud behavior.
        """
        path = os.path.join(self.out_dir, f"{stage}.png")
        res = self.adb.exec_out("screencap", "-p")
        problem = None
        if res.returncode != 0 or not res.stdout:
            problem = f"rc={res.returncode}, {len(res.stdout or b'')} bytes from screencap"
        elif not res.stdout.startswith(PNG_MAGIC):
            problem = f"not a PNG (bad magic): first bytes {res.stdout[:8]!r}"
        if problem is not None:
            if required:
                raise PipelineError(f"screenshot {stage!r} failed: {problem}")
            self.shot_failures += 1
            print(f"  [shot-WARN] {stage}: screencap unavailable ({problem}); "
                  f"saving UI text dump as fallback evidence")
            try:
                texts = self.texts(self.dump())
                with open(os.path.join(self.out_dir, f"{stage}.txt"), "w") as fh:
                    fh.write("\n".join(texts))
            except Exception as dump_exc:
                print(f"  [shot-WARN] {stage}: fallback UI dump also failed: {dump_exc}")
            return None
        with open(path, "wb") as fh:
            fh.write(res.stdout)
        size = os.path.getsize(path)
        if size <= 0:
            raise PipelineError(f"screenshot {path} is empty after write")
        print(f"  [shot] {path} ({size} bytes, PNG magic OK)")
        return path

    # -- UI hierarchy ---------------------------------------------------
    def dump(self):
        """One parsed UI snapshot; bounded retries, then PipelineError."""
        last_exc = None
        for _ in range(DUMP_TRIES):
            self.adb.shell("uiautomator", "dump", "/sdcard/ui.xml")
            res = self.adb.shell("cat", "/sdcard/ui.xml")
            xml = res.stdout or ""
            m = re.search(r"</hierarchy>", xml)
            if m:
                xml = xml[: m.end()]
            try:
                return ET.fromstring(xml)
            except ET.ParseError as exc:  # flaky dump mid-animation
                last_exc = exc
                self.bounded_sleep(1.0, "dump-retry")
        raise PipelineError(f"uiautomator dump unparseable after {DUMP_TRIES} tries: {last_exc}")

    @staticmethod
    def nodes(root):
        return [n.attrib for n in root.iter("node")]

    @staticmethod
    def center(bounds):
        m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", bounds or "")
        if not m:
            return None
        x1, y1, x2, y2 = (int(v) for v in m.groups())
        return ((x1 + x2) // 2, (y1 + y2) // 2)

    @staticmethod
    def texts(root):
        return [a["text"] for a in Desk.nodes(root) if a.get("text")]

    def tap(self, x, y):
        self.adb.shell("input", "tap", str(x), str(y))
        self.bounded_sleep(TAP_SETTLE, "tap-settle")

    def tap_matching(self, pred, tries, label):
        for _ in range(tries):
            if self.remaining() <= 0:
                return False
            for a in self.nodes(self.dump()):
                if pred(a):
                    c = self.center(a.get("bounds"))
                    if c:
                        print(f"  tap {label}: {(a.get('text') or a.get('content-desc') or '')!r} @ {c}")
                        self.tap(*c)
                        return True
            self.bounded_sleep(1.0, f"find-{label}")
        print(f"  NOT FOUND: {label}")
        return False

    def tap_composer(self):
        """Focus the composer whatever shape this build exposes it as.

        ChatComposer is a Compose BasicTextField: on some builds it shows
        as android.widget.EditText, on others as a wide focusable View
        whose placeholder text is the only label. Resolution order:
        EditText class -> "Message input" desc -> placeholder text ->
        widest clickable+focusable node low on screen (the + button is
        narrow and upper, so width + y separate the field from it).
        """
        def is_field(a):
            return (
                a.get("class") == "android.widget.EditText"
                or a.get("content-desc") == "Message input"
                or "Type, or hold to talk" in (a.get("text") or "")
                or "Type your answer" in (a.get("text") or "")
            )

        if self.tap_matching(is_field, tries=2, label="composer(field)"):
            return True
        root = self.dump()
        cands = []
        for a in self.nodes(root):
            if a.get("clickable") == "true" and a.get("focusable") == "true":
                c = self.center(a.get("bounds"))
                m = re.match(r"\[(\d+),(\d+)\]\[(\d+),(\d+)\]", a.get("bounds") or "")
                width = int(m.group(3)) - int(m.group(1)) if m else 0
                if c and c[1] > 1200 and width > 300:
                    cands.append((width, c))
        if cands:
            cands.sort(reverse=True)
            print(f"  tap composer fallback (widest low field) @ {cands[0][1]}")
            self.tap(*cands[0][1])
            return True
        return False

    def type_text(self, text):
        # adb input text: space -> %s, escape the two shell-hostile chars.
        escaped = text.replace("%", "\\%").replace(" ", "%s").replace("'", "\\'")
        self.adb.shell("input", "text", escaped)
        self.bounded_sleep(TYPE_SETTLE, "type-settle")

    def wait_settled(self, label, timeout):
        """Poll snapshots until the visible texts stop changing (bounded)."""
        deadline = min(time.time() + timeout, self.deadline)
        last, streak = None, 0
        while time.time() < deadline:
            texts = self.texts(self.dump())
            key = tuple(texts)
            if key == last:
                streak += 1
                if streak >= SETTLE_STREAK:
                    print(f"  [{label}] UI settled")
                    return texts
            else:
                streak, last = 0, key
            self.bounded_sleep(SURFACE_POLL, label)
        print(f"  [{label}] UI did not settle within {timeout}s; using last snapshot")
        return self.texts(self.dump())

    # -- persisted store --------------------------------------------------
    def read_store(self):
        """Parsed shiina-chat.json via run-as, or None (unreadable yet)."""
        res = self.adb.shell("run-as", PKG, "cat", STORE_REL)
        raw = (res.stdout or "").strip()
        if res.returncode != 0 or not raw.startswith("{"):
            return None
        try:
            return json.loads(raw)
        except json.JSONDecodeError:
            return None

    def find_completed_turn(self, marker, since_ms):
        """The live-run record: completed desk turn carrying our marker.

        Matches, in conversations[].turns[]:
          status == "desk" AND runId startswith "desk:" (set only when a
          reply lands; the send()-time pending row has runId null)
          AND outcome non-blank AND marker in userText (case-insensitive:
          IMEs such as SwiftKey autocapitalize the sentence-initial letter,
          so the persisted text may read "Deskcheck12345") AND atMs >= since_ms.
        Returns the turn dict, or None.
        """
        doc = self.read_store()
        if not doc:
            return None
        for conv in doc.get("conversations") or []:
            for turn in conv.get("turns") or []:
                if (
                    turn.get("status") == DESK_STATUS
                    and str(turn.get("runId") or "").startswith(DESK_RUN_PREFIX)
                    and (turn.get("outcome") or "").strip()
                    and marker.lower() in (turn.get("userText") or "").lower()
                    and (turn.get("atMs") or 0) >= since_ms
                ):
                    return turn
        return None

    def wait_persisted(self, marker, since_ms):
        deadline = min(time.time() + STORE_TIMEOUT, self.deadline)
        while time.time() < deadline:
            turn = self.find_completed_turn(marker, since_ms)
            if turn:
                return turn
            self.bounded_sleep(STORE_POLL, "store-poll")
        return None

    # -- installed / foreground -------------------------------------------------
    def assert_installed(self):
        """Fail loudly unless `pm path` resolves the package on this device."""
        path = self.adb.package_path(PKG)
        if not path:
            raise PipelineError(
                f"package {PKG} is not installed on {self.adb.serial} "
                "(`pm path` returned nothing); install the debug APK first"
            )
        print(f"  installed: {PKG} -> {path}")

    def assert_foreground(self):
        """Fail loudly unless dumpsys shows our package as resumed activity."""
        for _ in range(FOREGROUND_TRIES):
            res = self.adb.shell("dumpsys", "activity", "activities")
            for line in (res.stdout or "").splitlines():
                if PKG in line and "resumedactivity" in line.lower():
                    print(f"  foreground: {line.strip()[:160]}")
                    return
            self.bounded_sleep(1.0, "foreground-poll")
        raise PipelineError(
            f"{PKG} is not the foreground/resumed activity on "
            f"{self.adb.serial} after launch; refusing to drive a "
            "screen that is not Shiina"
        )

    # -- pipeline ---------------------------------------------------------
    def launch(self):
        self.assert_installed()
        # A sleeping/locked device renders taps and captures meaningless:
        # wake the display and dismiss the keyguard first (bounded).
        self.adb.shell("input", "keyevent", "WAKEUP")
        self.bounded_sleep(1.0, "wake-settle")
        self.adb.shell("input", "keyevent", "82")  # KEYCODE_MENU: dismiss keyguard
        self.bounded_sleep(1.0, "keyguard-settle")
        self.adb.shell("am", "force-stop", PKG)
        self.adb.shell("am", "start", "-n", ACTIVITY)
        self.bounded_sleep(LAUNCH_SETTLE, "launch-settle")
        self.assert_foreground()
        # Onboarding may or may not be shown depending on prior state.
        self.tap_matching(
            lambda a: (a.get("text") or "").strip() == "Skip setup",
            tries=SKIP_TRIES, label="Skip setup",
        )

    def send_marker(self, marker):
        if not self.tap_composer():
            raise PipelineError("composer not found; texts: " + repr(self.texts(self.dump())[:20]))
        self.type_text(marker)
        # Sending with an empty draft is a silent no-op in the app, so
        # prove the text reached the field before tapping Send.
        root = self.dump()
        # Case-insensitive: the IME may autocapitalize the first letter
        # ("Deskcheck12897") — the text reached the field either way.
        if not any(marker.lower() in (a.get("text") or "").lower()
                   for a in self.nodes(root)):
            raise PipelineError(f"marker {marker!r} never reached the composer field")
        sent = self.tap_matching(
            lambda a: a.get("content-desc") in ("Send", "Send message"),
            tries=3, label="Send",
        )
        if not sent:
            # Last resort: Enter. (Multiline drafts would newline instead;
            # our marker is single-line, so this is safe here.)
            self.adb.shell("input", "keyevent", "66")
            self.bounded_sleep(TAP_SETTLE, "enter-settle")


def main(argv=None):
    parser = argparse.ArgumentParser(description="Shiina desk pipeline check (A45)")
    parser.add_argument("--device", help="adb serial (default: $SHIINA_ADB_DEVICE / $ANDROID_SERIAL / `adb devices` discovery of a single ready device; no built-in fallback serial)")
    parser.add_argument("--adb", default="adb", help="adb binary (default: adb on PATH)")
    parser.add_argument("--timeout", type=int, default=600,
                        help="overall pipeline deadline in seconds (default: 600)")
    parser.add_argument("--keep-open", action="store_true",
                        help="leave the app running at the end (default also leaves it; kept for symmetry)")
    args = parser.parse_args(argv)

    started_ms = int(time.time() * 1000)
    stamp = datetime.now().strftime("%Y%m%d-%H%M%S")
    marker = f"deskcheck{int(time.time()) % 100000:05d}"
    out_dir = os.path.join(VERIFY_DIR, f"shots-{stamp}")

    try:
        serial, source = resolve_device(explicit=args.device, adb=args.adb)
    except PipelineError as exc:
        # No built-in fallback serial: fail loudly (resolve_device's
        # message names the full resolution order) instead of silently
        # driving a guessed fixed-IP device.
        print(f"FAIL: no device resolved: {exc}")
        print("VERDICT: FAIL (no device resolved; no screenshots taken)")
        return 1
    print(f"device: {serial} (via {source}); marker: {marker}")
    adb = Adb(serial, adb=args.adb, cmd_timeout=CMD_TIMEOUT)
    desk = Desk(adb, out_dir, deadline_s=args.timeout)

    verdict = "FAIL"
    try:
        print(f"== stage 01 launch ==")
        desk.launch()
        desk.shot("01-launch")

        print(f"== stage 02 send marker ==")
        desk.send_marker(marker)
        desk.shot("02-sent")

        print(f"== stage 03 wait for reply to settle (max {UI_SETTLE_TIMEOUT}s) ==")
        desk.wait_settled("reply", timeout=UI_SETTLE_TIMEOUT)
        desk.shot("03-reply-settled")

        print(f"== stage 04 persisted record (max {STORE_TIMEOUT}s) ==")
        turn = desk.wait_persisted(marker, since_ms=started_ms)
        desk.shot("04-persisted-check")
        if turn:
            verdict = "PASS"
            print(f"persisted turn: runId={turn.get('runId')} atMs={turn.get('atMs')} "
                  f"outcome={turn.get('outcome')[:120]!r}")
        else:
            print("no completed persisted turn for marker "
                  f"{marker!r} in {STORE_REL} via run-as; "
                  "see screenshots and PIPELINE.md troubleshooting")
    except PipelineError as exc:
        print(f"FAIL: {exc}")
        try:
            desk.shot("99-failure")
        except Exception as shot_exc:
            # Verdict is already FAIL; the failed capture is reported,
            # never silently swallowed (and never masks the real error).
            print(f"failure screenshot unavailable: {shot_exc}")
    finally:
        print(f"VERDICT: {verdict} (screenshots: {out_dir})")
        if desk.shot_failures:
            print(f"WARNING: {desk.shot_failures} screenshot(s) unavailable "
                  f"(device screencap returned empty/bad output); UI text dumps "
                  f"saved as fallback evidence in {out_dir}. The verdict above "
                  f"rests on the persisted-record assertion.")
    return 0 if verdict == "PASS" else 1


if __name__ == "__main__":
    sys.exit(main())
