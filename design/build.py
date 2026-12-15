"""Regenerate the Android design gallery and both interactive alternatives."""
from pathlib import Path
import re
import subprocess
import sys

root = Path(__file__).resolve().parent
subprocess.run([sys.executable, "-I", root / "ark-mockups/build-gallery.py"], check=True)
for folder in ("ark-alternative", "ark-refined"):
    target = root / folder
    page = (target / "index.html").read_text(encoding="utf-8")
    show_all = '<script>document.getElementById("all").click()</script>'
    (target / "overview.html").write_text(page.replace("</body>", show_all + "</body>"), encoding="utf-8")

for page in root.rglob("*.html"):
    fonts = re.findall(r"url\(([^)]+\.woff2)\)", page.read_text(encoding="utf-8"))
    if not fonts or not all((page.parent / name).is_file() for name in fonts):
        sys.exit(f"Missing local fonts in {page}")
