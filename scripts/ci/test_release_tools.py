"""Check release preflights in temporary folders with no external services."""
from contextlib import redirect_stderr, redirect_stdout
import hashlib
import importlib.util
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

SCRIPTS = Path(__file__).resolve().parents[1]


def load(name):
    spec = importlib.util.spec_from_file_location(name, SCRIPTS / (name + ".py"))
    module = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(module)
    return module


class ReleaseTools(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.pack = self.root / "pack"
        self.pack.mkdir()
        (self.pack / "book").write_bytes(b"book")

    def test_ci_cache_repairs_only_verified_files(self):
        subset = load("ci/fetch_subset")
        cache = self.root / "cache"
        cache.mkdir()
        (cache / "book").write_bytes(b"corrupt")
        entry = ("book", "https://example.org/book", hashlib.sha256(b"new").hexdigest())
        with patch.object(subset.subprocess, "run") as download, redirect_stdout(io.StringIO()):
            def respond(argv, **kwargs):
                argv[argv.index("-o") + 1].write_bytes(response)
            download.side_effect = respond
            response = b"bad"
            with self.assertRaisesRegex(ValueError, "CHECKSUM"):
                subset.fetch(entry, cache, self.pack)
            self.assertEqual((self.pack / "book").read_bytes(), b"book")
            response = b"new"
            subset.fetch(entry, cache, self.pack)
            self.assertEqual((self.pack / "book").read_bytes(), response)
            (self.pack / "book").unlink()
            subset.fetch(entry, cache, self.pack)
            self.assertEqual(download.call_count, 2)
            self.assertEqual((self.pack / "book").read_bytes(), response)

    def test_play_checks_before_opening_an_edit(self):
        play = load("play_upload")
        aab = self.root / "sample.aab"
        aab.touch()
        notes = self.root / "123.txt"
        with (patch.object(play, "validate_bundle", return_value=123),
              patch.object(play, "changelog", return_value=notes),
              patch.object(play, "service", side_effect=AssertionError("unexpected Play request"))):
            with self.assertRaisesRegex(SystemExit, "cannot read changelog"):
                play.main([str(aab)])
            for text, message in [("  ", "empty changelog"), ("x" * 501, "Play allows 500")]:
                notes.write_text(text)
                with self.assertRaisesRegex(SystemExit, message):
                    play.main([str(aab)])
            notes.write_text("Release notes")
            with redirect_stdout(io.StringIO()) as output:
                play.main([str(aab), "--dry-run"])
            self.assertIn("versionCode 123", output.getvalue())

    def test_custom_notes_cannot_bypass_bundle_validation(self):
        play = load("play_upload")
        aab = self.root / "sample.aab"
        aab.touch()
        with patch.object(play, "validate_bundle", side_effect=SystemExit("invalid bundle")):
            with self.assertRaisesRegex(SystemExit, "invalid bundle"):
                play.main([str(aab), "--notes", str(self.pack / "book")])

    def test_archive_checks_sizes_before_hashing_then_rejects_wrong_digest(self):
        ia = load("ia_upload")
        meta = self.root / "meta.json"
        args = [str(self.pack), "example", "--verify-only", "--metadata-json", str(meta)]
        row = dict(name="pack/book", size="3", md5="0" * 32)
        with patch.object(ia, "md5_file", wraps=ia.md5_file) as digest, redirect_stdout(io.StringIO()), redirect_stderr(io.StringIO()):
            meta.write_text(json.dumps({"files": [row]}))
            self.assertEqual(ia.main(args), 1)
            digest.assert_not_called()
            row["size"] = "4"
            meta.write_text(json.dumps({"files": [row]}))
            self.assertEqual(ia.main(args), 1)
            digest.assert_called_once()
            row["md5"] = hashlib.md5(b"book").hexdigest()
            meta.write_text(json.dumps({"files": [row]}))
            self.assertEqual(ia.main(args), 0)

    def test_resumed_archive_upload_checks_a_matching_file_only_once(self):
        ia = load("ia_upload")
        row = dict(name="pack/book", size="4", md5=hashlib.md5(b"book").hexdigest())
        remote = dict(exists=True, metadata=dict(title="Example"), files=[row])
        with (patch.object(ia, "get_remote_state", return_value=remote),
              patch.object(ia, "md5_file", wraps=ia.md5_file) as digest,
              patch.object(ia, "put_file") as upload, redirect_stdout(io.StringIO())):
            self.assertEqual(ia.main([str(self.pack), "example", "--title", "Example", "--description", "test",
                                      "--verify-timeout", "0"]), 0)
            upload.assert_not_called()
            digest.assert_called_once()

    @unittest.skipIf(os.name == "nt", "POSIX release helpers")
    def test_head_size_uses_the_final_response(self):
        curl = self.root / "curl"
        curl.write_text('#!/bin/sh\nprintf "%s\\n" "$HEADERS"\n')
        curl.chmod(0o755)
        env = dict(os.environ, PATH=str(self.root) + os.pathsep + os.environ["PATH"])
        for value in ("", "invalid", "0", "345"):
            env["HEADERS"] = "HTTP/2 302\r\nContent-Length: 32\r\n\r\nHTTP/2 200\r\nContent-Length: " + value + "\r\n"
            result = subprocess.run(["sh", SCRIPTS / "head_size.sh", "url"], env=env, capture_output=True, text=True)
            self.assertEqual(result.returncode == 0, value.isdigit(), (value, result.stderr, result.stdout))
            self.assertEqual(result.stdout, f"url\t{value}\n" if value.isdigit() else "")

    @unittest.skipIf(os.name == "nt", "POSIX signing helper")
    def test_signing_dry_run_validates_rows_and_disk_before_output(self):
        key = self.root / "key"
        subprocess.run(["ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", key], check=True)
        sha = hashlib.sha256(b"book").hexdigest()
        for row, error in [(f"book\t4\t{sha}", ""), ("book\t4", "3 tab-separated"),
                           ("book\t4\txyz", "invalid sha256"), (f"book\t3\t{sha}", "size mismatch"),
                           (f"other\t4\t{sha}", "unlisted file")]:
            (self.pack / "MANIFEST.tsv").write_text(row + "\n")
            result = subprocess.run(["sh", SCRIPTS / "sign_manifest.sh", "--dry-run", key, self.pack],
                                    capture_output=True, text=True)
            self.assertEqual(result.returncode == 0, not error, result.stderr)
            if error:
                self.assertIn(error, result.stderr)
            self.assertFalse((self.pack / "KEYS").exists())
            self.assertFalse((self.pack / "MANIFEST.tsv.sig").exists())

    @unittest.skipUnless((SCRIPTS / "export_public.py").exists(), "only available in the source workspace")
    def test_export_scans_across_binary_chunks(self):
        exporter = load("export_public")
        marker = exporter.FORBIDDEN[0].encode("ascii")
        data = b"\xff" * (256 * 1024 - 2) + marker + b"\x00"
        bad = []
        exporter.export_member(Path("sample.bin"), io.BytesIO(data), None, bad)
        self.assertTrue(bad)

    @unittest.skipUnless(importlib.util.find_spec("libtorrent"), "requires pinned torrent tools")
    def test_hybrid_pads_have_unique_names(self):
        import libtorrent as lt
        for name in ("second", "third", "fourth"):
            (self.pack / name).write_bytes(b"size")
        out = self.root / "test.torrent"
        subprocess.run([sys.executable, "-I", SCRIPTS / "make_torrent.py", self.pack, out, "--test"],
                       check=True, capture_output=True)
        info = lt.bdecode(out.read_bytes())[b"info"]
        self.assertIn(b"file tree", info)
        paths = [tuple(f[b"path"]) for f in info[b"files"] if b"p" in f.get(b"attr", b"")]
        self.assertGreaterEqual(len(paths), 3)
        self.assertEqual(len(set(paths)), len(paths))


if __name__ == "__main__":
    unittest.main()
