"""Offline pack builder regression tests. Run with python3 -I scripts/ci/test_build_pack.py."""
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tarfile
import tempfile
import unittest
import zipfile

BUILDER = Path(__file__).resolve().parents[1] / "build_pack.py"


class PackTest(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.dl = self.root / "downloads"
        self.dl.mkdir()
        self.out = self.root / "pack"

    def build(self, *flags, **fields):
        spec = self.root / "spec.json"
        spec.write_text(json.dumps(dict(release="test", modules=[], catalogue=[]) | fields))
        return subprocess.run([sys.executable, "-I", BUILDER, *flags, spec, self.dl, self.out],
                              capture_output=True, text=True)

    def test_invalid_destinations(self):
        for fields in [
            {"generated": {"bad\tname": {}}},
            {"files": [{"src": "missing", "dest": "bad\nname", "optional": True}]},
            {"dirs": [{"src": "missing", "dest": "../outside", "optional": True}]},
            {"unpack": [{"archive": "missing", "dest": "bad\rname", "optional": True}]},
            {"modules": [{"id": "maps", "dir": "../outside", "title": "Maps"}]},
            {"generated": {"Book": {}, "book": {}}},
        ]:
            with self.subTest(fields=fields):
                result = self.build(**fields)
                self.assertNotEqual(result.returncode, 0)
                self.assertIn("destination in spec", result.stderr)
                self.assertFalse(self.out.exists())
                self.assertFalse((self.root / "outside").exists())

    def test_dry_run_checks_required_files_without_creating_output(self):
        fields = dict(files=[dict(src="book", dest="Books/a", optional=True)])
        self.assertEqual(self.build("--dry-run", **fields).returncode, 0)
        self.assertFalse(self.out.exists())
        self.assertIn("missing required", self.build("--strict", "--dry-run", **fields).stderr)
        self.assertFalse(self.out.exists())

    def test_invalid_zip_member_rolls_back_the_build(self):
        with zipfile.ZipFile(self.dl / "data.zip", "w") as z:
            z.writestr("root/book", b"book")
            z.writestr("root/../misplaced", b"x")
        result = self.build(unpack=[dict(archive="data.zip", dest="Data")])
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("unsafe path", result.stderr)
        self.assertFalse(self.out.exists())
        self.assertFalse(list(self.root.glob(".pack.tmp-*")))

    def test_tar_link_chain_becomes_real_files_and_hardlink_is_skipped(self):
        with tarfile.open(self.dl / "data.tgz", "w:gz") as t:
            for name, target, kind in [("first", "second", tarfile.SYMTYPE), ("second", "book", tarfile.SYMTYPE),
                                       ("hard", "root/book", tarfile.LNKTYPE)]:
                info = tarfile.TarInfo("root/" + name)
                info.type, info.linkname = kind, target
                t.addfile(info)
            info = tarfile.TarInfo("root/book")
            info.size = 4
            t.addfile(info, io.BytesIO(b"book"))
        result = self.build(unpack=[dict(archive="data.tgz", dest="Data")])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("skipped 1 unsupported tar member", result.stderr)
        folder = self.out / "Data"
        self.assertFalse((folder / "hard").exists())
        for name in ("first", "second"):
            self.assertEqual((folder / name).read_bytes(), b"book")
            self.assertFalse((folder / name).is_symlink())
            self.assertFalse((folder / name).samefile(folder / "book"))

    def test_template_values_are_literal(self):
        result = self.build(release="<demo> & __MODULES__",
                            modules=[dict(id="books", dir="Books", title="</script>__RELEASE__")])
        self.assertEqual(result.returncode, 0, result.stderr)
        page = (self.out / "START-HERE.html").read_text(encoding="utf-8")
        self.assertIn("Release &lt;demo&gt; &amp; __MODULES__.", page)
        self.assertIn(r"<\/script>__RELEASE__", page)

    def test_module_bytes_include_uncatalogued_files_and_hashes_match_the_build(self):
        (self.dl / "a").write_bytes(b"book")
        (self.dl / "b").write_bytes(b"index")
        entry = dict(module="books", title="A", description="", topics=[], open=[], paths=["Books/English"])
        result = self.build(files=[dict(src="a", dest="Books/English/a"), dict(src="b", dest="Books/index")],
                            catalogue=[entry, entry], modules=[dict(id="books", dir="Books", title="Books")])
        self.assertEqual(result.returncode, 0, result.stderr)
        page = (self.out / "START-HERE.html").read_text(encoding="utf-8")
        modules = json.loads(page.split("var MODULES = ")[1].split(";\n")[0])
        self.assertEqual(modules[0]["bytes"], 9)
        lines = (self.out / "MANIFEST.tsv").read_text(encoding="utf-8").splitlines()[1:]
        listed = []
        for line in lines:
            path, size, digest = line.split("\t")
            data = (self.out / path).read_bytes()
            self.assertEqual(int(size), len(data))
            self.assertEqual(digest, hashlib.sha256(data).hexdigest())
            listed.append(self.out / path)
        self.assertEqual(listed, sorted(p for p in self.out.rglob("*") if p.is_file() and p.name != "MANIFEST.tsv"))

    def test_archive_path_cannot_split_manifest_rows(self):
        with zipfile.ZipFile(self.dl / "data.zip", "w") as z:
            z.writestr("root/bad\tname", b"x")
        result = self.build(unpack=[dict(archive="data.zip", dest="Data")])
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("manifest path", result.stderr)
        self.assertFalse(self.out.exists())

    @unittest.skipIf(os.name == "nt", "Unix permission bits")
    def test_zip_modes(self):
        with zipfile.ZipFile(self.dl / "data.zip", "w") as z:
            for name, system, mode in [("run", 3, 0o104755), ("doc", 3, 0o100600), ("dos", 0, 0o777)]:
                info = zipfile.ZipInfo("root/" + name)
                info.create_system = system
                info.external_attr = mode << 16
                z.writestr(info, b"x")
        result = self.build(unpack=[dict(archive="data.zip", dest="Data")])
        self.assertEqual(result.returncode, 0, result.stderr)
        for name, mode in [("run", 0o755), ("doc", 0o644), ("dos", 0o644)]:
            self.assertEqual((self.out / "Data" / name).stat().st_mode & 0o7777, mode)

    def test_unsupported_tar_members_reported(self):
        with tarfile.open(self.dl / "data.tgz", "w:gz") as t:
            for name, kind in [("folder", tarfile.DIRTYPE), ("pipe", tarfile.FIFOTYPE)]:
                info = tarfile.TarInfo("root/" + name)
                info.type = kind
                t.addfile(info)
        result = self.build(unpack=[dict(archive="data.tgz", dest="Data")])
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("skipped 1 unsupported tar member", result.stderr)
        self.assertIn("data.tgz", result.stderr)


if __name__ == "__main__":
    unittest.main()
