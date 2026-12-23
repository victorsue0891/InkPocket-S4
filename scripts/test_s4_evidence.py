import unittest

from s4_evidence import kernel, bluetooth


class EvidenceTest(unittest.TestCase):
    def test_logs_trimmed(self):
        source = """2026-12-22 17:03:26 SYSTEM_LAST_KMSG (compressed text)
[ 1234] list_del corruption. secret address
[ 1235]  __list_del_entry_valid+0xa8/0xb0
[ 1236] Kernel panic - not syncing: secret
        private"""
        self.assertEqual(kernel(source), ["2026-12-22 17:03:26", "list_del corruption",
                                          "__list_del_entry_valid+0xa8/0xb0", "Kernel panic - not syncing"])

    def test_separate_systemui(self):
        record = """2026-12-22 16:54:01 system_app_crash (text)
Process: com.android.systemui
NullPointerException: private
at com.android.systemui.statusbar.policy.BluetoothControllerImpl.onActiveDeviceChanged(BluetoothControllerImpl.java:368)"""
        self.assertEqual(bluetooth(record)[0]["line"], 368)
        self.assertNotIn("private", str(bluetooth(record)))
        self.assertFalse(bluetooth(record.replace("com.android.systemui", "other")))
