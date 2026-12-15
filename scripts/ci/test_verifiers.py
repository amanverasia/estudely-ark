"""Exercise signed partial packs using the current platform's desktop verifier."""
import hashlib
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]


class VerifyTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        tmp = tempfile.TemporaryDirectory()
        cls.addClassCleanup(tmp.cleanup)
        cls.key = Path(tmp.name) / "key"
        subprocess.run(["ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-f", cls.key], check=True)

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.pack = Path(tmp.name)
        script = "Verify.ps1" if os.name == "nt" else "Verify.sh"
        shutil.copy(ROOT / "src" / "pack-root" / script, self.pack)
        self.command = (["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", script]
                        if os.name == "nt" else ["sh", script])
        (self.pack / "KEYS").mkdir()
        pub = self.key.with_suffix(".pub").read_text().split()
        (self.pack / "KEYS/allowed_signers").write_text(
            f'estudely-ark-release namespaces="estudely-ark" {pub[0]} {pub[1]}\n', encoding="ascii")

    def verify(self, rows, status, message):
        manifest = self.pack / "MANIFEST.tsv"
        manifest.write_bytes(("# path\tbytes\tsha256\n" + rows).encode())
        subprocess.run(["ssh-keygen", "-q", "-Y", "sign", "-f", self.key, "-n", "estudely-ark", manifest],
                       check=True)
        result = subprocess.run(self.command, cwd=self.pack, capture_output=True, text=True)
        self.assertEqual(result.returncode, status, result.stdout + result.stderr)
        self.assertIn(message, result.stdout)
        self.assertNotIn("this copy is genuine", result.stdout)
        expected = subprocess.check_output(["ssh-keygen", "-lf", self.key.with_suffix(".pub")], text=True).split()[1]
        self.assertIn(expected, result.stdout)
        return result.stdout

    def test_header_only(self):
        self.verify("", 1, "No listed files")

    def test_all_missing(self):
        self.verify(f"missing\t1\t{hashlib.sha256(b'x').hexdigest()}\n", 1, "No listed files")

    def test_size_mismatch_with_matching_hash(self):
        (self.pack / "book").write_bytes(b"x")
        self.verify(f"book\t2\t{hashlib.sha256(b'x').hexdigest()}\n", 1, "DAMAGED OR CHANGED: book")

    def test_clean_partial_pack(self):
        script = "Verify.ps1" if os.name == "nt" else "Verify.sh"
        data = (self.pack / script).read_bytes()
        sha = hashlib.sha256(data).hexdigest()
        output = self.verify(f"{script}\t{len(data)}\t{sha}\nmissing\t1\t{sha}\nExtras/book\t1\t{sha}\n",
                             0, "The listed files present are undamaged.")
        self.assertIn("MISSING (check your selection): missing", output)
        self.assertIn("Not downloaded: 1", output)
        self.assertIn("Signature: GOOD", output)
        self.assertIn("Authenticity:", output)

    def test_parallel_checks_with_spaces_and_one_bad_hash(self):
        rows = []
        for i in range(13):
            name = f"Reader's book [{i}].txt"
            data = bytes([i])
            (self.pack / name).write_bytes(b"x" if i == 6 else data)
            rows.append(f"{name}\t1\t{hashlib.sha256(data).hexdigest()}\n")
        output = self.verify("".join(rows), 1, "DAMAGED OR CHANGED: Reader's book [6].txt")
        self.assertIn("Files OK: 12   Damaged/changed: 1", output)

    def test_partial_with_extra_file(self):
        (self.pack / "book").write_bytes(b"x")
        (self.pack / "other file").write_bytes(b"y")
        sha = hashlib.sha256(b"x").hexdigest()
        self.verify(f"book\t1\t{sha}\nmissing\t1\t{sha}\n", 0, "UNLISTED: other file")


if __name__ == "__main__":
    unittest.main()
