"""S4 diagnostics and narrowly scoped, reversible settings cleanup. Read-only by default."""
import argparse
import hashlib
import json
import secrets
from pathlib import Path
import re
import subprocess
import sys

import s4

FIRMWARE = "WT4S1CN20261211"
STRESS = "com.cghs.stresstest"
CLOCK = "com.google.android.deskclock"
MOBILE = ("mobile_data_always_on", "data_roaming", "mobile_data")
KEYS = {k: "global" for k in (*MOBILE, "wifi_display_on")}
KEYS.update(screensaver_enabled="secure", screensaver_activate_on_dock="secure")


def run(shell, *args):
    return shell(*args, timeout=20).strip()


def stress_state(shell):
    text = run(shell, "dumpsys", "package", STRESS)
    m = re.search(r"User 0: [^\n]*\benabled=(\d+)", text)
    if "codePath=/system/priv-app/StressTest" not in text or not m:
        return None
    return m[1]


def value(shell, key):
    if key == STRESS:
        return stress_state(shell)
    return run(shell, "settings", "get", KEYS[key], key)


def stress_runtime(shell):
    """An OEM persistent process can exist even when its receivers are disabled."""
    procs = run(shell, "ps", "-A").splitlines()
    services = run(shell, "dumpsys", "activity", "services", STRESS)
    result = {
        "process_present": any(line.split()[-1:] == [STRESS] for line in procs),
        "service_count": sum("* ServiceRecord{" in line and STRESS in line
                             for line in services.splitlines()),
    }
    for action, data in [("BOOT_COMPLETED", []), ("MEDIA_MOUNTED", ["-d", "file:///storage/"])]:
        args = ["-a", "android.intent.action." + action, *data, "-p", STRESS]
        for which, flags in [("enabled", []), ("including_disabled", ["--query-flags", "512"])]:
            reply = run(shell, "cmd", "package", "query-receivers", "--brief", "--user", "0",
                        *flags, *args)
            count = sum(line.strip().startswith(STRESS + "/") for line in reply.splitlines())
            result[action.lower() + "_" + which] = count if count or "No receivers found" in reply else None
    return result


def inspect(shell):
    get = lambda k: run(shell, "getprop", k)
    settings = {key: value(shell, key) for key in (*KEYS, STRESS)}
    features = run(shell, "pm", "list", "features")
    packages = run(shell, "pm", "list", "packages").splitlines()
    display = run(shell, "dumpsys", "display")
    dreams = run(shell, "dumpsys", "dreams")
    return {
        "device": [get("ro.product.manufacturer"), get("ro.product.model"), get("ro.build.display.id")],
        "user": run(shell, "am", "get-current-user"),
        "noril": get("ro.radio.noril") == "true" and "android.hardware.telephony" not in features,
        "missing_clock": "package:android" in packages and "package:" + CLOCK not in packages and
            run(shell, "settings", "get", "secure", "screensaver_components").startswith(CLOCK + "/")
            and "mCurrentDreamName=null" in dreams,
        "no_cast_adapter": "LocalDisplayAdapter" in display and "WifiDisplayAdapter" not in display
            and "mWifiDisplayScanRequestCount=0" in display,
        "home": run(shell, "cmd", "package", "resolve-activity", "--brief", *s4.HOME).splitlines()[-1],
        "boot_count": run(shell, "settings", "get", "global", "boot_count"),
        "boot_reason": get("sys.boot.reason"),
        "stress_runtime": stress_runtime(shell),
        "settings": settings
    }


def planned(info):
    if info["device"] != ["XTEINK", "S4", FIRMWARE] or info["user"] != "0":
        raise ValueError("Unknown firmware or user. Read-only.")
    old = info["settings"]
    keys = list(MOBILE) if info["noril"] else []
    if info["missing_clock"]:
        keys += ["screensaver_enabled", "screensaver_activate_on_dock"]
    if info["no_cast_adapter"]:
        keys.append("wifi_display_on")
    changes = {key: ("1", "0") for key in keys if old.get(key) == "1"}
    if old.get(STRESS) == "0":
        changes[STRESS] = ("0", "3")
    return changes


def set_checked(shell, key, expected, new):
    if value(shell, key) != expected:
        raise ValueError("Unexpected state for " + key)
    if key == STRESS:
        cmd = {"0": "default-state", "3": "disable-user"}[new]
        run(shell, "pm", cmd, "--user", "0", STRESS)
    else:
        run(shell, "settings", "put", KEYS[key], key, new)
    if value(shell, key) != new:
        raise ValueError("Verification failed for " + key)
    print(key, expected, "->", new)


def apply(shell, before, path):
    changes = planned(before)
    before = before.copy()
    before["salt"] = secrets.token_hex(16)
    before["device_check"] = hashlib.sha256((before["salt"] + shell.target).encode()).hexdigest()
    with path.open("x", encoding="utf8") as file:
        json.dump(before, file, indent=2)
    for key, (old, new) in changes.items():
        set_checked(shell, key, old, new)


def restore(shell, now, path):
    before = json.loads(path.read_text(encoding="utf8"))
    if before["device_check"] != hashlib.sha256((before["salt"] + shell.target).encode()).hexdigest():
        raise ValueError("Wrong device.")
    if any(before[k] != now[k] for k in ("device", "user")):
        raise ValueError("Firmware or user changed.")
    for key, (old, new) in reversed(list(planned(before).items())):
        if value(shell, key) == new:
            set_checked(shell, key, new, old)


def evidence(shell):
    # Keep summaries, not device identifiers, addresses, register dumps or unrelated logs.
    lines = []
    for tag, pattern in [
        ("SYSTEM_LAST_KMSG", r"^20\d\d-|^Last boot reason:|Kernel panic -|Internal error:|pc : |lr : |Not tainted|Hardware name:|  (?:psci_|cpu_suspend|arm_cpuidle|arm_enter_idle_state|cpuidle_enter|call_cpuidle|do_idle|cpu_startup_entry|secondary_start_kernel)"),
        ("SYSTEM_TOMBSTONE", r"^20\d\d-|name: memtrack@|FORTIFY: readdir: null DIR|memtrack\.rk3326\.so \(find_dir")
    ]:
        for line in run(shell, "dumpsys", "dropbox", "--print", tag).splitlines():
            if re.search(pattern, line):
                lines.append(line)
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--apply", type=Path, metavar="NEW_BACKUP_JSON")
    mode.add_argument("--restore", type=Path, metavar="BACKUP_JSON")
    mode.add_argument("--evidence", action="store_true")
    args = parser.parse_args()
    shell = s4.connect()
    if args.evidence:
        print(evidence(shell))
        return
    info = inspect(shell)
    if args.apply:
        apply(shell, info, args.apply)
    elif args.restore:
        restore(shell, info, args.restore)
    else:
        print(json.dumps(info, indent=2))


if __name__ == "__main__":
    try:
        main()
    except (KeyError, TypeError, ValueError, OSError, subprocess.SubprocessError) as exc:
        print("Stopped:", str(exc) if isinstance(exc, ValueError) else type(exc).__name__, file=sys.stderr)
        sys.exit(1)
