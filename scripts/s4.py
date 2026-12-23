"""Read-only by default. With --import-books, copy new EPUB and TXT files to InkPocket's inbox."""
import argparse
import base64
import hashlib
from pathlib import Path
import re
import shlex
import subprocess
import sys

APP = "tw.inkpocket.s4"
INBOX = "/sdcard/Android/data/" + APP + "/files/Books/"
HOME = ["-a", "android.intent.action.MAIN", "-c", "android.intent.category.HOME"]


def run(*args, **kwargs):
    return subprocess.run(["adb", *args], check=True, capture_output=True, **kwargs).stdout.decode("utf8").strip()


def select(devices, serial=None):
    rows = [line.split()[:2] for line in devices.splitlines()[1:] if len(line.split()) >= 2]
    if serial:
        rows = [row for row in rows if row[0] == serial]
    if len(rows) != 1:
        raise ValueError("Need one connected device. Use --serial to select one.")
    target, state = rows[0]
    if state != "device":
        raise ValueError("Device unavailable: " + state)
    return target


def connect(serial=None):
    target = select(run("devices"), serial)

    def shell(*args, **kwargs):
        result = run("-s", target, "shell", "-T", *args, **kwargs)
        return result.replace(target, "[redacted]")

    if shell("getprop", "ro.product.model") != "S4":
        raise ValueError("Expected S4. Stopping.")
    shell.target = target
    return shell


def diagnose(shell):
    print("model = S4")
    for field in ("ro.build.version.release", "ro.build.version.sdk", "ro.product.cpu.abilist", "ro.build.display.id"):
        print(field, "=", shell("getprop", field))
    for key in ("size", "density"):
        print(shell("wm", key))
    print("home =", shell("cmd", "package", "resolve-activity", "--brief", *HOME))
    queries = [HOME, ["-a", "android.intent.action.OPEN_DOCUMENT_TREE"],
               ["-a", "android.intent.action.OPEN_DOCUMENT", "-t", "'*/*'"],
               ["-a", "android.settings.HOME_SETTINGS"], ["-a", "android.settings.SETTINGS"]]
    for mime in ("application/epub+zip", "text/plain"):
        queries.append(["-a", "android.intent.action.VIEW", "-d", "content://inkpocket.invalid/test", "-t", mime])
    for query in queries:
        print(query[-1], "=", shell("cmd", "package", "query-activities", "--brief", *query))
    for key in ("screen_off_timeout", "shutdown_timeout", "font_scale"):
        print(key, "=", shell("settings", "get", "system", key))


def upload(shell, directory):
    if not shell("pm", "path", APP).startswith("package:"):
        raise ValueError("Install and open InkPocket first.")
    shell("test", "-d", INBOX)
    for path in sorted(directory.iterdir()):
        if path.suffix.lower() not in (".epub", ".txt") or not path.is_file():
            continue
        if re.search(r"[\x00-\x1f]", path.name):
            raise ValueError("Invalid filename.")
        quoted = shlex.quote(INBOX + path.name)
        # Some S4 builds reject adb push's chown. Base64 also avoids CR/LF translation.
        digest = hashlib.sha256()
        with path.open("rb") as source, subprocess.Popen(
            ["adb", "-s", shell.target, "shell", "-T", "set -C; base64 -d > " + quoted],
            stdin=subprocess.PIPE, stderr=subprocess.PIPE
        ) as process:
            try:
                for chunk in iter(lambda: source.read(3 * 65536), b""):
                    digest.update(chunk)
                    process.stdin.write(base64.b64encode(chunk))
                process.stdin.close()
            except BrokenPipeError:
                pass
            if process.wait() != 0:
                raise ValueError("Copy refused. Check free space and duplicate filenames. Existing files are not overwritten.")
        if shell("sha256sum", quoted).split()[0] != digest.hexdigest():
            raise ValueError("Checksum mismatch. Do not scan this copy.")
        print("Verified", path.suffix.lower(), path.stat().st_size, "bytes")
    print("Open InkPocket, then use the book import screen to scan the inbox.")


def main():
    args = argparse.ArgumentParser(description=__doc__)
    args.add_argument("--serial")
    args.add_argument("--import-books", type=Path, metavar="FOLDER")
    options = args.parse_args()
    shell = connect(options.serial)
    if options.import_books:
        upload(shell, options.import_books)
    else:
        diagnose(shell)


if __name__ == "__main__":
    try:
        main()
    except (ValueError, OSError, subprocess.CalledProcessError) as error:
        print(str(error) if isinstance(error, ValueError) else "ADB or file access failed.", file=sys.stderr)
        sys.exit(1)
