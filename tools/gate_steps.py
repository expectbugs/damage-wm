#!/usr/bin/env python3
"""The gate's steps for a branch: ONE line of step names for `private/tools/gate`, chosen from what the branch changed.

Context for the reader: Damage is Adam's own window manager for his own G2 glasses, phone and PC (display and
interface work on a personal device). This tool reads git and prints a line; it runs nothing else.

    python3 tools/gate_steps.py BASE          # the line for `git diff BASE...HEAD`
    python3 tools/gate_steps.py BASE --why    # the line, then each changed path and each Shell.kt hunk with its class
    python3 tools/gate_steps.py --list        # the full-path rules as this tree holds them: the files, Shell.kt's sections
    python3 tools/gate_steps.py --selftest    # a table of paths and hunks, the real Shell.kt's markers, three real commits

The rules (CLEANUP.md, step 1a; CLAUDE.md, Gates):
  - documents only (`*.md`, `.claude/**`): nothing (an empty line); `lint` when `DESIGN.md` changed;
  - the full path: core's `transport/`, `sim/`, `wire/`, `comp/`, `motion/`, `local/`, `bastion/`, `windows/files/`,
    `windows/torrents/`; the shell's files that hold the bound lists, page staging, the resident rows, the wheel's block
    and the transitions; `firmware/`; the phone's and the desktop's transports — the whole battery: FULL below;
  - `shell/Shell.kt` by section (`git diff -U0` hunks against its `// ----` markers): a hunk under the pump, the cached
    text, page staging, the cache count's reader, the bound and resident lists, the wheel's block, the transport or the
    transitions is the full path; any other hunk is the lean path plus `walk fuzz`;
  - everything else: LEAN, with `apk` when `:core`'s main code or build, `:phone`, the build's own files or the APK's
    wiring check changed (tests alone do not change the APK).
The line is the union of what each path asks; `coreall` runs every class `fast` runs, so a line with `coreall` drops
`fast`. A lane may add steps to the line, never remove one. `apk` (`:phone:assembleRelease` in its own invocation, then
`tools/check_apk_wiring.py`) and `battery` are words for the caller (`stagegate`); the gate itself skips a word it does
not know.
Exit status: 0 a line was printed; 1 the selftest failed; 2 git could not answer (no such BASE)."""
import os, re, subprocess, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CORE = 'core/src/main/kotlin/wm/damage/core/'
SHELL = CORE + 'shell/Shell.kt'
ORDER = 'compile shell wheel vec desktest fuzz fuzzreal fuzzgate walk desk coreall fast slow deskall lint apk battery'.split()
LEAN = {'compile', 'fast', 'vec', 'deskall', 'lint'}
# the gate's default chain (`private/tools/gate`, `land`), the battery's other two fuzz timings and the desktop suite
# (CLAUDE.md, Gates: the full path), the APK and the battery's own steps
FULL = {'compile', 'shell', 'vec', 'fuzz', 'fuzzreal', 'walk', 'desk', 'coreall', 'deskall', 'lint', 'apk', 'battery'}
FULL_DIRS = tuple(CORE + d for d in ('transport/', 'sim/', 'wire/', 'comp/', 'motion/', 'local/', 'bastion/',
                                     'windows/files/', 'windows/torrents/')) + ('firmware/',)
# the shell's files outside Shell.kt that hold a full-path part (each named in its own header comment): Main's bound
# list (ListBinding, ListStaging), page staging (Staging), the resident rows (ResidentRows), the wheel's block
# (WheelResident), a transition as the shell runs it (TransitionRun)
FULL_FILES = tuple(CORE + 'shell/' + f for f in ('ListBinding.kt', 'ListStaging.kt', 'Staging.kt', 'ResidentRows.kt',
                                                  'WheelResident.kt', 'TransitionRun.kt')) + (
    'phone/src/main/kotlin/wm/damage/phone/BleTransport.kt', 'desktop/src/main/kotlin/wm/damage/desktop/BlueZTransport.kt')
APK_FILES = ('build.gradle.kts', 'settings.gradle.kts', 'gradle.properties', 'tools/check_apk_wiring.py')
# Shell.kt's sections on the full path, by the words of their markers (one pattern a part)
FULL_SECTIONS = {'the pump': r'^pump\b', 'the cached text': r'\bcached text\b', 'page staging': r'\bpage staging\b',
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
    apk = path.startswith('phone/') or path.startswith('gradle/') or path in APK_FILES or (
        path.startswith('core/') and not path.startswith('core/src/test/'))
    return LEAN | ({'apk'} if apk else set()), 'lean' + (' + apk' if apk else '')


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
    return any(re.search(p, title, re.I) for p in FULL_SECTIONS.values())


def hunk_sections(old, new, hunks):
    """[(side, line, section title)] of each changed line: the old side's lines against the old text's markers, the new
    side's against the new text's. `hunks` are `git diff -U0`'s (old start, old count, new start, new count)."""
    om, nm = markers(old), markers(new)
    out = []
    for a, b, c, d in hunks:
        out += [('old', n, section_at(om, n)) for n in range(a, a + b)]
        out += [('new', n, section_at(nm, n)) for n in range(c, c + d)]
    return out


def steps_for(paths, sections):
    """The line for a change: its paths and the section titles of Shell.kt's changed lines."""
    want = set()
    for p in paths:
        if p != SHELL:
            want |= path_steps(p)[0]
    if SHELL in paths:
        want |= LEAN | {'apk'}
        if any(is_full(t) for t in sections):
            want |= FULL
        elif sections:
            want |= {'walk', 'fuzz'}
    if 'coreall' in want:
        want.discard('fast')
    return ' '.join(s for s in ORDER if s in want)


def git(*args):
    r = subprocess.run(['git', '-C', ROOT] + list(args), capture_output=True, text=True)
    if r.returncode:
        raise RuntimeError('git %s: %s' % (' '.join(args), r.stderr.strip()))
    return r.stdout


def change(base, head='HEAD'):
    """(paths, [(side, line, section)] of Shell.kt) of `git diff base...head`. --no-renames: a file moved out of a
    full-path directory counts on both sides."""
    paths = [p for p in git('diff', '--name-only', '--no-renames', '%s...%s' % (base, head)).split('\n') if p]
    if SHELL not in paths:
        return paths, []
    mb = git('merge-base', base, head).strip()
    hunks = [tuple(int(x) if x else 1 for x in m.groups()) for m in re.finditer(
        r'^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@', git('diff', '-U0', '--no-renames', '%s...%s' % (base, head), '--', SHELL), re.M)]

    def text(rev):
        try:
            return git('show', '%s:%s' % (rev, SHELL))
        except RuntimeError:
            return ''                                       # the file is new on that side, or gone
    return paths, hunk_sections(text(mb), text(head), [(a, b if b is not None else 1, c, d) for a, b, c, d in hunks])


def listing():
    """The full-path rules as this tree holds them: each directory with its file count, each file, Shell.kt's sections."""
    for d in FULL_DIRS:
        n = sum(len(f) for _, _, f in os.walk(os.path.join(ROOT, d)))
        print('full  %-55s %4d files' % (d, n))
    for f in FULL_FILES:
        print('full  %-55s %s' % (f, 'present' if os.path.isfile(os.path.join(ROOT, f)) else 'MISSING'))
    for at, t in markers(open(os.path.join(ROOT, SHELL), encoding='utf-8').read()):
        print('%s  Shell.kt:%-6d %s' % ('full' if is_full(t) else 'lean', at, t[:100]))


def selftest():
    bad, cases = [], 0

    def case(what, got, want):
        nonlocal cases
        cases += 1
        print('%s  %s%s' % ('ok  ' if got == want else 'FAIL', what, '' if got == want else '\n        got  %r\n        want %r' % (got, want)))
        if got != want:
            bad.append(what)
    lean, lean_apk = 'compile vec fast deskall lint', 'compile vec fast deskall lint apk'
    full = 'compile shell vec fuzz fuzzreal walk desk coreall deskall lint apk battery'
    norm = lambda s: ' '.join(x for x in ORDER if x in s.split())
    # 1. paths, no git
    for paths, want in (
            (['REMINDER.md', '.claude/agents/damage-builder.md', 'archive/HANDOFF.md'], ''),
            (['DESIGN.md', 'README.md'], 'lint'),
            (['core/src/test/kotlin/wm/damage/core/FooTest.kt'], lean),
            (['core/src/main/kotlin/wm/damage/core/windows/music/MusicCore.kt'], lean_apk),
            (['core/src/main/kotlin/wm/damage/core/shell/SettingsWindow.kt', 'IMPLEMENTATION.md'], lean_apk),
            (['phone/src/main/kotlin/wm/damage/phone/ShellService.kt'], lean_apk),
            (['phone/build.gradle.kts'], lean_apk), (['gradle/libs.versions.toml'], lean_apk), (['tools/check_apk_wiring.py'], lean_apk),
            (['desktop/src/main/kotlin/wm/damage/desktop/Main.kt'], lean), (['tools/lint.py', 'design/render_shots.py'], lean),
            (['phone/src/main/kotlin/wm/damage/phone/BleTransport.kt'], full),
            (['desktop/src/main/kotlin/wm/damage/desktop/BlueZTransport.kt', 'core/src/test/kotlin/wm/damage/core/X.kt'], full),
            (['firmware/make_vectors.py'], full), (['DESIGN.md', 'core/src/main/kotlin/wm/damage/core/wire/Frames.kt'], full),
            # a move out of a full-path directory: --no-renames gives both sides
            (['core/src/main/kotlin/wm/damage/core/transport/Old.kt', 'core/src/main/kotlin/wm/damage/core/util/Old.kt'], full)):
        case('paths %s' % ', '.join(paths), steps_for(paths, []), norm(want))
    for p in FULL_DIRS + FULL_FILES:
        case('full path: %s' % p, steps_for([p + ('X.kt' if p.endswith('/') else '')], []), norm(full))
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
    sh = [SHELL, 'core/src/test/kotlin/wm/damage/core/MainLocalShellTest.kt']
    case('Shell.kt changed under `menu` only: lean, apk, walk, fuzz', steps_for(sh, ['menu', 'switcher', '']), norm(lean_apk + ' walk fuzz'))
    for t in ('pump', "cached text (§40)", 'page staging (§66)', "the count's one reader (0.64). The envelope",
              "Main's bound list (build C2, stage DM2)", "K1-2 stage 3: a window's list, bound (glasses list 1)",
              'C4 K4c (§8.9 "Resident lists"; the envelope', "C3 DW-1a: the wheel's block resident in Main's region",
              'transport', 'build C3, stage DP2: transitions'):
        case('Shell.kt changed under %r: full' % t[:40], steps_for(sh, ['menu', t]), norm(full))
    for t in ('state', 'set-up', 'loop', 'notices', 'the shell asleep (§36, §37.0; 0.64: the reason)', 'compose', 'slides',
              "Music's motion update, stage L: the held lanes", 'build C4 K5: Global Pulse', 'build C2: local input',
              "C3 stage TXB: the probe `txbench`", "build C3, stage DM-T: Encode's cells", 'chrome', 'sync'):
        case('Shell.kt changed under %r: lean + walk fuzz' % t[:40], steps_for(sh, [t]), norm(lean_apk + ' walk fuzz'))
    # 3. the real Shell.kt: every full-path part is named by at least one of its markers
    real = markers(open(os.path.join(ROOT, SHELL), encoding='utf-8').read())
    for part, pat in FULL_SECTIONS.items():
        hit = [t for _, t in real if re.search(pat, t, re.I)]
        case('this tree\'s Shell.kt has a marker for %s' % part, bool(hit), True)
    case('this tree\'s FULL_FILES all exist', [f for f in FULL_FILES if not os.path.isfile(os.path.join(ROOT, f))], [])
    # 4. three real commits, through git
    for c, what, want in (('a0673d8f', 'documents only', ''),
                          ('d38bb203', 'the Popover width rows (Settings rows; Shell.kt under the `power` notes)', lean_apk + ' walk fuzz'),
                          ('bf6907f7', 'the film\'s simulated transport (transport/SimTransport.kt)', full)):
        try:
            paths, secs = change(c + '^', c)
            got = steps_for(paths, [t for _, _, t in secs])
        except RuntimeError as e:
            got = 'git: %s' % e
        case('commit %s, %s' % (c, what), got, norm(want))
    print('selftest: %d of %d' % (cases - len(bad), cases))
    return 1 if bad else 0


if __name__ == '__main__':
    a = sys.argv[1:]
    if a == ['--selftest']:
        sys.exit(selftest())
    if a == ['--list']:
        listing()
        sys.exit(0)
    if len(a) not in (1, 2) or a[0].startswith('-') or a[1:] not in ([], ['--why']):
        sys.exit(__doc__)
    try:
        paths, secs = change(a[0])
    except RuntimeError as e:
        print(e, file=sys.stderr)
        sys.exit(2)
    print(steps_for(paths, [t for _, _, t in secs]))
    if a[1:] == ['--why']:
        for p in paths:
            print('  %-70s %s' % (p, 'by its hunks' if p == SHELL else path_steps(p)[1]), file=sys.stderr)
        for side, n, t in secs:
            print('  Shell.kt %s:%-6d %s  %s' % (side, n, 'full' if is_full(t) else 'lean', t[:80]), file=sys.stderr)
