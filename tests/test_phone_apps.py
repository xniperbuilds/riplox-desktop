"""Our Google Play apps: shown once, openable, and never over another window.

/api/open-url refuses anything not on its allowlist and a refused button does
nothing visible, so each address is checked against the list it has to be on.

    python tests/test_phone_apps.py
"""
import json
import os
import shutil
import sys
import tempfile
from pathlib import Path

SANDBOX = Path(tempfile.mkdtemp(prefix="riplox-phone-"))
os.environ["LOCALAPPDATA"] = str(SANDBOX)
SRC = Path(__file__).resolve().parent.parent / "src"
sys.path.insert(0, str(SRC))

import engine                                               # noqa: E402

assert str(SANDBOX) in str(engine.data_dir()), "sandbox not in effect - stop"

import app                                                  # noqa: E402

PASS, FAIL = [], []
CLIENT = app.app.test_client()
HEAD = {"X-Riplox-Token": app.TOKEN}


def check(name, ok, detail=""):
    (PASS if ok else FAIL).append(name)
    print("  %s  %s%s" % ("PASS" if ok else "FAIL", name,
                          (" | " + str(detail)) if detail else ""))


print("\n-- every address can be opened, and nothing else on Play can --------")
opened = []
app.webbrowser.open = opened.append
for entry in engine.PLAY_APPS:
    got = CLIENT.post("/api/open-url", json={"url": entry["url"]}, headers=HEAD)
    check(entry["name"] + " opens", got.status_code == 200
          and opened[-1:] == [entry["url"]], got.status_code)
    check(entry["name"] + " has its icon", (SRC / "static" / entry["icon"]).exists())
got = CLIENT.post("/api/open-url", headers=HEAD, json={
    "url": "https://play.google.com/store/apps/details?id=somebody.else"})
check("another Play address is refused", got.status_code == 400, got.status_code)

print("\n-- the page carries them --------------------------------------------")
page = CLIENT.get("/").get_data(as_text=True)
for entry in engine.PLAY_APPS:
    check(entry["name"] + " is on the first screen and in the window",
          page.count('data-play="%s"' % entry["url"]) == 2)
check("one QR code each", page.count('aria-label="QR code for') == 2
      and all(a["svg"].startswith("<svg") for a in app.play_apps()))

print("\n-- a code that cannot be drawn does not stop the app opening --------")
real = app.sharing.qr_svg


def broken(*_a, **_k):
    raise RuntimeError("no segno")


app.sharing.qr_svg = broken
check("the page still loads", CLIENT.get("/").status_code == 200)
app.sharing.qr_svg = real

print("\n-- shown once -------------------------------------------------------")
if engine.settings_file().exists():
    engine.settings_file().unlink()
check("a new install has not seen it",
      engine.load_settings()["phone_apps_shown"] is False)
engine.settings_file().write_text(json.dumps(
    {"download_dir": str(SANDBOX), "first_run_done": True}), encoding="utf-8")
check("neither has somebody upgrading",
      engine.load_settings()["phone_apps_shown"] is False)
CLIENT.post("/api/settings", json={"phone_apps_shown": True}, headers=HEAD)
check("once shown, it is remembered",
      engine.load_settings()["phone_apps_shown"] is True)

print("\n" + "=" * 68)
print("  %d passed, %d failed" % (len(PASS), len(FAIL)))
for name in FAIL:
    print("   FAILED: " + name)
print("=" * 68)
shutil.rmtree(SANDBOX, ignore_errors=True)
sys.exit(1 if FAIL else 0)
