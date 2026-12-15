#!/usr/bin/env python3
"""Proves a change to Kotlin files touched comments and blank space only: the code reads the same.

Context for the reader: Damage is Adam's own window manager for his own G2 glasses, phone and PC (display and
interface work on a personal device). This tool reads git and the work tree and prints a verdict; it changes nothing
(CLEANUP.md, step 5: the history taken out of the comments).

    python3 tools/comment_only_diff.py BASE [PATH ...]   # each Kotlin file that differs between the work tree
                                                         # (committed or not, untracked included) and where it left
                                                         # BASE (their merge base, as gate_steps.py reads a branch), or each PATH
    python3 tools/comment_only_diff.py --selftest        # small texts in memory, one difference at a time; the tree's
                                                         # readers as this tool mirrors them

What it proves for each such file (`.kt`, `.kts`), lexed by tools/move_functions.py's `Src`:
  - old and new are the same tokens in the same order, each compared as its source text (a string whole, its
    templates with it, so a comment sign inside a string, a raw string, a char or a template is the string's text);
  - before each token the same kind of gap: none, blank space or a comment, or a line break. A line break counts
    where Kotlin's lexer reads one: in blank space, never inside a block comment (`a /* x⏎ */ + b` is `a + b`), and
    Kotlin ends a statement there (`return a` and `+ b` on two lines are not `return a + b`). Blank lines and the
    width of blank space are set aside; `return@l` and `return @l` are not the same gap;
  - the comments and text the tracked tools read are unchanged, in place:
      Shell.kt's `// ----` section markers and `// Its functions:` lines (tools/gate_steps.py reads that file's
        markers, its SHELL; tools/move_functions.py cut it by tools/move_shell.tsv): the same lines, each before the
        same token. A marker in another file is read by no tool, and is a comment like any other;
      `lint:allow-symbols` (tools/lint.py: on a string's line or the line above, it lets that string's symbols
        pass): the same lines before the same tokens, and the same strings covered;
      what desktop's NoticeActionsTest.sources() matches in main sources (its regexes over the whole text, comments
        included, read from the test itself): the same matches;
      in a test file, the class heads and their `@Test`, and the first column-0 `package` line, comments included,
        that tools/gate_steps.py reads to name a change's classes.
A file added or deleted is a finding. A path that is not Kotlin is named, not checked. A mutation row's text can span
a comment: `python3 research/mutate_core.py research/mutations-c2.json --check` says whether each row still applies.
Exit status: 0 proven; 1 a finding (each printed) or a selftest case failed; 2 the command line or git could not be
used, or a tool this one mirrors no longer reads what it says."""
import bisect, os, re, subprocess, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from move_functions import Src, MARKER, POINTER  # noqa: E402
import gate_steps  # noqa: E402
from gate_steps import SHELL  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
KOTLIN = ('.kt', '.kts')
PRAGMA = 'lint:allow-symbols'                        # tools/lint.py's PRAGMA, checked against it by mirror_problems
NOTICE_TEST = 'desktop/src/test/kotlin/wm/damage/desktop/NoticeActionsTest.kt'
NOTICE_DIRS = ('core/src/main/kotlin/', 'desktop/src/main/kotlin/', 'phone/src/main/kotlin/')
NOTICE_NAMES = ('calls', 'named', 'handle', 'tags', 'tagConst')
CLASS_HEAD = re.compile(r'^((?:\w+ )*)class (\w+)', re.M)     # tools/gate_steps.py's test_classes
PACKAGE = re.compile(r'^package ([\w.]+)', re.M)               # the same, its package
# The lines of the mirrored tools that say what they read: a tool that no longer holds its line is read again by hand.
MIRRORED = (
    ('tools/lint.py', ('PRAGMA = "lint:allow-symbols"', 'for n in (lineno, lineno - 1):', 'PRAGMA in lines[n - 1]')),
    ('tools/gate_steps.py', ("re.finditer(r'^((?:\\w+ )*)class (\\w+)', text, re.M)", "'@Test' in text[m.end():",
                             "re.search(r'^package ([\\w.]+)', text, re.M)")),
    (NOTICE_TEST, ('for (dir in listOf("core/src/main/kotlin", "desktop/src/main/kotlin", "phone/src/main/kotlin"))',
                   'if (!dir.startsWith("desktop")) for (re in listOf(tags, tagConst))',
                   'for (re in listOf(calls, named, handle))')),
)


def mirror_problems(read=None):
    """What no longer matches between this tool and the tools whose reading it mirrors (empty: all match)."""
    read = read or (lambda p: open(os.path.join(ROOT, p), encoding='utf-8').read())
    out = [] if gate_steps.MARKER.pattern == MARKER.pattern else ['tools/gate_steps.py reads another marker than move_functions.py']
    for path, lines in MIRRORED:
        try:
            text = read(path)
        except OSError as e:
            out.append('%s: %s' % (path, e))
            continue
        out += ['%s no longer holds: %s' % (path, l) for l in lines if l not in text]
    try:
        if set(notice_res(read)) != set(NOTICE_NAMES):
            out.append('%s: its regexes are not %s' % (NOTICE_TEST, ', '.join(NOTICE_NAMES)))
    except (OSError, re.error) as e:
        out.append('%s: %s' % (NOTICE_TEST, e))
    return out


_notice = {}


def notice_res(read=None):
    """{name: compiled} of NoticeActionsTest.sources()'s regexes, read from the test (Java's syntax, Python's reads it)."""
    read = read or (lambda p: open(os.path.join(ROOT, p), encoding='utf-8').read())
    text = read(NOTICE_TEST)
    if text not in _notice:
        _notice[text] = {k: re.compile(v) for k, v in
                         re.findall(r'val (\w+) = Regex\("""(.*?)"""\)', text) if k in NOTICE_NAMES}
    return _notice[text]


class Lexed:
    """A Kotlin text as this tool compares it: [(source text, gap before it, line)] per token, the lexer's comments."""

    def __init__(self, text):
        self.text, self.s = text, Src(text)
        s, parts, at = self.s, [], 0
        for a, b in sorted(s.comments):              # a line break inside a comment is not one Kotlin reads
            parts += [text[at:a], text[a:b].replace('\n', ' ')]
            at = b
        flat = ''.join(parts) + text[at:]
        self.toks, end = [], -1
        for t in s.toks:
            if t.start < end:
                gap = 'string'                       # a template's own token: its string's text holds it
            elif end < 0:
                gap = 'start'
            elif '\n' in flat[end:t.start]:
                gap = 'line break'
            elif t.start > end:
                gap = 'space'
            else:
                gap = 'no space'
            self.toks.append((text[t.start:t.end], gap, t.line))
            end = max(end, t.end)
        self.starts = [t.start for t in s.toks]

    def before(self, line):
        """How many tokens start before line `line` (1-based): where a whole-line comment sits among the code."""
        return bisect.bisect_left(self.starts, self.s.ls[line - 1])

    def comment_lines(self):
        """Lines that hold a comment and no code."""
        return sum(1 for c in self.s.lclass[1:] if c in ('comment', 'marker'))


def read_by_tools(path, lx, read=None):
    """{what: a value two versions are compared by} of what the tracked tools read in this file's comments and text."""
    s, out = lx.s, {}
    if path == SHELL:
        out['a section marker or `// Its functions:` line (tools/gate_steps.py, tools/move_functions.py)'] = [
            (l.strip(), lx.before(i + 1)) for i, l in enumerate(s.lines) if MARKER.match(l) or POINTER.match(l)]
    held = {i + 1 for i, l in enumerate(s.lines) if PRAGMA in l}
    out['`%s` (tools/lint.py)' % PRAGMA] = (
        sorted((s.lines[L - 1].strip(), lx.before(L)) for L in held),
        [k for k, t in enumerate(s.toks) if t.kind == 'str' and (t.line in held or t.line - 1 in held)])
    if path.startswith(NOTICE_DIRS):
        res = notice_res(read)
        names = NOTICE_NAMES if not path.startswith('desktop/') else ('calls', 'named', 'handle')
        out['what NoticeActionsTest.sources() matches'] = sorted(m.group(0) for n in names for m in res[n].finditer(lx.text))
    if '/src/test/' in path:
        tops = list(CLASS_HEAD.finditer(lx.text))
        out['a test class head or its `@Test` (tools/gate_steps.py)'] = [
            (m.group(0), '@Test' in lx.text[m.end():tops[i + 1].start() if i + 1 < len(tops) else len(lx.text)])
            for i, m in enumerate(tops)]
        pkg = PACKAGE.search(lx.text)
        out['a test file\'s first `package` line (tools/gate_steps.py)'] = pkg and pkg.group(1)
    return out


def verify(path, old, new, read=None):
    """(findings, (comment-only lines before, after)) for one file; old or new None: not there on that side."""
    if old is None or new is None:
        return ['%s: %s' % (path, 'a new file' if old is None else 'deleted')] if old is not None or new is not None \
            else ['%s: neither at the base nor in the tree' % path], None
    try:
        lo, ln = Lexed(old), Lexed(new)
    except ValueError as e:
        return ['%s: the lexer could not read it (%s)' % (path, e)], None
    out = []
    o, n = lo.toks, ln.toks
    for i in range(min(len(o), len(n)) + 1):
        if i == len(o) or i == len(n):
            if len(o) != len(n):
                out.append('%s:%d: %s' % ((path, n[i][2], 'a token put in: %r' % n[i][0]) if len(n) > len(o) else
                                          (path, n[-1][2] if n else 1, 'the old file\'s token %r (old line %d) is gone'
                                           % (o[i][0], o[i][2]))))
            break
        (ot, og, oL), (nt, ng, nL) = o[i], n[i]
        if ot != nt:
            out.append('%s:%d: the first token that differs: %r became %r (old line %d)' % (path, nL, ot, nt, oL))
            break
        if og != ng:
            out.append('%s:%d: before %r, %s became %s (old line %d)' % (path, nL, nt, og, ng, oL))
            break
    ro, rn = read_by_tools(path, lo, read), read_by_tools(path, ln, read)
    for what in ro:
        if ro[what] != rn[what]:
            out.append('%s: %s changed, moved, came or went' % (path, what))
    return out, (lo.comment_lines(), ln.comment_lines())


def git(*args):
    return subprocess.run(['git', '-C', ROOT] + list(args), capture_output=True, text=True, check=True).stdout


def main(argv):
    if argv == ['--selftest']:
        return selftest()
    if not argv or any(a.startswith('-') for a in argv):
        print(__doc__, file=sys.stderr)
        return 2
    base, paths = argv[0], argv[1:]
    problems = mirror_problems()
    if problems:
        print('comment_only_diff: a tool this one mirrors reads otherwise now; follow it here first: ' + '; '.join(problems),
              file=sys.stderr)
        return 2
    try:
        git('rev-parse', '--verify', base + '^{commit}')
        base = git('merge-base', base, 'HEAD').strip()
        if not paths:
            paths = sorted(set(git('diff', '--name-only', '--no-renames', base).split())
                           | set(git('ls-files', '--others', '--exclude-standard').split()))
    except subprocess.CalledProcessError as e:
        print('comment_only_diff: %s' % (e.stderr.strip() or e), file=sys.stderr)
        return 2
    kotlin = [p for p in paths if p.endswith(KOTLIN)]
    other = [p for p in paths if not p.endswith(KOTLIN)]
    findings, done = [], 0
    for p in kotlin:
        try:
            old = git('show', '%s:%s' % (base, p))
        except subprocess.CalledProcessError:
            old = None
        full = os.path.join(ROOT, p)
        new = open(full, encoding='utf-8').read() if os.path.isfile(full) else None
        got, lines = verify(p, old, new)
        findings += got
        if not got:
            done += 1
            print('same code  %s   comment-only lines %d -> %d' % (p, lines[0], lines[1]))
    for f in findings:
        print('FINDING  ' + f)
    if other:
        print('not Kotlin, not checked: %s' % ', '.join(other))
    print('%s: %d Kotlin file%s against %s (%s); %s' % (
        'NOT PROVEN' if findings else 'PROVEN', len(kotlin), '' if len(kotlin) == 1 else 's', argv[0], base[:8],
        '%d finding%s' % (len(findings), '' if len(findings) == 1 else 's') if findings
        else 'comments and blank space only.' if kotlin else 'nothing to prove.'))
    return 1 if findings else 0


SAMPLE = '''package p

// a whole-line comment
/** KDoc of f. */
fun f(a: Int, b: Int): Int {
    val s = "a // not a comment /* nor this */"   // an end-of-line comment
    val r = """raw // text /* too */"""
    val q = '"'; val u = "// in a string after a char's quote"
    val c = '/'
    val t = "$a//b ${"/*" + a /* a comment in a template */}"
    /* outer /* nested */ still the outer comment */
    run { return@f a + /* inline */ b }
    return a + b
}
'''


def selftest():
    bad, n = [], 0
    tree = {NOTICE_TEST: 'val calls = Regex("""(?:notifyInternal|raiseFault)\\(\\s*"([^"$]+)"""")\n'
                         'val named = Regex("""(?:source = )"([^"$]+)"""")\nval handle = Regex(""""DAMAGE · ([a-z]+)"""")\n'
                         'val tags = Regex("""Log\\.e\\(\\s*"([^"$]+)"""")\nval tagConst = Regex("""const val TAG = "([^"$]+)"""")\n'}
    read = lambda p: tree[p]                                    # noqa: E731

    def case(what, path, old, new, want_clean, must=''):
        nonlocal n
        n += 1
        got, _ = verify(path, old, new, read)
        ok = (not got) if want_clean else (bool(got) and must in got[0])
        print('%s  %s%s' % ('ok  ' if ok else 'FAIL', what, '' if ok else '\n        got %r' % got[:3]))
        if not ok:
            bad.append(what)

    def edit(old, new, text=SAMPLE):
        assert text.count(old) == 1, old
        return text.replace(old, new)
    K = 'core/src/main/kotlin/p/F.kt'
    case('the same text', K, SAMPLE, SAMPLE, True)
    case('a code change', K, SAMPLE, edit('return a + b', 'return a - b'), False, "'+' became '-'")
    case('a comment changed', K, SAMPLE, edit('an end-of-line comment', 'what the line does'), True)
    case('KDoc changed', K, SAMPLE, edit('/** KDoc of f. */', '/**\n * f, said on two lines.\n */'), True)
    case('a whole-line comment deleted', K, SAMPLE, edit('// a whole-line comment\n', ''), True)
    case('a whole-line comment added', K, SAMPLE, edit('    return a + b', '    // why it returns the sum\n    return a + b'), True)
    case('an end-of-line comment deleted', K, SAMPLE, edit('   // an end-of-line comment', ''), True)
    case('blank lines put in and taken out', K, SAMPLE, edit('    val c', '\n\n    val c').replace('package p\n\n', 'package p\n'), True)
    case('a comment sign inside a string is the string\'s', K, SAMPLE, edit('nor this', 'nor that'), False, 'became')
    case('a comment sign inside a raw string is the string\'s', K, SAMPLE, edit('/* too */', '/* also */'), False, 'became')
    case('a quote inside a char opens no string', K, SAMPLE, edit("after a char's quote", 'after a quote'), False, 'became')
    case('a comment sign inside a template is the string\'s', K, SAMPLE, edit('$a//b', '$a//c'), False, 'became')
    case('a string inside a template is code', K, SAMPLE, edit('${"/*" + a', '${"/*x" + a'), False, 'became')
    case('a comment inside a template is the string\'s text', K, SAMPLE, edit('a comment in a template', 'changed'),
         False, 'became')
    case('a nested block comment: its tail is comment', K, SAMPLE, edit('still the outer comment', 'the tail, said again'), True)
    case('a nested block comment: the code after it', K, SAMPLE, edit('run { return@f a', 'run { return@f b'), False, 'became')
    case('a line break put inside an expression', K, SAMPLE, edit('    return a + b', '    return a\n        + b'),
         False, 'line break')
    case('a line break taken out of a statement list', K, SAMPLE.replace('    val c = \'/\'', '    val c =\n        \'/\''),
         SAMPLE, False, 'line break')
    case('a line break inside a block comment is not one Kotlin reads', K, SAMPLE,
         edit('a + /* inline */ b', 'a + /* inline,\n  on two lines */ b'), True)
    case('a block comment that held the only line break, made blank space with one', K,
         edit('a + /* inline */ b', 'a /* inline,\n  on two lines */ + b'), edit('a + /* inline */ b', 'a\n  + b'),
         False, 'line break')
    case('blank space put after a label\'s @', K, SAMPLE, edit('return@f', 'return @f'), False, 'no space became space')
    case('a comment in place of blank space', K, SAMPLE, edit('a + /* inline */ b', 'a + b'), True)
    sh = SHELL
    shell = 'package p\n\nclass Shell {\n    // ------ menu\n    fun a() {}\n    // Its functions: ShellMenu.kt.\n    fun b() {}\n}\n'
    case('Shell.kt: a comment beside a marker changed', sh, shell, shell.replace('    fun b', '    // b\n    fun b'), True)
    case('Shell.kt: a marker changed', sh, shell, shell.replace('// ------ menu', '// ------ the menu'), False, 'marker')
    case('Shell.kt: a marker moved past a function', sh, shell,
         shell.replace('    // ------ menu\n    fun a() {}\n', '    fun a() {}\n    // ------ menu\n'), False, 'marker')
    case('Shell.kt: a pointer line changed', sh, shell, shell.replace('ShellMenu.kt.', 'ShellMenus.kt.'), False, 'marker')
    case('another file: a marker changed', K, shell, shell.replace('// ------ menu', '// ------ the menu'), True)
    lint = 'package p\n\nfun f() {\n    // lint:allow-symbols — the arrow is drawn in a face that holds it\n    g("→")\n}\n'
    case('lint:allow-symbols: the words on its line changed', K, lint, lint.replace('— the arrow is drawn', '— drawn'),
         False, 'lint')
    case('lint:allow-symbols: a line put between it and its string', K, lint,
         lint.replace('holds it\n', 'holds it\n    // one line more\n'), False, 'lint')
    case('lint:allow-symbols: a comment above it changed', K, lint, lint.replace('fun f() {\n', 'fun f() {\n    // above\n'), True)
    nt = 'package p\n\n// notifyInternal("old")\nfun f() = notifyInternal("x")\n'
    case('a notice source matched in a comment, taken out', K, nt, nt.replace('// notifyInternal("old")\n', ''), False,
         'NoticeActionsTest')
    case('a notice source in desktop code: tags are not read there', 'desktop/src/main/kotlin/p/F.kt',
         nt.replace('fun f', '// Log.e("tag")\nfun f'), nt, True)
    T = 'core/src/test/kotlin/p/FTest.kt'
    tt = 'package p\n\nclass Helper {\n    fun h() = 1\n}\n\nclass FTest {\n    @Test fun t() {}\n}\n'
    case('a test file: a comment naming @Test in a helper class', T, tt, tt.replace('fun h() = 1', 'fun h() = 1   // not a @Test'),
         False, 'test class')
    case('a test file: a comment changed', T, tt, tt.replace('    @Test', '    // the one test\n    @Test'), True)
    case('a test file: a column-0 `package` line in a comment above the real one', T, tt,
         '/*\npackage q is not this file\'s\n */\n' + tt, False, 'package')
    case('a new file', K, None, SAMPLE, False, 'a new file')
    case('a deleted file', K, SAMPLE, None, False, 'deleted')
    n += 1
    got = mirror_problems()
    print('%s  the tree: lint.py, gate_steps.py and NoticeActionsTest read what this tool mirrors%s'
          % ('ok  ' if not got else 'FAIL', '' if not got else '\n        got %r' % got))
    if got:
        bad.append('the tree')
    n += 1
    tree2 = dict(tree)
    tree2[NOTICE_TEST] = tree2[NOTICE_TEST].replace('val tagConst', 'val tagConstant')
    got = [p for p in mirror_problems(lambda p: tree2[p] if p in tree2 else open(os.path.join(ROOT, p), encoding='utf-8').read())
           if 'its regexes' in p]
    print('%s  the tree: a regex of NoticeActionsTest renamed is seen' % ('ok  ' if got else 'FAIL'))
    if not got:
        bad.append('a regex renamed')
    print('selftest: %d of %d' % (n - len(bad), n))
    return 1 if bad else 0


if __name__ == '__main__':
    sys.exit(main(sys.argv[1:]))
