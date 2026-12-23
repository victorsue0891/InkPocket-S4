import unittest
from unittest.mock import patch
import s4


class GuardTest(unittest.TestCase):
    def test_no_shell(self):
        for devices in ("", "only\tunauthorized", "one\tdevice\ntwo\tdevice", "only\toffline"):
            with self.subTest(devices=devices), patch("s4.run", return_value="List of devices attached\n" + devices) as run:
                with self.assertRaises(ValueError):
                    s4.connect()
                run.assert_called_once_with("devices")

    def test_specific(self):
        self.assertEqual("two", s4.select("List of devices attached\none\tdevice\ntwo\tdevice", "two"))

    def test_wrong_model(self):
        with patch("s4.run", side_effect=["List of devices attached\none\tdevice", "Other"]) as run:
            with self.assertRaises(ValueError):
                s4.connect()
            self.assertEqual(2, run.call_count)


if __name__ == "__main__":
    unittest.main()
