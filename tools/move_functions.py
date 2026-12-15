#!/usr/bin/env python3
"""Cuts one class's private functions out of its Kotlin file into new files of the same package, as extension
functions of the class, by a table of the file's section markers. The state, the nested types and the companion stay.

Context for the reader: Damage is Adam's own window manager for his own G2 glasses, phone and PC (display and
interface work on a personal device). This tool rewrites source files in the work tree by a fixed set of rules and
runs nothing else; tools/move_only_diff.py proves that only the place of the code changed (CLEANUP.md, step 3).

    python3 tools/move_functions.py FILE CLASS TABLE           # write the cut (FILE relative to the repository)
    python3 tools/move_functions.py FILE CLASS TABLE --dry     # print it: per new file its functions and lines, and
                                                               # every function of a listed section that stays, with its rule
    python3 tools/move_functions.py --selftest                 # a small class cut in memory; nothing is read or written

The table (tab-separated; a `#` line is a comment; no line numbers, so a cut can be made again on a changed file):
    section   the marker's exact title        NewFile.kt
    file      NewFile.kt                      what it holds (its header's first sentence)
    function  name                            stay|NewFile.kt     the reason

What moves: a function that is a direct member of CLASS, in a section the table names (a `// ----` marker opens a
section, also one inside a nested type, as tools/gate_steps.py reads them), unless one of these keeps it a member
(each said by --dry):
  non-private (its callers do not change) · override / open / abstract · annotated · it has a receiver already ·
  referenced as `::name` · its name is also the name of another declaration of the class that stays (a function at
  any depth, a property, a nested type, a companion member, a constructor property): a member beats an extension, so
  a call split between the two could bind differently and still compile (an object's or a local class's members are
  a nearer receiver and answer first before and after alike) · its name is a top-level function or
  property of the package (main and test sources) or an explicit import of FILE: an imported extension can rank above
  one of the same package · a `function NAME stay` row.
The rewrites, and nothing else:
  (a) a moved function's head: `CLASS.` before its name (after its type parameters); its `private` becomes `internal`
      when code outside its new file names it, and stays otherwise;
  (b) in FILE: `private` becomes `internal` on a declaration that a moved function names — a property, a function that
      stays, a nested type, a companion member, a constructor property — and `private set` becomes `internal set` on
      a property a moved function assigns;
  (c) each new file: a header comment, FILE's package line, FILE's imports that its code names, and an import for each
      nested type and companion member its code names (never a qualified name);
  and the layout: each moved function leaves FILE with the comment lines directly above it and is de-indented one
  level (a line inside a multi-line string is left as it is); its section's marker stays in FILE where it is, with one
  line under it, `// Its functions: NewFile.kt.`; a new file holds its sections in FILE's order, each under a copy of
  its marker, the functions in FILE's order.
A name is "named" when it occurs as a name in code (not after a `.` other than `this.`, not as a named argument, not a
label, and not where the function declares it as a parameter, a local, a lambda's, a `for`'s or a `catch`'s name).
On a tree already cut (a table file exists and FILE holds a pointer line) it says "already cut" and changes nothing.
Exit status: 0 the cut was written or printed, or the tree is already cut; 1 a selftest case failed; 2 the command
line, the table or the tree is not usable (nothing is written)."""
import bisect, os, re, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
POINTER = re.compile(r'^\s*// Its functions: (.*)\.$')
MARKER = re.compile(r'^\s*// -{4,}\s*(.*)$')

# ------------------------------------------------------------------------------------------------- the lexer
# Line comments, nested block comments, strings with escapes and `$name` / `${...}` templates (their code lexed as
# code), raw strings, char literals and backticked names; brackets matched on the code tokens.
MODS = {'private', 'protected', 'internal', 'public', 'open', 'override', 'abstract', 'final', 'inline', 'suspend',
        'operator', 'infix', 'tailrec', 'external', 'const', 'lateinit', 'data', 'sealed', 'enum', 'inner',
        'companion', 'annotation', 'value', 'expect', 'actual'}
DECL = {'fun', 'val', 'var', 'class', 'interface', 'object', 'init', 'constructor', 'typealias'}
OPS3 = ['===', '!==', '?:.', '...', '>>=', '<<=']
OPS2 = ['?.', '?:', '::', '->', '==', '!=', '<=', '>=', '&&', '||', '++', '--', '+=', '-=', '*=', '/=', '%=', '..',
        '!!', '=>']
CONT = {'=', '.', '?.', ',', '(', '[', ':', '->', '&&', '||', '?:', '+', '-', '*', '/', '%', '!', '==', '!=', '<',
        '<=', '>=', '..', '::', '+=', '-=', '*=', '/=', '%=', '@', 'in', 'is', 'as', '!!'}
OPEN, CLOSE = ('{', '(', '[', '${'), ('}', ')', ']', '$}')
ASSIGN = {'=', '+=', '-=', '*=', '/=', '%=', '++', '--'}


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

    def next_atom(self, k):
        """The index after the atom at k: a bracket group, a string with its templates, or one token."""
        t = self.toks[k]
        if t.kind == 'str':
            return t.skip
        if t.kind == 'op' and t.text in OPEN:
            return self.match[k] + 1
        return k + 1

    def atom_end_tok(self, k):
        t = self.toks[k]
        return self.toks[self.match[k]] if t.kind == 'op' and t.text in OPEN else t

    def skip_mods(self, k, lim):
        """Past annotations and modifiers from k: (the index of the next token, [modifier indices], [annotations])."""
        T, mods, anns = self.toks, [], []
        while k < lim:
            t = T[k]
            if t.text == '@' and t.kind == 'op':
                k += 1
                if T[k].text == '[':
                    anns.append('@[...]')
                    k = self.match[k] + 1
                    continue
                nm = [T[k].text]
                k += 1
                while k + 1 < lim and T[k].text in ('.', ':') and T[k].start == T[k - 1].end and T[k + 1].kind == 'id':
                    nm.append(T[k].text + T[k + 1].text)
                    k += 2
                if k < lim and T[k].text == '(' and T[k].start == T[k - 1].end:
                    k = self.match[k] + 1
                anns.append('@' + ''.join(nm))
            elif t.kind == 'id' and t.text in MODS:
                mods.append(k)
                k += 1
            else:
                break
        return k, mods, anns

    def starts_member(self, k, lim, prev_text, prev_line):
        t = self.toks[k]
        if not ((t.kind == 'id' and (t.text in MODS or t.text in DECL)) or (t.kind == 'op' and t.text == '@')):
            return False
        if prev_line is not None and prev_line == t.line:
            return False
        if prev_text in CONT:
            return False
        j, _, _ = self.skip_mods(k, lim)
        if j >= lim or self.toks[j].text not in DECL:
            return False
        if self.toks[j].text == 'fun' and j + 1 < lim and self.toks[j + 1].text == '(':
            return False                    # an anonymous function in an initializer
        return True

    def members(self, o, c, owner):
        """The members of the body between token o (`{`) and c (`}`)."""
        out, cur = [], None
        prev_text, prev_line, k = '{', None, o + 1
        while k < c:
            is_m = self.starts_member(k, c, prev_text, prev_line)
            if is_m or cur is None:
                cur = {'start': k, 'atoms': [], 'owner': owner, 'other': not is_m}
                out.append(cur)
            cur['atoms'].append(k)
            e = self.atom_end_tok(k)
            prev_text, prev_line = e.text if e.kind == 'op' else ('"' if e.kind == 'str' else e.text), e.eline
            k = self.next_atom(k)
        for m in out:
            self._describe(m)
        return out

    def _describe(self, m):
        T, atoms, k0 = self.toks, m['atoms'], m['start']
        lim = self.next_atom(atoms[-1])
        m['decl_line'], m['last'] = T[k0].line, self.atom_end_tok(atoms[-1]).eline
        m['range'] = (k0, lim)
        m['name_tok'] = None
        if m['other']:
            m.update(kind='other', name='(entries)', mods=[], anns=[], recv='', d=k0)
        else:
            d, mods, anns = self.skip_mods(k0, lim)
            m.update(d=d, mods=[T[i].text for i in mods], mod_toks=mods, anns=anns)
            kw = T[d].text
            kind = kw
            if kw == 'object' and 'companion' in m['mods']:
                kind = 'companion object'
            elif kw == 'fun' and T[d + 1].text == 'interface':
                kind = 'fun interface'
            m['kind'], m['recv'], m['name'] = kind, '', kw
            j = d + 1
            if kw in ('fun', 'val', 'var') and kind != 'fun interface':
                if T[j].text == '<':
                    a = 0
                    while True:
                        a += {'<': 1, '>': -1}.get(T[j].text, 0)
                        j += 1
                        if a == 0:
                            break
                m['after_tparams'] = j
                stop = ('(',) if kw == 'fun' else (':', '=', 'by', '{')
                seq, a = [], 0
                while j < lim:
                    t = T[j]
                    if t.text == '<':
                        a += 1
                    elif t.text == '>':
                        a -= 1
                    elif a == 0 and (t.text in stop or (kw != 'fun' and t.line != T[d].line)):
                        break
                    seq.append(j)
                    j = self.next_atom(j) if T[j].text in ('(', '[') else j + 1
                ids = [i for i in seq if T[i].kind == 'id']
                if ids:
                    m['name'], m['name_tok'] = T[ids[-1]].text, ids[-1]
                    rec = self.text[T[seq[0]].start:T[ids[-1]].start].strip() if len(seq) > 1 else ''
                    m['recv'] = rec[:-1] if rec.endswith('.') else rec
                if kw == 'fun' and j < lim and T[j].text == '(':
                    m['params'] = (j, self.match[j])
                    q = self.match[j] + 1
                    while q < lim:
                        if T[q].kind == 'op' and T[q].text in ('{', '='):
                            m['body_tok'] = q
                            break
                        q = self.next_atom(q)
            else:
                nmk = d + 2 if kind == 'fun interface' else d + 1
                if T[nmk].kind == 'id':
                    m['name'], m['name_tok'] = T[nmk].text, nmk
                else:
                    m['name'] = 'Companion' if kind == 'companion object' else '?'
                q = nmk
                while q < lim:
                    if T[q].text == '{' and T[q].kind == 'op':
                        m['body_tok'] = q
                        break
                    q = self.next_atom(q)
        m['vis'] = next((v for v in ('private', 'protected', 'internal', 'public') if v in m['mods']), 'public')
        L = m['decl_line'] - 1
        while L >= 1 and self.lclass[L] == 'comment':
            L -= 1
        m['first'] = L + 1

    def find_class(self, name):
        """(the `class` token, its body's `{`, its `}`) of the top-level class NAME."""
        T, depth = self.toks, 0
        for k, t in enumerate(T):
            if t.kind == 'op' and t.text in OPEN:
                depth += 1
            elif t.kind == 'op' and t.text in CLOSE:
                depth -= 1
            elif depth == 0 and t.kind == 'id' and t.text == 'class' and T[k + 1].text == name:
                q = k + 2
                while T[q].text != '{':
                    q = self.next_atom(q)
                return k, q, self.match[q]
        raise ValueError('no top-level class %s' % name)

    def ids(self, a, b):
        return {self.toks[k].text for k in range(a, b) if self.toks[k].kind == 'id'}


# ------------------------------------------------------------------------------------------------- names
def locals_of(s, m):
    """The names a member declares for itself: parameters, locals, local functions, lambda, `for` and `catch` names."""
    T, (a, b) = s.toks, m['range']
    names = set()
    if 'params' in m:
        p0, p1 = m['params']
        for k in range(p0 + 1, p1):
            if T[k].kind == 'id' and T[k + 1].text == ':' and s.encl[k] == p0:
                names.add(T[k].text)
    start = m.get('body_tok', a) if m['kind'] == 'fun' else a
    for k in range(start, b):
        t = T[k]
        if t.kind != 'id':
            continue
        if t.text in ('val', 'var', 'fun') and in_object_body(s, s.encl[k]):
            continue                        # a member of an object expression or a local class, not a local
        if t.text in ('val', 'var') and k + 1 < b:
            if T[k + 1].kind == 'id':
                names.add(T[k + 1].text)
            elif T[k + 1].text == '(':
                for q in range(k + 2, s.match[k + 1]):
                    if T[q].kind == 'id' and T[q + 1].text in (',', ')', ':'):
                        names.add(T[q].text)
        elif t.text == 'fun' and k > start and T[k + 1].kind == 'id':
            names.add(T[k + 1].text)
            if T[k + 2].text == '(':
                for q in range(k + 3, s.match[k + 2]):
                    if T[q].kind == 'id' and T[q + 1].text == ':' and s.encl[q] == k + 2:
                        names.add(T[q].text)
        elif t.text == 'for' and T[k + 1].text == '(':
            q = k + 2
            while q < b and T[q].text != 'in':
                if T[q].kind == 'id':
                    names.add(T[q].text)
                q += 1
        elif t.text == 'catch' and T[k + 1].text == '(':
            names.add(T[k + 2].text)
    for k in range(start, b):
        if T[k].text == '{' and T[k].kind == 'op':
            if T[k - 1].text == 'when' or (T[k - 1].text == ')' and T[s.match[k - 1] - 1].text == 'when'):
                continue                    # a `when`'s branches, not a lambda's parameters
            q, ids = k + 1, []
            while q < b and q < k + 40:
                tq = T[q]
                if tq.text == '->':
                    names.update(ids)
                    break
                if tq.kind == 'id':
                    if T[q - 1].text in ('{', ',', '('):
                        ids.append(tq.text)
                elif tq.text not in (',', ':', '(', ')', '<', '>', '?', '.'):
                    break
                q += 1
    return names


def in_object_body(s, brace):
    """Is the `{` at token index `brace` the body of an object expression or a class?"""
    T = s.toks
    if brace is None or T[brace].text != '{':
        return False
    j = brace - 1
    while j >= 0:
        t = T[j]
        if t.text in ('object', 'class', 'interface'):
            return True
        if t.text == ')':
            j = s.match[j] - 1
        elif t.kind == 'id' or t.text in (':', ',', '.', '<', '>', '?', '*'):
            j -= 1
        else:
            return False
    return False


def uses(s, m, cls, a=None, b=None, strict=True):
    """[(token index, name, how)] of the names code in [a, b) (the member's range by default) uses unqualified or
    through `this.` / `this@CLASS.`; how: 'plain', 'this', 'cref' (an unqualified `::name`), and 'set' added when the
    use is assigned (`name = `, `name += `, `name++`, `++name`)."""
    T = s.toks
    if a is None:
        a, b = m['range']
        if m['kind'] in ('fun', 'val', 'var') and not m['other']:
            a = m['d'] + 1
    loc = locals_of(s, m) if strict else set()
    out = []
    for k in range(a, b):
        t = T[k]
        if t.kind != 'id' or k == m.get('name_tok'):
            continue
        p = T[k - 1]
        how = 'plain'
        if t.text in loc and not (p.text in ('.', '?.') and (T[k - 2].text == 'this' or T[k - 2].text == cls)):
            continue                        # a local; `this.x` and `this@CLASS.x` name the member all the same
        if p.text in ('.', '?.'):
            if T[k - 2].text == 'this' or (T[k - 2].text == cls and T[k - 3].text == '@'):
                how = 'this'
            else:
                continue
        elif p.text == '::':
            pp = T[k - 2]
            if pp.end == p.start and (pp.kind == 'id' or pp.text in (')', '>', '?')) and pp.text != 'this':
                continue
            how = 'cref'
        elif p.text == '@' and p.end == t.start:
            continue
        nx = T[k + 1] if k + 1 < len(T) else None
        if nx is not None and nx.text == '@' and nx.start == t.end:
            continue
        if nx is not None and nx.text == '=' and p.text in ('(', ',') and s.encl[k] is not None \
                and T[s.encl[k]].text == '(':
            continue
        if (nx is not None and nx.kind == 'op' and nx.text in ASSIGN) or (p.kind == 'op' and p.text in ('++', '--')):
            how += ' set'
        out.append((k, t.text, how))
    return out


def plain_names(s, m):
    """The names a member's code holds not after a dot (nor a label, nor a named argument's key)."""
    T, (a, b) = s.toks, m['range']
    out = set()
    for k in range(a + 1, b):
        t = T[k]
        if t.kind != 'id' or k == m.get('name_tok') or T[k - 1].text in ('.', '?.', '@'):
            continue
        nx = T[k + 1] if k + 1 < len(T) else None
        if nx is not None and nx.text == '@' and nx.start == t.end:
            continue
        if nx is not None and nx.text == '=' and T[k - 1].text in ('(', ',') and s.encl[k] is not None \
                and T[s.encl[k]].text == '(':
            continue
        out.add(t.text)
    return out


# ------------------------------------------------------------------------------------------------- the table
def read_table(path_or_text, is_text=False):
    text = path_or_text if is_text else open(path_or_text, encoding='utf-8').read()
    sections, files, funcs = {}, {}, {}
    for n, raw in enumerate(text.split('\n'), 1):
        if not raw.strip() or raw.lstrip().startswith('#'):
            continue
        f = raw.split('\t')
        if f[0] == 'section' and len(f) == 3 and f[2].endswith('.kt'):
            if f[1] in sections:
                raise ValueError('table line %d: the section %r twice' % (n, f[1]))
            sections[f[1]] = f[2]
        elif f[0] == 'file' and len(f) == 3 and f[1].endswith('.kt'):
            files[f[1]] = f[2]
        elif f[0] == 'function' and len(f) == 4 and (f[2] == 'stay' or f[2].endswith('.kt')) and f[3].strip():
            funcs[f[1]] = (f[2], f[3])
        else:
            raise ValueError('table line %d not understood: %r' % (n, raw))
    for f in set(sections.values()) | {w for w, _ in funcs.values() if w != 'stay'}:
        if f not in files:
            raise ValueError('the table has no `file` row for %s' % f)
    return sections, files, funcs


# ------------------------------------------------------------------------------------------------- edits
class Edits:
    """Edits on a source text by offsets; the result keeps, for each of its characters, the source offset it came from
    (an inserted character takes the offset it was inserted at), so a span of the source can be found in it."""

    def __init__(self, text):
        self.text, self.ed = text, []

    def replace(self, a, b, new):
        self.ed.append((a, b, new))

    def apply(self, a=0, b=None):
        b = len(self.text) if b is None else b
        out, src, at = [], [], a
        for x, y, new in sorted(e for e in self.ed if a <= e[0] and e[1] <= b):
            if x < at:
                raise ValueError('two edits overlap at offset %d' % x)
            out.append(self.text[at:x])
            src.extend(range(at, x))
            out.append(new)
            src.extend([x + min(i, max(0, y - x - 1)) for i in range(len(new))])
            at = y
        out.append(self.text[at:b])
        src.extend(range(at, b))
        return ''.join(out), src


# ------------------------------------------------------------------------------------------------- the cut
class Cut:
    """The cut of class CLS in TEXT by TABLE: what moves where, what stays and why, the rewrites, the new texts."""

    def __init__(self, text, cls, table, pkg, outside_names=frozenset(), file_name='Shell.kt'):
        self.text, self.cls, self.pkg, self.file_name = text, cls, pkg, file_name
        self.sections, self.files, self.func_rows = table
        self.s = s = Src(text)
        T = s.toks
        self.kc, self.o, self.c = s.find_class(cls)
        self.direct = s.members(self.o, self.c, cls)
        self.all = []
        self._nest(self.direct, cls, 0)
        self.class_markers = [(L, MARKER.match(s.lines[L - 1]).group(1).strip()) for L in range(1, len(s.lines) + 1)
                              if s.lclass[L] == 'marker' and T[self.o].line < L < T[self.c].line
                              and not self._inside_member(L)]
        titles = [t for _, t in self.class_markers]
        for t in self.sections:
            if titles.count(t) != 1:
                raise ValueError('the table names the section %r: %s holds %d class-level markers with that title'
                                 % (t, file_name, titles.count(t)))
        for m in self.direct:
            m['section'] = self._section(m['decl_line'])
        self.ctor = self._ctor_props()
        self.imports = self._imports()
        self.outside_names = set(outside_names)
        self._decide()

    def _nest(self, ms, owner, depth):
        for m in ms:
            m['depth'], m['owner_path'] = depth, owner
            self.all.append(m)
            if m['kind'] not in ('fun', 'val', 'var', 'init', 'constructor', 'other', 'typealias') and 'body_tok' in m:
                b = m['body_tok']
                m['kids'] = self.s.members(b, self.s.match[b], owner + '.' + m['name'])
                self._nest(m['kids'], owner + '.' + m['name'], depth + 1)

    def _inside_member(self, L):
        """Is line L inside a function or a property? A marker inside a nested type still opens a section of the
        class's own members that follow it (as tools/gate_steps.py reads the markers)."""
        return any(m['first'] <= L <= m['last'] for m in self.direct if m['kind'] in ('fun', 'val', 'var'))

    def _section(self, line):
        title = ''
        for L, t in self.class_markers:
            if L > line:
                break
            title = t
        return title

    def _ctor_props(self):
        """The primary constructor's `val`/`var` parameters: [(name, the token of its visibility or None, name token)]."""
        T, out = self.s.toks, []
        q = self.kc + 2
        while q < self.o and T[q].text != '(':
            q += 1
        if q >= self.o:
            return out
        e = self.s.match[q]
        k = q + 1
        while k < e:
            if self.s.encl[k] == q and T[k].text in ('val', 'var'):
                j = k - 1
                vis = None
                while j > q and T[j].kind == 'id' and T[j].text in MODS:
                    if T[j].text in ('private', 'internal', 'protected', 'public'):
                        vis = j
                    j -= 1
                out.append((T[k + 1].text, vis, k + 1))
            k += 1
        return out

    def _imports(self):
        """FILE's import lines: [(the line's text, the name it brings in: its alias or its last part)]."""
        out = []
        for line in self.s.lines:
            mm = re.match(r'^import\s+([\w.`*]+)(?:\s+as\s+(\w+))?\s*$', line)
            if mm:
                out.append((line, mm.group(2) or mm.group(1).split('.')[-1]))
        return out

    # ------------------------------------------------------------------------------------- what moves
    def _decide(self):
        s, T, cls = self.s, self.s.toks, self.cls
        funs = [m for m in self.direct if m['kind'] == 'fun']
        crefs = {T[k + 1].text for k in range(len(T) - 1)
                 if T[k].text == '::' and T[k + 1].kind == 'id'
                 and not (s.toks[k - 1].end == T[k].start and (T[k - 1].kind == 'id' or T[k - 1].text in (')', '>', '?'))
                          and T[k - 1].text != 'this')}
        self.where, self.why = {}, {}          # id(member) -> file ; id(member) -> the rule that keeps it
        cand = []
        for m in funs:
            row = self.func_rows.get(m['name'])
            f = self.sections.get(m['section'])
            if row and row[0] != 'stay':
                f = row[0]
            if f is None:
                continue
            why = None
            if row and row[0] == 'stay':
                why = 'a `function stay` row: ' + row[1]
            elif {'override', 'open', 'abstract'} & set(m['mods']):
                why = 'override / open / abstract'
            elif m['anns']:
                why = 'annotated (%s)' % ' '.join(m['anns'])
            elif m['vis'] != 'private':
                why = 'non-private (%s): its callers do not change' % m['vis']
            elif m['recv']:
                why = 'it has a receiver already (%s)' % m['recv']
            elif m['name'] in crefs:
                why = 'referenced as `::%s`' % m['name']
            elif m['name'] in self.outside_names:
                why = 'a top-level function or property of the package, or an import of %s, has its name' % self.file_name
            elif m['name'] in {n for _, n in self.imports}:
                why = 'an import of %s brings in its name' % self.file_name
            if why:
                self.why[id(m)] = why
            else:
                cand.append((m, f))
        # a name another declaration of the class has: decided to a fixed point, since a function that stays makes
        # its overloads stay
        others = {}                            # name -> kinds of the declarations that are not candidate functions
        candidate_ids = {id(m) for m, _ in cand}
        for m in self.all:
            if m['kind'] == 'other' or id(m) in candidate_ids:
                continue
            if m['depth'] == 0 and m['kind'] == 'companion object':
                continue
            others.setdefault(m['name'], set()).add(('a function that stays' if m['kind'] == 'fun' else
                                                     'a property' if m['kind'] in ('val', 'var') else 'a nested type')
                                                    + (' of %s' % m['owner_path'] if m['depth'] else ''))
        for n, _, _ in self.ctor:
            others.setdefault(n, set()).add('a constructor property')
        changed = True
        while changed:
            changed = False
            keep = []
            for m, f in cand:
                if m['name'] in others:
                    self.why[id(m)] = 'its name is also %s' % ', '.join(sorted(others[m['name']]))
                    others[m['name']].add('a function that stays')
                    changed = True
                else:
                    keep.append((m, f))
            cand = keep
        for m, f in cand:
            self.where[id(m)] = f
        self.moved = [m for m in funs if id(m) in self.where]
        self.stayed = [m for m in funs if id(m) in self.why]
        self._visibility()

    def _code_units(self):
        """Every piece of the class's code with the member it belongs to: each leaf member (strict: its own locals set
        aside), each container's own code outside its members (not strict), and the class's header."""
        out = []
        for m in self.all:
            if m['kind'] == 'other' or 'kids' not in m:
                out.append((m, None, None, True))
            else:
                a, b = m['range']
                spans, at = [], a
                for kid in m['kids']:
                    ka, kb = kid['range']
                    spans.append((at, ka))
                    at = kb
                spans.append((at, b))
                for x, y in spans:
                    out.append((m, x, y, False))
        return out

    def _visibility(self):
        s, T, cls = self.s, self.s.toks, self.cls
        moved_by_name = {}
        for m in self.moved:
            moved_by_name.setdefault(m['name'], []).append(m)
        home = {}                               # id(member) -> the file its code ends up in
        for m in self.all:
            home[id(m)] = self.file_name
        for m in self.moved:
            home[id(m)] = self.where[id(m)]
        self.named_from = {}                    # name -> {file} : the files whose code names it
        self.assigned_from = {}                 # name -> {file} : the files whose code assigns it
        self.use_sites = []                     # (file, name, how) of moved code: for the imports and the report
        header = {'range': (self.kc, self.o), 'kind': 'header', 'other': True}
        for m, a, b, strict in self._code_units() + [(header, self.kc, self.o, False)]:
            f = home.get(id(m), self.file_name)
            for k, nm, how in uses(s, m, cls, a, b, strict):
                self.named_from.setdefault(nm, set()).add(f)
                if how.endswith(' set'):
                    self.assigned_from.setdefault(nm, set()).add(f)
        # (a) a moved function is internal when code outside its new file names it
        self.internal_funs = {id(m) for m in self.moved if self.named_from.get(m['name'], set()) - {self.where[id(m)]}}
        moved_files = set(self.where.values())
        named_by_moved = {n for n, fs in self.named_from.items() if fs & moved_files}
        assigned_by_moved = {n for n, fs in self.assigned_from.items() if fs & moved_files}
        # (b) the declarations that stay in FILE and that moved code names
        self.widen = []                         # (token index of `private`, what, name)
        comp = next((m for m in self.direct if m['kind'] == 'companion object'), None)
        self.companion_names = {}
        if comp is not None:
            for k in comp.get('kids', []):
                if k['kind'] != 'other':
                    self.companion_names.setdefault(k['name'], []).append(k)
        member_names = {m['name'] for m in self.direct if m['kind'] in ('fun', 'val', 'var')} | {n for n, _, _ in self.ctor}
        nested_types = {m['name']: m for m in self.direct
                        if m['kind'] not in ('fun', 'val', 'var', 'other', 'init', 'constructor', 'companion object')}
        moved_ids = {id(m) for m in self.moved}
        # a member extension (`private fun ListBind.x`) is called after a dot: `mainList.x()`
        dotted_by_moved = set()
        for m in self.moved:
            a, b = m['range']
            dotted_by_moved |= {T[k].text for k in range(a + 1, b) if T[k].kind == 'id' and T[k - 1].text in ('.', '?.')}
        # a nested type or a companion member: any occurrence not after a dot, locals or not (a name the new file does
        # not import could otherwise answer to a same-package declaration of that name)
        plain_by_moved = set()
        for m in self.moved:
            plain_by_moved |= plain_names(s, m)
        for m in self.direct:
            if id(m) in moved_ids or m['kind'] in ('other', 'init', 'constructor', 'companion object'):
                continue
            if m['vis'] == 'private' and (m['name'] in named_by_moved or (m['recv'] and m['name'] in dotted_by_moved)
                                          or (m['name'] in nested_types and m['name'] in plain_by_moved)):
                self.widen.append((m['mod_toks'][m['mods'].index('private')],
                                   'a member extension' if m['recv'] else self._kind(m), m['name']))
            if m['kind'] in ('val', 'var') and m['name'] in assigned_by_moved:
                a, b = m['range']
                for k in range(a, b - 1):
                    if T[k].text == 'private' and T[k + 1].text == 'set':
                        self.widen.append((k, 'a `private set`', m['name']))
        for name, vis, _ in self.ctor:
            if vis is not None and T[vis].text == 'private' and name in named_by_moved:
                self.widen.append((vis, 'a constructor property', name))
        self.comp_imports = set()
        for name, ks in self.companion_names.items():
            if name in plain_by_moved and name not in member_names and name not in nested_types:
                self.comp_imports.add(name)
                for k in ks:
                    if k['vis'] == 'private':
                        self.widen.append((k['mod_toks'][k['mods'].index('private')], 'a companion member', name))
        self.type_imports = {n for n in nested_types if n in plain_by_moved and n not in member_names}
        self._exposure(nested_types)
        self.widen.sort()

    # Kotlin refuses an internal declaration whose type, parameter types, return type or supertype is a private nested
    # type ("exposes its 'private-in-class' type", probe X1-X3): such a type becomes internal too, to a fixed point.
    def _api_types(self, m, private_types):
        s, T = self.s, self.s.toks
        a, b = m['range']
        out = set()

        def ids(x, y):
            return {T[k].text for k in range(x, y) if T[k].kind == 'id' and T[k].text in private_types
                    and not (k > 0 and T[k - 1].text in ('.', '?.'))}
        if m['kind'] in ('val', 'var'):
            k = m['name_tok'] + 1
            if T[k].text == ':':
                q, depth = k + 1, 0
                while q < b and not (depth == 0 and (T[q].text in ('=', 'by') or T[q].line != T[k].line)):
                    depth += {'<': 1, '>': -1}.get(T[q].text, 0)
                    q = s.next_atom(q) if T[q].text == '(' else q + 1
                out |= ids(k + 1, q)
            elif T[k].text in ('=', 'by'):
                out |= self._expr_types(k + 1, b, private_types, ids)
        elif m['kind'] == 'fun':
            p0, p1 = m['params']
            q = p0 + 1
            while q < p1:
                if T[q].text == ':' and s.encl[q] == p0:
                    r = q + 1
                    while r < p1 and not (s.encl[r] == p0 and T[r].text in (',', '=')):
                        r += 1
                    out |= ids(q + 1, r)
                    q = r
                q += 1
            body = m.get('body_tok', b)
            if T[p1 + 1].text == ':':
                out |= ids(p1 + 2, body)
            elif body < b and T[body].text == '=':
                out |= self._expr_types(body + 1, b, private_types, ids)
        elif m['kind'] not in ('other', 'init', 'constructor', 'companion object', 'typealias'):
            out |= ids(m['name_tok'] + 1, m.get('body_tok', b))
            for kid in m.get('kids', []):
                if kid['kind'] != 'other' and kid['vis'] != 'private':
                    out |= self._api_types(kid, private_types)
        return out

    def _expr_types(self, a, b, private_types, ids):
        """The private nested types an initializer or an expression body's inferred type can hold: a type it starts
        with (a constructor call), the type arguments of a call it starts with, a property it names alone."""
        T = self.s.toks
        if a >= b:
            return set()
        if T[a].text in private_types:
            return {T[a].text}
        if T[a].kind == 'id' and a + 1 < b and T[a + 1].text == '<':
            q = a + 1
            depth = 0
            while q < b:
                depth += {'<': 1, '>': -1}.get(T[q].text, 0)
                q += 1
                if depth == 0:
                    break
            return ids(a + 1, q)
        if T[a].text == 'lazy' and a + 1 < b and T[a + 1].text == '{':
            return self._expr_types(a + 2, self.s.match[a + 1], private_types, ids)
        if T[a].kind == 'id' and (a + 1 >= b or T[a + 1].line != T[a].line):
            prop = next((m for m in self.direct if m['name'] == T[a].text and m['kind'] in ('val', 'var')), None)
            if prop is not None:
                return self._api_types(prop, private_types)
        return set()

    def _exposure(self, nested_types):
        T = self.s.toks
        moved_internal = [m for m in self.moved if id(m) in self.internal_funs]
        widened = {k for k, _, _ in self.widen}
        self.exposed = []
        while True:
            private_types = {n for n, m in nested_types.items() if m['vis'] == 'private'
                             and m['mod_toks'][m['mods'].index('private')] not in widened}
            api = []
            for m in self.direct:
                if m['kind'] == 'other' or not m.get('mod_toks'):
                    continue
                if any(k in widened for k in m['mod_toks']) or (m['vis'] in ('public', 'internal', 'protected')
                                                                and m['kind'] != 'companion object'):
                    api.append(m)
            api += moved_internal
            for name, vis, k in self.ctor:
                pass
            need = {}
            for m in api:
                for n in self._api_types(m, private_types):
                    need.setdefault(n, m['name'])
            for name, vis, k in self.ctor:
                if vis is None or vis in widened:
                    q = k + 1
                    if T[q].text == ':':
                        r = q + 1
                        while T[r].text not in (',', ')', '=') or self.s.encl[r] != self.s.encl[k]:
                            r += 1
                        for x in range(q + 1, r):
                            if T[x].text in private_types:
                                need.setdefault(T[x].text, name)
            if not need:
                break
            for n, by in sorted(need.items()):
                m = nested_types[n]
                k = m['mod_toks'][m['mods'].index('private')]
                widened.add(k)
                self.widen.append((k, 'a nested type (exposed)', n))
                self.exposed.append((n, by))

    @staticmethod
    def _kind(m):
        return ('a function' if m['kind'] == 'fun' else 'a property' if m['kind'] in ('val', 'var') else 'a nested type')

    # ------------------------------------------------------------------------------------- the texts
    def string_spans(self):
        return [(t.start, t.end) for t in self.s.toks if t.kind == 'str' and '\n' in t.text]

    def moved_text(self, m, e):
        """The moved function's text as its new file holds it, by the edits `e` on FILE (the head's)."""
        s, T = self.s, self.s.toks
        a = s.ls[m['first'] - 1]
        b = s.ls[m['last']] if m['last'] < len(s.ls) else len(self.text)
        k = m['mod_toks'][m['mods'].index('private')]
        if id(m) in self.internal_funs:
            e.replace(T[k].start, T[k].end, 'internal')
        e.replace(T[m['name_tok']].start, T[m['name_tok']].start, self.cls + '.')
        # one level of indent off each line, but a line that starts inside a multi-line string
        strs = self.string_spans()
        for L in range(m['first'], m['last'] + 1):
            ls = s.ls[L - 1]
            if any(x < ls < y for x, y in strs):
                continue
            line = s.lines[L - 1]
            n = len(line) - len(line.lstrip(' '))
            e.replace(ls, ls + min(4, n), '')
        return a, b

    def build(self):
        """(FILE's new text, {new file: text}, {new file: [(where the function starts in it, the source offset of
        each of its characters)]}); FILE's own map is left in self.main_src."""
        s, T = self.s, self.s.toks
        e = Edits(self.text)                    # the moved functions' heads and indent
        spans = {id(m): self.moved_text(m, e) for m in self.moved}
        new_files, maps, by_file = {}, {}, {}
        for m in self.moved:
            by_file.setdefault(self.where[id(m)], []).append(m)
        pkg_line = next(l for l in s.lines if l.startswith('package '))
        for f in sorted(by_file, key=lambda f: by_file[f][0]['decl_line']):
            ms = by_file[f]
            ids, named = set(), set()
            for m in ms:
                named |= plain_names(s, m)
            for m in ms:
                a, b = m['range']
                ids |= s.ids(a, b)
            imps = [line for line, name in self.imports if name in ids]
            imps += ['import %s.%s.%s' % (self.pkg, self.cls, n) for n in sorted(self.type_imports) if n in named]
            imps += ['import %s.%s.Companion.%s' % (self.pkg, self.cls, n) for n in sorted(self.comp_imports) if n in named]
            out = '\n'.join('// ' + l for l in self._header(f)) + '\n' + pkg_line + '\n\n' + \
                ('\n'.join(imps) + '\n\n' if imps else '')
            fmap, sec = [], None
            for i, m in enumerate(ms):
                if m['section'] != sec:
                    sec = m['section']
                    mk = next(L for L, t in self.class_markers if t == sec)
                    out += ('\n' if i else '') + s.lines[mk - 1].lstrip(' ') + '\n'
                elif i:
                    out += '\n'
                a, b = spans[id(m)]
                txt, src = e.apply(a, b)
                fmap.append((len(out), src))
                out += txt
            new_files[f], maps[f] = out, fmap
        # FILE: the widened words, a pointer line under each marker whose functions left, the moved lines out with
        # the blank lines directly under them
        e2 = Edits(self.text)
        for k, _, _ in self.widen:
            e2.replace(T[k].start, T[k].end, 'internal')
        pointers = {}
        for m in self.moved:
            fs = pointers.setdefault(m['section'], [])
            if self.where[id(m)] not in fs:
                fs.append(self.where[id(m)])
        for L, t in self.class_markers:
            if t in pointers:
                line = s.lines[L - 1]
                e2.replace(s.ls[L], s.ls[L], '%s// Its functions: %s.\n' % (line[:len(line) - len(line.lstrip(' '))],
                                                                             ', '.join(pointers[t])))
        gone = set()
        for m in self.moved:
            L = m['last'] + 1
            while L <= len(s.lines) and not s.lines[L - 1].strip():
                L += 1
            gone.update(range(m['first'], L))
        L = 1
        while L <= len(s.lines):
            if L in gone:
                a = L
                while L in gone:
                    L += 1
                e2.replace(s.ls[a - 1], s.ls[L - 1] if L - 1 < len(s.ls) else len(self.text), '')
            else:
                L += 1
        main_text, self.main_src = e2.apply()
        return main_text, new_files, maps

    def _names_of(self, ms):
        out = set()
        for m in ms:
            out |= {nm for _, nm, _ in uses(self.s, m, self.cls)}
        return out

    def _header(self, f):
        what = self.files[f].rstrip('.')
        return ['%s.' % what,
                'Extensions of `%s`, cut from %s by tools/move_functions.py: the state they read and write, the nested'
                % (self.cls, self.file_name),
                'types and the companion stay in %s.' % self.file_name]

    # ------------------------------------------------------------------------------------- the report
    def dry(self):
        lines = []
        by_file = {}
        for m in self.moved:
            by_file.setdefault(self.where[id(m)], []).append(m)
        total = 0
        for f, ms in sorted(by_file.items(), key=lambda x: x[1][0]['decl_line']):
            n = sum(m['last'] - m['first'] + 1 for m in ms)
            total += n
            lines.append('%s: %d functions, %d lines (%d internal, %d private); sections: %s'
                         % (f, len(ms), n, sum(1 for m in ms if id(m) in self.internal_funs),
                            sum(1 for m in ms if id(m) not in self.internal_funs),
                            ' | '.join(dict.fromkeys(m['section'] for m in ms))))
            for m in ms:
                lines.append('    %-9s %-40s %4d lines  (%s)' % ('internal' if id(m) in self.internal_funs else 'private',
                                                               m['name'], m['last'] - m['first'] + 1, m['section']))
        lines.append('moved: %d functions, %d lines, into %d files' % (len(self.moved), total, len(by_file)))
        lines.append('stays, in a listed section (%d):' % len(self.stayed))
        for m in self.stayed:
            lines.append('    %-40s %s  [%s]' % (m['name'], self.why[id(m)], m['section']))
        kinds = {}
        for _, what, name in self.widen:
            kinds.setdefault(what, []).append(name)
        lines.append('widened in %s: %d' % (self.file_name, len(self.widen)))
        for what, names in sorted(kinds.items()):
            lines.append('    %-26s %3d  %s' % (what, len(names), ' '.join(names)))
        lines.append('exposed, so widened: %s' % (', '.join('%s (by %s)' % x for x in self.exposed) or '-'))
        lines.append('imports of nested types: %s' % (' '.join(sorted(self.type_imports)) or '-'))
        lines.append('imports of companion members: %s' % (' '.join(sorted(self.comp_imports)) or '-'))
        return lines


# ------------------------------------------------------------------------------------------------- the tree
def package_names(src_dir, skip, test_dir=None):
    """The names of the top-level functions and properties of the package's other files (main and test sources);
    `skip` holds paths and file names to pass over (FILE, the table's own files)."""
    rx = re.compile(r'^(?:@\S+\s+)*(?:(?:private|internal|public|inline|suspend|operator|infix|tailrec|external|const)\s+)*'
                    r'(?:fun|val|var)\s+(?:<[^>]*>\s*)?(?:[\w.<>?, *]+\.)?(\w+)\s*[(:=<]', re.M)
    names = set()
    pkg = None
    for d in (src_dir, test_dir):
        if not d or not os.path.isdir(d):
            continue
        for fn in sorted(os.listdir(d)):
            p = os.path.join(d, fn)
            if not fn.endswith('.kt') or os.path.abspath(p) in skip or fn in skip:
                continue
            text = open(p, encoding='utf-8').read()
            names |= set(rx.findall(text))
    return names


def main(argv):
    if argv == ['--selftest']:
        return selftest()
    dry = '--dry' in argv
    a = [x for x in argv if x != '--dry']
    if len(a) != 3 or any(x.startswith('-') for x in a):
        print(__doc__, file=sys.stderr)
        return 2
    rel, cls, table_path = a
    path = os.path.join(ROOT, rel)
    try:
        table = read_table(table_path)
    except (OSError, ValueError) as ex:
        print('move_functions: %s' % ex, file=sys.stderr)
        return 2
    d = os.path.dirname(path)
    new = sorted(set(table[1]))
    present = [f for f in new if os.path.exists(os.path.join(d, f))]
    text = open(path, encoding='utf-8').read()
    if present:
        if any(POINTER.match(l) for l in text.split('\n')):
            print('already cut: %s holds its pointer lines and %s exist%s; nothing is changed'
                  % (rel, ', '.join(present), 's' if len(present) == 1 else ''))
            return 0
        print('move_functions: %s exist%s but %s holds no pointer line: not a tree this tool cuts'
              % (', '.join(present), 's' if len(present) == 1 else '', rel), file=sys.stderr)
        return 2
    pkg = re.search(r'^package\s+([\w.]+)', text, re.M).group(1)
    test_dir = os.path.join(ROOT, rel.replace('/src/main/', '/src/test/'))
    names = package_names(d, {os.path.abspath(path)} | set(table[1]), os.path.dirname(test_dir))
    try:
        cut = Cut(text, cls, table, pkg, names, os.path.basename(rel))
        main_text, files, _ = cut.build()
    except ValueError as ex:
        print('move_functions: %s' % ex, file=sys.stderr)
        return 2
    missing = set(table[1]) - set(files)
    if dry:
        print('\n'.join(cut.dry()))
        if missing:
            print('the table names files no function goes to: %s' % ', '.join(sorted(missing)))
        print('%s: %d lines now, %d after' % (os.path.basename(rel), len(text.split('\n')) - 1, len(main_text.split('\n')) - 1))
        return 0
    if missing:
        print('move_functions: the table names files no function goes to: %s (nothing written)'
              % ', '.join(sorted(missing)), file=sys.stderr)
        return 2
    for f, t in files.items():
        with open(os.path.join(d, f), 'w', encoding='utf-8') as fh:
            fh.write(t)
    with open(path, 'w', encoding='utf-8') as fh:
        fh.write(main_text)
    print('cut: %d functions out of %s into %s' % (len(cut.moved), rel, ', '.join(sorted(files))))
    return 0


# ------------------------------------------------------------------------------------------------- selftest
SAMPLE = '''package p.q

import a.b.Imported
import a.b.helperTop
import a.b.Unused

class Shell(
    private val dep: Dep,
    private val unused: Int,
) {
    private class Msg(val x: Int)

    // ------------ state
    private var count = 0
    var shown = 0
        private set
    private val other = 1
    private val keep = 2

    // ------------ alpha
    /** Moves; named only in its new file. */
    private fun a1(m: Msg): Int = a2() + LIMIT + dep.v

    // moves: named from Shell.kt
    private fun a2(): Int {
        shown = 2
        val s = """x
    y"""
        return count + s.length
    }

    fun pub() = a2()

    override fun toString() = "x"

    @Synchronized private fun ann() = Unit

    private fun Msg.ext() = x

    private fun ref() = 1
    private val r = ::ref

    private fun over(x: Int) = x
    fun over(x: String) = x

    private fun helperTop() = 2

    private fun other() = 3

    private fun inPackage() = 4

    // ------------ beta
    private fun <T> b1(t: T): T = t.also { count++; Imported.go(keep = 1) }

    companion object {
        private const val LIMIT = 3
        const val OPEN = 4
    }
}
'''
SAMPLE_TABLE = ('# a sample\nsection\talpha\tAlpha.kt\nsection\tbeta\tBeta.kt\n'
                'file\tAlpha.kt\tThe alpha part\nfile\tBeta.kt\tThe beta part\n')


def sample_cut():
    return Cut(SAMPLE, 'Shell', read_table(SAMPLE_TABLE, True), 'p.q', {'inPackage'})


def selftest():
    bad, n = [], 0

    def case(what, ok):
        nonlocal n
        n += 1
        print('%s  %s' % ('ok  ' if ok else 'FAIL', what))
        if not ok:
            bad.append(what)
    cut = sample_cut()
    main_text, files, _ = cut.build()
    A, B = files.get('Alpha.kt', ''), files.get('Beta.kt', '')
    case('two new files', sorted(files) == ['Alpha.kt', 'Beta.kt'])
    case('a function named only in its new file stays private, its head gains the receiver',
         'private fun Shell.a1(m: Msg): Int = a2() + LIMIT + dep.v' in A)
    case('a function named from the old file becomes internal', 'internal fun Shell.a2(): Int {' in A)
    case('type parameters stay before the receiver', 'private fun <T> Shell.b1(t: T): T' in B)
    case('its comment travels with it', '/** Moves; named only in its new file. */\nprivate fun Shell.a1' in A)
    case('de-indented one level, a raw string\'s lines left as they are', '    val s = """x\n    y"""\n' in A)
    rules = {}
    for m in cut.stayed:
        rules[m['name']] = rules.get(m['name'], '') + ' / ' + cut.why[id(m)]
    case('stays: non-private', 'non-private' in rules.get('pub', ''))
    case('stays: override', 'override' in rules.get('toString', ''))
    case('stays: annotated', 'annotated' in rules.get('ann', ''))
    case('stays: a receiver already', 'it has a receiver' in rules.get('ext', ''))
    case('stays: referenced as ::name', 'referenced' in rules.get('ref', ''))
    case('stays: an overload of a function that stays', 'a function that stays' in rules.get('over', ''))
    case('stays: an import has its name', 'import' in rules.get('helperTop', ''))
    case('stays: a property has its name', 'a property' in rules.get('other', ''))
    case('stays: a top-level function of the package has its name', 'package' in rules.get('inPackage', ''))
    case('the old file: a property moved code names becomes internal', '    internal var count = 0' in main_text)
    case('... a property it does not name stays private', '    private val other = 1' in main_text
         and '    private val keep = 2' in main_text)
    case('... a named argument is not a use', 'keep' not in {n for _, _, n in cut.widen})
    case('... `private set` becomes `internal set` where moved code assigns it', '        internal set' in main_text)
    case('... a nested type moved code names becomes internal, and is imported',
         '    internal class Msg(val x: Int)' in main_text and 'import p.q.Shell.Msg\n' in A)
    case('... a constructor property moved code names becomes internal, another stays private',
         '    internal val dep: Dep,' in main_text and '    private val unused: Int,' in main_text)
    case('... a companion member is imported, never qualified, and becomes internal',
         'import p.q.Shell.Companion.LIMIT\n' in A and '        internal const val LIMIT = 3' in main_text
         and 'Shell.LIMIT' not in A)
    case('imports: only those the new file\'s code names', 'import a.b.Imported\n' in B and 'Unused' not in A + B
         and 'Imported' not in A)
    case('the marker stays, with one pointer line under it',
         '    // ------------ alpha\n    // Its functions: Alpha.kt.\n' in main_text)
    case('a new file holds its section under a copy of its marker', '// ------------ beta\nprivate fun <T> Shell.b1' in B)
    case('the header: four lines at most, then the package', A.split('\n').index('package p.q') <= 4)
    case('the moved functions are gone from the old file', 'fun a1' not in main_text and 'fun b1' not in main_text)
    try:
        Cut(SAMPLE, 'Shell', read_table('section\tgamma\tG.kt\nfile\tG.kt\tx\n', True), 'p.q')
        case('a section the file does not hold is refused', False)
    except ValueError:
        case('a section the file does not hold is refused', True)
    try:
        read_table('section\talpha\n', True)
        case('a table line it does not understand is refused', False)
    except ValueError:
        case('a table line it does not understand is refused', True)
    print('selftest: %d of %d' % (n - len(bad), n))
    return 1 if bad else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
