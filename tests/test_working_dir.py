"""
Riplox moves its working directory to the data folder before any engine runs.

yt-dlp writes a temp file into its working directory when it tests a format,
and every engine run inherits Riplox's. Started from the Start-menu shortcut
that was the install folder; under Program Files it is not writable, and some
TikTok downloads failed with "Permission denied: C:\\Program Files\\Riplox\\
tmpXXXX.tmp" (5-Nov-2026, 1.8.0).

The behaviour half: an engine-style child started after main()'s chdir writes
its temp file in the data folder, not in a read-only start folder.
"""
import os
import re
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
passed = failed = 0


def check(name, ok, detail=""):
    global passed, failed
    if ok:
        passed += 1
    else:
        failed += 1
        print("FAIL ", name, detail)


src = (ROOT / "src" / "app.py").read_text(encoding="utf-8")
main = src[src.index("def main() -> None:"):]
chdir = main.find("os.chdir(engine.data_dir())")
check("main() moves to the data folder", chdir != -1)
for later in ("manager.restore()", "sharing.start()", "watch.start()",
              "dropfolder.start()", "serve(port)"):
    at = main.find(later)
    check(f"... before {later}", chdir != -1 and at != -1 and chdir < at)
check("... and a failure to move cannot stop the start",
      re.search(r"try:\s*\n\s*os\.chdir\(engine\.data_dir\(\)\)\s*\n\s*except OSError:", main) is not None)

# Behaviour: a child that does what yt-dlp's format test does
# (NamedTemporaryFile with dir=".") lands in whatever cwd it inherited.
with tempfile.TemporaryDirectory() as data:
    probe = ("import tempfile, os\n"
             "f = tempfile.NamedTemporaryFile(suffix='.tmp', dir='.', delete=False)\n"
             "print(os.path.dirname(os.path.abspath(f.name))); f.close(); os.remove(f.name)\n")
    here = os.getcwd()
    try:
        os.chdir(data)          # what main() now does
        out = subprocess.run([sys.executable, "-c", probe], capture_output=True,
                             text=True).stdout.strip()
    finally:
        os.chdir(here)
    check("an engine child writes its temp file in the folder Riplox moved to",
          os.path.normcase(out) == os.path.normcase(os.path.realpath(data)), out)

print(f"{passed} passed, {failed} failed")
sys.exit(1 if failed else 0)
