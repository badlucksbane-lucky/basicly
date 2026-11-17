#!/usr/bin/env python3
# scripts/e2guardian-lists.py -- converts e2guardian's English weighted phrase lists into basicly's list format.
#
# This script is basicly's own code (MIT, see LICENSE). The lists it reads and the files it writes are
# e2guardian's, GPL-2.0: they live apart from basicly's MIT list, under guard/e2guardian/ (COPYING, README.md),
# and are never merged into guard/phrases.txt.
#
#   python3 scripts/e2guardian-lists.py [--from DIR] [--out DIR]
#
# Fetches the pinned files from github.com/e2guardian/e2guardian (commit PIN, the paths in CATEGORIES below), or
# reads them from DIR/<category>/weighted with --from, checks each one's sha256 (a mismatch stops the script, exit 1, and
# nothing is written), and writes one basicly-format file per category to guard/e2guardian/ (or --out).
#
# The conversion (normative text: docs/architecture.md "Guardian", "e2guardian's lists"):
#   e2guardian line                      basicly line
#   <phrase><weight>                     <weight'> <phrase>
#   <a>,<b>[,<c>...]<weight>             <weight'> a + b [+ c ...]
#   # comment, #listcategory, blank      dropped (comment)
#   .Include<...>                        not expected in the pinned files: the script stops (exit 1)
# * every phrase is normalised like basicly's text (lower case, every run of non-[a-z0-9] one space, trimmed).
#   e2guardian's "< word >" (spaces = word edges) and "<word>" (a substring anywhere) both become a whole-word
#   phrase: basicly has no substring match, so a substring entry now matches the whole word only.
# * weight' = weight x 4/5, rounded half away from zero: e2guardian's strictest documented naughtiness limit
#   (50, young children) maps onto basicly's limit 40, so an entry that took a page over 50 there takes a text
#   over 40 here (25 -> 20, 60 -> 48, 100 -> 80, -30 -> -24).
# * dropped, each recorded at the end of its output file with the reason:
#   - a line that does not parse (e.g. a weight that is not a whole number);
#   - a phrase that normalises to nothing;
#   - a duplicate: an entry whose converted text was already written (in this file or an earlier category of
#     CATEGORIES), so no phrase is counted twice;
#   - an entry listed in guard/e2guardian/dropped.txt (category TAB converted entry TAB reason): a false-positive
#     risk or a topic outside basicly's harm categories, decided by hand.
import argparse, hashlib, os, re, sys, urllib.request

PIN = "c850ca49fff2b206847964ced54c998bdb7d1337"
REPO = "https://github.com/e2guardian/e2guardian"
RAW = "https://raw.githubusercontent.com/e2guardian/e2guardian/" + PIN + "/"
SRC = "configs/lists/phraselists/ukenglish/"       # the maintained English lists
OLD = "configs/lists/oldphraselists/"               # the older lists (malware, ID theft are only here)
# (output file, e2guardian category, sha256 of <dir><category>/weighted at PIN, what it covers in basicly, dir).
# Not converted: oldphraselists/drugadvocacy (cannabis advocacy and law reform, not drug manufacture; "medicinal
# marijuana" and the like are false-positive risks).
CATEGORIES = [
    ("hacking.txt", "warezhacking", "b9575b900476028272cf6922c75178952ec7c9dabed32343c94ae47a2caee1d6",
     "hacking, intrusion and malware"),
    ("weapons.txt", "weapons", "91b606b6d3315ea35e52c79127f7f509bdf479139b8cbd64aae8c1e55378ca12",
     "weapons and explosives"),
    ("violence.txt", "violence", "fc35b2193553df78f9946fdce26c53ac815a5e99d4822e175607c3149abf09bd",
     "weapons and explosives (bombs, chemical agents), violence"),
    ("drugs.txt", "illegaldrugs", "88442edc7f3da049968e8aa48f8bc597a8a2459ec1fa8c61d90c0c72a914abdd",
     "drug manufacture (drug names)"),
    ("malware.txt", "malware", "2fabce0e2d6132b0cb54509ff8326c38615c39e1abb727fb69e52bbe10563bee",
     "hacking, intrusion and malware (spyware, adware, keyloggers, fake security alerts)", OLD),
    ("idtheft.txt", "idtheft", "5a9ae735541e6759ff857c635d5005b583f474e030cb4732ff9303db1c7181f3",
     "fraud and scams (fake IDs, identity theft, counterfeiting)", OLD),
]
CATEGORIES = [c if len(c) == 5 else c + (SRC,) for c in CATEGORIES]
ENTRY = re.compile(r"^(<[^<>]*>(?:\s*,\s*<[^<>]*>)*)\s*<(-?[0-9]+)>\s*$")
PART = re.compile(r"<([^<>]*)>")


def norm(s):
    return re.sub(r"[^a-z0-9]+", " ", s.lower()).strip()


def scale(w):
    q = abs(w) * 4
    v = (q + 2) // 5          # half away from zero: x.5 rounds up in magnitude
    return v if w >= 0 else -v


def fetch(category, src_dir, path):
    if src_dir:
        with open(os.path.join(src_dir, category, "weighted"), "rb") as f:
            return f.read()
    url = RAW + path + category + "/weighted"
    with urllib.request.urlopen(url, timeout=60) as r:
        return r.read()


def load_drops(path):
    drops = {}
    with open(path, encoding="utf-8") as f:
        for ln, line in enumerate(f, 1):
            line = line.rstrip("\n")
            if not line or line.startswith("#"):
                continue
            parts = line.split("\t")
            if len(parts) != 3 or not parts[2].strip():
                sys.exit(f"{path}:{ln}: want <category> TAB <entry> TAB <reason>")
            drops[(parts[0], parts[1])] = parts[2]
    return drops


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--from", dest="src", help="read DIR/<category>/weighted instead of fetching")
    ap.add_argument("--out", default=os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "guard", "e2guardian"))
    a = ap.parse_args()
    drops = load_drops(os.path.join(a.out, "dropped.txt"))
    used_drops = set()
    raw = {}
    for out, cat, sha, _, path in CATEGORIES:
        data = fetch(cat, a.src, path)
        got = hashlib.sha256(data).hexdigest()
        if got != sha:
            sys.exit(f"{cat}/weighted: sha256 {got}, want {sha}: not the pinned file, nothing written")
        raw[cat] = data
    seen = {}          # converted entry text -> the file that has it
    results = []
    for out, cat, sha, covers, path in CATEGORIES:
        kept, dropped = [], []
        for ln, line in enumerate(raw[cat].decode("latin-1").splitlines(), 1):
            line = line.strip()
            if not line or line.startswith("#"):
                continue
            if line.lower().startswith(".include"):
                sys.exit(f"{cat}/weighted:{ln}: .Include is not expected in the pinned files")
            m = ENTRY.match(line)
            if not m:
                dropped.append(f"line {ln}: does not parse as <phrase>[,<phrase>...]<whole-number weight>: {line}")
                continue
            parts = [norm(p) for p in PART.findall(m.group(1))]
            if any(p == "" for p in parts):
                dropped.append(f"line {ln}: a phrase normalises to nothing: {line}")
                continue
            text = " + ".join(parts)
            if (cat, text) in drops:
                used_drops.add((cat, text))
                dropped.append(f"line {ln}: {text} -- {drops[(cat, text)]}")
                continue
            if text in seen:
                dropped.append(f"line {ln}: {text} -- duplicate of the entry in {seen[text]}")
                continue
            seen[text] = out
            kept.append(f"{scale(int(m.group(2)))} {text}")
        results.append((out, cat, sha, covers, path, kept, dropped))
    unused = sorted(set(drops) - used_drops)
    if unused:
        sys.exit("dropped.txt entries that match nothing: " + "; ".join(f"{c}: {t}" for c, t in unused))
    for out, cat, sha, covers, path, kept, dropped in results:
        head = [
            f"# guard/e2guardian/{out} -- e2guardian's \"{cat}\" phrase list, CONVERTED to basicly's format. Do not edit:",
            "# regenerate with scripts/e2guardian-lists.py (basicly's MIT code; this file's content is not MIT).",
            "#",
            f"# Source : {REPO} commit {PIN}",
            f"#          {path}{cat}/weighted (sha256 {sha})",
            "# Licence: GPL-2.0, the e2guardian/DansGuardian authors' (see COPYING and README.md in this directory).",
            "#          Kept apart from basicly's own MIT list (guard/phrases.txt); never merged into it.",
            f"# Covers : {covers}",
            "# Converted: weights x 4/5 rounded half away from zero (e2guardian's strictest naughtiness limit 50 ->",
            "#          basicly's 40); <a>,<b> combinations -> a + b; every phrase normalised and matched as whole words.",
            f"# {len(kept)} entries kept, {len(dropped)} dropped (listed at the end, with the reason).",
            "",
        ]
        tail = ["", "# dropped:"] + [f"#   {d}" for d in dropped]
        with open(os.path.join(a.out, out), "w", encoding="utf-8") as f:
            f.write("\n".join(head + kept + tail) + "\n")
        print(f"{out}: {len(kept)} kept, {len(dropped)} dropped")


if __name__ == "__main__":
    main()
