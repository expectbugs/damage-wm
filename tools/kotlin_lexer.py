"""A lexer for Kotlin source: its tokens, its comments, and each line's kind (code, comment, a `// ----` marker, blank).

Context for the reader: Damage is Adam's own window manager for his own G2 glasses, phone and PC (display and
interface work on a personal device). This module reads a text and returns its tokens; it reads no file and runs
nothing. tools/comment_only_diff.py compares two versions of a file by it; `python3 tools/comment_only_diff.py
--selftest` is this lexer's check (strings, raw strings, chars, templates and nested comments, each read as Kotlin
reads it), run after any change to it.

`Src(text)` raises ValueError where it cannot read the text (an unclosed comment, string, template or bracket, a
bracket mismatch, a char literal it does not know). `POINTER` is the `// Its functions:` line under each of Shell.kt's
section markers, naming the file that holds that section's functions; a marker is a line `MARKER` matches, as
tools/gate_steps.py reads it."""
import bisect, re

from gate_steps import MARKER

POINTER = re.compile(r'^\s*// Its functions: (.*)\.$')

# ------------------------------------------------------------------------------------------------- the lexer
# Line comments, nested block comments, strings with escapes and `$name` / `${...}` templates (their code lexed as
# code), raw strings, char literals and backticked names; brackets matched on the code tokens.
OPS3 = ['===', '!==', '?:.', '...', '>>=', '<<=']
OPS2 = ['?.', '?:', '::', '->', '==', '!=', '<=', '>=', '&&', '||', '++', '--', '+=', '-=', '*=', '/=', '%=', '..',
        '!!', '=>']
OPEN, CLOSE = ('{', '(', '[', '${'), ('}', ')', ']', '$}')


class Tok:
    __slots__ = ('kind', 'text', 'start', 'end', 'line', 'eline', 'tmpl', 'skip')

    def __init__(self, kind, text, start, end, tmpl):
        self.kind, self.text, self.start, self.end, self.tmpl, self.skip = kind, text, start, end, tmpl, None


class Src:
    def __init__(self, text):
        self.text = text
        self.ls = [0] + [m.end() for m in re.finditer('\n', text)]
        self.lines = text.split('\n')
        self.toks, self.comments, self.tdepth = [], [], 0
        end = self.code(0, False)
        if end != len(text):
            raise ValueError('the lexer stopped at line %d' % self.line(end))
        for t in self.toks:
            t.line, t.eline = self.line(t.start), self.line(max(t.start, t.end - 1))
        self._match()
        self._classify_lines()

    def line(self, off):
        return bisect.bisect_right(self.ls, off)

    def add(self, kind, text, s, e):
        t = Tok(kind, text, s, e, self.tdepth > 0)
        self.toks.append(t)
        return t

    def code(self, i, in_tmpl):
        s, n, depth = self.text, len(self.text), 0
        while i < n:
            c = s[i]
            if c in ' \t\r\n\f':
                i += 1
            elif s.startswith('//', i):
                j = s.find('\n', i)
                j = n if j < 0 else j
                self.comments.append((i, j))
                i = j
            elif s.startswith('/*', i):
                j, d = i + 2, 1
                while d:
                    if j >= n:
                        raise ValueError('an unclosed comment at line %d' % self.line(i))
                    if s.startswith('/*', j):
                        d, j = d + 1, j + 2
                    elif s.startswith('*/', j):
                        d, j = d - 1, j + 2
                    else:
                        j += 1
                self.comments.append((i, j))
                i = j
            elif s.startswith('"""', i):
                i = self.string(i, True)
            elif c == '"':
                i = self.string(i, False)
            elif c == "'":
                j = i + 1
                if s[j] == '\\':
                    j += 2
                    while s[j] != "'":
                        j += 1
                else:
                    j += 1
                if s[j] != "'":
                    raise ValueError('a char literal at line %d' % self.line(i))
                self.add('char', s[i:j + 1], i, j + 1)
                i = j + 1
            elif c == '`':
                j = s.index('`', i + 1)
                self.add('id', s[i + 1:j], i, j + 1)
                i = j + 1
            elif c.isalpha() or c == '_':
                j = i + 1
                while j < n and (s[j].isalnum() or s[j] == '_'):
                    j += 1
                self.add('id', s[i:j], i, j)
                i = j
            elif c.isdigit():
                j = i + 1
                while j < n and (s[j].isalnum() or s[j] == '_' or (s[j] == '.' and j + 1 < n and s[j + 1].isdigit()
                                                                     and s[j - 1] != '.')):
                    j += 1
                self.add('num', s[i:j], i, j)
                i = j
            elif c == '{':
                depth += 1
                self.add('op', '{', i, i + 1)
                i += 1
            elif c == '}':
                if in_tmpl and depth == 0:
                    return i
                depth -= 1
                self.add('op', '}', i, i + 1)
                i += 1
            else:
                o = None
                for L in (OPS3, OPS2):
                    o = next((o for o in L if s.startswith(o, i)), None)
                    if o:
                        break
                o = o or c
                self.add('op', o, i, i + len(o))
                i += len(o)
        if in_tmpl:
            raise ValueError('an unclosed template')
        return i

    def string(self, i, raw):
        s, n = self.text, len(self.text)
        t = self.add('str', '', i, i)
        j = i + (3 if raw else 1)
        while True:
            if j >= n:
                raise ValueError('an unclosed string at line %d' % self.line(i))
            c = s[j]
            if raw and s.startswith('"""', j):
                while j < n and s[j] == '"':
                    j += 1
                break
            if not raw and c == '"':
                j += 1
                break
            if not raw and c == '\\':
                j += 2
                continue
            if c == '$' and j + 1 < n and s[j + 1] == '{':
                self.add('op', '${', j, j + 2)
                self.tdepth += 1
                k = self.code(j + 2, True)
                self.tdepth -= 1
                self.add('op', '$}', k, k + 1)
                j = k + 1
                continue
            if c == '$' and j + 1 < n and (s[j + 1].isalpha() or s[j + 1] == '_'):
                k = j + 2
                while k < n and (s[k].isalnum() or s[k] == '_'):
                    k += 1
                self.tdepth += 1
                self.add('id', s[j + 1:k], j + 1, k)
                self.tdepth -= 1
                j = k
                continue
            j += 1
        t.end, t.text = j, s[i:j]
        t.skip = len(self.toks)            # the index after the string's template tokens
        return j

    def _match(self):
        pair = dict(zip(CLOSE, OPEN))
        self.match, st = {}, []
        self.encl = [None] * len(self.toks)
        for k, t in enumerate(self.toks):
            self.encl[k] = st[-1] if st else None
            if t.kind != 'op':
                continue
            if t.text in OPEN:
                st.append(k)
            elif t.text in pair:
                if not st:
                    raise ValueError('an unmatched %r at line %d' % (t.text, t.line))
                o = st.pop()
                if self.toks[o].text != pair[t.text]:
                    raise ValueError('a bracket mismatch: %r line %d against %r line %d'
                                     % (self.toks[o].text, self.toks[o].line, t.text, t.line))
                self.match[o], self.match[k] = k, o
        if st:
            raise ValueError('an unclosed bracket at line %d' % self.toks[st[-1]].line)

    def _classify_lines(self):
        n = len(self.lines)
        code, com = [False] * (n + 2), [False] * (n + 2)
        for t in self.toks:
            for L in range(t.line, t.eline + 1):
                code[L] = True
        for a, b in self.comments:
            for L in range(self.line(a), self.line(max(a, b - 1)) + 1):
                com[L] = True
        self.lclass = [None] * (n + 1)
        for L in range(1, n + 1):
            if code[L]:
                self.lclass[L] = 'code'
            elif com[L]:
                self.lclass[L] = 'marker' if MARKER.match(self.lines[L - 1]) else 'comment'
            else:
                self.lclass[L] = 'blank'
