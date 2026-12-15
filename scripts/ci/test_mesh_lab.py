"""Behaviour of the in-memory encounter and relay lab. No network or hardware fixtures."""
from dataclasses import replace
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import Mock

SCRIPT = Path(__file__).resolve().parents[1] / "mesh_lab.py"
spec = importlib.util.spec_from_file_location("mesh_lab", SCRIPT)
lab = importlib.util.module_from_spec(spec)
spec.loader.exec_module(lab)


class MeshLab(unittest.TestCase):
    def setUp(self):
        self.book = lab.fixtures()["algebra p.12"]
        self.rng = Mock()
        self.rng.random.return_value = 0  # earliest possible arrival on each lossless link

    def test_discovery_is_opt_in_and_distinct_from_notes(self):
        self.assertEqual(lab.beacon(7), b"")
        data = lab.beacon(7, advertise=True)
        self.assertIsNone(lab.discover(data))
        self.assertEqual(lab.discover(data, scan=True), 7)
        for invalid in (b"", data[:-1], b"\xff" + data[1:], self.book.encode()):
            self.assertIsNone(lab.discover(invalid, scan=True))
        with self.assertRaises(ValueError):
            lab.Note.decode(data)

    def test_scan_window_must_overlap_a_surviving_beacon(self):
        self.assertIsNone(lab.encounter(self.rng, scan_ms=5000))
        self.assertIsNone(lab.encounter(self.rng, advertise=True))
        self.rng.random.assert_not_called()
        self.rng.random.side_effect = [0.5, 0.5, 0.01, 0.9]
        self.assertIsNone(lab.encounter(self.rng, advertise=True, scan_ms=1000))
        # First at 1000 ms is lost, next at 3000 ms succeeds.
        self.assertEqual(lab.encounter(self.rng, advertise=True, scan_ms=3001), 3000)

    def test_reference_points_to_the_manifest_without_carrying_a_path(self):
        digest, page = lab.REFERENCE.unpack(self.book.body)
        self.assertEqual(page, 12)
        self.assertIn(f"/Elementary-Algebra-2e.pdf\t56728705\t{digest.hex()}\n",
                      lab.MANIFEST.read_text(encoding="utf-8"))
        for note in lab.fixtures().values():
            data = note.encode()
            self.assertLessEqual(len(data), lab.MAX_BYTES)
            self.assertNotIn(b"Algebra", data)
            self.assertEqual(lab.Note.decode(data), note)

    def test_rejects_unbounded_or_unknown_records(self):
        book = self.book.encode()
        offer = lab.fixtures()["offer study space"].encode()
        for data in (book[:-1], b"\xff" + book[1:], book + bytes(100), offer[:-1] + b"\xff",
                     offer + b"personal details", offer[:1] + b"\xff" + offer[2:]):
            with self.subTest(data=data), self.assertRaises(ValueError):
                lab.Note.decode(data)
        for options in (dict(hops=0), dict(hops=4), dict(deadline_ms=0), dict(deadline_ms=6001)):
            with self.subTest(options=options), self.assertRaises(ValueError):
                replace(self.book, **options)

    def test_no_implicit_sender_listener_or_relay(self):
        for opts in ({}, {"send": True}, {"receive": True}):
            self.assertEqual(lab.trial(self.book, lab.DIRECT, self.rng, **opts), (None, 0, 0))
        self.assertEqual(lab.trial(self.book, lab.ONE_RELAY, self.rng, send=True, receive=True),
                         (None, 0, 0))
        self.rng.random.assert_not_called()

    def test_hop_limit_and_expiry_do_not_reset_on_forwarding(self):
        def run(**budgets):
            return lab.trial(replace(self.book, **budgets), lab.TWO_RELAYS, self.rng,
                             send=True, receive=True, relays=(1, 2), loss=0)

        self.assertEqual(run(hops=2), (None, 2, 0))
        self.assertEqual(run(deadline_ms=3000), (None, 3, 0))
        self.assertEqual(run(deadline_ms=3001), (3000, 3, 0))

    def test_duplicate_paths_and_a_loop_do_not_rebroadcast(self):
        # Both branches reach relay 3; it must forward once. Its echo to 0 must stop there.
        graph = ((1, 2), (3,), (3,), (0, 4), ())
        outcome = lab.trial(self.book, graph, self.rng, send=True, receive=True,
                            relays=(1, 2, 3), loss=0)
        self.assertEqual(outcome, (3000, 6, 2))

    def test_loss_and_delivery_percentiles(self):
        lost = lab.simulate(self.book, lab.TWO_RELAYS, 9, 10, relays=(1, 2), loss=1)
        self.assertEqual(lost, (0, 10, 0, None, None))
        params = dict(seed=9, trials=3000, relays=(1, 2), loss=0.10)
        result = lab.simulate(self.book, lab.TWO_RELAYS, **params)
        self.assertEqual(result, lab.simulate(self.book, lab.TWO_RELAYS, **params))
        delivered, _, _, median, p95 = result
        self.assertAlmostEqual(delivered / 3000, 0.9 ** 3, delta=0.03)
        self.assertTrue(3000 <= median <= p95 < 6000)
        redundant = lab.simulate(self.book, lab.DIAMOND, **params)
        self.assertAlmostEqual(redundant[0] / 3000, 1 - (1 - 0.9 ** 2) ** 2, delta=0.02)


if __name__ == "__main__":
    unittest.main()
