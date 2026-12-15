#!/usr/bin/env python3
"""Proves a cut made by tools/move_functions.py: nothing but the place of the code changed.

Context for the reader: Damage is Adam's own window manager for his own G2 glasses, phone and PC (display and
interface work on a personal device). This tool reads git and the work tree and prints a verdict; it changes nothing
(CLEANUP.md, step 3).

    python3 tools/move_only_diff.py BASE_REV FILE CLASS TABLE    # the work tree's cut against FILE at BASE_REV
    python3 tools/move_only_diff.py --selftest                   # a small cut in memory, then one defect at a time

What it proves, with comments and blank space set aside (a token is compared whole, so a string's own spaces count) but
not line breaks (each token carries whether one comes before it, a member's first token excepted: Kotlin ends a
statement at a line break, so `return a` and `+ b` on two lines are not `return a + b`):
  - each function of the new files (the table's) is one member of CLASS in the old FILE, token for token, but for its
    head: `CLASS.` before its name, and `internal` where the old one said `private`, allowed only where code outside
    that new file names it; each old member is found once at most;
  - the old FILE's members, the moved ones taken out, are the new FILE's members in the same order, token for token,
    but for `private` → `internal` on a declaration a new file's code names (a member, a companion member, a
    constructor property), on a nested type a new file names or a non-private declaration of the new FILE holds
    (Kotlin refuses an internal declaration that exposes a private type), and `private set` → `internal set` on a
    property a new file's code assigns; what is outside the class body is the same, but for those constructor words;
  - a new file holds FILE's package line, imports that are FILE's own or of a nested type or a companion member of
    CLASS, and functions only, in the old order; and it holds each of FILE's imports whose name its code holds, and
    the import of each nested type and companion member of CLASS its code names (not after a dot), as the cut makes
    them (a dropped import lets another declaration of the name answer);
  - the old FILE's comments are all there, each once (each line's indent set aside), beside the new files' headers
    (the comment lines above their package line), their copies of FILE's markers and FILE's `// Its functions:` lines;
  - nothing else in the tree changed since BASE_REV but FILE, the new files, tools/gate_steps.py (the selector),
    tools/lint.py (its list), research/mutations-c2.json (the rows) and this stage's own tools (move_functions.py,
    this file, the table, research/mutate_core.py).
Exit status: 0 proven; 1 a finding (each printed) or a selftest case failed; 2 the command line or git could not be used."""
import collections, os, re, subprocess, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from move_functions import Src, MARKER, POINTER, read_table, uses, plain_names, Cut, SAMPLE, SAMPLE_TABLE  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
STAGE_FILES = ('tools/gate_steps.py', 'tools/lint.py', 'research/mutations-c2.json', 'tools/move_functions.py',
               'tools/move_only_diff.py', 'research/mutate_core.py')


def all_members(s, ms, depth=0, out=None):
    out = [] if out is None else out
    for m in ms:
        m['depth'] = depth
        out.append(m)
        if m['kind'] not in ('fun', 'val', 'var', 'init', 'constructor', 'other', 'typealias') and 'body_tok' in m:
            b = m['body_tok']
            m['kids'] = s.members(b, s.match[b], m['name'])
            all_members(s, m['kids'], depth + 1, out)
    return out


def texts(s, a, b):
    return [s.toks[k].text for k in range(a, b)]


def toks(s, a, b):
    """The tokens of [a, b) as (text, whether a line break comes before it); the first token's break is set aside."""
    T = s.toks
    return [(T[k].text, k > a and T[k].line > T[k - 1].eline) for k in range(a, b)]


def import_name(line):
    """The name an import line (tokens joined by spaces) brings in: its alias or its last part; None for a `*`."""
    w = line.split(' ')
    return None if w[-1] == '*' else w[-1]


def comments(s):
    """Each comment, its lines' indent set aside."""
    return ['\n'.join(l.strip() for l in s.text[a:b].split('\n')) for a, b in s.comments]


def top_members(s):
    """The members of a file outside any class: (its package text, [import lines], [members])."""
    T, k = s.toks, 0
    pkg, imps = None, []
    while k < len(T) and T[k].text in ('package', 'import'):
        ln, start = T[k].line, k
        while k < len(T) and T[k].line == ln:
            k += 1
        line = ' '.join(texts(s, start, k))
        if T[start].text == 'package':
            pkg = line
        else:
            imps.append(line)
    if k >= len(T):
        return pkg, imps, []
    return pkg, imps, s.members(k - 1, len(T), '(file)')


def verify(old_text, new_text, new_files, cls):
    """The findings of the cut (empty: proven). new_files: {name: text}."""
    out = []
    so, sn = Src(old_text), Src(new_text)
    ko, oo, co = so.find_class(cls)
    kn, on, cn = sn.find_class(cls)
    old_direct, new_direct = so.members(oo, co, cls), sn.members(on, cn, cls)
    all_members(so, old_direct)
    new_all = all_members(sn, new_direct)
    old_pkg = top_members(so)[0]
    old_imports = set(top_members(so)[1])
    member_names = {m['name'] for m in old_direct if m['kind'] in ('fun', 'val', 'var')}
    pkg_name = old_pkg.replace('package', '').replace(' ', '')
    nested = {m['name'] for m in old_direct if m['kind'] not in ('fun', 'val', 'var', 'other', 'init', 'constructor',
                                                                   'companion object')}
    comp = next((m for m in old_direct if m['kind'] == 'companion object'), None)
    comp_names = {k['name'] for k in (comp or {}).get('kids', []) if k['kind'] != 'other'}
    # ---- the new files: their functions, their names in code, their imports
    moved = []                                  # (file, member, normalized tokens, visibility)
    named, assigned, dotted = collections.defaultdict(set), collections.defaultdict(set), collections.defaultdict(set)
    plain = collections.defaultdict(set)
    srcs = {}
    for f, text in sorted(new_files.items()):
        try:
            s = srcs[f] = Src(text)
        except ValueError as e:
            out.append('%s: %s' % (f, e))
            continue
        pkg, imps, ms = top_members(s)
        if pkg != old_pkg:
            out.append('%s: its package line is %r, not %r' % (f, pkg, old_pkg))
        for imp in imps:
            mm = re.match(r'^import %s \. %s \. (?:Companion \. )?(\w+)$' % (re.escape(' . '.join(pkg_name.split('.'))), cls), imp)
            if imp not in old_imports and not (mm and (mm.group(1) in nested if 'Companion' not in imp
                                                       else mm.group(1) in comp_names)):
                out.append('%s: an import the old file does not hold and that is not a nested type or a companion '
                           'member of %s: %s' % (f, cls, imp))
        ids, plain_f = set(), set()
        for m in ms:
            if m['kind'] == 'fun':
                ids |= s.ids(*m['range'])
                plain_f |= plain_names(s, m)
        held = set(imps)
        want = {imp for imp in old_imports if import_name(imp) in ids}
        dot_pkg = ' . '.join(pkg_name.split('.'))
        want |= {'import %s . %s . %s' % (dot_pkg, cls, n) for n in nested if n in plain_f and n not in member_names}
        want |= {'import %s . %s . Companion . %s' % (dot_pkg, cls, n) for n in comp_names
                 if n in plain_f and n not in member_names and n not in nested}
        for imp in sorted(want - held):
            out.append('%s: its code names %s and it does not hold the import of it: %s'
                       % (f, import_name(imp), imp.replace(' . ', '.')))
        for m in ms:
            if m['kind'] != 'fun' or m['recv'] != cls:
                out.append('%s: %s %s at line %d is not a function with the receiver %s'
                           % (f, m['kind'], m['name'], m['decl_line'], cls))
                continue
            a, b = m['range']
            T = s.toks
            nt = m['name_tok']
            tk = toks(s, a, b)
            cut = [nt - 2 - a, nt - 1 - a]
            if not (T[nt - 2].text == cls and T[nt - 1].text == '.'):
                out.append('%s: %s has no `%s.` right before its name' % (f, m['name'], cls))
                continue
            vis = m['vis']
            norm = [('private', br) if (a + i < nt and x == 'internal' and a + i in m['mod_toks']) else (x, br)
                    for i, (x, br) in enumerate(tk) if i not in cut]
            moved.append((f, m, tuple(norm), vis))
            for k in range(a + 1, b):
                if T[k].kind == 'id' and T[k - 1].text in ('.', '?.'):
                    dotted[T[k].text].add(f)
            for nm in plain_names(s, m):
                plain[nm].add(f)
            for k, nm, how in uses(s, m, cls):
                named[nm].add(f)
                if how.endswith(' set'):
                    assigned[nm].add(f)
    # ---- each new function is one old member, once
    by_key = collections.defaultdict(list)
    for m in old_direct:
        a, b = m['range']
        by_key[tuple(toks(so, a, b))].append(m)
    found, order = {}, collections.defaultdict(list)
    for f, m, key, vis in moved:
        cands = by_key.get(key, [])
        free = [c for c in cands if id(c) not in found]
        if not cands:
            out.append('%s: %s (line %d) is not a member of the old %s, token for token and line break for line break, '
                       'but for its head'
                       % (f, m['name'], m['decl_line'], cls))
            continue
        if not free:
            out.append('%s: %s (line %d) is there twice: the old member is already found in %s'
                       % (f, m['name'], m['decl_line'], found[id(cands[0])]))
            continue
        old = free[0]
        found[id(old)] = f
        order[f].append(old['decl_line'])
        if old['vis'] != 'private':
            out.append('%s: %s was %s in the old file: only private functions move' % (f, m['name'], old['vis']))
        if vis == 'internal' and not (named.get(m['name'], set()) - {f}) and not _named_in(sn, new_all, m['name'], cls):
            out.append('%s: %s is internal, but no code outside its file names it' % (f, m['name']))
    for f, lines in order.items():
        if lines != sorted(lines):
            out.append('%s: its functions are not in the old order' % f)
    # ---- the old members, the moved ones out, are the new FILE's
    rest = [m for m in old_direct if id(m) not in found]
    if len(rest) != len(new_direct):
        out.append('%s: %d members stay by the moved functions, the new file holds %d'
                   % (cls, len(rest), len(new_direct)))
    exposure_text = set()
    for m in new_all:
        if m['kind'] != 'other' and m['vis'] != 'private' and m['depth'] <= 1:
            a, b = m['range']
            exposure_text |= {(sn.toks[k].text, id(m)) for k in range(a, b) if sn.toks[k].kind == 'id'}
    for om, nm in zip(rest, new_direct):
        a, b = om['range']
        c, d = nm['range']
        ot, nt = toks(so, a, b), toks(sn, c, d)
        if len(ot) != len(nt):
            out.append('%s.%s (old line %d): a token was added or removed' % (cls, om['name'], om['decl_line']))
            continue
        for i, ((x, bx), (y, by)) in enumerate(zip(ot, nt)):
            if (x, bx) == (y, by):
                continue
            k = c + i
            if bx != by:
                out.append('%s.%s (new line %d): a line break %s before %r' % (cls, om['name'], sn.toks[k].line,
                                                                              'put' if by else 'taken out', y))
                continue
            why = None
            if x == 'private' and y == 'internal':
                why = _widen_ok(sn, nm, k, named, assigned, dotted, plain, nested, comp_names, exposure_text, cls)
            if why is not True:
                out.append('%s.%s (new line %d): %r became %r%s' % (cls, om['name'], sn.toks[k].line, x, y,
                                                                    (': ' + why) if why else ''))
    # ---- outside the class body
    for (a, b), (c, d), what in (((0, oo + 1), (0, on + 1), 'above the class body'),
                                 ((co, len(so.toks)), (cn, len(sn.toks)), 'below the class body')):
        ot, nt = toks(so, a, b), toks(sn, c, d)
        if len(ot) != len(nt):
            out.append('%s: a token was added or removed %s' % (cls, what))
            continue
        for i, ((x, bx), (y, by)) in enumerate(zip(ot, nt)):
            if bx != by:
                out.append('%s: a line break %s before %r %s (new line %d)' % (cls, 'put' if by else 'taken out', y, what,
                                                                             sn.toks[c + i].line))
            elif x != y:
                k = c + i
                ok = (x == 'private' and y == 'internal' and sn.toks[k + 1].text in ('val', 'var')
                      and sn.toks[k + 2].text in named and kn < k < on)
                if not ok:
                    out.append('%s: %r became %r %s (new line %d)' % (cls, x, y, what, sn.toks[k].line))
    # ---- comments: each old one once, beside the headers, the marker copies and the pointer lines
    old_c = collections.Counter(comments(so))
    new_c = collections.Counter(c for c in comments(sn) if not POINTER.match(c))
    markers_old = {c for c in old_c if MARKER.match(c)}
    for f, s in srcs.items():
        pkg_line = next((t.line for t in s.toks if t.text == 'package'), 1)
        for (a, b), c in zip(s.comments, comments(s)):
            if s.line(a) < pkg_line:
                continue                        # the header
            if c in markers_old:
                continue                        # a copy of a marker
            new_c[c] += 1
    for c, n in sorted((old_c - new_c).items()):
        out.append('a comment of the old file is missing%s: %s' % (' (%d of its copies)' % n if n > 1 else '', c[:90]))
    for c, n in sorted((new_c - old_c).items()):
        out.append('a comment that is not one of the old file%s: %s' % (' (%d more)' % n if n > 1 else '', c[:90]))
    return out


def _named_in(s, ms, name, cls):
    """Does code in the new FILE name `name` (by the same rule as the cut)?"""
    return any(nm == name for m in ms if m['kind'] != 'other' and 'kids' not in m for _, nm, _ in uses(s, m, cls))


def _widen_ok(s, m, k, named, assigned, dotted, plain, nested, comp_names, exposure_text, cls):
    """True when `private` → `internal` at token k (inside the new FILE's direct member m) is one the cut may make,
    else why not."""
    T = s.toks
    if T[k + 1].text == 'set':
        own = m if m['kind'] in ('val', 'var') else None
        if own is None:
            return 'a `set` that is not a property\'s'
        return True if assigned.get(own['name']) else 'no new file assigns %s' % own['name']
    decl = None
    if k in m.get('mod_toks', []):
        decl = m
    else:
        for kid in m.get('kids', []) if m['kind'] == 'companion object' else []:
            if k in kid.get('mod_toks', []):
                decl = kid
    if decl is None:
        return 'not the visibility of a member, a companion member or a constructor property'
    if named.get(decl['name']) or (decl.get('recv') and dotted.get(decl['name'])):
        return True
    if (decl['name'] in nested or (decl is not m and decl['name'] in comp_names)) and plain.get(decl['name']):
        return True                             # a nested type or a companion member, imported by the new file
    if decl['name'] in nested and any(t == decl['name'] and o != id(m) for t, o in exposure_text):
        return True
    return 'no other file names %s, and no non-private declaration holds it' % decl['name']


def tree_findings(base, rel, table_path, files, changed=None):
    """A finding for each path changed since BASE that the cut may not touch (`changed`: the paths, else git's)."""
    d = os.path.dirname(rel)
    allowed = {rel, os.path.relpath(os.path.abspath(table_path), ROOT)} | {d + '/' + f for f in files} | set(STAGE_FILES)
    if changed is None:
        changed = subprocess.run(['git', '-C', ROOT, 'diff', '--name-only', base], capture_output=True, text=True,
                                 check=True).stdout.split()
        changed += subprocess.run(['git', '-C', ROOT, 'ls-files', '--others', '--exclude-standard'], capture_output=True,
                                  text=True, check=True).stdout.split()
    return ['changed since %s and not a file this cut may touch: %s' % (base, p) for p in sorted(set(changed) - allowed)]


def main(argv):
    if argv == ['--selftest']:
        return selftest()
    if len(argv) != 4 or any(a.startswith('-') for a in argv):
        print(__doc__, file=sys.stderr)
        return 2
    base, rel, cls, table_path = argv
    try:
        old = subprocess.run(['git', '-C', ROOT, 'show', '%s:%s' % (base, rel)], capture_output=True, text=True, check=True).stdout
        files = sorted(set(read_table(table_path)[1]))
    except (subprocess.CalledProcessError, OSError, ValueError) as e:
        print('move_only_diff: %s' % (getattr(e, 'stderr', '') or e), file=sys.stderr)
        return 2
    d = os.path.join(ROOT, os.path.dirname(rel))
    new = open(os.path.join(ROOT, rel), encoding='utf-8').read()
    new_files, out = {}, []
    for f in files:
        p = os.path.join(d, f)
        if os.path.exists(p):
            new_files[f] = open(p, encoding='utf-8').read()
        else:
            out.append('the table names %s and it is not there' % f)
    out += verify(old, new, new_files, cls)
    out += tree_findings(base, rel, table_path, files)
    for line in out:
        print('FINDING  ' + line)
    so, sn = len(old.split('\n')) - 1, len(new.split('\n')) - 1
    print('%s: %s at %s, %d lines; now %d, and %d in %d new files. %s'
          % ('NOT PROVEN' if out else 'PROVEN', rel, base, so, sn,
             sum(len(t.split('\n')) - 1 for t in new_files.values()), len(new_files),
             '%d finding%s' % (len(out), '' if len(out) == 1 else 's') if out else 'Only the place of the code changed.'))
    return 1 if out else 0


def selftest():
    bad, n = [], 0

    def case(what, got, want_clean, must=''):
        nonlocal n
        n += 1
        ok = (not got) if want_clean else (bool(got) and all(must in g for g in got[:1]) if must else bool(got))
        print('%s  %s%s' % ('ok  ' if ok else 'FAIL', what, '' if ok else '\n        got %r' % got[:3]))
        if not ok:
            bad.append(what)
    cut = Cut(SAMPLE, 'Shell', read_table(SAMPLE_TABLE, True), 'p.q', {'inPackage'})
    main_text, files, _ = cut.build()
    case('the cut as made: proven', verify(SAMPLE, main_text, files, 'Shell'), True)

    def with_file(f, old, new):
        fs = dict(files)
        assert old in fs[f], (f, old)
        fs[f] = fs[f].replace(old, new, 1)
        return fs
    case('a changed token in a moved function', verify(SAMPLE, main_text, with_file('Alpha.kt', 'a2() + LIMIT', 'a2() - LIMIT'),
                                                       'Shell'), False, 'not a member of the old')
    case('a changed character inside a string', verify(SAMPLE, main_text, with_file('Alpha.kt', '"""x', '"""z'), 'Shell'),
         False, 'not a member of the old')
    fs = dict(files)
    fs['Beta.kt'] = fs['Beta.kt'][:fs['Beta.kt'].index('private fun <T>')]
    case('a dropped function', verify(SAMPLE, main_text, fs, 'Shell'), False, 'members stay')
    fs = dict(files)
    a1 = files['Alpha.kt'][files['Alpha.kt'].index('/** Moves'):files['Alpha.kt'].index('// moves: named')]
    fs['Beta.kt'] = fs['Beta.kt'].replace('import a.b.Imported\n', 'import a.b.Imported\nimport p.q.Shell.Msg\n'
                                          'import p.q.Shell.Companion.LIMIT\n') + '\n' + a1     # its imports with it
    case('a function twice', verify(SAMPLE, main_text, fs, 'Shell'), False, 'twice')
    case('a changed comment', verify(SAMPLE, main_text, with_file('Alpha.kt', 'named only in its new file', 'named once'),
                                     'Shell'), False, 'comment')
    case('a dropped comment', verify(SAMPLE, main_text, with_file('Alpha.kt', '// moves: named from Shell.kt\n', ''),
                                     'Shell'), False, 'comment')
    case('a visibility word changed where no other file names the declaration',
         verify(SAMPLE, main_text.replace('    private val other = 1', '    internal val other = 1'), files, 'Shell'),
         False, 'no other file names other')
    case('a moved function made internal where only its own file names it',
         verify(SAMPLE, main_text, with_file('Alpha.kt', 'private fun Shell.a1', 'internal fun Shell.a1'), 'Shell'),
         False, 'no code outside its file')
    old2 = SAMPLE.replace('    private val keep = 2\n', '    private val keep = 2\n    var spare = 0\n        private set\n')
    cut2 = Cut(old2, 'Shell', read_table(SAMPLE_TABLE, True), 'p.q', {'inPackage'})
    main2, files2, _ = cut2.build()
    case('a second sample, as cut: proven', verify(old2, main2, files2, 'Shell'), True)
    case('`private set` widened where no new file assigns the property',
         verify(old2, main2.replace('var spare = 0\n        private set', 'var spare = 0\n        internal set'), files2,
                'Shell'), False, 'no new file assigns spare')
    case('an import the old file does not hold', verify(SAMPLE, main_text, with_file('Beta.kt', 'import a.b.Imported\n',
                                                                                    'import a.b.Imported\nimport x.y.Z\n'),
                                                       'Shell'), False, 'an import')
    case('a token changed in a member that stays', verify(SAMPLE, main_text.replace('fun pub() = a2()', 'fun pub() = a2() + 1'),
                                                          files, 'Shell'), False)
    case('a changed constructor word', verify(SAMPLE, main_text.replace('private val unused', 'internal val unused'),
                                              files, 'Shell'), False, 'above the class body')
    # a line break: Kotlin reads it (a line that starts with `+` or `-` is an expression of its own)
    case('a line break put inside a moved body',
         verify(SAMPLE, main_text, with_file('Alpha.kt', 'return count + s.length', 'return count\n        + s.length'),
                'Shell'), False, 'not a member of the old')
    old3 = SAMPLE.replace('    fun pub() = a2()\n', '    fun pub() = a2()\n\n    fun sub(): Int {\n        return a2() - 1\n    }\n')
    main3, files3, _ = Cut(old3, 'Shell', read_table(SAMPLE_TABLE, True), 'p.q', {'inPackage'}).build()
    case('a third sample, as cut: proven', verify(old3, main3, files3, 'Shell'), True)
    case('a line break put inside a member that stays',
         verify(old3, main3.replace('return a2() - 1', 'return a2()\n            - 1'), files3, 'Shell'), False, 'line break')
    # an import dropped from a new file whose code names it: another declaration of the name could answer
    case('an import of the old file dropped', verify(SAMPLE, main_text, with_file('Beta.kt', 'import a.b.Imported\n', ''),
                                                     'Shell'), False, 'does not hold')
    case('the import of a nested type dropped', verify(SAMPLE, main_text, with_file('Alpha.kt', 'import p.q.Shell.Msg\n', ''),
                                                       'Shell'), False, 'does not hold')
    case('the import of a companion member dropped',
         verify(SAMPLE, main_text, with_file('Alpha.kt', 'import p.q.Shell.Companion.LIMIT\n', ''), 'Shell'), False,
         'does not hold')
    # the checks without a case so far
    assert '    fun pub() = a2()\n\n' in main_text
    fs = with_file('Beta.kt', 'private fun <T>', 'fun Shell.pub() = a2()\n\nprivate fun <T>')
    case('a non-private function moved', verify(SAMPLE, main_text.replace('    fun pub() = a2()\n\n', ''), fs, 'Shell'),
         False, 'only private functions move')
    A = files['Alpha.kt']
    i1, i2 = A.index('/** Moves'), A.index('// moves: named')
    fs = dict(files)
    fs['Alpha.kt'] = A[:i1] + A[i2:].rstrip('\n') + '\n\n' + A[i1:i2]
    case('functions out of the old order', verify(SAMPLE, main_text, fs, 'Shell'), False, 'old order')
    case('a package line changed', verify(SAMPLE, main_text, with_file('Beta.kt', 'package p.q\n', 'package p.r\n'), 'Shell'),
         False, 'package line')
    fs = dict(files)
    fs['Beta.kt'] = files['Beta.kt'] + '\nfun stray() = 1\n'
    case('a top-level declaration that is not a Shell extension', verify(SAMPLE, main_text, fs, 'Shell'), False,
         'not a function with the receiver')
    tbl = os.path.join(ROOT, 'tools/move_shell.tsv')
    cut_paths = ['p/Shell.kt', 'p/Alpha.kt', 'p/Beta.kt', 'tools/lint.py', 'tools/move_shell.tsv']
    case('the tree: the cut\'s own paths', tree_findings('B', 'p/Shell.kt', tbl, ['Alpha.kt', 'Beta.kt'], cut_paths), True)
    case('the tree: a file outside the cut changed',
         tree_findings('B', 'p/Shell.kt', tbl, ['Alpha.kt', 'Beta.kt'], cut_paths + ['p/Other.kt']), False, 'p/Other.kt')
    print('selftest: %d of %d' % (n - len(bad), n))
    return 1 if bad else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
