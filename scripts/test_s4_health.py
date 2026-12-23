import json
import tempfile
from pathlib import Path
import unittest
from unittest.mock import Mock, patch

import s4_health as h


def fixture():
    return {
        "user": "0", "device": ["XTEINK", "S4", h.FIRMWARE],
        "noril": True, "missing_clock": True, "no_cast_adapter": True,
        "settings": {**dict.fromkeys(h.KEYS, "1"), h.STRESS: "0"},
    }


class HealthTest(unittest.TestCase):
    def test_unverified_hardware_protected(self):
        state = fixture()
        state.update(noril=False, missing_clock=False, no_cast_adapter=False)
        state["settings"][h.STRESS] = None
        self.assertEqual(h.planned(state), {})
        for key, new in [("device", ["XTEINK", "S4", "different"]), ("user", "1")]:
            with self.assertRaises(ValueError):
                h.planned(dict(state, **{key: new}))

    def test_only_expected_values(self):
        state = fixture()
        self.assertEqual(len(h.planned(state)), 7)
        for key in list(state["settings"]):
            state["settings"][key] = "null"
        self.assertFalse(h.planned(state))

    def test_restore_uses_allowlist_and_checks_device(self):
        shell = Mock(target="exampleA")
        state = fixture()
        current = state["settings"].copy()

        def edit(_, key, old, new):
            self.assertEqual(current[key], old)
            current[key] = new

        with tempfile.TemporaryDirectory() as folder, patch.object(h, "set_checked", side_effect=edit), \
                patch.object(h, "value", side_effect=lambda _, k: current[k]):
            path = Path(folder) / "before.json"
            h.apply(shell, state, path)
            self.assertEqual(current[h.STRESS], "3")
            with self.assertRaises(FileExistsError):
                h.apply(shell, state, path)
            with self.assertRaises(ValueError):
                h.restore(Mock(target="exampleB"), state, path)
            saved = json.loads(path.read_text())
            saved["settings"]["unrelated"] = "1"
            path.write_text(json.dumps(saved))
            current["mobile_data"] = "null"
            h.restore(shell, state, path)
            self.assertEqual(current, dict(state["settings"], mobile_data="null"))

    def test_verification_failure(self):
        with patch.object(h, "value", return_value="1"):
            with self.assertRaises(ValueError):
                h.set_checked(Mock(), "mobile_data", "1", "0")

    def test_persistent_process_is_not_an_enabled_receiver(self):
        replies = ["system 956 " + h.STRESS, "(nothing)",
                   "No receivers found", h.STRESS + "/.RebootReceiver",
                   "No receivers found", h.STRESS + "/.MountReceiver\n" + h.STRESS + "/.RecoveryReceiver"]
        with patch.object(h, "run", side_effect=replies):
            status = h.stress_runtime(None)
        self.assertTrue(status["process_present"])
        self.assertEqual(status["service_count"], 0)
        self.assertEqual(status["boot_completed_enabled"], 0)
        self.assertEqual(status["boot_completed_including_disabled"], 1)
        self.assertEqual(status["media_mounted_enabled"], 0)
        self.assertEqual(status["media_mounted_including_disabled"], 2)

    def test_evidence_does_not_copy_all_log_lines(self):
        with patch.object(h, "run", return_value="private user data\n[1.5] Kernel panic - test\n"):
            text = h.evidence(None)
            self.assertNotIn("private", text)
            self.assertIn("Kernel panic", text)
