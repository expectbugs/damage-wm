#!/usr/bin/env python3
"""Damage layout linter — the build gate described in DESIGN.md §9.2b.

Every silent failure mode on this hardware becomes an error HERE, because the glasses
will never tell you: they draw a tofu box, skip a delta, or reject a rect, and say
nothing.

    SYM001  a drawn string contains a codepoint the target face cannot render
    SYM002  a KOTLIN string literal contains one (the shell's own drawing code)
    SEC001  a KOTLIN string literal inside a `Log.` call interpolates a name ending in `token`
            (a config secret is never displayed; damage.log is 0644)
    RO001   the bus watcher's package (core/…/bastion/) only READS the home hub: exactly one
            `Http.request(` whose method is the literal "GET", no POST/PUT/PATCH/DELETE literal,
            no other HTTP client (build W, R6 §2)
    IMP001  a core file of the kernel side (`app`) naming a glasses-side package, or the reverse, by an import
            or a qualified name, that is not on the list of known crossings; a listed one gone from the tree
            (REPLAN.md §18.2 item 5)
    GEO000-003, GEO007  the cells DESIGN.md §2.3 declares (tools/geometry.py)
    BUD000, BUD005-007  ink budgets measured from design/shots

The runtime rules (stereo pairs, the rect budget, fid order, the frame walls) are core's
`geom` package (`Geometry.kt`, `FidTracker.kt`), checked on every emit and pinned by `GeometryTest` (the emit's
refusals by `EmitRulesTest`) — not here.

Usage:
    tools/lint.py [PATH ...]              lint files/dirs (default: the whole repo)
    tools/lint.py --faces                 show glyph coverage for the locked faces
    tools/lint.py --codepoint ▸ ⚙         check specific characters against every face

Exit status is 1 if any rule fails, so it works as a pre-commit or CI gate.
"""
from __future__ import annotations
import argparse, ast, re, subprocess, sys, unicodedata
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import geometry as G

# ---------------------------------------------------------------------------
# The locked typeface assignments (DESIGN.md §Type). A symbol is only safe if
# EVERY face that could draw it has the glyph — content faces vary per window,
# so a string in shared code must survive all of them.
LOCKED_FACES = {
    "Clear Sans":     "system face — all chrome, everywhere, plus Main",
    "Fira Sans":      "Mail and other dense lists",
    "Alegreya":       "Reader and long-form",
    "JetBrains Mono": "Terminal and column-aligned views",
}
# Latin-1 is assumed present in any text face; only look past it. Control characters are
# formatting, not glyphs, and are never drawn.
ALWAYS_OK = set(range(0x20, 0x7F)) | set(range(0xA0, 0x100))
PRAGMA = "lint:allow-symbols"


def _pragma_at(lines: list[str], lineno: int) -> bool:
    """The pragma on the string's own line, or on the line above it.

    A one-line escape hatch forces the reason onto the end of a long literal,
    where it is unreadable; the line above is where an explanation actually
    fits, and every current use of it is a paragraph."""
    for n in (lineno, lineno - 1):
        if 1 <= n <= len(lines) and PRAGMA in lines[n - 1]:
            return True
    return False

# Only strings that actually reach a text-drawing call can produce tofu. Checking every
# literal in the repo instead floods the report with log lines and docstrings and trains
# people to ignore it, which is worse than not having the rule.
DRAW_FUNCS = {"text", "rtext", "ctext", "multiline_text", "draw_text", "draw_string"}


def _font_file(family: str, bold: bool = False) -> str | None:
    style = "Bold" if bold else "Regular"
    out = subprocess.run(["fc-match", "-f", "%{family[0]}|%{file}", f"{family}:style={style}"],
                         capture_output=True, text=True).stdout
    if "|" not in out:
        return None
    got, path = out.split("|", 1)
    # fc-match substitutes silently when a family is missing; reject the substitute.
    return path if got.split()[0].lower() == family.split()[0].lower() else None


def load_coverage() -> dict[str, set[int]]:
    """family -> set of codepoints, read from the real cmap.

    PIL's getmask().getbbox() is NOT a coverage test — a tofu box has a bbox too. That
    false negative is exactly how U+25B8 reached three separate renders.
    """
    try:
        from fontTools.ttLib import TTFont
    except ImportError:
        sys.exit("lint: fontTools is required (pip install fonttools)")
    cov: dict[str, set[int]] = {}
    for fam in LOCKED_FACES:
        path = _font_file(fam)
        if not path:
            print(f"lint: WARNING — face {fam!r} is not installed; skipping", file=sys.stderr)
            continue
        cps: set[int] = set()
        for style_bold in (False, True):
            p = _font_file(fam, style_bold) or path
            try:
                font = TTFont(p, fontNumber=0, lazy=True)
                for table in font["cmap"].tables:
                    cps |= set(table.cmap.keys())
            except Exception as exc:                       # loud, never silent
                print(f"lint: WARNING — could not read {p}: {exc}", file=sys.stderr)
        cov[fam] = cps
    if not cov:
        sys.exit("lint: no locked faces installed — cannot verify symbol coverage")
    return cov


def _literal_parts(node):
    """String constants inside an expression, including f-string literal segments."""
    for sub in ast.walk(node):
        if isinstance(sub, ast.Constant) and isinstance(sub.value, str):
            yield sub.lineno, sub.value


def _docstring_nodes(tree: ast.AST) -> set[int]:
    out = set()
    for node in ast.walk(tree):
        if isinstance(node, (ast.Module, ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            body = getattr(node, "body", None)
            if body and isinstance(body[0], ast.Expr) and isinstance(body[0].value, ast.Constant) \
               and isinstance(body[0].value.value, str):
                out.add(id(body[0].value))
    return out


def _string_literals(tree: ast.AST, every: bool):
    """Strings to check: by default only those passed to a text-drawing call."""
    docs = _docstring_nodes(tree)
    if every:
        for node in ast.walk(tree):
            if isinstance(node, ast.Constant) and isinstance(node.value, str) \
               and id(node) not in docs:
                yield node.lineno, node.value
        return
    for node in ast.walk(tree):
        if not isinstance(node, ast.Call):
            continue
        fn = node.func
        name = fn.attr if isinstance(fn, ast.Attribute) else getattr(fn, "id", "")
        if name not in DRAW_FUNCS:
            continue
        for arg in list(node.args) + [k.value for k in node.keywords]:
            for lineno, val in _literal_parts(arg):
                yield lineno, val


def python_files(root: Path) -> list[Path]:
    """Every `*.py` under [root], and the Python tools under its `tools/` that carry no extension (POP P6a: the
    `damage-show` command line is named as he types it) — a file there whose first line is a python shebang."""
    out = sorted(root.rglob("*.py"))
    tools = root / "tools"
    if tools.is_dir():
        for f in sorted(tools.iterdir()):
            if f.is_file() and not f.suffix:
                with f.open("rb") as fh:
                    first = fh.readline()
                if first.startswith(b"#!") and b"python" in first:
                    out.append(f)
    return out


def check_file(path: Path, cov: dict[str, set[int]], every: bool = False) -> list[str]:
    src = path.read_text(encoding="utf-8", errors="replace")
    lines = src.splitlines()
    try:
        tree = ast.parse(src, filename=str(path))
    except SyntaxError as exc:
        return [f"{path}:{exc.lineno}: SYN000 could not parse ({exc.msg})"]

    findings, seen = [], set()
    for lineno, text in _string_literals(tree, every):
        if _pragma_at(lines, lineno):
            continue
        for ch in text:
            cp = ord(ch)
            if cp in ALWAYS_OK or cp < 0x20 or 0x7F <= cp < 0xA0 or (lineno, cp) in seen:
                continue
            missing = sorted(f for f, cps in cov.items() if cp not in cps)
            if missing:
                seen.add((lineno, cp))
                name = unicodedata.name(ch, "?")
                findings.append(
                    f"{path}:{lineno}: SYM001 {ch!r} U+{cp:04X} ({name}) "
                    f"is missing from {len(missing)}/{len(cov)} locked faces: "
                    f"{', '.join(missing)}\n"
                    f"    -> draw it as a shape; only plain text goes through the font "
                    f"(DESIGN.md §Type)")
    return findings


# ---------------------------------------------------------------------------
# SYM002 — the same rule, applied to the KOTLIN that actually ships.
#
# Every pixel the glasses show is now drawn by Kotlin, and a glyph the face
# lacks is SILENT TOFU: `Draw.dynamic` substitutes a visible '?' where it is
# used, and where it is not the box just appears. SYM001 has always covered
# `design/render_shots.py`; this covers the shell.
#
# Scope is deliberately every string literal in `core/`, `desktop/` and
# `phone/` rather than only the ones reaching a draw call: Kotlin has no single
# drawing function to key on (each window has its own helpers), and a string
# that starts as a log line reaches the glass the moment someone hands it to
# `setNotice`. `lint:allow-symbols` on the line is the escape hatch.
KOTLIN_ROOTS = ("core/src/main", "desktop/src/main", "phone/src/main")


def _kotlin_strings(src: str):
    """(line, text) for every string literal, comments and KDoc skipped.

    A character walk rather than a regex: Kotlin comments contain apostrophes
    and quotes, and a regex over the raw text reports half the prose in this
    repo as string content.

    CHAR literals are skipped whole. `'"'` is legal Kotlin (Journal.kt writes
    three of them) and without this the quote inside it opens a string, which
    flips the string/code parity for the whole rest of the file — code read as
    literals and literals read as code, i.e. both false positives and false
    negatives in a build gate (review pass 3, 2026-09-04).

    Templates (0.65 P7 item 8, green-gate GG-6): inside a `"…"` or a raw (triple-quoted) literal a
    `${` opens CODE that runs to its matching `}` (braces counted, comments and char
    literals known, lines counted — a template body may span lines); a literal inside it
    is yielded as its own (line, text), and the template's code is not part of the outer
    literal's text. The old walk ended the outer literal at the first inner quote, read
    the nested literal as code and never scanned it (231 such literals in the repo).
    `\\uXXXX` in a `"…"` literal is decoded to its character (it was scanned as the text
    `uXXXX`); a raw string has no escapes. A `"…"` literal still ends at a newline outside a
    template, so malformed text never runs on through the file."""
    out = []
    n = len(src)
    st = [0, 1]                                      # position, line

    def code(in_template: bool) -> None:
        depth = 0
        while st[0] < n:
            i = st[0]
            c = src[i]
            if c == "\n":
                st[1] += 1; st[0] = i + 1; continue
            if c == "'":
                j = i + 1
                if j < n and src[j] == "\\":
                    j += 1
                    if j < n and src[j] == "u":
                        j += 4                       # '\\uXXXX'
                j += 1                               # the character itself
                if j < n and src[j] == "'":
                    st[0] = j + 1
                    continue
                # not a char literal after all (it cannot be anything else outside
                # a string or comment, but never consume past the line if it is)
                st[0] = i + 1
                continue
            if c == "/" and i + 1 < n and src[i + 1] == "/":
                while st[0] < n and src[st[0]] != "\n":
                    st[0] += 1
                continue
            if c == "/" and i + 1 < n and src[i + 1] == "*":
                st[0] = i + 2
                while st[0] + 1 < n and not (src[st[0]] == "*" and src[st[0] + 1] == "/"):
                    if src[st[0]] == "\n":
                        st[1] += 1
                    st[0] += 1
                st[0] += 2
                continue
            if src.startswith('"""', i):
                st[0] = i + 3
                literal(raw=True)
                continue
            if c == '"':
                st[0] = i + 1
                literal(raw=False)
                continue
            if in_template:
                if c == "{":
                    depth += 1
                elif c == "}":
                    if depth == 0:
                        st[0] = i + 1
                        return
                    depth -= 1
            st[0] = i + 1

    def literal(raw: bool) -> None:
        start, buf = st[1], []
        while st[0] < n:
            i = st[0]
            c = src[i]
            if raw and src.startswith('"""', i):
                j = i
                while j < n and src[j] == '"':
                    j += 1
                buf.append('"' * (j - i - 3))        # a run of quotes ends the raw string at its LAST three
                st[0] = j
                break
            if not raw and c == '"':
                st[0] = i + 1
                break
            if c == "$" and i + 1 < n and src[i + 1] == "{":
                st[0] = i + 2
                code(in_template=True)
                continue
            if not raw and c == "\\" and i + 1 < n:
                e = src[i + 1]
                h = src[i + 2:i + 6]
                if e == "u" and len(h) == 4 and all(x in "0123456789abcdefABCDEF" for x in h):
                    buf.append(chr(int(h, 16)))
                    st[0] = i + 6
                    continue
                buf.append(e)
                st[0] = i + 2
                continue
            if c == "\n":
                st[1] += 1
                if not raw:
                    st[0] = i + 1
                    break
            buf.append(c)
            st[0] = i + 1
        out.append((start, "".join(buf)))

    code(in_template=False)
    return out


def check_kotlin(path: Path, cov: dict[str, set[int]]) -> list[str]:
    src = path.read_text(encoding="utf-8", errors="replace")
    lines = src.splitlines()
    findings, seen = [], set()
    for lineno, text in _kotlin_strings(src):
        if _pragma_at(lines, lineno):
            continue
        for ch in text:
            cp = ord(ch)
            if cp in ALWAYS_OK or cp < 0x20 or 0x7F <= cp < 0xA0 or (lineno, cp) in seen:
                continue
            missing = sorted(f for f, cps in cov.items() if cp not in cps)
            if missing:
                seen.add((lineno, cp))
                name = unicodedata.name(ch, "?")
                findings.append(
                    f"{path}:{lineno}: SYM002 {ch!r} U+{cp:04X} ({name}) "
                    f"is missing from {len(missing)}/{len(cov)} locked faces: "
                    f"{', '.join(missing)}\n"
                    f"    -> draw it as a shape, or use an ASCII form; a glyph the face "
                    f"lacks is silent tofu on the glass (DESIGN.md §Type)")
    return findings


# SEC001 — no token reaches a log line (APK 0.64 R2, review 1b RE-8).
#
# Adam's rule: a config secret is never displayed. `damage.log` is 0644 under a 0755 home, and the
# phone's log ring is served; a `Log.` call whose text interpolates the token puts it in both. The
# start banner printed `?token=${cfg.token}` until R2. Read: every "…" and raw string literal whose
# opening quote lies inside the parentheses of a `Log.<x>(` call, and the names in its templates
# (`$name`, and every identifier of `${…}` outside a string nested in it); a name whose lower case
# ends in `token` is a finding. `\$token` (an escaped dollar) is text, not a template. The walk
# knows comments and char literals as `_kotlin_strings` does, and a template's nested strings
# and braces.
SEC_NAME = re.compile(r"[A-Za-z_][A-Za-z0-9_]*")
LOG_CALL = re.compile(r"(?<![A-Za-z0-9_])Log\.[a-z]\s*\(")


def _kotlin_log_templates(src: str):
    """(line, [names in templates]) for every string literal opened inside a `Log.<x>(` call."""
    out, i, line, n = [], 0, 1, len(src)
    depth, calls = 0, []                     # code paren depth; the depths at which Log calls opened

    def string(i, line, raw):
        """Reads one string literal from just past its opening quote(s): (end, line, names)."""
        names = []
        while i < n:
            if raw and src.startswith('"""', i):
                while src.startswith('"', i + 3):   # a raw string whose text ends with quotes
                    i += 1
                return i + 3, line, names
            c = src[i]
            if not raw and c == '"':
                return i + 1, line, names
            if c == "\n":
                if not raw:
                    return i + 1, line + 1, names    # a "…" string never passes its line
                line += 1
            if not raw and c == "\\":
                i += 2; continue
            if c == "$" and i + 1 < n and src[i + 1] == "{":
                i, line, inner = template(i + 2, line)
                names += inner; continue
            if c == "$":
                m = SEC_NAME.match(src, i + 1)
                if m:
                    names.append(m.group(0)); i = m.end(); continue
            i += 1
        return i, line, names

    def template(i, line):
        """Reads a `${…}` body from just past `${`: (end, line, identifiers outside nested strings)."""
        names, braces = [], 1
        while i < n:
            c = src[i]
            if c == "\n":
                line += 1
            if src.startswith('"""', i):
                i, line, inner = string(i + 3, line, True); names += inner; continue
            if c == '"':
                i, line, inner = string(i + 1, line, False); names += inner; continue
            if c == "{":
                braces += 1
            elif c == "}":
                braces -= 1
                if braces == 0:
                    return i + 1, line, names
            m = SEC_NAME.match(src, i)
            if m and (i == 0 or not (src[i - 1].isalnum() or src[i - 1] == "_")):
                names.append(m.group(0)); i = m.end(); continue
            i += 1
        return i, line, names

    while i < n:
        c = src[i]
        if c == "\n":
            line += 1; i += 1; continue
        if c == "'":
            j = i + 1
            if j < n and src[j] == "\\":
                j += 1
            j += 1
            if j < n and src[j] == "'":
                i = j + 1; continue
            i += 1; continue
        if c == "/" and i + 1 < n and src[i + 1] == "/":
            while i < n and src[i] != "\n":
                i += 1
            continue
        if c == "/" and i + 1 < n and src[i + 1] == "*":
            i += 2
            nest = 1
            while i < n and nest:
                if src.startswith("/*", i):
                    nest += 1; i += 2; continue
                if src.startswith("*/", i):
                    nest -= 1; i += 2; continue
                if src[i] == "\n":
                    line += 1
                i += 1
            continue
        if c == '"':
            raw = src.startswith('"""', i)
            start = line
            i, line, names = string(i + (3 if raw else 1), line, raw)
            if calls:
                out.append((start, names))
            continue
        m = LOG_CALL.match(src, i)
        if m:
            depth += 1
            calls.append(depth)
            i = m.end(); continue
        if c == "(":
            depth += 1
        elif c == ")":
            if calls and calls[-1] == depth:
                calls.pop()
            depth -= 1
        i += 1
    return out


def check_kotlin_secrets(path: Path) -> list[str]:
    src = path.read_text(encoding="utf-8", errors="replace")
    findings = []
    for lineno, names in _kotlin_log_templates(src):
        bad = sorted({nm for nm in names if nm.lower().endswith("token")})
        if bad:
            findings.append(
                f"{path}:{lineno}: SEC001 a Log line interpolates {', '.join(bad)}\n"
                f"    -> a config secret is never displayed: say where it is (`?token=…`, config.json), "
                f"never its value (damage.log is 0644; the phone's log ring is served)")
    return findings


# RO001 — the bus watcher only READS Adam's home hub (build W, R6 §2 and P17; the lead's decision E.3).
#
# Context: Damage's PC reads his own home hub to raise notices on his glasses and phone; it never writes to
# it. "Only reads" is held in code by `HaReader` (one private `get`, no method or body parameter) and held
# HERE across the whole package, so a later file cannot add a second way in. Over every `*.kt` under
# `core/src/main/kotlin/wm/damage/core/bastion/` (comments skipped, string literals read as literals):
# exactly ONE `Http.request(` site in the package, its first argument the literal "GET" (no template, no
# name, no reference `Http::request`); no string literal equal, in any case, to POST/PUT/PATCH/DELETE; and no
# other HTTP client in code (`openConnection`, `openStream`, `HttpURLConnection`, `java.net.http`). Runs on the
# repo run only (the rule is about the package as a whole).
RO_DIR = "core/src/main/kotlin/wm/damage/core/bastion"
RO_VERBS = {"POST", "PUT", "PATCH", "DELETE"}
RO_SITE = re.compile(r"(?<![A-Za-z0-9_])Http\s*(?:\.|::)\s*request(?![A-Za-z0-9_])")
RO_CLIENTS = re.compile(r"(?<![A-Za-z0-9_])(openConnection|openStream|HttpURLConnection|java\.net\.http)(?![A-Za-z0-9_])")


def _kotlin_code(src: str):
    """(code, literals) for RO001: `code` is the source with comments and char literals blanked and every
    string literal's own text blanked (its opening quote kept at its offset; a template's `${…}` code stays
    code); `literals` maps each literal's opening offset to (line, text, templated, end offset). The walk is
    `_kotlin_strings`'s (block comments nest here, as Kotlin's do); `\\uXXXX` escapes are decoded."""
    n = len(src)
    out = list(src)
    lits: dict[int, tuple[int, str, bool, int]] = {}
    st = [0, 1]                                      # position, line

    def blank(i: int, j: int) -> None:
        for k in range(i, min(j, n)):
            if out[k] != "\n":
                out[k] = " "

    def code(in_template: bool) -> None:
        depth = 0
        while st[0] < n:
            i = st[0]
            c = src[i]
            if c == "\n":
                st[1] += 1; st[0] = i + 1; continue
            if c == "'":
                j = i + 1
                if j < n and src[j] == "\\":
                    j += 1
                    if j < n and src[j] == "u":
                        j += 4
                j += 1
                if j < n and src[j] == "'":
                    blank(i, j + 1); st[0] = j + 1; continue
                st[0] = i + 1; continue
            if src.startswith("//", i):
                j = src.find("\n", i)
                j = n if j < 0 else j
                blank(i, j); st[0] = j; continue
            if src.startswith("/*", i):
                j, nest = i + 2, 1
                while j < n and nest:
                    if src.startswith("/*", j):
                        nest += 1; j += 2; continue
                    if src.startswith("*/", j):
                        nest -= 1; j += 2; continue
                    if src[j] == "\n":
                        st[1] += 1
                    j += 1
                blank(i, j); st[0] = j; continue
            if src.startswith('"""', i):
                st[0] = i + 3; literal(i, True); continue
            if c == '"':
                st[0] = i + 1; literal(i, False); continue
            if in_template:
                if c == "{":
                    depth += 1
                elif c == "}":
                    if depth == 0:
                        st[0] = i + 1; return
                    depth -= 1
            st[0] = i + 1

    def literal(open_at: int, raw: bool) -> None:
        line, buf, templated = st[1], [], False
        blank(open_at + 1, st[0])                    # a raw literal's second and third quotes
        while st[0] < n:
            i = st[0]
            c = src[i]
            if raw and src.startswith('"""', i):
                j = i
                while j < n and src[j] == '"':
                    j += 1
                buf.append('"' * (j - i - 3))
                blank(i, j); st[0] = j; break
            if not raw and c == '"':
                blank(i, i + 1); st[0] = i + 1; break
            if c == "$" and i + 1 < n and src[i + 1] == "{":
                templated = True
                blank(i, i + 2); st[0] = i + 2
                code(in_template=True)
                blank(st[0] - 1, st[0])              # the template's closing brace
                continue
            if c == "$" and i + 1 < n and (src[i + 1].isalpha() or src[i + 1] == "_"):
                templated = True
            if not raw and c == "\\" and i + 1 < n:
                e, h = src[i + 1], src[i + 2:i + 6]
                if e == "u" and len(h) == 4 and all(x in "0123456789abcdefABCDEF" for x in h):
                    buf.append(chr(int(h, 16))); blank(i, i + 6); st[0] = i + 6; continue
                buf.append(e); blank(i, i + 2); st[0] = i + 2; continue
            if c == "\n":
                st[1] += 1
                if not raw:
                    st[0] = i + 1; break
            buf.append(c); blank(i, i + 1); st[0] = i + 1
        lits[open_at] = (line, "".join(buf), templated, st[0])

    code(in_template=False)
    return "".join(out), lits


def check_readonly(pkg: Path) -> list[str]:
    files = sorted(pkg.rglob("*.kt")) if pkg.is_dir() else []
    if not files:
        return []
    findings, sites = [], []
    for path in files:
        src = path.read_text(encoding="utf-8", errors="replace")
        code, lits = _kotlin_code(src)

        def line_of(off: int) -> int:
            return code.count("\n", 0, off) + 1

        def skip(j: int) -> int:
            while j < len(code) and code[j].isspace():
                j += 1
            return j

        for m in RO_SITE.finditer(code):
            ln = line_of(m.start())
            sites.append(f"{path}:{ln}")
            j = skip(m.end())
            lit = lits.get(skip(j + 1)) if j < len(code) and code[j] == "(" else None
            ok = lit is not None and lit[1] == "GET" and not lit[2] and skip(lit[3]) < len(code) \
                and code[skip(lit[3])] in ",)"
            if not ok:
                findings.append(
                    f"{path}:{ln}: RO001 an Http.request whose method is not the literal \"GET\"\n"
                    f"    -> the bus watcher only reads the hub: the one request site passes \"GET\" and nothing else")
        for off, (ln, text, _, _) in lits.items():
            if text.upper() in RO_VERBS:
                findings.append(
                    f"{path}:{ln}: RO001 a string literal {text!r} in the bus watcher's package\n"
                    f"    -> the bus watcher only reads the hub; a write method has no place here")
        for m in RO_CLIENTS.finditer(code):
            findings.append(
                f"{path}:{line_of(m.start())}: RO001 {m.group(1)} in the bus watcher's package\n"
                f"    -> the hub is read only through HaReader's one Http.request(\"GET\", ...) site")
    if len(sites) != 1:
        findings.append(
            f"{pkg}: RO001 {len(sites)} Http.request sites in the bus watcher's package, exactly one wanted "
            f"(HaReader.get){': ' + ', '.join(sites) if sites else ''}")
    return findings


# IMP001 — no new crossing between the kernel side and the glasses side (REPLAN.md §18.2 item 5; final_form.md
# §13). The kernel (`app`) and the glasses face are to come apart at a build boundary; the crossings standing on
# 2026-11-30 are re-cut as each piece is next touched, and none is added meanwhile. Over every `*.kt` under
# `core/src/main/kotlin/wm/damage/core/` (comments and string literals skipped, `_kotlin_code`'s walk): a file of
# one side naming a package of the other, by an import or by a qualified name in code, is a finding unless the
# (file, package) pair is in IMP_KNOWN; a listed pair no longer in the tree is a finding too, so the list only gets
# shorter. Packages on neither side (windows, web, bastion, content, net, util) and the desktop and phone modules
# are not checked. Runs on the repo run only (the stale half needs the whole tree).
IMP_DIR = "core/src/main/kotlin/wm/damage/core"
IMP_KERNEL = {"app"}
IMP_GLASSES = {"shell", "comp", "motion", "geom", "gfx", "local", "wire", "transport", "text", "sim", "replica"}
IMP_REF = re.compile(r"(?<![A-Za-z0-9_.])wm\.damage\.core\.([A-Za-z0-9_]+)\s*\.")
IMP_KNOWN = {    # (file under IMP_DIR, the other side's package it names), read from the tree on 2026-11-30
    # the kernel side naming the glasses side: 12 files, 14 pairs
    ("app/AppHost.kt", "comp"), ("app/Health.kt", "shell"), ("app/Migrate.kt", "shell"),
    ("app/NoticeMirror.kt", "shell"), ("app/Notices.kt", "comp"), ("app/Notices.kt", "shell"),
    ("app/OpLog.kt", "comp"), ("app/OpQueue.kt", "shell"), ("app/PcScopes.kt", "shell"),
    ("app/PhoneHealth.kt", "shell"), ("app/PhoneHealth.kt", "transport"), ("app/RecordStore.kt", "shell"),
    ("app/Windows.kt", "shell"), ("app/WorkingCopy.kt", "shell"),
    # the glasses side naming the kernel: 5 files, 5 pairs
    ("shell/Notifications.kt", "app"), ("shell/SettingsCore.kt", "app"), ("shell/SettingsMigration.kt", "app"),
    ("shell/Shell.kt", "app"), ("shell/WindowContract.kt", "app"),
    # Shell.kt's functions that name the kernel, in the files they were cut into
    ("shell/ShellInput.kt", "app"), ("shell/ShellNotices.kt", "app"), ("shell/ShellTypography.kt", "app"),
}


def _imp_side(pkg: str) -> str | None:
    return "kernel" if pkg in IMP_KERNEL else "glasses" if pkg in IMP_GLASSES else None


def check_imports(root: Path, known: set[tuple[str, str]] = IMP_KNOWN) -> list[str]:
    findings, seen = [], set()
    for path in sorted(root.rglob("*.kt")):
        rel = path.relative_to(root).as_posix()
        side = _imp_side(rel.split("/")[0])
        if side is None:
            continue
        code, _ = _kotlin_code(path.read_text(encoding="utf-8", errors="replace"))
        for m in IMP_REF.finditer(code):
            pkg = m.group(1)
            if _imp_side(pkg) in (None, side) or (rel, pkg) in seen:
                continue
            seen.add((rel, pkg))
            if (rel, pkg) not in known:
                findings.append(
                    f"{path}:{code.count(chr(10), 0, m.start()) + 1}: IMP001 a new crossing: the {side} side "
                    f"names `wm.damage.core.{pkg}`\n"
                    f"    -> the kernel (`app`) and the glasses face come apart at a build boundary "
                    f"(REPLAN.md §18.2 item 5): no new import or qualified name across it")
    for rel, pkg in sorted(known - seen):
        findings.append(f"{root / rel}: IMP001 the listed crossing ({rel!r}, {pkg!r}) is no longer in the tree\n"
                        f"    -> remove it from IMP_KNOWN: the list only gets shorter")
    return findings


# ---------------------------------------------------------------------------
# GEO — validate the geometry the spec DECLARES. DESIGN.md §2.3's cell table is the
# current source of truth for the shell's layout, and it is machine-readable. Both real
# layout bugs so far (the 96/128/96 ribbon, the 250 px notification) were errors in that
# table, found by eye. This finds them by build.
def check_design_table(design: Path) -> list[str]:
    if not design.exists():
        return [f"{design}: GEO000 spec not found; cannot validate declared geometry"]
    findings, cells, rows = [], {}, 0
    for lineno, line in enumerate(design.read_text(encoding="utf-8").splitlines(), 1):
        parts = [c.strip() for c in line.split("|")[1:-1]]
        if len(parts) != 6:
            continue
        try:
            x, w, y, h = (int(parts[2]), int(parts[3]), int(parts[4]), int(parts[5]))
        except ValueError:
            continue
        rows += 1
        name = (parts[1] or parts[0]).strip("* `") or f"row{lineno}"
        rect = G.Rect(x, y, w, h)
        cells[f"{name}@{lineno}"] = rect
        findings += [f"{design}:{lineno}: {e}" for e in G.check_rect(rect, what=name)]
    if not rows:
        findings.append(f"{design}: GEO000 no geometry rows parsed — has the cell table moved?")
    for a, b in ((a, b) for i, a in enumerate(cells) for b in list(cells)[i + 1:]):
        ra, rb = cells[a], cells[b]
        if ra.y == rb.y and ra.h == rb.h and ra.overlaps(rb):
            findings.append(f"{design}: GEO007 declared cells {a} {ra} and {b} {rb} overlap")
    return findings


# ---------------------------------------------------------------------------
# BUD005 — ink coverage, measured from the rendered surface (DESIGN.md §4.2).
INK_BUDGETS = {"main-active": 0.15, "main-resting": 0.05, "window-list": 0.15,
               "window-doc": 0.25, "notification": 0.25, "emergency": 0.25,
               "switcher": 0.25, "silent": 0.02, "silent-notif": 0.02}


def check_ink_budgets(shots: Path) -> list[str]:
    try:
        from PIL import Image
    except ImportError:
        return [f"{shots}: BUD000 Pillow unavailable; cannot measure ink"]
    findings = []
    for name, budget in sorted(INK_BUDGETS.items()):
        png = shots / f"{name}.png"
        if not png.exists():
            findings.append(f"{shots}: BUD006 no render for surface {name!r} — "
                            f"an unrendered surface is an unchecked one")
            continue
        im = Image.open(png).convert("L")
        hist = im.histogram()                       # faster and not deprecated
        lit, total = sum(hist[9:]), im.width * im.height
        findings += [f"{png}: {e}" for e in G.check_ink(lit, total, budget, surface=name)]
    return findings


def check_doc_matches_renders(design: Path, shots: Path) -> list[str]:
    """BUD007 — DESIGN.md's stated measured ink must match the actual renders.

    Documentation disagreeing with reality is this project's recurring failure mode; every
    correction so far came from prose that had drifted from working code. This closes that
    loop for the one table that is claimed as measured.
    """
    import re
    try:
        from PIL import Image
    except ImportError:
        return []
    if not design.exists():
        return []
    label_to_shot = {"Main, active": "main-active", "Main, resting": "main-resting",
                     "notification box": "notification", "emergency banner": "emergency",
                     "switcher": "switcher", "silent mode": "silent",
                     "window, list mode": "window-list", "window, document mode": "window-doc"}
    findings, checked = [], 0
    for m in re.finditer(r"\| ([A-Za-z, ]+?) \| \u2264 ?([\d.]+) ?% \| \*\*([\d.]+) ?%\*\*", 
                         design.read_text(encoding="utf-8")):
        label, _budget, claimed = m.group(1).strip(), float(m.group(2)), float(m.group(3))
        shot = label_to_shot.get(label)
        if not shot:
            continue
        png = shots / f"{shot}.png"
        if not png.exists():
            continue
        im = Image.open(png).convert("L")
        actual = sum(im.histogram()[9:]) / (im.width * im.height) * 100
        checked += 1
        if abs(actual - claimed) > 0.15:
            findings.append(
                f"{design}: BUD007 the spec claims surface {label!r} measures {claimed:.1f}% ink "
                f"but {png.name} actually measures {actual:.1f}% — regenerate the shots or fix "
                f"the table; a stale 'measured' number is worse than no number")
    if checked == 0:
        findings.append(f"{design}: BUD007 parsed no measured-ink rows — has the table moved?")
    return findings


# ---------------------------------------------------------------------------
def selftest() -> int:
    """Prove each rule fires. A gate nobody has seen fail is a gate nobody trusts."""
    cases = [
        ("GEO001 x", G.check_rect(G.Rect(250, 100, 100, 50)), "GEO001"),
        ("GEO001 y", G.check_rect(G.Rect(100, 33, 100, 50)), "GEO001"),
        ("GEO002 bounds", G.check_rect(G.Rect(600, 400, 100, 100)), "GEO002"),
        ("GEO003 degenerate", G.check_rect(G.Rect(0, 0, 0, 10)), "GEO003"),
        ("BUD005 ink", G.check_ink(50, 100, 0.15, surface="x"), "BUD005"),
    ]

    # SYM002 needs a file and the real cmaps; the interesting half is the
    # SCANNER — a regex over Kotlin reports half this repo's prose as string
    # content, so the walk that skips comments is what is proved here.
    import tempfile
    kt = ('/* a block comment with \u2508 in it */\n'
          '// a line comment with \u276f in it\n'
          'val a = "safe text"\n'
          'val b = "tofu \u2508 here"\n'
          # a CHAR literal holding a quote, with a real literal after it ON
          # THE SAME LINE: without the walker's char branch the quote inside
          # it opens a string, the parity flips, and line 5's tofu is read as
          # CODE and never reported (Journal.kt writes three of these)
          "val q = '\"'; val c = \"and \u2508 after a char literal\"\n"
          # 0.65 P7 item 8 (GG-6): a literal NESTED in a template, a `\\uXXXX` escape, and a template body that
          # spans lines with its nested literal on the first line — the old walk read the first as code, the second
          # as the text `u2508`, and the third's literal as code too (a `"` ended the string at the newline)
          'val d = "x ${f("nested \u2508")} y"\n'
          'val e = "escaped \\u2508 here"\n'
          'val h = "a ${f("first \u2508",\n'
          '    y)} b"\n')
    with tempfile.NamedTemporaryFile("w", suffix=".kt", delete=False) as f:
        f.write(kt)
        tmp = Path(f.name)
    try:
        found = check_kotlin(tmp, load_coverage())
        cases.append(("SYM002 kotlin literal", found, "SYM002"))
        cases.append(("SYM002 skips comments",
                      ["ok"] if any(":4:" in g for g in found) and
                      not any(":1:" in g or ":2:" in g for g in found) else [], "ok"))
        # the char-literal branch: line 5's literal must still be scanned
        cases.append(("SYM002 past a char literal",
                      ["ok"] if any(":5:" in g for g in found) else [], "ok"))
        cases.append(("SYM002 a literal in a template",
                      ["ok"] if any(":6:" in g and "U+2508" in g for g in found) else [], "ok"))
        cases.append(("SYM002 a \\uXXXX escape",
                      ["ok"] if any(":7:" in g and "U+2508" in g for g in found) else [], "ok"))
        cases.append(("SYM002 a template over lines",
                      ["ok"] if any(":8:" in g and "U+2508" in g for g in found) else [], "ok"))
    finally:
        tmp.unlink()

    # SEC001 (R2, RE-8): synthetic Kotlin only — no real token is read or printed here. Lines 1, 2, 3
    # and 5 must be found (a plain template, a property in braces, a name ending in Token, the literal
    # of a call spread over lines 4-5); lines 6-10 must not (the text `?token=…`, an escaped dollar, a
    # token outside any Log call, a token named only in a comment, a string nested in a template that
    # merely SAYS token).
    sec = ('Log.i("x", "url ?token=$token")\n'
           'Log.w(TAG, "a ${cfg.token} b")\n'
           'Log.e("x", "c $setupToken d", e)\n'
           'Log.i("x",\n "e ${f(cfg.token)}")\n'
           'Log.i("x", "url ?token=\u2026 (in config.json)")\n'
           'Log.i("x", "plain \\$token text")\n'
           'val u = "?token=$token"; Log.i("x", "f")\n'
           'Log.i("x", "g") // "$token"\n'
           'Log.i("x", "h ${f("token")}")\n')
    with tempfile.NamedTemporaryFile("w", suffix=".kt", delete=False) as f:
        f.write(sec)
        tmp = Path(f.name)
    try:
        hits = check_kotlin_secrets(tmp)
        lines_hit = sorted(int(h.split(":")[1]) for h in hits)
        cases.append(("SEC001 a token in a Log line", hits, "SEC001"))
        cases.append(("SEC001 four found, five silent",
                      ["ok"] if lines_hit == [1, 2, 3, 5] else [f"lines {lines_hit}"], "ok"))
    finally:
        tmp.unlink()

    # RO001 (build W, R6 T19): synthetic packages only. A clean one — the one GET site, with POST, a second
    # Http.request and openConnection named only in comments and a longer string — stays silent; a second
    # Http.request, a "POST" literal, a non-literal method and an openConnection each fire.
    import shutil
    clean = ('/* Http.request("POST", u) and openConnection are named in a comment only */\n'
             'class R(private val base: String) {\n'
             '    // a second Http.request("GET", x) in a line comment\n'
             '    private fun get(path: String) = Http.request("GET", base + path, mapOf("Connection" to "close"))\n'
             '    val note = "POST is never sent; openConnection is not used"\n'
             '    val q = \'"\'; val t = "after a char literal"\n'
             '}\n')
    ro_cases = {
        "clean": {"R.kt": clean},
        "a second Http.request": {"R.kt": clean, "S.kt": 'fun s(u: String) = Http.request("GET", u)\n'},
        "a \"POST\" literal": {"R.kt": clean, "S.kt": 'val m = "post"\n'},
        "a non-literal method": {"R.kt": clean.replace('Http.request("GET",', 'Http.request(method,')},
        "an openConnection": {"R.kt": clean, "S.kt": 'fun s(u: java.net.URL) = u.openConnection()\n'},
    }
    ro_hits = {}
    for label, files in ro_cases.items():
        d = Path(tempfile.mkdtemp(prefix="ro001-"))
        try:
            for name, text in files.items():
                (d / name).write_text(text, encoding="utf-8")
            ro_hits[label] = check_readonly(d)
        finally:
            shutil.rmtree(d)
    cases.append(("RO001 a clean package is silent",
                  ["ok"] if not ro_hits["clean"] else ro_hits["clean"], "ok"))
    for label in ("a second Http.request", "a \"POST\" literal", "a non-literal method", "an openConnection"):
        cases.append((f"RO001 {label}", ro_hits[label], "RO001"))

    # IMP001 (stage IL): synthetic trees only, listing app/A.kt -> shell and shell/S.kt -> app. The listed pair
    # each way, an import of a package on neither side, and the other side named only in a comment or a string
    # stay silent; a new crossing each way, one by a qualified name alone, and a listed pair gone are each found.
    listed = {"app/A.kt": "package wm.damage.core.app\nimport wm.damage.core.shell.Shell\n",
              "shell/S.kt": "package wm.damage.core.shell\nimport wm.damage.core.app.Op\n"}
    imp_cases = {
        "a listed crossing passes": listed,
        "a package on neither side passes": {**listed, "app/B.kt": "import wm.damage.core.util.Clock\n",
                                             "shell/T.kt": "import wm.damage.core.windows.Feed\n"},
        "a comment or a string passes": {**listed, "app/B.kt": "// wm.damage.core.comp.Journal\n"
                                         'val s = "wm.damage.core.comp.Journal"\n'},
        "a new kernel -> glasses": {**listed, "app/B.kt": "import wm.damage.core.comp.Journal\n"},
        "a new glasses -> kernel": {**listed, "motion/M.kt": "import wm.damage.core.app.Op\n"},
        "a qualified name alone": {**listed, "app/B.kt": "val r: wm.damage.core.geom.Rect? = null\n"},
        "a listed crossing gone": {"app/A.kt": listed["app/A.kt"]},
    }
    imp_hits = {}
    for label, files in imp_cases.items():
        d = Path(tempfile.mkdtemp(prefix="imp001-"))
        try:
            for name, text in files.items():
                (d / name).parent.mkdir(parents=True, exist_ok=True)
                (d / name).write_text(text, encoding="utf-8")
            imp_hits[label] = check_imports(d, {("app/A.kt", "shell"), ("shell/S.kt", "app")})
        finally:
            shutil.rmtree(d)
    for label, hits in imp_hits.items():
        silent = label.endswith("passes")
        cases.append((f"IMP001 {label}", (["ok"] if not hits else hits) if silent else hits,
                      "ok" if silent else "IMP001"))

    ok = True
    for label, got, expect in cases:
        hit = any(expect in g for g in got)
        print(f"  {'PASS' if hit else 'FAIL'}  {label:30s} -> {got[0][:74] if got else '(silent)'}")
        ok &= hit
    good = G.check_rect(G.Rect(16, 34, 608, 416))
    print(f"  {'PASS' if not good else 'FAIL'}  {'valid geometry stays silent':30s} -> "
          f"{good or '(silent)'}")
    ok &= not good
    # "all rules fire" was computed over the `cases` list alone, so a rule with no case at all —
    # or one whose case had quietly stopped naming it — could stop firing forever and this line
    # still said every rule fired (2026-09-16 review). The claim is now checked against the rule
    # ids the two files define, and the ones with no case are NAMED rather than counted as fired.
    # POP P6a: a Python tool with no extension (`tools/damage-show`) is linted as the `.py` tools are
    with tempfile.TemporaryDirectory() as td:
        t = Path(td) / "tools"
        t.mkdir()
        (t / "show").write_text("#!/usr/bin/env python3\nprint('x')\n")
        (t / "run").write_text("#!/bin/sh\necho x\n")
        (t / "a.py").write_text("x = 1\n")
        names = sorted(f.name for f in python_files(Path(td)))
    good = names == ["a.py", "show"]
    print(f"  {'PASS' if good else 'FAIL'}  {'an extensionless Python tool':30s} -> {names}")
    ok &= good
    fired = {e for _, got, e in cases for g in got if e in g}
    missing = sorted(RULE_IDS - fired)
    if missing:
        print(f"\n  {len(missing)} rule(s) have no selftest case: {', '.join(missing)}")
    print(f"\nselftest: {'every rule with a case fires' if ok else 'A RULE DID NOT FIRE'}"
          + (f" ({len(fired)} of {len(RULE_IDS)} rules covered)" if missing else " (every rule covered)"))
    return 0 if ok else 1


#: every rule id `lint.py` and `tools/geometry.py` define — the selftest names the ones it does
#: not exercise rather than reporting "all rules fire" over the cases it happens to have.
#: (The stereo, budget, frame-wall and fid rules are `Geometry.kt`'s; retired here 2026-09-16.)
RULE_IDS = {
    "GEO000", "GEO001", "GEO002", "GEO003", "GEO007",
    "BUD000", "BUD005", "BUD006", "BUD007",
    "SYM001", "SYM002",
    "SEC001",
    "RO001",
    "IMP001",
}


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("paths", nargs="*", default=None)
    ap.add_argument("--faces", action="store_true", help="show coverage for the locked faces")
    ap.add_argument("--codepoint", nargs="+", metavar="CHAR", help="check specific characters")
    ap.add_argument("--all-strings", action="store_true",
                    help="check every literal, not just those passed to a drawing call")
    ap.add_argument("--selftest", action="store_true", help="prove every rule fires")
    ap.add_argument("--no-geometry", action="store_true", help="skip the GEO/BUD passes")
    args = ap.parse_args()
    if args.selftest:
        return selftest()
    cov = load_coverage()

    if args.faces:
        print(f"{'locked face':16s} {'glyphs':>8s}  role")
        for fam, cps in cov.items():
            print(f"{fam:16s} {len(cps):8,d}  {LOCKED_FACES[fam]}")
        return 0

    if args.codepoint:
        bad = 0
        for item in args.codepoint:
            for ch in item:
                cp = ord(ch)
                missing = sorted(f for f, c in cov.items() if cp not in c)
                mark = "OK  " if not missing else "FAIL"
                bad += bool(missing)
                print(f"{mark} {ch!r} U+{cp:04X} {unicodedata.name(ch, '?')}"
                      + (f"  missing from: {', '.join(missing)}" if missing else ""))
        return 1 if bad else 0

    roots = [Path(p) for p in (args.paths or [Path(__file__).resolve().parent.parent])]
    files: list[Path] = []
    for r in roots:
        files.extend(python_files(r) if r.is_dir() else [r])
    # reference/ is other people's code; venv/ is vendored; research/ renders mockups with
    # a pinned face and is measurement code, not shell code. Pass a path explicitly to
    # lint any of them anyway.
    if not args.paths:
        skip = ("reference/", "/venv/", "research/")
        files = [f for f in files if not any(k in str(f) for k in skip)]

    findings = [f for path in files for f in check_file(path, cov, args.all_strings)]
    kt: list[Path] = []
    if not args.paths:
        root = Path(__file__).resolve().parent.parent
        for r in KOTLIN_ROOTS:
            kt.extend(sorted((root / r).rglob("*.kt")))
    else:
        for r in roots:
            kt.extend(sorted(r.rglob("*.kt")) if r.is_dir() else ([r] if r.suffix == ".kt" else []))
    findings += [f for path in kt for f in check_kotlin(path, cov)]
    findings += [f for path in kt for f in check_kotlin_secrets(path)]
    if not args.paths:
        findings += check_readonly(Path(__file__).resolve().parent.parent / RO_DIR)
        findings += check_imports(Path(__file__).resolve().parent.parent / IMP_DIR)
    if not args.paths and not args.no_geometry:
        root = Path(__file__).resolve().parent.parent
        findings += check_design_table(root / "DESIGN.md")
        findings += check_ink_budgets(root / "design" / "shots")
        findings += check_doc_matches_renders(root / "DESIGN.md", root / "design" / "shots")
    for f in findings:
        print(f)
    scope = "all string literals" if args.all_strings else f"strings passed to {sorted(DRAW_FUNCS)}"
    print(f"lint: {len(files)} python + {len(kt)} kotlin file(s), {len(findings)} finding(s)   "
          f"[scope: {scope}, and every kotlin literal]")
    return 1 if findings else 0


if __name__ == "__main__":
    sys.exit(main())
