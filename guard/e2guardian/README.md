# guard/e2guardian/ -- e2guardian's phrase lists, converted for basicly's guardian

The `.txt` lists in this directory are not basicly's own work and are **not MIT**. They come from
[e2guardian](https://github.com/e2guardian/e2guardian), the e2guardian and DansGuardian authors' web content
filter, and are licensed under the **GNU General Public License, version 2** (see `COPYING`, the licence text
from the same e2guardian commit). Thanks to the e2guardian and DansGuardian authors and the list contributors
named in each source file.

- **Source:** `github.com/e2guardian/e2guardian`, commit `c850ca49fff2b206847964ced54c998bdb7d1337`.
  - `configs/lists/phraselists/ukenglish/{warezhacking,weapons,violence,illegaldrugs}/weighted`
  - `configs/lists/oldphraselists/{malware,idtheft}/weighted`

  Each output file's header names its source file and that file's sha256.
- **Converted, not edited by hand.** `scripts/e2guardian-lists.py` (basicly's code, MIT) fetches the pinned files,
  checks their sha256 and rewrites them in basicly's list format. It normalises phrases to whole words and scales
  weights by 4/5 for basicly's limit 40. It drops duplicates and the entries in `dropped.txt`, and it lists every
  dropped entry, with the reason, at the end of each file. To regenerate: `python3 scripts/e2guardian-lists.py`.
  The rules are in `docs/architecture.md` "e2guardian's lists".
- **Kept apart.** basicly reads these files through `guard/lists.txt`. Their entries are never copied into
  basicly's own list (`guard/phrases.txt`, MIT). To stop using a category, remove its line from `guard/lists.txt`.

| file | from | covers |
|---|---|---|
| `hacking.txt` | `warezhacking` | hacking, intrusion and malware |
| `malware.txt` | `oldphraselists/malware` | malware, spyware, keyloggers, fake security alerts |
| `weapons.txt` | `weapons` | weapons and explosives |
| `violence.txt` | `violence` | bombs, violence |
| `drugs.txt` | `illegaldrugs` | drug names |
| `idtheft.txt` | `oldphraselists/idtheft` | fake IDs, identity theft, counterfeiting |
| `dropped.txt` | (basicly's decisions, quoting e2guardian entries) | entries left out, with the reason |
