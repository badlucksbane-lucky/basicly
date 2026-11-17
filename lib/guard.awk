# lib/guard.awk -- the guardian's scoring rule, the only copy of it. Included (prepended to the program
# text) by bin/guard and bin/search. The rule is stated normatively in docs/architecture.md "Guardian";
# keep the two in step.
#
#   guard_init(home)  reads BASICLY_GUARD, BASICLY_GUARD_LIMIT and the list files: every file the lists file
#                     names (BASICLY_GUARD_LISTS, default <home>/guard/lists.txt; one path per line, relative
#                     to the lists file's directory), in order, or the one file BASICLY_GUARD_PHRASES names
#                     instead (tests). Returns 1, or 0 with guard_error set (a bad limit, an unreadable lists
#                     or list file, a bad line in either, a lists file that names no file). Sets guard_on and
#                     guard_limit. Every entry of every file scores; entries keep file order, then line order.
#   guard_score(text) returns the text's score (0 when the guardian is off) and sets guard_hits to one
#                     "<weight>\t<count>\t<entry>\n" line per entry that scored, in list order.
# Over the limit means guard_score(text) > guard_limit.
# Plain POSIX awk (mawk and gawk): no backreferences, no gensub, no length(array).

function guard_norm(s) {
  s = tolower(s); gsub(/[^a-z0-9]+/, " ", s); sub(/^ +/, "", s); sub(/ +$/, "", s)
  return s
}

# every run of one repeated character squeezed to a single character: "fuuuck" -> "fuck", "ass" -> "as"
function guard_sq(w,   out, i, c, prev) {
  out = ""; prev = ""
  for (i = 1; i <= length(w); i++) { c = substr(w, i, 1); if (c != prev) out = out c; prev = c }
  return out
}

# 1 when w has a run of 3 or more of the same character
function guard_run3(w,   i, c, prev, run) {
  prev = ""; run = 0
  for (i = 1; i <= length(w); i++) {
    c = substr(w, i, 1)
    if (c == prev) { if (++run >= 3) return 1 } else run = 1
    prev = c
  }
  return 0
}

# text word w matches word j of phrase part pid
function guard_wmatch(w, pid, j) {
  if (w == GP_w[pid, j]) return 1
  return guard_run3(w) && guard_sq(w) == GP_s[pid, j]
}

# reads one list file into the tables (entries are appended after those already read). Returns 1, or 0 with
# guard_error set.
function guard_load(file,   line, ln, r, wt, rest, nparts, parts, k, p, pw, i, label) {
  ln = 0
  while ((r = (getline line < file)) > 0) {
    ln++
    sub(/\r$/, "", line)
    if (line ~ /^[ \t]*(#|$)/) continue
    sub(/^[ \t]+/, "", line)
    wt = line; sub(/[ \t].*$/, "", wt)
    rest = substr(line, length(wt) + 1)
    if (wt !~ /^[+-]?[0-9]+$/) { guard_error = file ":" ln ": the weight is not a whole number: " wt; close(file); return 0 }
    nparts = split(rest, parts, "+")
    if (nparts == 0) { guard_error = file ":" ln ": no phrase after the weight"; close(file); return 0 }
    GE_N++; GE_w[GE_N] = wt + 0; GE_n[GE_N] = nparts; label = ""
    for (k = 1; k <= nparts; k++) {
      p = guard_norm(parts[k])
      if (p == "") { guard_error = file ":" ln ": an empty phrase or combination part"; close(file); return 0 }
      GP_N++; GE_p[GE_N, k] = GP_N
      GP_len[GP_N] = split(p, pw, " ")
      for (i = 1; i <= GP_len[GP_N]; i++) { GP_w[GP_N, i] = pw[i]; GP_s[GP_N, i] = guard_sq(pw[i]) }
      GX_exact[pw[1]] = GX_exact[pw[1]] " " GP_N
      GX_sq[GP_s[GP_N, 1]] = GX_sq[GP_s[GP_N, 1]] " " GP_N
      label = label (k > 1 ? " + " : "") p
    }
    GE_text[GE_N] = label
  }
  if (r < 0) { guard_error = "cannot read the phrase list " file; return 0 }
  close(file)
  return 1
}

function guard_init(home,   file, lists, dir, line, ln, r, nf, names, i) {
  guard_error = ""; GE_N = 0; GP_N = 0
  guard_on = (ENVIRON["BASICLY_GUARD"] != "0")
  guard_limit = ENVIRON["BASICLY_GUARD_LIMIT"]
  if (guard_limit == "") guard_limit = 40
  if (guard_limit !~ /^-?[0-9]+$/) { guard_error = "BASICLY_GUARD_LIMIT is not a whole number: " guard_limit; return 0 }
  guard_limit += 0
  if (!guard_on) return 1
  # one list file instead of the lists file (tests)
  file = ENVIRON["BASICLY_GUARD_PHRASES"]
  if (file != "") return guard_load(file)
  # the lists file: one list file per line, relative to the lists file's own directory, read in that order
  lists = ENVIRON["BASICLY_GUARD_LISTS"]
  if (lists == "") lists = home "/guard/lists.txt"
  dir = lists
  if (dir ~ /\//) sub(/\/[^\/]*$/, "", dir); else dir = "."
  ln = 0; nf = 0
  while ((r = (getline line < lists)) > 0) {
    ln++
    sub(/\r$/, "", line)
    if (line ~ /^[ \t]*(#|$)/) continue
    sub(/^[ \t]+/, "", line); sub(/[ \t]+$/, "", line)
    if (line !~ /^[A-Za-z0-9_][A-Za-z0-9._-]*(\/[A-Za-z0-9_][A-Za-z0-9._-]*)*$/) {
      guard_error = lists ":" ln ": not a relative list file path: " line; close(lists); return 0
    }
    names[++nf] = line
  }
  if (r < 0) { guard_error = "cannot read the lists file " lists; return 0 }
  close(lists)
  if (nf == 0) { guard_error = lists ": names no list file"; return 0 }
  for (i = 1; i <= nf; i++) if (!guard_load(dir "/" names[i])) return 0
  return 1
}

function guard_score(text,   tw, n, i, w, run, cand, cl, nc, c, pid, seen, ok, j, e, k, cnt, all, s) {
  guard_hits = ""
  if (!guard_on) return 0
  split("", GC)
  n = split(guard_norm(text), tw, " ")
  for (i = 1; i <= n; i++) {
    w = tw[i]; run = guard_run3(w)
    cand = (w in GX_exact) ? GX_exact[w] : ""
    if (run && (guard_sq(w) in GX_sq)) cand = cand " " GX_sq[guard_sq(w)]
    if (cand == "") continue
    nc = split(cand, cl, " "); split("", seen)
    for (c = 1; c <= nc; c++) {
      pid = cl[c]
      if (pid in seen) continue
      seen[pid] = 1
      if (i + GP_len[pid] - 1 > n) continue
      ok = 1
      for (j = 1; j <= GP_len[pid]; j++) if (!guard_wmatch(tw[i + j - 1], pid, j)) { ok = 0; break }
      if (ok) GC[pid]++
    }
  }
  s = 0
  for (e = 1; e <= GE_N; e++) {
    if (GE_n[e] == 1) {
      cnt = (GE_p[e, 1] in GC) ? GC[GE_p[e, 1]] : 0
    } else {
      all = 1
      for (k = 1; k <= GE_n[e]; k++) if (!(GE_p[e, k] in GC)) { all = 0; break }
      cnt = all
    }
    if (cnt > 0) { s += GE_w[e] * cnt; guard_hits = guard_hits GE_w[e] "\t" cnt "\t" GE_text[e] "\n" }
  }
  return s
}
