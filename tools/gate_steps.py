#!/usr/bin/env python3
"""The gate's steps for a branch: ONE line of step names for `private/tools/gate`, chosen from what the branch changed.

Context for the reader: Damage is Adam's own window manager for his own G2 glasses, phone and PC (display and
interface work on a personal device). This tool reads git and prints a line; it runs nothing else.

    python3 tools/gate_steps.py BASE [--lane 'WORDS'] [--why]
                                              # the line for `git diff BASE...HEAD`; --lane merges a lane's own line
                                              # (its GATE.txt); --why then lists each path and Shell.kt hunk on stderr
    python3 tools/gate_steps.py --list        # the rules as this tree holds them: the files, Shell.kt's sections, words
    python3 tools/gate_steps.py --selftest    # a table of paths and hunks, the tree's own checks, real commits

The rules (CLEANUP.md, step 1a; CLAUDE.md, Gates):
  - documents only (`*.md`, `.claude/**`): nothing (an empty line); `lint` when `DESIGN.md` changed;
  - the full path (the whole battery: FULL below): core's `transport/`, `sim/`, `wire/`, `comp/`, `motion/`, `local/`,
    `bastion/`, `windows/files/`, `windows/torrents/`; `firmware/`; the files in FULL_FILES, each with its reason;
  - `shell/Shell.kt` by section (`git diff -U0` hunks against its `// ----` markers): a hunk in a section LEAN_SECTIONS
    names is the lean path plus `walk fuzz`; every other hunk is the full path — text above the first marker, every
    section the table does not name, and any marker added later; the files Shell.kt's lean sections were cut into
    (LEAN_WALK_FILES) take what those sections took: the lean path, `apk` and `walk fuzz`;
  - everything else: LEAN, with `apk` when `:core`'s main code or build, `:phone`, the build's own files or the APK's
    wiring check changed (tests alone do not change the APK).
The line is the union of what each path asks; `coreall` runs every class `fast` runs, so a line with `coreall` drops
`fast`. Three words name things for a run: `classes=` the test classes the changed `core/src/test/…kt` files declare,
`dclasses=` those of the changed `desktop/src/test/…kt` files (the gate's own words), `selftest=` each changed `.py` that takes
`--selftest`, for the caller to run (`selftest=tools/a.py,tools/b.py`). A lane may add steps to the line, never remove
one; `--lane` merges its words, one `classes=` (and `dclasses=`, `selftest=`) holding both sides' names. `apk`
(`:phone:assembleRelease` in its own invocation, then `tools/check_apk_wiring.py`), `battery` and `selftest=` are words
for the caller (`stagegate`); the gate itself skips a word it does not know.
Before a line is printed, the tables are checked against this tree: each lean section's marker present once and its
section ending at the marker its row names, a marker for each part CLAUDE.md puts on the full path, each FULL_FILES
and LEAN_WALK_FILES path present. A failed check prints one line saying which on stderr and no step line.
Exit status: 0 a line was printed; 1 the selftest failed; 2 git could not answer (no such BASE); 3 the tables do not
match this tree."""
import os, re, subprocess, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE = 'core/src/main/kotlin/wm/damage/core/'
DESK = 'desktop/src/main/kotlin/wm/damage/desktop/'
SHELL = CORE + 'shell/Shell.kt'
ORDER = 'compile shell wheel vec desktest fuzz fuzzreal fuzzgate walk desk coreall fast slow deskall lint apk battery'.split()
LISTS = ('classes', 'dclasses', 'selftest')            # the words that carry names, in the order they are printed
# where each list word's tests live, and the package the gate puts before a name (`--tests wm.damage.core.NAME`)
TESTS = {'classes': ('core/src/test/kotlin/', 'wm.damage.core'), 'dclasses': ('desktop/src/test/kotlin/', 'wm.damage.desktop')}
LEAN = {'compile', 'fast', 'vec', 'deskall', 'lint'}
# the gate's default chain (`private/tools/gate`, `land`), the battery's other two fuzz timings and the desktop suite
# (CLAUDE.md, Gates: the full path), the APK and the battery's own steps
FULL = {'compile', 'shell', 'vec', 'fuzz', 'fuzzreal', 'walk', 'desk', 'coreall', 'deskall', 'lint', 'apk', 'battery'}
FULL_DIRS = tuple(CORE + d for d in ('transport/', 'sim/', 'wire/', 'comp/', 'motion/', 'local/', 'bastion/',
                                     'windows/files/', 'windows/torrents/')) + ('firmware/',)
# Files outside those directories that hold a full-path part: wire bytes or a codec's output, a motion program or a PLAY
# chain, the fid rule, a transport or its seam, a bound list or its surface, files of his moved, written or deleted.
FULL_FILES = {
    CORE + 'shell/ListBinding.kt': "Main's bound list: the holder",
    CORE + 'shell/ListStaging.kt': "Main's bound list: its staging",
    CORE + 'shell/Staging.kt': 'page staging and the cache ledger',
    CORE + 'shell/ResidentRows.kt': 'the resident rows',
    CORE + 'shell/WheelResident.kt': "the wheel's block",
    CORE + 'shell/TransitionRun.kt': 'a transition as the shell runs it',
    CORE + 'shell/MainSurface.kt': "the surface Main's bound list is offered through (offered, bound, shift)",
    CORE + 'shell/WindowListSurface.kt': "the surface a window's bound list is offered through",
    CORE + 'shell/WindowLanes.kt': "the held lanes' motion programs: PLAY / PLAY-AFTER chains",
    CORE + 'shell/PulseChain.kt': 'Global Pulse: one PULSE a stretch',
    CORE + 'shell/TxBenchRun.kt': "the probe `txbench`: its PLAYs on the glasses, one at a time",
    CORE + 'shell/ShellKeeper.kt': "the session keeper: starts, stops and starts again the shell's transport",
    CORE + 'shell/MainLocalCheck.kt': "`--local-check`'s core: Main's bound-list messages to the firmware model",
    CORE + 'shell/WindowListCheck.kt': "`--local-check`'s window lists: DISCARD, LIST and COMMIT to the firmware model",
    # Shell.kt's functions, cut into files of its package by section; the sections' markers stay in Shell.kt (below).
    # The two files of lean sections only are in LEAN_WALK_FILES.
    CORE + 'shell/ShellPump.kt': "the flush pump: one mode-8 flush per frame, its lease and its rects; the shell's submits",
    CORE + 'shell/ShellAtlas.kt': 'the cached text: the glyph atlas the glasses hold, its writes and its growth',
    CORE + 'shell/ShellLedger.kt': "page staging and the cache count's reader: cache writes and what the cache holds",
    CORE + 'shell/ShellWheel.kt': "the wheel's block resident in Main's region: its cache writes and bound list",
    CORE + 'shell/ShellTransitions.kt': "the transitions: motion programs and PLAYs on the glasses",
    CORE + 'shell/ShellMotion.kt': 'the emblem block, the held lanes, Global Pulse and local input: motion programs and cache writes',
    CORE + 'shell/ShellNotices.kt': "the notices' lanes, the ticks and the notice's timer on the engine: PLAY programs",
    CORE + 'shell/ShellLink.kt': "the shell's side of the transport: link states, events, the session's start",
    CORE + 'shell/ShellPower.kt': "the queue while the link is down, the low-battery latch, the power notes, the shell asleep",
    CORE + 'shell/ShellTypography.kt': "typography: the faces and styles every cached glyph is drawn with",
    CORE + 'shell/ShellProbe.kt': "the probe `txbench`: its PLAYs on the glasses, one at a time",
    CORE + 'gfx/Codec.kt': "the firmware's codec chain: RLE, Pack, `Zl.encodeCfw` (the bytes of modes 3, 6 and 8)",
    CORE + 'geom/FidTracker.kt': 'the fid rule: never a fid on the wire twice',
    CORE + 'geom/Geometry.kt': "the compositor's gate on every emit: panel bounds, the 4x2 grid, the fid budget, frame sizes",
    CORE + 'windows/music/MusicMotion.kt': "Music's motion programs: the bar's and the scope's",
    CORE + 'windows/music/ScopeRehearsal.kt': "Scope's lane on the firmware model: cache writes, PLAY / PLAY-AFTER",
    CORE + 'web/Uploads.kt': 'puts uploaded files into his folders',
    DESK + 'BlueZTransport.kt': 'the PC-direct transport',
    DESK + 'BlueZLink.kt': "the PC-direct transport's D-Bus seam",
    DESK + 'NightlyCopy.kt': 'deletes old copies in his backup folder',
    DESK + 'EmblemGen.kt': 'writes the emblem image record the glasses hold (RLE)',
    DESK + 'MotionCheck.kt': '`--motion-check`: cache writes and PLAYs to the firmware model',
    DESK + 'PopoverCheck.kt': "`--popover-check`: each op's wire bytes priced, a spy over the transport",
    'phone/src/main/kotlin/wm/damage/phone/BleTransport.kt': "the phone's transport",
    'gradle/libs.versions.toml': "the versions of the BLE library the phone's transport runs on, and of coroutines",
}
# The files of Shell.kt's cut that hold only its lean sections: a change there asks for what a hunk in those sections
# of Shell.kt asks (the lean path, `apk`, `walk fuzz`).
LEAN_WALK_FILES = {
    CORE + 'shell/ShellInput.kt': 'input, exclusive, menu, keyboard, modes, switcher (the lean sections of the same names)',
    CORE + 'shell/ShellCompose.kt': 'compose, slides (the lean sections of the same names)',
}
APK_FILES = ('build.gradle.kts', 'settings.gradle.kts', 'gradle.properties', 'tools/check_apk_wiring.py')
# Shell.kt's LEAN sections: (the marker's words, the words of the marker that ends the section, what it holds). Each was
# read whole before it was listed: it builds no wire message, cache write, lease act, bound list or motion program, and
# holds none of their state; what it causes on the wire goes through a call into a full-path section or the compositor.
LEAN_SECTIONS = {
    'input': (r'^input$', r'^exclusive\b', 'routes gestures and typed text to acts; a transition only through `transitionAct`'),
    'exclusive': (r'^exclusive\b', r'^menu$', "exclusive mode's enter, paints and exit; damage and translations go to the compositor"),
    'menu': (r'^menu$', r'^keyboard\b', "the menu's open, paint, commit and close; its dim is one `comp.declareLut` call"),
    'keyboard': (r'^keyboard\b', r'^modes$', "the on-screen keyboard's paint, commit and cancel"),
    'modes': (r'^modes$', r'^switcher$', "a window's commit, Silent Mode's enter and exit: the mode and its paints"),
    'switcher': (r'^switcher$', r'^notices$', "the wheel's open, commit, cancel, paint and preview (its bound block is full)"),
    'compose': (r'^compose$', r'^typography\b', 'the layout from the settings; a height change asks the compositor to reseed'),
    'slides': (r'^slides$', r'^pump\b', "the host's scroll slides: slices painted through the text recorder, sent by the pump"),
    'chrome': (r'^chrome$', r'^misc$', "the bars from the link state; the harnesses' idle reads"),
}
# the parts CLAUDE.md puts on the full path that live in Shell.kt, by the words of their markers: each must keep one, or
# its code would fall into the section above it
FULL_PARTS = {'the pump': r'^pump\b', 'the cached text': r'\bcached text\b', 'page staging': r'\bpage staging\b',
              "the cache count's reader": r"\bcount's one reader\b",
              'the bound and resident lists': r"\bbound list\b|\blist, bound\b|\bresident lists\b",
              "the wheel's block": r"\bwheel's block\b", 'the transport': r'^transport\b', 'the transitions': r'\btransitions\b'}
MARKER = re.compile(r'^\s*// -{4,}\s*(.*)$')


def path_steps(path):
    """(the steps a changed path asks for, its class) — Shell.kt is decided by its hunks, not here."""
    if path.endswith('.md') or path.startswith('.claude/'):
        return ({'lint'} if path == 'DESIGN.md' else set()), 'document'
    if path.startswith(FULL_DIRS) or path in FULL_FILES:
        return set(FULL), 'full'
    if path in LEAN_WALK_FILES:
        return LEAN | {'apk', 'walk', 'fuzz'}, 'lean + apk + walk fuzz'
    apk = path.startswith('phone/') or path.startswith('gradle/') or path in APK_FILES or (
        path.startswith('core/') and not path.startswith('core/src/test/'))
    return LEAN | ({'apk'} if apk else set()), 'lean' + (' + apk' if apk else '')


def has_selftest(path):
    """A `.py` in this tree that takes `--selftest` (the flag as a quoted string in its text)."""
    try:
        return path.endswith('.py') and re.search(r'''['"]--selftest['"]''', open(os.path.join(ROOT, path), encoding='utf-8').read()) is not None
    except OSError:
        return False


def test_classes(path, base):
    """The runnable test classes a Kotlin test file in this tree declares, named after `base` (a file may hold several,
    none named for the file: `TmuxTest.kt` holds `SgrTest` … `TmuxScrollbackTapTest`): each top-level class that is not
    private or abstract and has a `@Test` before the next top-level class."""
    try:
        text = open(os.path.join(ROOT, path), encoding='utf-8').read()
    except OSError:
        return []
    pkg = (re.search(r'^package ([\w.]+)', text, re.M) or [None, ''])[1]
    rel = pkg[len(base) + 1:] + '.' if pkg.startswith(base + '.') else ''
    tops = list(re.finditer(r'^((?:\w+ )*)class (\w+)', text, re.M))
    return [rel + m.group(2) for i, m in enumerate(tops) if not re.search(r'\b(private|abstract)\b', m.group(1))
            and '@Test' in text[m.end():tops[i + 1].start() if i + 1 < len(tops) else len(text)]]


def path_words(path):
    """[(list word, name)] a path that still exists adds: its test classes, or itself as a tool with a selftest."""
    out = [(k, c) for k, (d, base) in TESTS.items() if path.startswith(d) and path.endswith('.kt') for c in test_classes(path, base)]
    return out + ([('selftest', path)] if has_selftest(path) else [])


def markers(text):
    """[(line number, title)] of a Kotlin text's `// ----` section markers."""
    return [(i + 1, m.group(1).strip()) for i, l in enumerate(text.split('\n')) for m in [MARKER.match(l)] if m]


def section_at(marks, n):
    """The title of the section line `n` sits in ('' above the first marker)."""
    title = ''
    for at, t in marks:
        if at > n:
            break
        title = t
    return title


def is_full(title):
    """Full unless LEAN_SECTIONS names the section: '' (above the first marker) and an unknown marker are full."""
    return not any(re.search(p, title, re.I) for p, _, _ in LEAN_SECTIONS.values())


def hunk_sections(old, new, hunks):
    """[(side, line, section title)] of each changed line: the old side's lines against the old text's markers, the new
    side's against the new text's. `hunks` are `git diff -U0`'s (old start, old count, new start, new count)."""
    om, nm = markers(old), markers(new)
    out = []
    for a, b, c, d in hunks:
        out += [('old', n, section_at(om, n)) for n in range(a, a + b)]
        out += [('new', n, section_at(nm, n)) for n in range(c, c + d)]
    return out


def steps_for(paths, sections, gone=(), lane=''):
    """The line for a change: its paths (`gone`: those deleted), the section titles of Shell.kt's changed lines, and the
    lane's own words merged in."""
    want, named, other = set(), {k: [] for k in LISTS}, []
    for w in lane.split():
        k, eq, v = w.partition('=')
        if eq and k in named:
            named[k] += [x for x in v.split(',') if x]
        elif w in ORDER:
            want.add(w)
        else:
            other.append(w)                                 # a word this tool does not know: kept, after the steps
    for p in paths:
        if p != SHELL:
            want |= path_steps(p)[0]
        if p not in gone:
            for k, v in path_words(p):
                named[k].append(v)
    if SHELL in paths:
        want |= LEAN | {'apk'}
        if any(is_full(t) for t in sections):
            want |= FULL
        elif sections:
            want |= {'walk', 'fuzz'}
    if 'coreall' in want:
        want.discard('fast')
    return ' '.join([s for s in ORDER if s in want] + ['%s=%s' % (k, ','.join(dict.fromkeys(named[k]))) for k in LISTS if named[k]]
                    + list(dict.fromkeys(other)))


def tree_problems():
    """What in this tree no longer matches the tables (empty: all of it does)."""
    try:
        titles = [t for _, t in markers(open(os.path.join(ROOT, SHELL), encoding='utf-8').read())]
    except OSError:
        titles = None
    out = []
    if titles is None:
        out.append('%s is gone: the section table has no file to read' % SHELL)
    else:
        for name, (pat, ends, _) in LEAN_SECTIONS.items():
            at = [i for i, t in enumerate(titles) if re.search(pat, t, re.I)]
            if len(at) != 1:
                out.append('Shell.kt has %d markers for the lean section %r' % (len(at), name))
            elif at[0] + 1 >= len(titles) or not re.search(ends, titles[at[0] + 1], re.I):
                out.append('Shell.kt\'s lean section %r no longer ends at the marker its row names (%s): it ends at %r'
                           % (name, ends, titles[at[0] + 1] if at[0] + 1 < len(titles) else 'the end of the file'))
        out += ['Shell.kt has no marker for %s' % part for part, pat in FULL_PARTS.items()
                if not any(re.search(pat, t, re.I) for t in titles)]
    out += ['%s is in FULL_FILES and gone' % f for f in FULL_FILES if not os.path.isfile(os.path.join(ROOT, f))]
    out += ['%s is in LEAN_WALK_FILES and gone' % f for f in LEAN_WALK_FILES if not os.path.isfile(os.path.join(ROOT, f))]
    return out


def git(*args):
    r = subprocess.run(['git', '-C', ROOT] + list(args), capture_output=True, text=True)
    if r.returncode:
        raise RuntimeError('git %s: %s' % (' '.join(args), r.stderr.strip()))
    return r.stdout


def change(base, head='HEAD'):
    """(paths, the deleted ones, [(side, line, section)] of Shell.kt) of `git diff base...head`. --no-renames: a file moved
    out of a full-path directory counts on both sides."""
    rows = [l.split('\t') for l in git('diff', '--name-status', '--no-renames', '%s...%s' % (base, head)).split('\n') if l]
    paths, gone = [r[-1] for r in rows], {r[-1] for r in rows if r[0] == 'D'}
    if SHELL not in paths:
        return paths, gone, []
    mb = git('merge-base', base, head).strip()
    hunks = [tuple(int(x) if x else 1 for x in m.groups()) for m in re.finditer(
        r'^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@', git('diff', '-U0', '--no-renames', '%s...%s' % (base, head), '--', SHELL), re.M)]

    def text(rev):
        try:
            return git('show', '%s:%s' % (rev, SHELL))
        except RuntimeError:
            return ''                                       # the file is new on that side, or gone
    return paths, gone, hunk_sections(text(mb), text(head), [(a, b if b is not None else 1, c, d) for a, b, c, d in hunks])


def listing():
    """The rules as this tree holds them: each directory with its file count, each file, Shell.kt's sections, the words."""
    for d in FULL_DIRS:
        n = sum(len(f) for _, _, f in os.walk(os.path.join(ROOT, d)))
        print('full  %-62s %4d files' % (d, n))
    for f, why in FULL_FILES.items():
        print('full  %-62s %s%s' % (f, '' if os.path.isfile(os.path.join(ROOT, f)) else 'MISSING  ', why))
    for f, why in LEAN_WALK_FILES.items():
        print('walk  %-62s %s%s' % (f, '' if os.path.isfile(os.path.join(ROOT, f)) else 'MISSING  ', why))
    lean = {t for t in [t for _, t in markers(open(os.path.join(ROOT, SHELL), encoding='utf-8').read())] if not is_full(t)}
    for at, t in markers(open(os.path.join(ROOT, SHELL), encoding='utf-8').read()):
        why = next((w for p, _, w in LEAN_SECTIONS.values() if re.search(p, t, re.I)), '') if t in lean else ''
        print('%s  Shell.kt:%-6d %s%s' % ('lean' if t in lean else 'full', at, t, ('\n        ' + why) if why else ''))
    print('word  classes=A,B    the test classes each changed %s…kt declares' % TESTS['classes'][0])
    print('word  dclasses=A,B   the test classes each changed %s…kt declares' % TESTS['dclasses'][0])
    print('word  selftest=P,Q   each changed .py that takes --selftest, for the caller to run; in this tree: %s'
          % ','.join(sorted(p for p in git('ls-files', '*.py').split('\n') if p and has_selftest(p))))
    for p in tree_problems():
        print('TREE  ' + p)


def selftest():
    bad, cases = [], 0

    def case(what, got, want):
        nonlocal cases
        cases += 1
        print('%s  %s%s' % ('ok  ' if got == want else 'FAIL', what, '' if got == want else '\n        got  %r\n        want %r' % (got, want)))
        if got != want:
            bad.append(what)
    lean, lean_apk = 'compile vec fast deskall lint', 'compile vec fast deskall lint apk'
    lean_walk = 'compile vec fuzz walk fast deskall lint apk'      # lean + apk with `walk fuzz`, in the gate's order
    full = 'compile shell vec fuzz fuzzreal walk desk coreall deskall lint apk battery'
    # 1. paths, no git (a `.py` is read from this tree for its --selftest)
    T, D = 'core/src/test/kotlin/wm/damage/core/', 'desktop/src/test/kotlin/wm/damage/desktop/'
    tmux = 'SgrTest,TermRenderTest,FlowRenderTest,TmuxProviderTest,TmuxProviderStartTest,TmuxNetTest,TmuxWindowTest,TmuxScrollbackTapTest'
    for paths, want in (
            (['REMINDER.md', '.claude/agents/damage-builder.md', 'archive/HANDOFF.md'], ''),
            (['DESIGN.md', 'README.md'], 'lint'),
            ([T + 'FontScaleTest.kt'], lean + ' classes=FontScaleTest'),
            # a file of several classes, none named for it; a helper file (no @Test); a desktop test in a sub-package
            ([T + 'TmuxTest.kt', T + 'ScalingText.kt', D + 'music/MpvProcessTest.kt'], lean + ' classes=%s dclasses=music.MpvProcessTest' % tmux),
            ([CORE + 'windows/music/MusicCore.kt'], lean_apk),
            ([CORE + 'shell/SettingsWindow.kt', 'IMPLEMENTATION.md'], lean_apk),
            (['phone/src/main/kotlin/wm/damage/phone/ShellService.kt'], lean_apk),
            (['phone/build.gradle.kts'], lean_apk), (['gradle/wrapper/gradle-wrapper.properties'], lean_apk),
            (['gradle/libs.versions.toml'], full),
            (['tools/check_apk_wiring.py'], lean_apk + ' selftest=tools/check_apk_wiring.py'),
            (['tools/gate_steps.py', 'tools/lint.py'], lean + ' selftest=tools/gate_steps.py,tools/lint.py'),
            # the comments' proof (CLEANUP.md, step 5): its selftest for a change to it
            (['tools/comment_only_diff.py'], lean + ' selftest=tools/comment_only_diff.py'),
            ([DESK + 'Main.kt'], lean), (['design/render_shots.py'], lean),
            # Shell.kt's cut: a file of its lean sections takes what those sections took in Shell.kt (lean + `walk
            # fuzz`), one of a full section the full path
            ([CORE + 'shell/ShellInput.kt'], lean_walk), ([CORE + 'shell/ShellCompose.kt'], lean_walk),
            ([CORE + 'shell/ShellPump.kt'], full),
            (['phone/src/main/kotlin/wm/damage/phone/BleTransport.kt'], full),
            ([DESK + 'BlueZTransport.kt', T + 'X.kt'], full),
            (['firmware/make_vectors.py'], full), (['DESIGN.md', CORE + 'wire/Frames.kt'], full),
            # a move out of a full-path directory: --no-renames gives both sides
            ([CORE + 'transport/Old.kt', CORE + 'util/Old.kt'], full)):
        case('paths %s' % ', '.join(paths), steps_for(paths, []), want)
    for p in FULL_DIRS + tuple(FULL_FILES):
        case('full path: %s' % p, steps_for([p + ('X.kt' if p.endswith('/') else '')], []), full)
    # a deleted test file names no class (the gate would not find it); a deleted tool runs no selftest
    case('a deleted test and a deleted tool', steps_for([T + 'FontScaleTest.kt', 'tools/lint.py'], [], gone={T + 'FontScaleTest.kt', 'tools/lint.py'}), lean)
    # a lane's own words: merged, one list word a kind, a word this tool does not know kept after the steps
    for what, paths, lane, want in (
            ("the lane's classes merged with the change's", [T + 'FontScaleTest.kt'], 'compile fast lint classes=BarTest,FontScaleTest',
             lean + ' classes=BarTest,FontScaleTest'),
            ('a documents change: the lane\'s line alone', ['README.md'], 'compile fast lint dclasses=ZTest', 'compile fast lint dclasses=ZTest'),
            ('the lane adds steps to a full line; fast goes with coreall', [CORE + 'wire/Frames.kt'], 'fast wheel mystep classes=A',
             'compile shell wheel vec fuzz fuzzreal walk desk coreall deskall lint apk battery classes=A mystep')):
        case('lane: ' + what, steps_for(paths, [], lane=lane), want)
    # 2. Shell.kt's hunks against its markers, no git
    old = '\n'.join(['import x', 'class Shell {', '    // ------ menu', '    fun a() {}', '    fun b() {}',
                     '    // ------------ pump', '    fun c() {}', '    fun d() {}'])
    new = '\n'.join(['import x', 'class Shell {', '    // ------ menu', '    fun a() {}', '    fun a2() {}', '    fun b() {}',
                     '    // ------------ pump', '    fun c() {}', '    fun d() {}'])
    for what, hunks, want in (
            ('an added line under `menu` (old count 0)', [(4, 0, 5, 1)], [('new', 5, 'menu')]),
            ('a removed line under `pump` (new count 0)', [(8, 1, 8, 0)], [('old', 8, 'pump')]),
            ('a changed line above the first marker', [(1, 1, 1, 1)], [('old', 1, ''), ('new', 1, '')]),
            ('a hunk across a marker', [(5, 2, 6, 2)], [('old', 5, 'menu'), ('old', 6, 'pump'), ('new', 6, 'menu'), ('new', 7, 'pump')])):
        case('hunks: ' + what, hunk_sections(old, new, hunks), want)
    sh = [SHELL, T + 'MainLocalShellTest.kt']
    lean_sh = lean_walk + ' classes=MainLocalShellTest'
    full_sh = full + ' classes=MainLocalShellTest'
    case('Shell.kt changed under lean sections only', steps_for(sh, ['menu', 'switcher', 'chrome']), lean_sh)
    # each lean section by the words of its marker as this tree has them
    for t in ('input', 'exclusive (§4.9)', 'menu', 'keyboard (§4.8)', 'modes', 'switcher', 'compose', 'slides', 'chrome'):
        case('Shell.kt changed under %r: lean + walk fuzz' % t, steps_for(sh, [t]), lean_sh)
    # full: above the first marker, a marker the table does not know, the parts CLAUDE.md names, every other section
    for t in ('', 'build Z9: a section added later', 'input2', 'local input',
              'pump', "cached text (§40)", 'page staging (§66)', "the count's one reader (0.64). The envelope",
              "Main's bound list (build C2, stage DM2)", "K1-2 stage 3: a window's list, bound (glasses list 1)",
              'C4 K4c (§8.9 "Resident lists"; the envelope', "C3 DW-1a: the wheel's block resident in Main's region",
              'transport', 'build C3, stage DP2: transitions',
              'state', '§72: the queue while down', '0.64: the low-battery latch', '0.64: the `power` notes', 'set-up', 'loop',
              'notices', 'ticks', "build K1-4a: the notice's timer on the engine", 'stage A1: the emblem block',
              "Music's motion update, stage L: the held lanes", "C3 stage TXB: the probe `txbench`",
              'build C4 K5: Global Pulse (`FIRMWARE.md` §8.6, §8.9; D84)', 'build C2: local input (`FIRMWARE.md` §6.7)',
              'the shell asleep (§36, §37.0; 0.64: the reason)', 'typography (Style.kt)',
              "build C3, stage DM-T: Encode's cells", 'misc', 'sync'):
        case('Shell.kt changed under %r: full' % t, steps_for(sh, ['menu', t]), full_sh)
    # 3. this tree against the tables: lean markers once each and ending where their rows say, the parts, the files
    case("this tree matches the tables", tree_problems(), [])
    # 4. real commits, through git
    for c, what, want in (('a0673d8f', 'documents only', ''),
                          ('d69c6644', 'Shell.kt under `input` and `menu` (lean sections)', lean_walk),
                          ('d38bb203', 'the Popover width rows (Settings rows; Shell.kt under the `power` notes: full)', full),
                          ('bf6907f7', 'the film\'s simulated transport (transport/SimTransport.kt)', full)):
        try:
            paths, gone, secs = change(c + '^', c)
            got = ' '.join(w for w in steps_for(paths, [t for _, _, t in secs], gone).split() if '=' not in w)
        except RuntimeError as e:
            got = 'git: %s' % e
        case('commit %s, %s (steps)' % (c, what), got, want)
    print('selftest: %d of %d' % (cases - len(bad), cases))
    return 1 if bad else 0


if __name__ == '__main__':
    a = sys.argv[1:]
    if a == ['--selftest']:
        sys.exit(selftest())
    if a == ['--list']:
        listing()
        sys.exit(0)
    why, lane = '--why' in a, ''
    a = [x for x in a if x != '--why']
    if '--lane' in a:
        i = a.index('--lane')
        if i + 1 >= len(a):
            sys.exit(__doc__)
        lane = a[i + 1]
        del a[i:i + 2]
    if len(a) != 1 or a[0].startswith('-'):
        sys.exit(__doc__)
    problems = tree_problems()
    if problems:
        print('gate_steps: the tables no longer match this tree (no line printed): ' + '; '.join(problems), file=sys.stderr)
        sys.exit(3)
    try:
        paths, gone, secs = change(a[0])
    except RuntimeError as e:
        print(e, file=sys.stderr)
        sys.exit(2)
    print(steps_for(paths, [t for _, _, t in secs], gone, lane), flush=True)
    if why:
        for p in paths:
            print('  %-70s %s' % (p, 'by its hunks' if p == SHELL else path_steps(p)[1] + (' (deleted)' if p in gone else '')), file=sys.stderr)
        for side, n, t in secs:
            print('  Shell.kt %s:%-6d %s  %s' % (side, n, 'full' if is_full(t) else 'lean', t), file=sys.stderr)
