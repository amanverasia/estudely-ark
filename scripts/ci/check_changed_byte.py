"""Check both detection and recovery on a disposable, signed CI pack."""
import os
from pathlib import Path
import subprocess
import sys

pack = Path(sys.argv[1]).resolve()
command = (["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", "Verify.ps1"]
           if os.name == "nt" else ["sh", "Verify.sh"])


def verify(code, message):
    result = subprocess.run(command, cwd=pack, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)
    if result.returncode != code or message.encode("ascii") not in result.stdout.splitlines():
        sys.stdout.buffer.write(result.stdout)
        raise SystemExit(f"Expected exit {code} and {message!r}, got exit {result.returncode}")


# This generated file is small and never hardlinked to the downloads cache.
victim = pack / "START-HERE.html"
original = victim.read_bytes()
changed = bytearray(original)
changed[0] ^= 1
try:
    victim.write_bytes(changed)
    verify(1, f"DAMAGED OR CHANGED: {victim.name}")
finally:
    victim.write_bytes(original)
verify(0, "RESULT: The listed files present are undamaged.")
print("Verifier identified the changed file and accepted the restored pack.")
