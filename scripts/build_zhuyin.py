"""Build the offline character index. Pass a directory with the three pinned files."""
import hashlib
from pathlib import Path
import sys
from collections import defaultdict

SOURCE = "https://raw.githubusercontent.com/openvanilla/McBopomofo/93b0bf56e54ef1c4f8e134e22278dd35865ddc1c/"
FILES = {
    "Source/Data/BPMFBase.txt": "0acea11158afb2d4bf6e81729b427c3807c377c9656f6438221ac510ccae29bd",
    "Source/Data/phrase.occ": "0f60e605b2ae497c33b9ec0eb04c1f2fb9ea441d7c9294f0378b88067507af7a",
    "LICENSE.txt": "72ed32193b0c629def66df63791b2fb125946b593a3251380e6b949488f47b72",
}
def source(name):
    file = Path(sys.argv[1]) / Path(name).name
    if not file.is_file() or hashlib.sha256(file.read_bytes()).hexdigest() != FILES[name]:
        raise ValueError("Expected " + SOURCE + name)
    return file.read_text(encoding="utf-8")

assets = Path(__file__).resolve().parents[1] / "search/assets"
assets.mkdir(parents=True, exist_ok=True)
notice = "Derived character data from OpenVanilla/McBopomofo\n" + SOURCE + "\n\n" + source("LICENSE.txt")
(assets / "McBopomofo-LICENSE.txt").write_bytes(notice.encode())
freq = {}
for line in source("Source/Data/phrase.occ").splitlines():
    item, score = line.rsplit(maxsplit=1)
    if len(item) == 1:
        freq[item] = int(score)
index = defaultdict(dict)
for line in source("Source/Data/BPMFBase.txt").splitlines():
    char, reading, *_ = line.split()
    if char in "ˇˊˋ˙" or "ㄅ" <= char <= "ㄩ":
        continue
    base = reading.rstrip("ˇˊˋ˙")
    tone = reading if base != reading else base + "ˉ"
    # Stable order for ties. Include no-tone readings and short initial previews.
    score = freq.get(char, 0) + (1 if line.endswith(" big5") else 0)
    for key in (tone, base):
        index[key][char] = max(index[key].get(char, -1), score)
    for i in range(1, len(base)):
        values = index[base[:i]]
        values[char] = max(values.get(char, -2), -1 / (1 + score))
with (assets / "zhuyin.tsv").open("w", encoding="utf-8", newline="\n") as out:
    for key, candidates in sorted(index.items()):
        chars = sorted(candidates, key=candidates.get, reverse=True)
        if candidates[chars[0]] < 0:
            chars = chars[:10]
        else:
            chars = [c for c in chars if candidates[c] >= 0]
        print(key, "".join(chars), sep="\t", file=out)
