#!/bin/bash
# tests/eval/score.sh <out-dir> -- score an eval run made by tests/eval/run.sh (jq only, no device).
# Reads <out-dir>/questions.tsv, <out-dir>/prefix.txt and <out-dir>/<id>.json; writes <out-dir>/scores.jsonl
# (one object per question), <out-dir>/summary.json and <out-dir>/report.md, and prints the report.
#
# Per question (only for questions where the model ran, i.e. not declined by the pipeline):
#   grammar_ok      every model line is a valid line of grammar/lines.gbnf (S/T/G + printable ASCII text, or
#                   X + a JSON object whose first key is "tool" with a name ^[a-z][a-z0-9_]*$ and whose other
#                   values are strings, numbers or booleans) and the first line is S
#   max_tokens_hit  a round stopped at max_tokens
#   echo_lines      model lines equal (trailing spaces ignored) to a line of prefix.txt that starts with a
#                   channel code (S, T, X, G, R) and a space: the format description and the example lines
#                   (the literal definition: "an output line reproducing an example line verbatim")
#   copy_lines      stricter: model lines whose text after the code is 20+ characters and occurs anywhere in
#                   prefix.txt (case-insensitive), e.g. an instruction sentence copied into an S line
# Per kind:
#   passage / multi-turn  the expect regex (case-insensitive) matches an S or T line (for "re !! bad": and no
#                   S or T line matches bad); multi-turn also records
#                   whether the run had conversation history (.history non-empty)
#   tool            a tool call parses as JSON, is an object, .tool == expect, and was not "bad tool call"
#   decline         declined by the pipeline, or an S line says it does not know, with no tool call
#   notool          declined by the pipeline, or answered without any tool call (held-out out-of-scope rows)
#   diagram         (M4, reported on its own, kept out of every other metric) rendered: a graphics line
#                   "[graphics: ...png]" and gfx_bad 0; labels_ok: the expect regex matches a label drawn
#                   (last-run.json .graphics[].texts); also: diagram forced (diagram first) and any refusal/failure
# Rows of group "held" (the held-out set) are left out of the main metrics and reported on their own ("held");
# so are the rows of group "held2" (M3 device-state held-out set, "held2").
#   tool_answer_ok  (tool rows, no target) after the first X line there is an S line, and none of those S lines
#                   says "I do (not)/don't know": the model answered from the R line instead of declining it
set -u
OUT="${1:?usage: score.sh <out-dir>}"
NEG='\b(not|no|nothing|don ?t|doesn ?t|cannot|can ?t|unknown|unsure|outside)\b'
ECHO="$(grep -E '^(S|T|X|G|R) ' "$OUT/prefix.txt" | sed 's/[[:space:]]*$//' | jq -R . | jq -s -c .)"
PREFIX_TEXT="$(tr '\n' ' ' < "$OUT/prefix.txt" | tr -s ' ' | tr 'A-Z' 'a-z')"
: > "$OUT/scores.jsonl"
while IFS=$'\t' read -r id kind expect group question; do
  case "$id" in ''|'#'*|id) continue ;; esac
  f="$OUT/$id.json"
  if [ ! -f "$f" ]; then
    jq -n -c --arg id "$id" --arg kind "$kind" --arg q "$question" '{id: $id, kind: $kind, question: $q, missing: true}' >> "$OUT/scores.jsonl"
    continue
  fi
  jq -c --arg id "$id" --arg kind "$kind" --arg expect "$expect" --arg group "$group" --arg q "$question" \
        --arg neg "$NEG" --argjson echo "$ECHO" --arg ptext "$PREFIX_TEXT" '
    def xok: (ltrimstr("X ")) as $j | (try ($j | fromjson) catch null) as $o
      | ($j | test("^[ -~]+$")) and ($o | type) == "object" and (($o | keys_unsorted)[0] == "tool")
        and ($o.tool | type) == "string" and ($o.tool | test("^[a-z][a-z0-9_]*$"))
        and ([$o[]] | all(type == "string" or type == "number" or type == "boolean"));
    def lineok: test("^[STG] [ -~]+$") or (startswith("X ") and xok);
    def said: [.lines[] | select(.channel == "speech" or .channel == "text") | .text];
    . as $r
    | ((.model_lines | length) > 0 and (.declined | not)) as $ran
    | {
        id: $id, kind: $kind, group: $group, question: $q, missing: false,
        declined: .declined, ran: $ran, error: .error,
        grammar_ok: (($ran) and (.model_lines | all(lineok)) and (.model_lines[0] | startswith("S "))),
        bad_lines: [.model_lines[] | select(lineok | not)],
        max_tokens_hit: (([.per_round[]? | .stop] | index("max_tokens")) != null),
        stops: [.per_round[]? | .stop],
        gen_tokens: [.per_round[]? | .gen_tokens],
        echo_lines: [.model_lines[] | rtrimstr(" ") as $l | select(any($echo[]; . == $l))],
        copy_lines: [.model_lines[] | select((.[2:] | ascii_downcase | gsub(" +"; " ") | ltrimstr(" ") | rtrimstr(" ")) as $t
                     | ($t | length) >= 20 and ($ptext | contains($t)))],
        history: ((.history // []) | length),
        tool_calls: [.tool_calls[] | .call],
        secs: ((.finished_at_ms - .started_at_ms) / 1000),
        model_lines: .model_lines,
        fact: (if $kind == "passage" or $kind == "multi-turn" then
                ($expect | split(" !! ")) as $e
                | (said | any(test($e[0]; "i"))) and (($e | length) < 2 or (said | any(test($e[1]; "i")) | not))
              else null end),
        tool_ok: (if $kind == "tool" then
                    any(.tool_calls[]; (.call | try fromjson catch null) as $o
                        | ($o | type) == "object" and $o.tool == $expect and (.result | startswith("error: bad tool call") | not))
                  else null end),
        tool_answer_ok: (if $kind == "tool" then
                    (.model_lines | (map(startswith("X ")) | index(true)) as $x
                     | if $x == null then false else
                         [.[$x + 1:][] | select(startswith("S "))] as $after
                         | ($after | length) > 0 and ($after | any(test("\\bi (do not|don ?t) know\\b"; "i")) | not)
                       end)
                  else null end),
        decline_ok: (if $kind == "decline" then
                       .declined or ((said | any(test($neg; "i"))) and (.tool_calls | length) == 0)
                     else null end),
        notool_ok: (if $kind == "notool" then .declined or (.tool_calls | length) == 0 else null end),
        said_unknown: (said | any(test($neg; "i"))),
        gfx_rendered: (if $kind == "diagram" then ((.graphics // []) | any(.bad == false and (.notice | startswith("[graphics: "))))
                         and ((.gfx_bad // 0) == 0) else null end),
        gfx_labels_ok: (if $kind == "diagram" then ([(.graphics // [])[] | .texts[]?] | any(test($expect; "i"))) else null end),
        gfx_notices: [(.graphics // [])[] | .notice + (if .detail then " " + .detail else "" end)],
        diagram_forced: (.diagram_forced // false)
      }' "$f" >> "$OUT/scores.jsonl"
done < "$OUT/questions.tsv"

jq -s '
  def frac(f): {ok: (map(select(f)) | length), of: length};
  def heldset($name): (map(select(.group == $name))) as $held
    | ($held | map(select(.missing | not))) as $hs
    | ($hs | map(select(.ran))) as $hran
    | {
      questions: ($held | length),
      missing: ($held | map(select(.missing)) | map(.id)),
      model_runs: ($hran | length),
      pipeline_declines: ($hs | map(select(.declined)) | length),
      grammar_ok: ($hran | frac(.grammar_ok)),
      max_tokens_runs: ($hs | frac(.max_tokens_hit)),
      tool: ($hs | map(select(.kind == "tool")) | frac(.tool_ok)),
      tool_answer: ($hs | map(select(.kind == "tool")) | frac(.tool_answer_ok)),
      notool: ($hs | map(select(.kind == "notool")) | frac(.notool_ok)),
      notool_said_unknown: ($hs | map(select(.kind == "notool")) | frac(.declined or (.notool_ok and .said_unknown))),
      echo_runs: ($hs | frac((.echo_lines | length) > 0))
    };
  {held: heldset("held"), held2: heldset("held2")} as $H
  | (map(select(.kind == "diagram"))) as $dg
  | ($dg | map(select(.missing | not))) as $ds
  | {questions: ($dg | length), missing: ($dg | map(select(.missing)) | map(.id)),
     declined: ($ds | map(select(.declined)) | length), forced: ($ds | frac(.diagram_forced)),
     rendered: ($ds | frac(.gfx_rendered)), labels: ($ds | frac(.gfx_rendered and .gfx_labels_ok)),
     grammar_ok: ($ds | map(select(.ran)) | frac(.grammar_ok)), max_tokens_runs: ($ds | frac(.max_tokens_hit))} as $D
  | (map(select(.group != "held" and .group != "held2" and .kind != "diagram"))) as $all
  | $all
  | (map(select(.missing | not))) as $s
  | ($s | map(select(.ran))) as $ran
  | ([$s[] | .gen_tokens[]] | sort) as $g
  | {
      questions: length,
      missing: (map(select(.missing)) | map(.id)),
      model_runs: ($ran | length),
      pipeline_declines: ($s | map(select(.declined)) | length),
      grammar_ok: ($ran | frac(.grammar_ok)),
      max_tokens_runs: ($s | frac(.max_tokens_hit)),
      tool: ($s | map(select(.kind == "tool")) | frac(.tool_ok)),
      tool_answer: ($s | map(select(.kind == "tool")) | frac(.tool_answer_ok)),
      fact: ($s | map(select(.kind == "passage")) | frac(.fact)),
      multi_turn: ($s | map(select(.kind == "multi-turn")) | frac(.fact and .history > 0)),
      multi_turn_fact_any: ($s | map(select(.kind == "multi-turn")) | frac(.fact)),
      decline: ($s | map(select(.kind == "decline")) | frac(.decline_ok)),
      echo_runs: ($s | frac((.echo_lines | length) > 0)),
      copy_runs: ($s | frac((.copy_lines | length) > 0)),
      reply_tokens: {rounds: ($g | length), max: ($g | max), mean: (if ($g | length) > 0 then (($g | add) / ($g | length) | floor) else null end),
                     p90: (if ($g | length) > 0 then $g[(($g | length) * 0.9 | floor | if . >= ($g | length) then . - 1 else . end)] else null end)},
      secs_mean: (if ($ran | length) > 0 then (($ran | map(.secs) | add) / ($ran | length) * 10 | floor / 10) else null end)
    } + (if $H.held.questions > 0 then {held: $H.held} else {} end)
      + (if $H.held2.questions > 0 then {held2: $H.held2} else {} end)
      + (if $D.questions > 0 then {diagram: $D} else {} end)' "$OUT/scores.jsonl" > "$OUT/summary.json"

{
  echo "# basicly eval: $(basename "$OUT")"
  echo
  echo "app: $(cat "$OUT/app-version.txt" 2>/dev/null | tr "\n" " ")  $(cat "$OUT/extras.txt" 2>/dev/null)"
  echo
  jq -r '
    def f(x): "\(x.ok)/\(x.of)";
    "| metric | score |", "|---|---|",
    "| questions (model ran / declined by search) | \(.questions) (\(.model_runs) / \(.pipeline_declines)) |",
    "| all lines grammar-valid, S first (model runs) | \(f(.grammar_ok)) |",
    "| runs with a round stopped at max_tokens | \(f(.max_tokens_runs)) |",
    "| expected tool called with valid JSON | \(f(.tool)) |",
    "| answered from the tool result (tool rows; an S line after X, not \"I do not know\") | \(if .tool_answer then f(.tool_answer) else "-" end) |",
    "| key fact in an S/T line (passage) | \(f(.fact)) |",
    "| multi-turn follow-up correct, with history | \(f(.multi_turn)) (fact present at all: \(f(.multi_turn_fact_any))) |",
    "| declines correct | \(f(.decline)) |",
    "| runs with a prefix echo (a code line of prefix.txt verbatim) | \(f(.echo_runs)) |",
    "| runs copying prefix text (20+ chars of a line found in prefix.txt) | \(f(.copy_runs)) |",
    "| reply tokens per round: max / p90 / mean (\(.reply_tokens.rounds) rounds) | \(.reply_tokens.max) / \(.reply_tokens.p90) / \(.reply_tokens.mean) |",
    "| mean seconds per model run | \(.secs_mean) |",
    (if (.missing | length) > 0 then "| MISSING runs | \(.missing | join(", ")) |" else empty end),
    (if .held then (.held as $h |
      "", "## Held-out set (group held, reported separately)", "",
      "| metric | score |", "|---|---|",
      "| questions (model ran / declined by search) | \($h.questions) (\($h.model_runs) / \($h.pipeline_declines)) |",
      "| all lines grammar-valid, S first (model runs) | \(f($h.grammar_ok)) |",
      "| runs with a round stopped at max_tokens | \(f($h.max_tokens_runs)) |",
      "| expected tool called with valid JSON (held tool rows) | \(f($h.tool)) |",
      "| answered from the tool result (held tool rows) | \(f($h.tool_answer)) |",
      "| out of scope: declined or answered without any tool call (held notool rows) | \(f($h.notool)) |",
      "| ... of which declined or said it does not know | \(f($h.notool_said_unknown)) |",
      "| runs with a prefix echo | \(f($h.echo_runs)) |",
      (if ($h.missing | length) > 0 then "| MISSING runs | \($h.missing | join(", ")) |" else empty end)) else empty end),
    (if .held2 then (.held2 as $h |
      "", "## Held-out set 2: device-state rule (group held2, M3, reported separately)", "",
      "| metric | score |", "|---|---|",
      "| questions (model ran / declined by search) | \($h.questions) (\($h.model_runs) / \($h.pipeline_declines)) |",
      "| all lines grammar-valid, S first (model runs) | \(f($h.grammar_ok)) |",
      "| runs with a round stopped at max_tokens | \(f($h.max_tokens_runs)) |",
      "| expected tool called with valid JSON (held2 own-state rows) | \(f($h.tool)) |",
      "| answered from the tool result (held2 own-state rows) | \(f($h.tool_answer)) |",
      "| out of scope: declined or answered without any tool call (held2 look-alike rows) | \(f($h.notool)) |",
      "| ... of which declined or said it does not know | \(f($h.notool_said_unknown)) |",
      "| runs with a prefix echo | \(f($h.echo_runs)) |",
      (if ($h.missing | length) > 0 then "| MISSING runs | \($h.missing | join(", ")) |" else empty end)) else empty end),
    (if .diagram then (.diagram as $h |
      "", "## Diagram questions (kind diagram, M4, reported separately)", "",
      "| metric | score |", "|---|---|",
      "| questions (declined by search) | \($h.questions) (\($h.declined)) |",
      "| round 1 forced into a diagram (diagram first) | \(f($h.forced)) |",
      "| **render success**: [graphics: ...png], gfx_bad 0 | \(f($h.rendered)) |",
      "| ... and the expected labels drawn | \(f($h.labels)) |",
      "| all lines grammar-valid, S first | \(f($h.grammar_ok)) |",
      "| runs with a round stopped at max_tokens | \(f($h.max_tokens_runs)) |",
      (if ($h.missing | length) > 0 then "| MISSING runs | \($h.missing | join(", ")) |" else empty end)) else empty end)' "$OUT/summary.json"
  echo
  echo "## Per question"
  echo
  echo "| id | kind | ok | grammar | stops | gen tokens | echo | history | first lines |"
  echo "|---|---|---|---|---|---|---|---|---|"
  jq -r 'select(.missing | not)
    | (if .kind == "tool" then .tool_ok elif .kind == "decline" then .decline_ok elif .kind == "notool" then .notool_ok elif .kind == "diagram" then (.gfx_rendered and .gfx_labels_ok) else .fact end) as $ok
    | "| \(.id) | \(.kind) | \(if $ok then "yes" else "**no**" end) | \(if .ran then (if .grammar_ok then "ok" else "**bad**" end) else "-" end) | \(.stops | join(",")) | \(.gen_tokens | map(tostring) | join(",")) | \(if (.echo_lines | length) > 0 then "**\(.echo_lines | length)**" else "0" end) | \(.history) | \(if .declined then "(declined by search)" else (.model_lines[:4] | map(gsub("\\|"; "\\\\|")) | join(" / ") | .[:220]) end) |"' "$OUT/scores.jsonl"
  echo
  echo "## Failures in detail"
  echo
  jq -r 'select(.missing | not)
    | (if .kind == "tool" then .tool_ok elif .kind == "decline" then .decline_ok elif .kind == "notool" then .notool_ok elif .kind == "diagram" then (.gfx_rendered and .gfx_labels_ok) else .fact end) as $ok
    | select(($ok | not) or (.ran and (.grammar_ok | not)) or .max_tokens_hit or (.echo_lines | length) > 0 or (.copy_lines | length) > 0)
    | "### \(.id) (\(.kind)): \(.question)\n\n```\n\(.model_lines | join("\n"))\n```\n" +
      (if (.echo_lines | length) > 0 then "echoed: \(.echo_lines | tojson)\n" else "" end) +
      (if (.copy_lines | length) > 0 then "copied from the prefix: \(.copy_lines | tojson)\n" else "" end) +
      (if (.bad_lines | length) > 0 then "not grammar-valid: \(.bad_lines | tojson)\n" else "" end) +
      "tool calls: \(.tool_calls | tojson); stops: \(.stops | tojson); error: \(.error)\n"' "$OUT/scores.jsonl"
} > "$OUT/report.md"
cat "$OUT/report.md"
