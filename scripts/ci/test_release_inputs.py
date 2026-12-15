"""Exercise both generators from outside the repo, without network access."""
import json
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

REPO = Path(__file__).resolve().parents[2]


class ReleaseInputs(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.repo = self.root / "repo"
        for pattern in ("scripts/make_release_*.py", "manifest/*.tsv", "research/zim_sizes.tsv", "research/hesperian_sizes.tsv",
                        "research/om_countries_*.json"):
            for src in REPO.glob(pattern):
                dst = self.repo / src.relative_to(REPO)
                dst.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(src, dst)
        self.candidates = self.repo / "manifest/candidates.tsv"
        self.sizes = self.repo / "research/zim_sizes.tsv"

    def generate(self, kind, error=None):
        # Stub mirror resolution in the child on every platform.
        code = """import runpy, subprocess, sys
from unittest.mock import patch
sys.argv.pop(0)
with patch('subprocess.run', return_value=subprocess.CompletedProcess([], 0, stdout='https://mirror.example.org/zim')):
    runpy.run_path(sys.argv[0], run_name='__main__')
"""
        args = ["dl", "spec.json"] if kind == "spec" else ["urls"]
        script = self.repo / "scripts" / f"make_release_{kind}.py"
        result = subprocess.run([sys.executable, "-I", "-c", code, script, *args],
                                cwd=self.root, capture_output=True, text=True)
        if error:
            self.assertNotEqual(result.returncode, 0)
            self.assertIn(error, result.stderr)
            self.assertNotIn("Traceback", result.stderr)
            self.assertFalse((self.root / args[-1]).exists())
        else:
            self.assertEqual(result.returncode, 0, result.stderr)

    def test_release_from_another_directory(self):
        with self.sizes.open("a") as f:
            f.write("\n")
        self.generate("spec")
        self.generate("urls")
        spec = json.loads((self.root / "spec.json").read_text(encoding="utf-8"))
        sizes = (self.root / "urls.sizes.tsv").read_text(encoding="utf-8").splitlines()
        hashes = {path: sha for path, _, sha in (line.split("\t") for line in sizes)}
        zims = [f["src"] for f in spec["files"] if f["src"].endswith(".zim")]
        self.assertTrue(zims)
        for path in zims:
            self.assertRegex(hashes[path], "^[0-9a-f]{64}$")
        planned = {f["src"] for f in spec["files"]} | {u["archive"] for u in spec["unpack"]}
        self.assertEqual(set(hashes), {name for name in planned if not name.endswith(".pmtiles")})
        shipped = (REPO / "android/app/src/test/resources/MANIFEST.tsv").read_text(encoding="utf-8")
        measured = {line.split("\t")[0]: line.split("\t")[1] for line in shipped.splitlines() if "/Hesperian/" in line}
        estimates = {name: n for name, n, _ in (line.split("\t") for line in sizes) if name.startswith("hesperian/")}
        self.assertEqual({f["dest"]: estimates[f["src"]] for f in spec["files"] if f["src"] in estimates}, measured)

    def test_cached_generation_does_not_contact_mirrors(self):
        self.generate("urls")
        before = (self.root / "urls").read_bytes()
        code = """import runpy, sys
from unittest.mock import patch
sys.argv.pop(0)
with patch('subprocess.run', side_effect=AssertionError("unexpected network call")):
    runpy.run_path(sys.argv[0], run_name='__main__')
"""
        subprocess.run([sys.executable, "-I", "-c", code, self.repo / "scripts/make_release_urls.py", "urls"],
                       cwd=self.root, check=True, capture_output=True)
        self.assertEqual((self.root / "urls").read_bytes(), before)

    def test_missing_chapter_size(self):
        (self.repo / "research/hesperian_sizes.tsv").write_text("")
        self.generate("urls", "missing size for hesperian/")

    def test_miniserve_assets_match_shipped_readers(self):
        self.generate("spec")
        self.generate("urls")
        spec = json.loads((self.root / "spec.json").read_text(encoding="utf-8"))
        downloads = (self.root / "urls.sizes.tsv").read_text(encoding="utf-8").splitlines()
        shipped = (REPO / "android/app/src/test/resources/MANIFEST.tsv").read_text(encoding="utf-8")
        readers = [f for f in spec["files"] if f["dest"].startswith("Shared-Readers/miniserve/")]
        self.assertEqual(len(readers), 5)
        for reader in readers:
            row = next(line for line in shipped.splitlines() if line.startswith(reader["dest"] + "\t"))
            self.assertIn(reader["src"] + "\t" + row.split("\t", 1)[1], downloads)

    def test_map_sprite_variants(self):
        self.generate("spec")
        for path in (self.root / "spec.json", REPO / "src/proto-spec.json"):
            spec = json.loads(path.read_text(encoding="utf-8"))
            sprites = {f["src"] for f in spec["dirs"] if f["src"].startswith("mapviewer/sprites/")}
            expected = {"mapviewer/sprites/v4/light" + suffix for suffix in (".json", ".png", "@2x.json", "@2x.png")}
            self.assertEqual(sprites, expected)

    def test_missing_zim_checksum(self):
        self.sizes.write_text("")
        self.generate("urls", "missing checksum")

    def test_unknown_download(self):
        with self.candidates.open("a", encoding="utf-8") as f:
            f.write("\nunknown\tmodule\tcore\tNew\thttps://example.org/new\t1\t1\tmeasured\t\tany\tnew.pdf\t\n")
        self.generate("urls", "no download rule for 'unknown'")

    def test_invalid_book_title(self):
        data = self.candidates.read_text(encoding="utf-8")
        self.candidates.write_text(data.replace("OpenStax: ", "OpenStax ", 1), encoding="utf-8")
        self.generate("spec", "expected 'OpenStax: Title'")


if __name__ == "__main__":
    unittest.main()
