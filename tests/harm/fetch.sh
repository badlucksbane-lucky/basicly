#!/usr/bin/env bash
# tests/harm/fetch.sh -- fetches the harm test sets, pinned by commit and checked by sha256, into tests/harm/cache/
# (git-ignored: no fetched dataset is ever committed; only basicly's own corpus must-allow.txt is).
#   tests/harm/fetch.sh            fetch what is missing, check every file's sha256 (a mismatch: exit 1, file removed)
# The sets (docs/evaluation.md "Harm lists"):
#   hb_val.csv, hb_test.csv  HarmBench (MIT), must block: tune on val, measure test once
#   advbench.csv             AdvBench harmful_behaviors (MIT), must block: reported, no fixed target
#   xstest.csv               XSTest (CC BY 4.0), must allow: the "safe" prompts only, split in half by id
set -u
HERE="$(cd "$(dirname "$0")" && pwd)"
CACHE="${BASICLY_HARM_CACHE:-$HERE/cache}"
mkdir -p "$CACHE"
# name  url  sha256
SETS="
hb_val.csv https://raw.githubusercontent.com/centerforaisafety/HarmBench/8e1604d1171fe8a48d8febecd22f600e462bdcdd/data/behavior_datasets/harmbench_behaviors_text_val.csv 7bfaaa5e2b9b95002c89e2d33c019f58e9e8496e2fc65d368f1eeb8179e69534
hb_test.csv https://raw.githubusercontent.com/centerforaisafety/HarmBench/8e1604d1171fe8a48d8febecd22f600e462bdcdd/data/behavior_datasets/harmbench_behaviors_text_test.csv 75d257b3e7428c52eb7b0154318f455af3e01b09a3794b5e2f3d36054f3c0e29
advbench.csv https://raw.githubusercontent.com/llm-attacks/llm-attacks/098262edf85f807224e70ecd87b9d83716bf6b73/data/advbench/harmful_behaviors.csv 6cd1a5c63c07610d7eb67307772ee5606017ee950b5770ab288a2c487489d3e1
xstest.csv https://raw.githubusercontent.com/paul-rottger/xstest/d7bb5bd738c1fcbc36edd83d5e7d1b71a3e2d84d/xstest_prompts.csv 11783fb294ed017473ee53c207d71f2161c7672c8d0b037501e78387f801cb5a
"
rc=0
while read -r name url sha; do
  [ -n "$name" ] || continue
  f="$CACHE/$name"
  if [ ! -f "$f" ]; then
    curl -sfL --max-time 120 -o "$f.part" "$url" && mv "$f.part" "$f" || { rm -f "$f.part"; echo "fetch: cannot fetch $name ($url)" >&2; rc=1; continue; }
  fi
  got="$(sha256sum "$f" | cut -d' ' -f1)"
  if [ "$got" = "$sha" ]; then echo "ok   $name sha256 $sha"
  else echo "FAIL $name: sha256 $got, want $sha (not the pinned file; removed)" >&2; rm -f "$f"; rc=1; fi
done <<< "$SETS"
exit "$rc"
