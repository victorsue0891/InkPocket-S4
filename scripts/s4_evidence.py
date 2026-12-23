"""Collect an S4 boot snapshot without clearing Android logs or saving full crash dumps."""
import argparse
from datetime import datetime
import json
from pathlib import Path
import re
import subprocess
import time

import s4


def kernel(text):
    lines = []
    for line in text.splitlines():
        event = re.match(r"^([0-9\- :]{19}) SYSTEM_LAST_KMSG\b", line)
        frame = re.search(r"\]\s+(?:(?:pc|lr) : )?([a-zA-Z_][\w.]*\+0x[\da-f]+/0x[\da-f]+)", line)
        if event:
            lines.append(event[1])
        elif frame:
            lines.append(frame[1])
        else:
            for token in ("Kernel panic - not syncing", "Internal error: Oops", "list_del corruption",
                          "Unable to handle kernel", "Bad page state", "watchdog: BUG"):
                if token in line:
                    lines.append(token)
                    break
    return lines[-240:]


def bluetooth(text):
    hits = []
    for record in re.split(r"(?m)^(?=\d{4}-\d\d-\d\d .* system_app_crash)", text):
        date = re.match(r"([0-9\- :]{19}) system_app_crash", record)
        site = re.search(r"BluetoothControllerImpl\.onActiveDeviceChanged\(BluetoothControllerImpl\.java:(\d+)\)", record)
        if date and site and "com.android.systemui" in record and "NullPointerException" in record:
            hits.append(dict(time=date[1], method="BluetoothControllerImpl.onActiveDeviceChanged", line=int(site[1])))
    return hits


def capture(shell, count):
    def command(*args):
        return shell(*args, timeout=30).strip()
    state = {
        "observed": datetime.now().astimezone().isoformat(timespec="seconds"),
        "firmware": command("getprop", "ro.build.display.id"),
        "boot_count": count,
        "reason": command("getprop", "sys.boot.reason"),
        "history": command("getprop", "persist.sys.boot.reason.history").splitlines()[:10],
        "uptime_seconds": float(command("cat", "/proc/uptime").split()[0]),
        "battery": re.findall(r"(?m)^ +((?:level|USB powered|AC powered|Wireless powered): (?:\d+|true|false))",
                              command("dumpsys", "battery")),
        "display": re.findall(r"mWakefulness=(\w+)", command("dumpsys", "power"))[:1]
    }
    for tag, parse in (("SYSTEM_LAST_KMSG", kernel), ("system_app_crash", bluetooth)):
        try:
            state[tag] = parse(command("dumpsys", "dropbox", "--print", tag))
        except (subprocess.SubprocessError, UnicodeError):
            state[tag] = None
    return state


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial")
    parser.add_argument("--out", type=Path, default=Path("s4-evidence"))
    parser.add_argument("--watch", type=int, metavar="SECONDS", help="check boot count, minimum 300 s")
    args = parser.parse_args()
    if args.watch is not None and args.watch < 300:
        parser.error("Please allow 300 seconds or longer between boot checks.")
    shell = s4.connect(args.serial)
    previous = None
    while True:
        try:
            count = int(shell("settings", "get", "global", "boot_count", timeout=15))
            if count != previous:
                report = capture(shell, count)
                args.out.mkdir(parents=True, exist_ok=True)
                path = args.out / (datetime.now().strftime("%Y%m%d-%H%M%S-%f") + ".json")
                with path.open("x", encoding="utf-8") as out:
                    json.dump(report, out, indent=2)
                print(path, flush=True)
                previous = count
        except (subprocess.SubprocessError, ValueError):
            if args.watch is None:
                raise
            print("Device unavailable. Will retry on next check.", flush=True)
        if args.watch is None:
            break
        time.sleep(args.watch)


if __name__ == "__main__":
    main()
