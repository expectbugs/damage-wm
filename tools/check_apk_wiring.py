#!/usr/bin/env python3
"""The APK's wiring gate (APK 0.64, HANDOFF.md §75.1): run it after `./gradlew :phone:assembleRelease`.

Context for the reader: a personal device; Damage's own phone app. The uncaught-error record is
installed by `DamageApp`, an `Application` class that Android runs only when the manifest's
`<application android:name>` names it. An APK without the attribute assembles, installs and runs —
with a class nothing calls and no record of an uncaught error. No Kotlin test and no mutation of
`core` can see that (the phone module has no tests), so this reads the build's own outputs.

    ./gradlew :phone:assembleRelease      # its own gradle invocation
    python3 tools/check_apk_wiring.py
    python3 tools/check_apk_wiring.py --for-staging   # also: the APK carries the PC's token (before any staging)
    python3 tools/check_apk_wiring.py --for-staging --config PATH   # the PC's config from PATH, not ~/.damage/config.json
    python3 tools/check_apk_wiring.py --selftest      # the gate's own checks, on a scratch root; no gradle

It checks, and prints one line each:
  0. the SOURCE manifest's <application> names it (`.DamageApp`) — what the two build outputs are held
     against, and a text check like 3-7: it needs no build;
  1. the MERGED manifest's <application> names wm.damage.phone.DamageApp;
  2. the release APK (the variant `stageApk` copies) holds that class (its dex files) and that name (its binary manifest);
  3. `DamageApp.onCreate` installs the record;
  4. `ShellService.onCreate` runs, in this order: startForeground, the journal's rotation, the
     pickup of the last run's record, the stack, and only then the last run's line — logged, then raised on
     the glasses as a `process` fault (0.65 P7, shown whatever `Notify · Damage` says); the desktop's
     `runShell` claims the data directory (`InstanceLock.claimOrExit`, R2) and then runs the record, the
     rotation and the pickup before its store, host and journal writer; `hostOnly` claims it before its
     providers, its store and its host (4c);
  5. `Journal.rotateAtStart` and `UncaughtRecord.install` are called from the two process starts and
     nowhere else in main code (the phone's `ShellService.onCreate` / `DamageApp.onCreate`, the
     desktop's `runShell`): a tool entry (`--selfcheck`, `--snapshot`, the `--*-check` entries) or
     `--host-only` must never rename the service's journal; `InstanceLock.claimOrExit` from `runShell`
     and `hostOnly` only (a tool that claimed the directory would exit while the service runs); and (build
     S1-1, dec. D.3) `AppHost.atProcessStart` from `runShell` and `hostOnly` only, after the alert store and
     before the content host, whose `app` lane serves it (a tool that opened the PC record could set its log
     aside and would write `record.json`);
  6. (0.64 P4) the low glasses battery reaches the phone: `ShellService.startStack` sets the shell's
     `onGlassesBattery` hook — it shows and withdraws the notification and is not behind `Phone
     notifications` — `channels()` creates the "Glasses battery" channel at the default importance, and
     `batteryNotification` posts under the fixed id on it, with a big-text style (R2) so its text is not cut
     to one line. A shell whose hook nothing sets builds and runs.
  7. (0.64 P4) the dev probes reach the shell: both hosts' probe routes (`ShellService`'s and the desktop's
     replica `onProbe`) offer a probe to `Shell.devProbe` first and to the transport only when the shell
     says it is not its own — `rest=on|off` is the shell's, and a route that skips the shell builds and
     runs and answers `rest` with "not a probe this transport runs".
  8. (build W, package D) the bus alert watcher reaches the phone and the PC: `channels()` creates "Bus alerts"
     (default), "Bus alerts · urgent" (high) and "Home unreachable" (default); `busNotification` and
     `homeNotification` post on them and nothing of the path reads `Phone notifications` or `onUrgent`;
     `startStack` builds the delivery over that shade; `stopStack` closes the watcher's copy (`RemoteBastion`),
     its judge (`HomeWatch`) and `NetState`; the source and merged manifests ask for `ACCESS_NETWORK_STATE` (the
     network callback needs it); `onStartCommand` routes the notification's Acknowledge (`ACTION_ACK`) to the
     channel's `ack`; both PC builders build the alert store and the nightly copy after the directory's claim and
     put `"bastion"` in their content host's window map (4b, 4c); every listener built in main code passes a reach
     gate (the selfcheck's loopback replica keeps the strict default by name); and the desktop's replica offers a
     `drive=` probe to the standby before the shell sees it.
  9. (build W, package F) presence from the phone's own position: the source manifest asks for coarse, fine and
     background location and NOT for `FOREGROUND_SERVICE_LOCATION`, and the shell service's foreground types stay
     `connectedDevice|mediaPlayback` (W-decisions G.5: they change only if the platform's documentation says so);
     the merged manifest holds the three; `startStack` builds the position watch over the platform adapter and
     hands it to the channel's copy; `stopStack` stops it, and that stop reaches `removeUpdates` (`PlaceWatch.close`
     -> `AndroidPlaceSource.stop`); the adapter asks only the passive and network providers (no GPS provider, no
     fused provider); and none of the adapter's log calls names a coordinate, a distance or an accuracy (G.6).
  10. (build C1-P R1 §1) `ShellService.onCreate` reads whether the last run's uncaught-error record is pending
     (`UncaughtRecord.isPending`) before the pickup (in 4's order: the pickup returns null on its "the same again"
     path, which a start loop is) and hands that to its first stack, which steps a stored C1 ladder stage down to 0.
  11. the token: `phone/build.gradle.kts` puts the PC's token into the APK at build time (`BuildConfig.DAMAGE_TOKEN`,
     from the gitignored `damage-secrets.properties`), read here from the APK's dex. Without --for-staging an APK
     without one is said (`no token: not for his phone`) and passes: a gate's build in a worktree has no secrets file.
     With --for-staging the APK must hold a token and it must equal the `token` of the PC's config, read when the tool
     runs; the two are compared as SHA-256 hashes and the line says only `present, matches`, `absent` or `differs`.
Checks 3-10 read the sources as text: they catch a line removed or moved, not a wrong meaning. The
text is read with its comments blanked by one pass that knows a string from a comment (`blank_comments`).

A build output OLDER than the source manifest is judged by content, not refused by its time: when the
source manifest and the output both name the application the check is made and a `note` line says the
output is older (a manifest rewritten with the same bytes leaves the build up to date — gradle
decides by content and would rewrite nothing); when they differ it is not judged.
A file the gate cannot read is a line, never a Python fault (R2): no source manifest, or one that is not
XML, is a FAIL and nothing is held against it; an APK with no AndroidManifest.xml in it FAILs the manifest
line; a merged manifest that is not XML, or an APK that is not a zip, is not judged.

Exit status: 0 every check holds; 1 a check failed; 2 not judged — no build output, one that cannot be
read, or one older than the source manifest that does not agree with it (assemble first;
`--rerun-tasks` if that rewrites nothing).
"""
import glob, hashlib, hmac, json, os, re, struct, sys, zipfile
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
APP = 'wm.damage.phone.DamageApp'
# The variant that is staged, so the one gated (Adam, 2026-11-30: `stageApk` copies the `release` build): the task that
# writes its outputs, its merged manifest's directory and the selftest's stand-in under it, its APK. The debug type
# stays buildable and is not read here.
BUILD_TASK = ':phone:assembleRelease'
MERGED_DIR = 'phone/build/intermediates/merged_manifests/release'
MERGED_MANIFEST = MERGED_DIR + '/processReleaseManifest/AndroidManifest.xml'
APK_PATH = 'phone/build/outputs/apk/release/phone-release.apk'
ANDROID = '{http://schemas.android.com/apk/res/android}'
MAIN_SOURCES = ('core/src/main', 'desktop/src/main', 'phone/src/main')


# What can change how Kotlin text is read, per place: in code, in a "…" string, in a raw (three-quote) string,
# in a comment.
_IN_CODE = re.compile(r'//|/\*|"""|"|\'|`|[{}]')
_IN_STRING = re.compile(r'\\.|\$\{|"|\n')
_IN_RAW_STRING = re.compile(r'\$\{|"""+')
_IN_COMMENT = re.compile(r'/\*|\*/')
_blanked = {}                   # by the text itself — never by a file's time and size, which two texts can share


BUILD_CONFIG = 'Lwm/damage/phone/BuildConfig;'
FIXTURES = os.path.join(ROOT, 'tools', 'fixtures', 'apk_wiring')
# the PC's config, read only when --for-staging asks (never shown): its `token` is what the APK must carry
PC_CONFIG = os.path.join(os.path.expanduser('~'), '.damage', 'config.json')


def uleb(b, i):
    """(value, next offset) of the unsigned LEB128 at `b[i]`."""
    v = shift = 0
    while True:
        x = b[i]
        i += 1
        v |= (x & 0x7f) << shift
        shift += 7
        if x < 0x80:
            return v, i


def build_config(dex):
    """{name: value} of the static fields of `wm.damage.phone.BuildConfig` in one dex file's bytes, or None when the
    file does not define the class. A string's value is its text, a number or a boolean its value; a field past the
    static-values array has its default (None). The layout is the Dalvik executable format (source.android.com,
    "Dalvik executable format": header_item offsets 0x38-0x64, string_data_item, field_id_item, class_def_item,
    class_data_item, encoded_array_item); `phone/build.gradle.kts` puts the token and the server's host in with
    `buildConfigField`, and the release build is not minified, so the class and its constants are in the APK."""
    if dex[:4] != b'dex\n':
        return None
    u32 = lambda o: struct.unpack_from('<I', dex, o)[0]
    n_str, str_off, n_type, type_off = u32(0x38), u32(0x3C), u32(0x40), u32(0x44)
    field_off, n_class, class_off = u32(0x54), u32(0x60), u32(0x64)

    def string(k):
        o = u32(str_off + 4 * k)
        _, o = uleb(dex, o)
        return dex[o:dex.index(b'\0', o)].decode('utf-8', 'surrogatepass')
    want = None
    for t in range(n_type):
        if string(u32(type_off + 4 * t)) == BUILD_CONFIG:
            want = t
            break
    if want is None:
        return None
    for c in range(n_class):
        d = class_off + 32 * c
        if u32(d) != want:
            continue
        data, values = u32(d + 24), u32(d + 28)
        if not data:
            return {}
        n_static, o = uleb(dex, data)
        for _ in range(3):
            _, o = uleb(dex, o)
        names, idx = [], 0
        for _ in range(n_static):
            diff, o = uleb(dex, o)
            _, o = uleb(dex, o)
            idx += diff
            names.append(string(u32(field_off + 8 * idx + 4)))
        out = dict.fromkeys(names)
        if values:
            n, o = uleb(dex, values)
            for name in names[:n]:
                head = dex[o]
                kind, arg = head & 0x1f, head >> 5
                o += 1
                if kind == 0x1e:                            # VALUE_NULL
                    continue
                if kind == 0x1f:                            # VALUE_BOOLEAN: the value is the argument
                    out[name] = bool(arg)
                    continue
                if kind > 0x1a:                             # an array or an annotation: not a BuildConfig constant
                    return out
                raw = int.from_bytes(dex[o:o + arg + 1], 'little')
                o += arg + 1
                out[name] = string(raw) if kind == 0x17 else raw   # VALUE_STRING: an index into string_ids
        return out
    return None


def apk_build_config(z):
    """BuildConfig's static fields from the first of an open APK's dex files that defines the class, or None."""
    for n in sorted(z.namelist()):
        if re.fullmatch(r'classes\d*\.dex', n):
            got = build_config(z.read(n))
            if got is not None:
                return got
    return None


def token_line(fields, for_staging, config):
    """(passes, the line) for the APK's token. Only hashes are compared and nothing of either value is said."""
    token = (fields or {}).get('DAMAGE_TOKEN') or ''
    if not for_staging:
        return True, ('token: present (compared with the PC\'s only under --for-staging)' if token else 'no token: not for his phone')
    if not token:
        return False, 'token: absent'
    try:
        pc = json.load(open(config, encoding='utf-8')).get('token') or ''
    except (OSError, ValueError, AttributeError) as e:
        return False, 'token: the PC\'s cannot be read from %s (%s)' % (config, type(e).__name__)
    if not pc:
        return False, 'token: the PC\'s config %s holds none' % config
    same = hmac.compare_digest(hashlib.sha256(token.encode()).digest(), hashlib.sha256(pc.encode()).digest())
    return same, 'token: present, ' + ('matches' if same else 'differs')


def blank_comments(s):
    """Kotlin text with its comments blanked: same length and line breaks, so offsets and line numbers hold.
    ONE pass that knows where it is (RF-7). The two regular expressions this replaces took `//` and `/*` for a
    comment wherever they stood: `"*/*"` opened one that ran to the end of the NEXT comment, and
    `"http://x"; call()` lost the call — code the checks below then could not see. So: a `"…"` string (with
    its backslash escapes) and a raw, three-quote string hold no comment; a `${…}` inside either is code
    again, with strings and braces of its own; a quote in a character literal opens no string, and neither
    a quote nor two slashes in a name in backticks open anything; block comments nest. Strings stay as they
    are — the checks look for some. A `"…"` string never passes a line end here, so a text no compiler would
    take cannot hide more than the rest of one line.
    Not read: a `$$"…"` string, where `${` is plain text (none in this code base)."""
    out, done, i, n = [], 0, 0, len(s)
    string = None               # None: in code; else the quote of the string being read, '"' or '"""'
    templates = []              # one per `${` being read: [the quote of its string, `{` open inside it]
    while i < n:
        if string is None:
            m = _IN_CODE.search(s, i)
            if m is None:
                break
            t, i = m.group(), m.end()
            if t in ('//', '/*'):
                if t == '//':
                    i = s.find('\n', i)
                    i = n if i < 0 else i
                else:
                    depth = 1
                    while depth:
                        c = _IN_COMMENT.search(s, i)
                        if c is None:
                            i = n
                            break
                        depth += 1 if c.group() == '/*' else -1
                        i = c.end()
                out += [s[done:m.start()], re.sub(r'[^\n]', ' ', s[m.start():i])]
                done = i
            elif t in ('"', '"""'):
                string = t
            elif t == "'":
                # a character literal — 'x', '"', '\n', '\'', '\u0041': step over it, its quote included
                close = s.find("'", i + 2, i + 8) if s.startswith('\\', i) else i + 1
                if 0 <= close < n and s[close] == "'":
                    i = close + 1
            elif t == '`':
                # a name in backticks — `is`, a test's `it says "x"`: step over it; it never passes a line end
                close, line_end = s.find('`', i), s.find('\n', i)
                if close >= 0 and (line_end < 0 or close < line_end):
                    i = close + 1
            elif templates:
                if t == '{':
                    templates[-1][1] += 1
                elif templates[-1][1]:
                    templates[-1][1] -= 1
                else:
                    string = templates.pop()[0]         # the `}` of its `${`: the string goes on
        else:
            m = (_IN_STRING if string == '"' else _IN_RAW_STRING).search(s, i)
            if m is None:
                break
            t, i = m.group(), m.end()
            if t == '${':
                templates.append([string, 0])
                string = None
            elif t[0] in '"\n':
                string = None                           # its closing quote(s) — or, for "…", the line's end
    return ''.join(out) + s[done:]


def kotlin_code(path):
    """A Kotlin file with its comments blanked (`blank_comments`)."""
    s = open(path, encoding='utf-8').read()
    if s not in _blanked:
        _blanked[s] = blank_comments(s)
    return _blanked[s]


def application_name(manifest):
    """The `android:name` of a text manifest's <application>, or None. Raises `ET.ParseError` for a file that
    is not XML (the caller says it as a line)."""
    app = ET.parse(manifest).getroot().find('application')
    return None if app is None else app.get(ANDROID + 'name')


def body_of(code, signature):
    """The text of the function whose declaration starts with `signature`, up to its closing brace
    (found by its indentation: the next line that holds only that indentation and `}`)."""
    i = code.find(signature)
    if i < 0:
        return None
    indent = code[code.rfind('\n', 0, i) + 1:i]
    indent = indent[:len(indent) - len(indent.lstrip())]
    end = code.find('\n' + indent + '}', i)
    return code[i:end] if end >= 0 else None


def callers(root, owner, name):
    """[(file relative to root, the function the use is in)] of every use of `owner.name` in main
    sources — and of a bare `name(` inside owner's own file, where it needs no qualifier.
    Outside the owner's file the name is reached through the owner, so every form of that counts:
    `Owner.name(`, the same behind its package (`wm.damage.core.comp.Owner.name(` — this code base
    writes many calls that way, and the first form of this check did not see one: 0.64 P3 verify),
    a reference (`Owner::name`), and an import of it (the call is then bare; the import line is
    not, and it sits in no function, so it never equals an expected caller)."""
    out = []
    for src in MAIN_SOURCES:
        for path in sorted(glob.glob(os.path.join(root, src, '**', '*.kt'), recursive=True)):
            code = kotlin_code(path)
            own = os.path.basename(path) == owner + '.kt'
            pattern = (r'(?<![\w.])(?:%s\.)?%s\(' if own else r'(?<!\w)%s(?:\.Companion)?(?:\.|::)%s\b') % (owner, name)
            for m in re.finditer(pattern, code):
                if code[:m.start()].endswith('fun '):
                    continue                                   # its own declaration
                out.append((os.path.relpath(path, root), enclosing_fun(code, m.start())))
    return sorted(out)


def enclosing_fun(code, at):
    """The name of the function a use at `code[at]` sits in: the nearest declaration before it, passing over a local
    function written on one line (`fun stack() = stackRef.get()` inside `runShell`: build S1-1 found a call after it
    named `stack`) and a block function whose body (found by its indentation, as `body_of` does) closed before `at`.
    When none is left, the nearest declaration, as before."""
    decls = list(re.finditer(r'^([ \t]*)(?:(?:private|internal|override|suspend|public) )*fun (\w+)[^\n]*', code[:at], re.M))
    for d in reversed(decls):
        line = d.group(0).rstrip()
        if not line.endswith('{') and re.search(r'\)\s*(?::[^={]+)?=\s*\S', line):
            continue                                       # one line, an expression body: it encloses nothing after it
        end = code.find('\n' + d.group(1) + '}', d.end())
        if end < 0 or end > at:
            return d.group(2)
    return decls[-1].group(2) if decls else '?'


def permissions(manifest):
    """The `android:name`s of a text manifest's <uses-permission> elements. Raises `ET.ParseError` for a file that is
    not XML (the caller says it as a line)."""
    return {e.get(ANDROID + 'name') for e in ET.parse(manifest).getroot().findall('uses-permission')}


NET_STATE = 'android.permission.ACCESS_NETWORK_STATE'
# build W, package F: presence from the phone's own position (W-decisions G.4-G.6)
LOCATION = ('android.permission.ACCESS_COARSE_LOCATION', 'android.permission.ACCESS_FINE_LOCATION',
            'android.permission.ACCESS_BACKGROUND_LOCATION')
FGS_LOCATION = 'android.permission.FOREGROUND_SERVICE_LOCATION'
SHELL_TYPES = 'connectedDevice|mediaPlayback'
PLACE_SRC = 'phone/src/main/kotlin/wm/damage/phone/AndroidPlaceSource.kt'
PLACE_CORE = 'core/src/main/kotlin/wm/damage/core/bastion/PlaceWatch.kt'


def service_types(manifest, name):
    """The `android:foregroundServiceType` of a text manifest's <service android:name=`name`>, or None."""
    app = ET.parse(manifest).getroot().find('application')
    for svc in ([] if app is None else app.findall('service')):
        if svc.get(ANDROID + 'name') == name:
            return svc.get(ANDROID + 'foregroundServiceType')
    return None
# The listener classes (build W, dec. B.4): each takes a reach gate; a construction in main code passes one, except the
# selfcheck's replica on loopback, which keeps the strict default on purpose.
LISTENERS = ('ContentHostServer', 'MediaServer', 'ReplicaServer', 'RemoteTransportServer', 'SetupServer')
DEFAULT_GATE_OK = {('desktop/src/main/kotlin/wm/damage/desktop/SelfCheck.kt', 'ReplicaServer')}


def call_args(code, i):
    """The text between the parenthesis at `code[i]` and its match: strings ("…", with escapes) are skipped whole, so
    a parenthesis inside one is not counted. A trailing lambda is not part of it. None when no match is found."""
    depth, j = 0, i
    while j < len(code):
        c = code[j]
        if c == '"':
            j += 1
            while j < len(code) and code[j] != '"':
                j += 2 if code[j] == '\\' else 1
        elif c == '(':
            depth += 1
        elif c == ')':
            depth -= 1
            if depth == 0:
                return code[i + 1:j]
        j += 1
    return None


def listener_constructions(root):
    """[(file relative to root, class, its argument text or None)] of every construction of a listener class in main
    sources (a declaration `class X(` is not one)."""
    out = []
    for src in MAIN_SOURCES:
        for path in sorted(glob.glob(os.path.join(root, src, '**', '*.kt'), recursive=True)):
            code = kotlin_code(path)
            for m in re.finditer(r'(?<![\w])(%s)\(' % '|'.join(LISTENERS), code):
                if re.search(r'\bclass\s+$', code[:m.start()]):
                    continue
                out.append((os.path.relpath(path, root), m.group(1), call_args(code, m.end() - 1)))
    return out


def check(root=ROOT, say=print, for_staging=False, config=PC_CONFIG):
    """Runs every check on the tree at `root`; with `for_staging`, the APK's token against the PC's in `config`.
    Returns the exit status."""
    failed, unjudged, notes = [], [], []

    def line(ok, what, why=''):
        say('%s  %s%s' % ('ok  ' if ok else 'FAIL', what, (': ' + why) if why and not ok else ''))
        if not ok:
            failed.append(what)

    src_manifest = os.path.join(root, 'phone/src/main/AndroidManifest.xml')

    # 0. the source manifest: what a build output is held against (and a text check: it needs no build).
    #    Missing or not XML is a FAIL line, and nothing is held against it (R2: both ended as a Python fault)
    try:
        src_time = os.path.getmtime(src_manifest)
        src_name = application_name(src_manifest)
        src_why = 'android:name is %r in phone/src/main/AndroidManifest.xml' % src_name
    except (OSError, ET.ParseError) as e:
        src_time, src_name = None, None
        src_why = 'phone/src/main/AndroidManifest.xml cannot be read (%s: %s)' % (type(e).__name__, e)
    src_names = src_name in (APP, '.' + APP.rsplit('.', 1)[1])
    line(src_names, 'the source manifest names %s as the application' % APP, src_why)
    if src_time is not None:
        line(NET_STATE in permissions(src_manifest), 'the source manifest asks for %s (build W: the phone\'s own network)' % NET_STATE,
             'no <uses-permission android:name="%s"/> in phone/src/main/AndroidManifest.xml' % NET_STATE)
        src_perms = permissions(src_manifest)
        lacking = [p for p in LOCATION if p not in src_perms]
        line(not lacking and FGS_LOCATION not in src_perms,
             'the source manifest asks for coarse, fine and background location and not %s (build W, package F)' % FGS_LOCATION,
             ('it lacks ' + ', '.join(lacking)) if lacking else 'it asks for %s: the service\'s types do not change' % FGS_LOCATION)
        types = service_types(src_manifest, '.ShellService')
        line(types == SHELL_TYPES, 'the shell service\'s foreground types stay %s (build W, package F)' % SHELL_TYPES,
             'its foregroundServiceType is %r' % types)

    def stale(what, path, agrees):
        """An output older than the source manifest is judged by CONTENT, not refused by time (RF-7). Gradle
        decides by content: after the manifest is rewritten with the same bytes (a branch switched and
        switched back) the build is up to date and rewrites nothing, so "run the build" could never clear a
        refusal by time. Both name the application → judged, with a note. They differ → not judged (True).
        With no readable source manifest there is nothing to hold the output against: not judged (True)."""
        if src_time is None:
            unjudged.append('%s: no readable source manifest to hold it against (the FAIL above)' % what)
            return True
        if os.path.getmtime(path) >= src_time:
            return False
        if agrees:
            notes.append('%s is older than phone/src/main/AndroidManifest.xml; both name the application, so it is judged '
                         '(a manifest rewritten with the same bytes leaves the build up to date)' % what)
            return False
        unjudged.append('%s is older than phone/src/main/AndroidManifest.xml and the two do not agree on the application '
                        '(run %s; add --rerun-tasks if that rewrites nothing)' % (what, BUILD_TASK))
        return True

    # 1. the merged manifest
    merged = sorted(glob.glob(os.path.join(root, MERGED_DIR, '**/AndroidManifest.xml'), recursive=True))
    if not merged:
        unjudged.append('no merged manifest under %s (run %s)' % (MERGED_DIR, BUILD_TASK))
    else:
        try:
            name = application_name(merged[0])
            merged_perms = permissions(merged[0])
        except ET.ParseError as e:
            # a build output that cannot be read is not judged (R2: it ended as a Python fault)
            unjudged.append('the merged manifest %s is not XML (%s): run %s'
                            % (os.path.relpath(merged[0], root), e, BUILD_TASK))
            merged = None
        if merged and not stale('the merged manifest', merged[0], src_names and name == APP):
            line(name == APP, 'the merged manifest names %s as the application' % APP,
                 'android:name is %r in %s' % (name, os.path.relpath(merged[0], root)))
            line(NET_STATE in merged_perms, 'the permission %s is in the merged manifest' % NET_STATE,
                 'no such <uses-permission> in %s' % os.path.relpath(merged[0], root))
            lacking = [p for p in LOCATION if p not in merged_perms]
            line(not lacking, 'the location permissions of build W, package F are in the merged manifest',
                 'it lacks %s' % ', '.join(lacking))

    # 2. the APK itself
    apk = os.path.join(root, APK_PATH)
    if not os.path.isfile(apk):
        unjudged.append('no %s (run %s)' % (APK_PATH, BUILD_TASK))
    else:
        try:
            with zipfile.ZipFile(apk) as z:
                descriptor = ('L' + APP.replace('.', '/') + ';').encode()
                in_dex = any(descriptor in z.read(n) for n in z.namelist() if re.fullmatch(r'classes\d*\.dex', n))
                man = z.read('AndroidManifest.xml') if 'AndroidManifest.xml' in z.namelist() else None
                fields = apk_build_config(z)
        except zipfile.BadZipFile as e:
            # a build output that cannot be read is not judged (R2: it ended as a Python fault)
            unjudged.append('%s is not a zip (%s): run %s' % (APK_PATH, e, BUILD_TASK))
            in_dex = man = None
        else:
            in_manifest = man is not None and (APP.encode('utf-16-le') in man or APP.encode('utf-8') in man)
            # an APK with no manifest in it (R2: a KeyError before) is judged: its manifest holds no name
            if not stale('the APK', apk, src_names and in_manifest):
                line(in_dex, 'the APK holds the class %s' % APP, 'no dex file holds its descriptor')
                line(in_manifest, 'the APK\'s manifest holds the name %s' % APP,
                     'the APK holds no AndroidManifest.xml' if man is None else 'the binary manifest does not hold the string')
                # 11. the token the phone reaches the PC with (`phone/build.gradle.kts`, from the gitignored
                #     damage-secrets.properties): an APK staged without it, or with another, cannot reach the PC
                line(*token_line(fields, for_staging, config))

    # 3. DamageApp installs the record
    app_kt = os.path.join(root, 'phone/src/main/kotlin/wm/damage/phone/DamageApp.kt')
    on_create = body_of(kotlin_code(app_kt), 'override fun onCreate()') if os.path.isfile(app_kt) else None
    line(on_create is not None and 'UncaughtRecord.install(' in on_create and 'super.onCreate()' in on_create,
         'DamageApp.onCreate installs the uncaught-error record', 'no UncaughtRecord.install( in its onCreate')

    # 4. the order in ShellService.onCreate
    svc = body_of(kotlin_code(os.path.join(root, 'phone/src/main/kotlin/wm/damage/phone/ShellService.kt')), 'override fun onCreate()')
    steps = ['Log.addSink(', 'startForeground(', 'UncaughtRecord.isPending(', 'Journal.rotateAtStart(', 'Journal.archivesSaid(',
             'UncaughtRecord.installedLine(', 'UncaughtRecord.takePending(', 'startWorkingCopy(', 'startStack(', 'Log.e("uncaught", it)',
             'raiseHostFault("process", it)']
    at = [svc.find(s) if svc else -1 for s in steps]
    missing = [s for s, i in zip(steps, at) if i < 0]
    line(not missing and at == sorted(at), 'ShellService.onCreate: sink, foreground, whether a record is pending, rotation, the archives counted '
         'for the process note, record in place, pickup, the working copy, stack, then the last run\'s line (logged, then raised as a `process` fault)',
         ('missing ' + ', '.join(missing)) if missing else 'out of order: ' + ' < '.join(s for _, s in sorted(zip(at, steps))))
    # 10. (build C1-P R1 §1) the first stack is told what the file said, not what the pickup returned
    pend = re.search(r'\bval (\w+) = UncaughtRecord\.isPending\(', svc or '')
    i = svc.find('startStack(') if svc else -1
    first = call_args(svc, i + len('startStack')) if i >= 0 else None
    line(bool(pend and first and re.search(r'\bc1StepDown = %s$' % pend.group(1), first.strip())),
         'ShellService.onCreate hands its first stack c1StepDown = the pending record, read before the pickup (C1-P R1 §1)',
         'no `val X = UncaughtRecord.isPending(…)`' if not pend else 'its startStack(…) is (%s)' % (first or '').strip())

    # 4b. the same order at the desktop's start, ahead of the store and the content host — and FIRST the claim of
    #     the data directory (R2, RE-3): a second process on it would rename the service's journal and take its
    #     pending record in the steps that follow
    main_kt = kotlin_code(os.path.join(root, 'desktop/src/main/kotlin/wm/damage/desktop/Main.kt'))
    run = body_of(main_kt, 'private fun runShell(')
    steps = ['InstanceLock.claimOrExit(', 'UncaughtRecord.install(', 'Journal.rotateAtStart(', 'Journal.archivesSaid(', 'UncaughtRecord.installedLine(',
             'UncaughtRecord.takePending(', 'Persistence(', 'cfg.alertStore()', 'AppHost.atProcessStart(', 'WebAccess.atProcessStart(',
             'ContentHostServer(', 'startWeb(', 'cfg.nightlyCopy(', 'Journal(']
    at = [run.find(s) if run else -1 for s in steps]
    missing = [s for s, i in zip(steps, at) if i < 0]
    line(not missing and at == sorted(at), 'runShell: the data directory claimed, then record, rotation, the archives counted, record in place, pickup — '
         'before the store, the alert store, the PC record, the host, the nightly copy and any journal writer',
         ('missing ' + ', '.join(missing)) if missing else 'out of order: ' + ' < '.join(s for _, s in sorted(zip(at, steps))))

    def bastion_in_host(body):
        """Build W: the content host this builder constructs carries the `bastion` window channel."""
        i = body.find('ContentHostServer(') if body else -1
        args = call_args(body, i + len('ContentHostServer')) if i >= 0 else None
        return bool(args) and '"bastion" to' in args
    line(bastion_in_host(run), 'runShell: its content host serves the "bastion" window channel', 'no "bastion" to … in its ContentHostServer(…)')

    def app_in_host(body):
        """Build S1-1 (P2): the content host this builder constructs carries the `app` lane over the record it opened;
        (P6) that lane is the one the web listener shares, it serves the device table, and the content host takes the
        local secret from the start's access state."""
        i = body.find('ContentHostServer(') if body else -1
        args = call_args(body, i + len('ContentHostServer')) if i >= 0 else None
        return (bool(args) and 'app = appNet' in args and 'localSecret = web::localSecret' in args
                and 'val appNet = wm.damage.core.app.AppNet(appHost, devices = web.core)' in body
                and re.search(r'startWeb\(cfg, [a-zA-Z]+, reach, web, appNet,', body) is not None)
    line(app_in_host(run), 'runShell: its content host serves the "app" lane over the record it opened, shared with the web listener, with the local secret',
         'no val appNet = …AppNet(appHost, devices = web.core) given to its ContentHostServer(… app = appNet, localSecret = web::localSecret) and startWeb(…)')

    # 4c. --host-only claims the directory before its providers, its store and its host (the same store, ports, engines)
    host = body_of(main_kt, 'private suspend fun hostOnly(')
    steps = ['InstanceLock.claimOrExit(', 'LocalTmuxProvider(', 'Persistence(', 'startMusic(', 'cfg.alertStore()', 'AppHost.atProcessStart(',
             'WebAccess.atProcessStart(', 'ContentHostServer(', 'startWeb(', 'cfg.nightlyCopy(']
    at = [host.find(s) if host else -1 for s in steps]
    missing = [s for s, i in zip(steps, at) if i < 0]
    line(not missing and at == sorted(at), 'hostOnly: the data directory claimed before its providers, its store, its alert store, its PC record, its host and its nightly copy',
         ('missing ' + ', '.join(missing)) if missing else 'out of order: ' + ' < '.join(s for _, s in sorted(zip(at, steps))))
    line(bastion_in_host(host), 'hostOnly: its content host serves the "bastion" window channel', 'no "bastion" to … in its ContentHostServer(…)')
    line(app_in_host(host), 'hostOnly: its content host serves the "app" lane over the record it opened, shared with the web listener, with the local secret',
         'no val appNet = …AppNet(appHost, devices = web.core) given to its ContentHostServer(… app = appNet, localSecret = web::localSecret) and startWeb(…)')
    # build S1-2 (Q3): the PC's notice mirror is made once in runShell and handed to every stack, whose shell attaches
    # as its sink (host-only runs no shell: no mirror, on purpose); the phone's is made with its working copy and each
    # stack's shell attaches
    line('val noticeMirror = wm.damage.core.app.NoticeMirror(' in run and 'notices = noticeMirror' in run,
         'runShell: one notice mirror for the process, handed to every stack it builds',
         'no val noticeMirror = …NoticeMirror(…) given to DesktopStack(… notices = noticeMirror)')
    stack_init = body_of(main_kt, 'class DesktopStack(') or ''
    line('shell.noticeInput = m' in stack_init and 'm.attach(shell.noticeSink)' in stack_init and 'notices?.detach(shell.noticeSink)' in stack_init,
         'DesktopStack: its shell is the notice mirror\'s sink while the stack runs (attached at the build, detached at the stop)',
         'no shell.noticeInput = m / m.attach(shell.noticeSink) / notices?.detach(shell.noticeSink) in DesktopStack')
    line('NoticeMirror(' not in host, 'hostOnly: no notice mirror (no shell)', 'hostOnly builds a NoticeMirror')
    # build W, package F: the phone's reports reach damage.phone, and its path signal goes back, in both builders
    line('BastionService(alertStore, bastionWatcher::stateLine, tmuxScope, phonePresence)' in run,
         'runShell: the bastion channel carries the phone\'s presence reports to damage.phone', 'its BastionService(…) is not given phonePresence')
    line('BastionService(alerts, watcher::stateLine, scope, presence)' in host,
         'hostOnly: the bastion channel carries the phone\'s presence reports to damage.phone', 'its BastionService(…) is not given presence')

    # build S1-2 (Q5): Files on the PC record in both builders — one FilesPc whose slotted provider every PC caller receives (the window channel's FilesService, the stacks' glasses), its parts
    # served on the lane before the web listener starts, its blobs and its upload op on the listener's uploads
    def files_in_builder(body, uploads):
        b = body or ''
        order = ['FilesPc(appHost, filesLocal, cfg.booksDir, %s, FilesThumbs::jpeg)' % uploads,
                 'filesPc.serveOn(appNet)', 'val filesProvider = filesPc.slotted', 'ContentHostServer(', 'startWeb(']
        at = [b.find(s) for s in order]
        i = b.find('startWeb(')
        args = call_args(b, i + len('startWeb')) if i >= 0 else ''
        return (all(x >= 0 for x in at) and at == sorted(at) and '"files" to wm.damage.core.windows.files.FilesService(filesProvider)' in b
                and bool(args) and (', %s,' % uploads) in args and 'FilesBlobs.PREFIX to filesPc.blobs' in args)
    line(files_in_builder(run, 'shellUploads'), 'runShell: Files on the PC record behind its one slot (window channel, stacks, lane, blobs, uploads)',
         'the FilesPc(…) → serveOn → filesProvider = filesPc.slotted → ContentHostServer → startWeb(… uploads, blobs) chain is broken')
    line(files_in_builder(host, 'hostUploads'), 'hostOnly: Files on the PC record behind its one slot (window channel, lane, blobs, uploads)',
         'the FilesPc(…) → serveOn → filesProvider = filesPc.slotted → ContentHostServer → startWeb(… uploads, blobs) chain is broken')
    line('files = filesProvider' in run and '(it as? wm.damage.core.windows.files.SlottedFiles)?.pc' in stack_init
         and 'pc.glassesSource()' in stack_init and 'filesGlasses?.detach()' in stack_init and 'filesSource?.close()' in stack_init,
         'DesktopStack: Files\' glasses on the PC record through the slotted provider runShell hands it, left at the stop',
         'no files = filesProvider in runShell, or no SlottedFiles.pc / pc.glassesSource() / filesGlasses?.detach() / filesSource?.close() in DesktopStack')

    # 5. who calls the two start-only functions
    want = {('Journal', 'rotateAtStart'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'runShell'),
                                           ('phone/src/main/kotlin/wm/damage/phone/ShellService.kt', 'onCreate')],
            ('UncaughtRecord', 'install'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'runShell'),
                                            ('phone/src/main/kotlin/wm/damage/phone/DamageApp.kt', 'onCreate')],
            # R2 (RE-3): the PC's two starts on a data directory, and never a tool — a tool that claimed it would
            # exit while the service runs
            ('InstanceLock', 'claimOrExit'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'hostOnly'),
                                              ('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'runShell')],
            # build S1-1 (dec. D.3): the PC record opens at the PC's two process starts, never from a tool flag —
            # opening it may set its log aside and writes record.json and the sequence file
            ('AppHost', 'atProcessStart'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'hostOnly'),
                                            ('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'runShell')],
            # build S1-1 (P6): the local secret is written and the device table read at the PC's two process starts,
            # and the web listener opened there, never from a tool flag (--selfcheck, --snapshot, the checks); the
            # secret is read by the start's access state and by the device commands' client alone
            ('WebAccess', 'atProcessStart'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'hostOnly'),
                                              ('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'runShell')],
            ('Main', 'startWeb'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'hostOnly'),
                                   ('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'runShell')],
            # build S1-2 (Q2): the uploads' list in the data directory is read, and the temp files it names deleted,
            # at the PC's two process starts only, never from a tool flag
            ('Main', 'webUploads'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'hostOnly'),
                                     ('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'runShell')],
            # build S1-2 (Q3): the notice record's raiser, once per PC process at its start (a core raises once on the
            # PC, never once per stack or from a tool); the phone raises nothing into the record
            ('NoticeCore', 'atProcessStart'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'hostOnly'),
                                               ('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'runShell')],
            # build S1-2 (Q4): Torrents' parts on the lane and its notices (raised once per PC process, from the
            # provider's events, its ring replayed) are made at the PC's two starts — never per stack, never from a tool
            ('Main', 'torrentsParts'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'hostOnly'),
                                        ('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'runShell')],
            # build S1-3 (B7, B16): Feed's core, scopes and notices are made at the PC's two starts — never per stack,
            # never from a tool
            ('Main', 'feedParts'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'hostOnly'),
                                    ('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'runShell')],
            # build S1-3 (B15, B16): Tmux's parts (scopes, keys, live sources, the alerts raised once per PC process) are
            # made at the PC's two starts — never per stack or tool
            ('Main', 'tmuxParts'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'hostOnly'),
                                    ('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'runShell')],
            # POP P6a (D201 L1; D206 point 5): the agent's deck door, the decks' store and their ending listener (a second
            # record listener that writes into the data directory) are made at the PC's two starts — never per stack or tool
            ('Main', 'deckParts'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'hostOnly'),
                                    ('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'runShell')],
            ('LocalSecret', 'ensure'): [('core/src/main/kotlin/wm/damage/core/web/WebAccess.kt', 'atProcessStart')],
            ('LocalSecret', 'read'): [('core/src/main/kotlin/wm/damage/core/app/DeviceCli.kt', 'run'),
                                      ('core/src/main/kotlin/wm/damage/core/web/WebAccess.kt', 'localSecret')],
            # the command line's entry: `main` hands its arguments to `desktopMain`, which returns the exit status
            ('DeviceCli', 'run'): [('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'desktopMain')]}
    said_as = {'InstanceLock': 'two PC starts (runShell, hostOnly)', 'AppHost': 'two PC starts (runShell, hostOnly)',
               'WebAccess': 'two PC starts (runShell, hostOnly)', 'Main': 'two PC starts (runShell, hostOnly)',
               'NoticeCore': 'two PC starts (runShell, hostOnly)',
               'LocalSecret': 'start\'s access state (and the device commands\' client)', 'DeviceCli': 'command line\'s entry (desktopMain)'}
    for (owner, name), expect in want.items():
        got = callers(root, owner, name)
        line(got == sorted(expect), '%s.%s is called from the %s only' % (owner, name, said_as.get(owner, 'two process starts')),
             'called from ' + (', '.join('%s (%s)' % c for c in got) or 'nowhere'))
    # build S1-1 (P6): the device table's file is named only where the start opens it and where the nightly copy lists it
    named = sorted(os.path.relpath(p, root) for src in MAIN_SOURCES
                   for p in glob.glob(os.path.join(root, src, '**', '*.kt'), recursive=True)
                   if re.search(r'(?<!\w)Devices\.FILE\b', kotlin_code(p)))
    line(named == ['core/src/main/kotlin/wm/damage/core/web/WebAccess.kt', 'desktop/src/main/kotlin/wm/damage/desktop/NightlyCopy.kt'],
         'the device table (Devices.FILE) is named by the start\'s access state and the nightly copy only',
         'named in ' + (', '.join(named) or 'nowhere'))

    # 6. the low-battery notification (0.64 P4): the shell's latch reaches the phone through a hook only
    #    startStack can set, on a channel only channels() can create — a shell with no hook builds and runs
    svc_code = kotlin_code(os.path.join(root, 'phone/src/main/kotlin/wm/damage/phone/ShellService.kt'))
    stack = body_of(svc_code, 'private fun startStack(') or ''
    # build S1-2 (Q3): the phone's notice mirror over its working copy, made with the copy; each stack's shell its sink
    wc_start = body_of(svc_code, 'private fun startWorkingCopy(') or ''
    line('noticeMirror = wm.damage.core.app.NoticeMirror(wc,' in wc_start and 'sh.noticeInput = m' in stack and 'm.attach(sh.noticeSink)' in stack,
         'ShellService: the notice mirror is made over the working copy at its start, and each stack\'s shell attaches as its sink',
         'no noticeMirror = …NoticeMirror(wc, …) in startWorkingCopy, or no sh.noticeInput = m / m.attach(sh.noticeSink) in startStack')

    # build S1-2 (Q5): the phone's Files glasses over the working copy (their calls through the PC's window channel),
    # the presenter and its source left at the stack's stop
    stop = body_of(svc_code, 'private fun stopStack(') or ''
    line('wm.damage.core.app.LocalWindowSource(core, wc)' in stack and 'FilesGlasses(text, core, src, fp, scope' in stack
         and 'filesGlasses?.detach()' in stop and 'filesSource?.close()' in stop,
         'ShellService: Files\' glasses over the working copy, left at the stack\'s stop',
         'no FilesGlasses over LocalWindowSource(core, wc), or no detach/close in stopStack')
    i = stack.find('sh.onGlassesBattery = {')
    hook = stack[i:stack.find('\n        }', i)] if i >= 0 else ''
    line(bool(hook) and 'batteryNotification(' in hook and '.cancel(BATTERY_NOTIF_ID)' in hook and 'phoneNotifications' not in hook,
         'ShellService.startStack sets the low-battery hook: shown and withdrawn, and not behind `Phone notifications`',
         'no sh.onGlassesBattery = { … } in startStack' if not hook else 'the hook is ' + ' '.join(hook.split()))
    chans = body_of(svc_code, 'private fun channels()') or ''
    line('NotificationChannel(CHANNEL_BATTERY, "Glasses battery", NotificationManager.IMPORTANCE_DEFAULT)' in chans,
         'channels() creates the Glasses battery channel at the default importance',
         'no NotificationChannel(CHANNEL_BATTERY, "Glasses battery", NotificationManager.IMPORTANCE_DEFAULT) in channels()')
    shown = body_of(svc_code, 'private fun batteryNotification(') or ''
    line('.notify(BATTERY_NOTIF_ID' in shown and 'NotificationCompat.Builder(this, CHANNEL_BATTERY)' in shown,
         'batteryNotification posts under the fixed id on that channel',
         'no .notify(BATTERY_NOTIF_ID … Builder(this, CHANNEL_BATTERY) in batteryNotification')
    # R2 (RG-7): with no big-text style a collapsed notification shows one line and cuts the rest, and there is
    # nothing to expand — its sibling `urgentNotification` sets the style beside the same call
    line('BigTextStyle' in shown,
         'batteryNotification sets a big-text style, so its text is never cut to one line',
         'no BigTextStyle in batteryNotification')

    # 7. the dev probes (0.64 P4): `rest=on|off` is the SHELL's; both hosts offer a probe to it first
    for path, to_shell, to_transport in (
            ('phone/src/main/kotlin/wm/damage/phone/ShellService.kt', 'shell?.devProbe(n, v)', 'transport?.devProbe(n, v)'),
            ('desktop/src/main/kotlin/wm/damage/desktop/Main.kt', 'it.shell.devProbe(n, v)', 'it.transport.devProbe(n, v)')):
        code = kotlin_code(os.path.join(root, path))
        i = code.find('onProbe = {')
        route = code[i:code.find('\n', code.find('Log.w(', i))] if i >= 0 else ''
        a, b = route.find(to_shell), route.find(to_transport)
        line(0 <= a < b, '%s: the probe route offers a probe to the shell, then to the transport' % os.path.basename(path),
             'no onProbe = { … } route' if not route else 'the route is ' + ' '.join(route.split()))

    # 8. build W, package D: the bus alert watcher's wiring (the spec's D9, R6 P17 / T18). A shell whose delivery nothing
    #    builds, a channel nothing creates or a listener with no gate all build and run.
    chans = body_of(svc_code, 'private fun channels()') or ''
    for const, title, imp in (('CHANNEL_BUS', 'Bus alerts', 'DEFAULT'), ('CHANNEL_BUS_URGENT', 'Bus alerts · urgent', 'HIGH'),
                              ('CHANNEL_HOME', 'Home unreachable', 'DEFAULT')):
        want = 'NotificationChannel(%s, "%s", NotificationManager.IMPORTANCE_%s)' % (const, title, imp)
        line(want in chans, 'channels() creates the %s channel at the %s importance' % (title, imp.lower()), 'no %s in channels()' % want)
    bus = body_of(svc_code, 'private fun busNotification(') or ''
    home = body_of(svc_code, 'private fun homeNotification(') or ''
    i = svc_code.find('private val busAlerts = object : PhoneAlerts {')
    shade = svc_code[i:svc_code.find('\n    }\n', i)] if i >= 0 else ''
    behind = [w for w in ('phoneNotifications', 'onUrgent', 'urgentNotification') if w in bus + home + shade]
    line(bool(bus) and bool(home) and bool(shade) and 'Builder(this, channel)' in bus and 'CHANNEL_BUS_URGENT else CHANNEL_BUS' in bus
         and 'BUS_NOTIF_ID' in bus and 'Builder(this, CHANNEL_HOME)' in home and 'HOME_NOTIF_ID' in home
         and 'busNotification(' in shade and 'homeNotification(' in shade and not behind,
         'the bus alerts and "home unreachable" post on their own channels, not behind `Phone notifications` or `onUrgent`',
         ('they read ' + ', '.join(behind)) if behind else 'busNotification / homeNotification / the busAlerts shade are missing or post elsewhere')
    line('AlertDelivery(sh, busAlerts' in stack and 'RemoteBastion(' in stack and 'HomeWatch(' in stack and 'NetState(this)' in stack
         and 'sh.hostCategories = listOf(BastionRows.category(' in stack,
         'ShellService.startStack builds the delivery over the phone\'s shade, the channel\'s copy, the judge and the Bastion category',
         'one of AlertDelivery(sh, busAlerts …), RemoteBastion(, HomeWatch(, NetState(this), sh.hostCategories = … is not in startStack')
    # fix round 1 of build W: the `Phone · alerts` row's change reconciles the shade at once
    line('delivery.phoneRowChanged(' in stack,
         'ShellService.startStack: the Phone · alerts row reconciles the shade when it changes',
         'no delivery.phoneRowChanged( in startStack (the row would leave the shade as it was)')
    stop = body_of(svc_code, 'private fun stopStack()') or ''
    gone = [w for w in ('remoteBastion = null', 'rb?.close()', 'homeWatchJob?.cancel()', 'netState?.close()') if w not in stop]
    line(not gone, 'ShellService.stopStack closes RemoteBastion, stops HomeWatch and unregisters NetState',
         'not in stopStack: ' + ', '.join(gone))
    # 9. build W, package F: presence from the phone's own position. A watch nothing stops keeps the platform's
    #    updates after the stack; a log line with a coordinate in it builds and runs.
    line('PlaceWatch(AndroidPlaceSource(this)' in stack and 'placeJob = place.start(scope)' in stack and 'place = place)' in stack,
         'ShellService.startStack builds the position watch over the platform adapter and hands it to the channel\'s copy',
         'one of PlaceWatch(AndroidPlaceSource(this) …, placeJob = place.start(scope), RemoteBastion(… place = place) is not in startStack')
    try:
        place_src = kotlin_code(os.path.join(root, PLACE_SRC))
        place_core = kotlin_code(os.path.join(root, PLACE_CORE))
    except OSError as e:
        place_src = place_core = ''
        line(False, 'the position adapter and watch can be read', '%s: %s' % (type(e).__name__, e))
    pstop = body_of(place_src, 'override fun stop()') or ''
    pclose = body_of(place_core, 'override fun close()') or ''
    gone = [w for w in ('placeJob?.cancel()', 'placeWatch?.close()') if w not in stop]
    line(not gone and 'source.stop()' in pclose and 'removeUpdates(' in pstop,
         'ShellService.stopStack removes the position updates (PlaceWatch.close -> AndroidPlaceSource.stop -> removeUpdates)',
         ('not in stopStack: ' + ', '.join(gone)) if gone else 'PlaceWatch.close does not call source.stop() or AndroidPlaceSource.stop has no removeUpdates(')
    pstart = body_of(place_src, 'override fun start(') or ''
    asked = set(re.findall(r'LocationManager\.(\w+_PROVIDER)', pstart))
    others = [w for w in ('GPS_PROVIDER', 'FUSED_PROVIDER', 'com.google.android.gms') if w in place_src]
    line(asked == {'PASSIVE_PROVIDER', 'NETWORK_PROVIDER'} and 'requestLocationUpdates(' in pstart and not others,
         'the position adapter asks only the passive and network providers (no GPS, no fused provider, no Play services)',
         'it names %s' % ', '.join(sorted(asked) + others))
    leaks = []
    for m in re.finditer(r'(?<![\w.])Log\.[diwe]\(', place_src):
        args = call_args(place_src, m.end() - 1) or ''
        if re.search(r'latitude|longitude|accuracy|\bloc\b|fixOf\(|Fix\(', args):
            leaks.append(' '.join(args.split())[:80])
    line(bool(place_src) and not leaks, 'none of the position adapter\'s log calls names a coordinate, a distance or an accuracy',
         'it logs ' + ' | '.join(leaks) if leaks else 'the adapter cannot be read')
    cmd = body_of(svc_code, 'override fun onStartCommand(') or ''
    tap = body_of(svc_code, 'private fun onAcknowledgeTap(') or ''
    line('ACTION_ACK' in cmd and 'onAcknowledgeTap(' in cmd and '.ack(id, episode)' in tap and 'Dispatchers.IO' in tap,
         'onStartCommand routes the notification\'s Acknowledge to the channel\'s ack, off the main thread',
         'no ACTION_ACK → onAcknowledgeTap → .ack(id, episode) on Dispatchers.IO')
    # POP P3b: the glasses box's Acknowledge runs through the same channel's ack (one door), set on the stack's shell
    line('sh.noticeActions = AlertAckDoor(rb::ack' in stack,
         'ShellService.startStack gives the shell the bus alert box\'s door (Acknowledge through the channel\'s ack)',
         'no sh.noticeActions = AlertAckDoor(rb::ack … in startStack (the box\'s Acknowledge row would say "Not available")')
    ungated = ['%s (%s)' % (f, c) for f, c, args in listener_constructions(root)
               if (f, c) not in DEFAULT_GATE_OK and (args is None or not re.search(r'\breach\b', args))]
    line(not ungated, 'every listener built in main code passes a reach gate', 'built with no gate: ' + ', '.join(ungated))
    main_code = kotlin_code(os.path.join(root, 'desktop/src/main/kotlin/wm/damage/desktop/Main.kt'))
    i = main_code.find('onProbe = {')
    route = main_code[i:main_code.find('\n', main_code.find('Log.w(', i))] if i >= 0 else ''
    a, b = route.find('if (n == "drive") driveProbe(v)'), route.find('it.shell.devProbe(n, v)')
    line(0 <= a < b, 'Main.kt: the replica offers a drive= probe to the standby before the shell',
         'no onProbe = { … } route' if not route else 'the route is ' + ' '.join(route.split()))

    # 10. build S1-1, P3: the working copy, its core executor and its app lane are the SERVICE's — built once from
    #     onCreate, kept across stack rebuilds, closed at the service's end. One built or closed per stack drops the
    #     queue's in-memory ops and the lane at every rebuild; one never closed keeps its threads after the service.
    wc_start = body_of(svc_code, 'private fun startWorkingCopy(') or ''
    wc_lane = body_of(svc_code, 'private fun appClientFor(') or ''
    wc_close = body_of(svc_code, 'private fun closeWorkingCopy()') or ''
    destroy = body_of(svc_code, 'override fun onDestroy()') or ''
    per_stack = [w for w in ('WorkingCopy(', 'CoreExecutor(', 'AppClient(', 'closeWorkingCopy(', 'workingCopy?.close(', 'coreExecutor?.shutdown(')
                 if re.search(r'(?<![\w])' + re.escape(w), stack + stop)]
    line('CoreExecutor(' in wc_start and 'WorkingCopy(' in wc_start and '.start(appClientFor(' in wc_start
         and 'AppClient(' in wc_lane and 'serviceScope)' in wc_lane
         and 'wc?.close()' in wc_close and 'coreExecutor?.shutdown()' in wc_close and 'serviceScope.cancel()' in wc_close
         and 'closeWorkingCopy()' in destroy and not per_stack,
         'ShellService keeps the working copy, its core executor and its app lane for the service: built in onCreate, '
         'closed in onDestroy, neither in startStack nor in stopStack (S1-1 P3)',
         ('per stack: ' + ', '.join(per_stack)) if per_stack else
         'startWorkingCopy / appClientFor / closeWorkingCopy / onDestroy do not build and close them as the service\'s')

    # 12. build S1-2 (Q4): Torrents on both hosts. The PC hands every stack the process's core and source (its stacks'
    #     presenters show the PC's notices from the record and raise none of their own); the phone builds the presenter
    #     over its working copy, raising from its provider only while the PC does not share `torrents` and `notices`,
    #     and leaves the source at a stop.
    line('torrentsCore = torrentsScopes.core to torrentsSource' in run,
         'runShell: Torrents\' process-wide core and source, handed to every stack it builds',
         'no torrentsCore = torrentsScopes.core to torrentsSource in DesktopStack(…) of runShell')
    line('TorrentsGlasses(text, p, scope, core, source, recordNotices = { notices != null })' in stack_init,
         'DesktopStack: Torrents\' presenter over the core, showing the PC\'s notices from the record while its shell has the mirror',
         'no TorrentsGlasses(text, p, scope, core, source, recordNotices = { notices != null }) in DesktopStack')
    line('recordNotices = { wc.shares(core.window) && wc.shares(wm.damage.core.app.Notices.WINDOW) }' in stack,
         'ShellService.startStack: Torrents\' presenter over the working copy raises its own notices only while the PC does not '
         'share both torrents and notices',
         'no recordNotices = { wc.shares(core.window) && wc.shares(…Notices.WINDOW) } in startStack')
    gone = [w for w in ('torrentsGlasses?.detach()', 'torrentsSource?.close()') if w not in stop]
    line(not gone, 'ShellService.stopStack: Torrents\' presenter leaves its source, and the source the working copy',
         'not in stopStack: ' + ', '.join(gone))

    # 13. build S1-3 (B5, B16): Feed on both hosts. The PC hands every stack the process's core and source; the phone has
    #     no engine of its own and no switch to one (its fetching retired), builds the presenter over its working copy
    #     on the PC's engine through the window channel, and leaves the source at a stop.
    line('feedCore = feedScopes.core to feedSource' in run,
         'runShell: Feed\'s process-wide core and source, handed to every stack it builds',
         'no feedCore = feedScopes.core to feedSource in DesktopStack(…) of runShell')
    line('FeedGlasses(text, p, scope, core, source)' in stack_init,
         'DesktopStack: Feed\'s presenter over the core on the PC record',
         'no FeedGlasses(text, p, scope, core, source) in DesktopStack')
    phone_feed = [w for w in ('FeedEngine(', 'SwitchingFeedProvider', 'FeedStore(', 'RealFeedHttp(') if w in svc_code]
    line(not phone_feed and 'FeedGlasses(text, feedRemote, scope, core, src, device = wc.device)' in stack,
         'ShellService: no Feed engine or switch on the phone; Feed\'s presenter over the working copy on the PC\'s engine',
         ('on the phone: ' + ', '.join(phone_feed)) if phone_feed else 'no FeedGlasses(text, feedRemote, scope, core, src, …) in startStack')
    gone = [w for w in ('feedGlasses?.detach()', 'feedSource?.close()') if w not in stop]
    line(not gone, 'ShellService.stopStack: Feed\'s presenter leaves its source, and the source the working copy',
         'not in stopStack: ' + ', '.join(gone))

    # 14. build S1-3 (B16): Tmux on both hosts. The PC hands every stack the process's core and source (the PC raises
    #     the alerts; no presenter raises any); the phone builds the presenter over its working copy and leaves the
    #     source at a stop.
    line('tmuxCore = tmuxScopes.core to tmuxSource' in run,
         'runShell: Tmux\'s process-wide core and source, handed to every stack it builds',
         'no tmuxCore = tmuxScopes.core to tmuxSource in DesktopStack(…) of runShell')
    line('TmuxGlasses(text, tp, scope, core, src)' in stack,
         'ShellService.startStack: Tmux\'s presenter over the working copy',
         'no TmuxGlasses(text, tp, scope, core, src) in startStack')
    gone = [w for w in ('tmuxGlasses?.detach()', 'tmuxSource?.close()') if w not in stop]
    line(not gone, 'ShellService.stopStack: Tmux\'s presenter leaves its source, and the source the working copy',
         'not in stopStack: ' + ', '.join(gone))

    # 15. build S1-4 (K; ruling 9): the phone's music player lives with the service, on the working copy — made after
    #     the copy at the service's start, closed before the copy at its end; a stack builds only the presenter over
    #     the player's source and detaches it at its stop, never closing the player. The PC hands every stack its one
    #     player, core and source.
    music_start = body_of(svc_code, 'private fun startMusicPlayer(') or ''
    line('startWorkingCopy(dir, journalFile)\n' in svc and svc.find('startMusicPlayer(') > svc.find('startWorkingCopy(') >= 0
         and 'AndroidMusicPlayer(' in music_start and 'player.bind(src' in music_start,
         'ShellService.onCreate: the music player made once, after the working copy, and put on it',
         'startMusicPlayer( does not follow startWorkingCopy( in onCreate, or does not build and bind the player')
    line('closeMusicPlayer()' in destroy and destroy.find('closeMusicPlayer()') < destroy.find('closeWorkingCopy()'),
         'ShellService.onDestroy: the music player closed before the working copy',
         'no closeMusicPlayer() before closeWorkingCopy() in onDestroy')
    per = [w for w in ('AndroidMusicPlayer(', 'RemoteMusicLibrary(', 'musicPlayer?.close(') if w in stack or w in stop]
    line(not per and 'MusicGlasses(' in stack and 'musicGlasses?.detach()' in stop,
         'ShellService.startStack/stopStack: Music\'s presenter per stack over the service\'s player, detached at the stop',
         ('built or closed per stack: ' + ', '.join(per)) if per else 'no MusicGlasses( in startStack or musicGlasses?.detach() in stopStack')
    line('musicPc = musicParts?.let' in run,
         'runShell: the PC\'s one music player, core and source, handed to every stack it builds',
         'no musicPc = musicParts?.let { … } in DesktopStack(…) of runShell')

    for n in notes:
        say('note  ' + n)
    for u in unjudged:
        say('NOT JUDGED  ' + u)
    return 1 if failed else 2 if unjudged else 0


def selftest():
    """The gate's own checks, on a scratch root: a COPY of this tree's main Kotlin sources and source manifest,
    with stand-in build outputs (a merged manifest, a zip that holds what the gate reads of an APK). No gradle
    runs and nothing under the repository is written. The cases stand on this tree's sources, so the first one
    fails when the tree's own text checks do — mend the tree, then run this again."""
    import shutil, tempfile
    root = tempfile.mkdtemp(prefix='apk-wiring-selftest-')
    T = 1794000000                                           # a fixed time for the outputs; nothing reads the clock
    manifest = os.path.join(root, 'phone/src/main/AndroidManifest.xml')
    merged = os.path.join(root, MERGED_MANIFEST)
    apk = os.path.join(root, APK_PATH)
    tool = os.path.join(root, 'core/src/main/kotlin/wm/damage/core/util/SelftestTool.kt')
    scrap = os.path.join(root, 'Snippet.kt')
    missed, cases = 0, 0

    def outputs(named=True, at=T, net=True, loc=True, dex2=None):
        """The stand-in build outputs, with or without the application's name in them (and the network and location
        permissions in the merged manifest), last written at `at`."""
        for f in (merged, apk):
            os.makedirs(os.path.dirname(f), exist_ok=True)
        perms = ([NET_STATE] if net else []) + (list(LOCATION) if loc else [])
        open(merged, 'w').write('<manifest xmlns:android="http://schemas.android.com/apk/res/android">%s<application%s/></manifest>'
                                % (''.join('<uses-permission android:name="%s"/>' % p for p in perms),
                                   ' android:name="%s"' % APP if named else ''))
        with zipfile.ZipFile(apk, 'w') as z:
            z.writestr('classes.dex', b'..' + (('L' + APP.replace('.', '/') + ';').encode() if named else b'') + b'..')
            z.writestr('AndroidManifest.xml', (APP if named else 'wm.damage.phone.MainActivity').encode('utf-16-le'))
            if dex2:
                z.writestr('classes2.dex', open(os.path.join(FIXTURES, dex2), 'rb').read())
        for f in (merged, apk):
            os.utime(f, (at, at))

    def source(text, at):
        open(manifest, 'w').write(text)
        os.utime(manifest, (at, at))

    def manifest_naming(value):
        """This tree's source manifest with its <application android:name> set to `value` (None: taken out)."""
        text, n = re.subn(r'(<application\b[^>]*?)\s+android:name="[^"]*"',
                          lambda m: m.group(1) + ('' if value is None else ' android:name="%s"' % value), real, count=1, flags=re.S)
        assert n == 1, 'the source manifest\'s <application> has no android:name to stand in for'
        return text

    def run(**kw):
        out = []
        return check(root=root, say=out.append, **kw), out

    def case(title, notes):
        nonlocal missed, cases
        cases += 1
        missed += bool(notes)
        print('%s  %s%s' % ('FAIL' if notes else 'ok  ', title, ''.join('\n        ' + n for n in notes)))

    def said(out, *starts):
        """The lines of `out` that open with one of `starts`."""
        return [l for l in out if l.startswith(starts)]

    def tool_with(line):
        """A main source file no check expects, whose one function makes the call `line` holds."""
        open(tool, 'w').write('package wm.damage.core.util\n\nimport wm.damage.core.comp.Journal\n\nobject SelftestTool {\n'
                              '    fun run(p: java.nio.file.Path) {\n%s\n    }\n\n    /** a later comment */\n    fun other() {}\n}\n' % line)

    try:
        for src in MAIN_SOURCES:
            for path in glob.glob(os.path.join(ROOT, src, '**', '*.kt'), recursive=True):
                to = os.path.join(root, os.path.relpath(path, ROOT))
                os.makedirs(os.path.dirname(to), exist_ok=True)
                shutil.copyfile(path, to)
        real = open(os.path.join(ROOT, 'phone/src/main/AndroidManifest.xml'), encoding='utf-8').read()
        os.makedirs(os.path.dirname(manifest), exist_ok=True)
        rotate = 'Journal.rotateAtStart is called from the two process starts only'
        seen = 'FAIL  %s: called from core/src/main/kotlin/wm/damage/core/util/SelftestTool.kt (run), ' % rotate

        source(real, T - 3600)
        outputs()
        code, out = run()
        case('outputs newer than the source manifest: every check holds (this tree\'s own sources, stand-in outputs)',
             [n for n in ['exit %d, not 0' % code if code else ''] if n] + ['said: ' + l for l in out if not l.startswith('ok  ')])

        source(manifest_naming(APP), T - 3600)
        code, out = run()
        case('...and with the name written in full in the source manifest',
             [n for n in ['the stand-in source manifest does not hold the full name' if application_name(manifest) != APP else '',
                          'exit %d, not 0' % code if code else ''] if n] + ['said: ' + l for l in out if not l.startswith('ok  ')])

        source(real, T + 5)
        code, out = run()
        build = said(out, 'ok    the merged manifest', 'ok    the APK')
        case('RF-7: the source manifest\'s time moved and its bytes did not: the outputs are judged, with a note; '
             'the answer is not "run the build"',
             [n for n in ['exit %d, not 0' % code if code else '',
                          'the three build lines are not all ok: %r' % build if len(build) != 3 else '',
                          'no note of the older outputs: %r' % said(out, 'note') if len(said(out, 'note')) != 2 else ''] if n]
             + ['said: ' + l for l in said(out, 'NOT JUDGED', 'FAIL')])

        outputs(named=False)
        code, out = run()
        refused = said(out, 'NOT JUDGED')
        case('...older outputs that do NOT name what the source names are not judged, and the line says how they get rewritten',
             [n for n in ['exit %d, not 2' % code if code != 2 else '',
                          'said %r' % refused if len(refused) != 2 or not all('--rerun-tasks' in l for l in refused) else '']
              if n] + ['said: ' + l for l in said(out, 'FAIL')])

        source(real, T - 3600)
        code, out = run()
        case('outputs newer than the source manifest that do not name the application FAIL (what the gate is for)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '',
                          'said %r' % said(out, 'FAIL') if len(said(out, 'FAIL  the merged manifest', 'FAIL  the APK')) != 3 else ''] if n]
             + ['said: ' + l for l in said(out, 'NOT JUDGED')])

        source(manifest_naming(None), T - 3600)
        outputs()
        code, out = run()
        source(manifest_naming(None), T + 5)
        code2, out2 = run()
        case('the SOURCE manifest without the name is a FAIL of its own; outputs older than it that hold the name are not judged',
             [n for n in ['the stand-in source manifest still names it' if application_name(manifest) is not None else '',
                          'newer outputs: exit %d, not 1' % code if code != 1 else '',
                          'newer outputs: said %r' % said(out, 'FAIL') if not said(out, 'FAIL  the source manifest names') else '',
                          'older outputs: exit %d, not 1' % code2 if code2 != 1 else '',
                          'older outputs: said %r' % out2[:1] if not said(out2, 'FAIL  the source manifest names') else '',
                          'older outputs were judged: %r' % (said(out2, 'ok    the merged', 'ok    the APK', 'note') + said(out2, 'NOT JUDGED'))
                          if said(out2, 'ok    the merged', 'ok    the APK', 'note') or len(said(out2, 'NOT JUDGED')) != 2 else ''] if n])

        # R2 item 29 (c): three older arms ended as a Python fault (R2t-verify §3c) — each is a line and the
        # gate's own exit status now; a fourth of the class (an APK that is not a zip) with them
        def guarded():
            try:
                return run()
            except Exception as e:
                return 'raised %s' % type(e).__name__, []
        source(real, T - 3600)
        outputs()
        os.remove(manifest)
        code, out = guarded()
        case('R2: no SOURCE manifest is a FAIL line (exit 1), and the outputs are not judged against nothing',
             [n for n in ['exit %r, not 1' % (code,) if code != 1 else '',
                          'said %r' % out[:2] if not said(out, 'FAIL  the source manifest') else '',
                          'an output was judged: %r' % said(out, 'ok    the merged', 'ok    the APK') if said(out, 'ok    the merged', 'ok    the APK') else ''] if n])
        source(real, T - 3600)
        with zipfile.ZipFile(apk, 'w') as z:
            z.writestr('classes.dex', b'..' + ('L' + APP.replace('.', '/') + ';').encode() + b'..')
        os.utime(apk, (T, T))
        code, out = guarded()
        case('R2: an APK with no AndroidManifest.xml in it is a FAIL line (exit 1)',
             [n for n in ['exit %r, not 1' % (code,) if code != 1 else '',
                          'said %r' % said(out, 'FAIL', 'NOT JUDGED') if not said(out, 'FAIL  the APK\'s manifest') else ''] if n])
        open(apk, 'wb').write(b'not a zip at all')
        os.utime(apk, (T, T))
        code, out = guarded()
        case('R2: an APK that is not a zip is NOT JUDGED (exit 2), with a line',
             [n for n in ['exit %r, not 2' % (code,) if code != 2 else '',
                          'said %r' % said(out, 'FAIL', 'NOT JUDGED') if not [l for l in said(out, 'NOT JUDGED') if os.path.basename(APK_PATH) in l] else ''] if n])
        outputs()
        open(merged, 'w').write('<manifest><application')
        os.utime(merged, (T, T))
        code, out = guarded()
        case('R2: a merged manifest that is not XML is NOT JUDGED (exit 2), with a line',
             [n for n in ['exit %r, not 2' % (code,) if code != 2 else '',
                          'said %r' % said(out, 'FAIL', 'NOT JUDGED') if not [l for l in said(out, 'NOT JUDGED') if 'merged manifest' in l and 'XML' in l] else ''] if n])
        outputs()

        # build W, package D: the network permission and the listeners' gate
        source(real, T - 3600)
        outputs(net=False)
        code, out = run()
        case('build W: a merged manifest without ACCESS_NETWORK_STATE is a FAIL line (exit 1)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '',
                          'said %r' % said(out, 'FAIL') if said(out, 'FAIL') != ['FAIL  the permission %s is in the merged manifest: no such <uses-permission> in %s' % (NET_STATE, MERGED_MANIFEST)] else ''] if n])
        # build W, package F: the location permissions, the service's types, the adapter's providers and log lines
        outputs(loc=False)
        code, out = run()
        case('build W, package F: a merged manifest without the location permissions is a FAIL line (exit 1)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '',
                          'said %r' % said(out, 'FAIL') if said(out, 'FAIL') != ['FAIL  the location permissions of build W, package F are '
                          'in the merged manifest: it lacks %s' % ', '.join(LOCATION)] else ''] if n])
        outputs()
        source(real.replace('connectedDevice|mediaPlayback', 'connectedDevice|mediaPlayback|location'), T - 3600)
        code, out = run()
        case('build W, package F: a location type added to the shell service is a FAIL line (exit 1)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '',
                          'said %r' % said(out, 'FAIL') if not said(out, 'FAIL  the shell service\'s foreground types stay') else ''] if n])
        source(real, T - 3600)
        place = os.path.join(root, PLACE_SRC)
        kept = open(place, encoding='utf-8').read()
        for title, edit, want in (
                ('a log call that names a coordinate', ('Log.w(TAG, "the $p location provider', 'Log.w(TAG, "${loc.latitude} the $p location provider'),
                 'FAIL  none of the position adapter\'s log calls'),
                ('a GPS provider asked for', ('LocationManager.NETWORK_PROVIDER)', 'LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER)'),
                 'FAIL  the position adapter asks only'),
                ('a stop that removes nothing', ('try { lm?.removeUpdates(l) }', 'try { lm?.toString() }'),
                 'FAIL  ShellService.stopStack removes the position updates')):
            assert kept.count(edit[0]) == 1, edit[0]
            open(place, 'w', encoding='utf-8').write(kept.replace(edit[0], edit[1]))
            code, out = run()
            case('build W, package F: %s is a FAIL line (exit 1)' % title,
                 [n for n in ['exit %d, not 1' % code if code != 1 else '',
                              'said %r' % said(out, 'FAIL') if not said(out, want) else ''] if n])
        open(place, 'w', encoding='utf-8').write(kept)

        outputs()
        gate = 'every listener built in main code passes a reach gate'
        tool_with('        val r = wm.damage.core.replica.ReplicaServer(1, "(t", { null }, { wm.damage.core.replica.ReplicaServer.Status() })')
        code, out = run()
        case('build W: a listener built with no gate is a FAIL line naming its file (a parenthesis inside a string is not counted)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '',
                          'said %r' % said(out, 'FAIL') if said(out, 'FAIL') != ['FAIL  %s: built with no gate: '
                          'core/src/main/kotlin/wm/damage/core/util/SelftestTool.kt (ReplicaServer)' % gate] else ''] if n])
        tool_with('        val r = wm.damage.core.replica.ReplicaServer(1, "(t", { null }, { wm.damage.core.replica.ReplicaServer.Status() },\n'
                  '            reach = g)')
        code, out = run()
        case('...the same construction with a gate passes',
             [n for n in ['exit %d, not 0' % code if code else '', 'said %r' % said(out, 'FAIL') if said(out, 'FAIL') else ''] if n])
        os.remove(tool)

        source(real, T - 3600)
        tool_with('        val accept = "*/*"\n        Journal.rotateAtStart(p)')
        code, out = run()
        case('RF-7: a call after a "*/*" literal is seen (a comment opener inside a string opens no comment)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '', 'said %r' % said(out, 'FAIL') if not said(out, seen) else ''] if n])

        tool_with('        val accept = "any"\n        Journal.rotateAtStart(p)')
        code, out = run()
        case('...the same file without the literal is seen (the case above fails for the literal, not for the file)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '', 'said %r' % said(out, 'FAIL') if not said(out, seen) else ''] if n])

        tool_with('        val u = "http://x"; Journal.rotateAtStart(p)')
        code, out = run()
        case('RF-7: a call on one line after a "http://…" literal is seen (two slashes inside a string open no comment)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '', 'said %r' % said(out, 'FAIL') if not said(out, seen) else ''] if n])

        # build S1-1 (dec. D.3): a tool that opens the PC record is named
        opened = ('FAIL  AppHost.atProcessStart is called from the two PC starts (runShell, hostOnly) only: called from '
                  'core/src/main/kotlin/wm/damage/core/util/SelftestTool.kt (run), ')
        tool_with('        wm.damage.core.app.AppHost.atProcessStart(p, kotlinx.coroutines.GlobalScope, wm.damage.core.app.RecordAlerts.NONE, null)')
        code, out = run()
        case('S1-1: a tool that opens the PC record is a FAIL line naming it (exit 1)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '', 'said %r' % said(out, 'FAIL') if not said(out, opened) else ''] if n])
        os.remove(tool)

        # build S1-1 (P6): a tool that writes the local secret, or opens the web listener's access state, is named
        tool_with('        wm.damage.core.web.LocalSecret.ensure(p)')
        code, out = run()
        case('S1-1 P6: a tool that writes the local secret is a FAIL line naming it (exit 1)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '',
                          'said %r' % said(out, 'FAIL') if not said(out, 'FAIL  LocalSecret.ensure is called from the start\'s access state (and the device '
                          'commands\' client) only: called from core/src/main/kotlin/wm/damage/core/util/SelftestTool.kt (run), ') else ''] if n])
        tool_with('        wm.damage.core.web.WebAccess.atProcessStart(p) { }')
        code, out = run()
        case('S1-1 P6: a tool that opens the web access state (the device table) is a FAIL line naming it (exit 1)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '',
                          'said %r' % said(out, 'FAIL') if not said(out, 'FAIL  WebAccess.atProcessStart is called from the two PC starts (runShell, hostOnly) only: '
                          'called from core/src/main/kotlin/wm/damage/core/util/SelftestTool.kt (run), ') else ''] if n])
        # POP P6a (D206 point 5): a tool that makes the deck door (a second record listener writing into the data
        # directory) is named
        tool_with('        Main.deckParts(appNet, appHost, notices, p, { _, _ -> true }) { }')
        code, out = run()
        case('POP P6a: a tool that makes the deck door and its store is a FAIL line naming it (exit 1)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '',
                          'said %r' % said(out, 'FAIL') if not said(out, 'FAIL  Main.deckParts is called from the two PC starts (runShell, '
                          'hostOnly) only: called from core/src/main/kotlin/wm/damage/core/util/SelftestTool.kt (run), ') else ''] if n])
        tool_with('        val f = p.resolve(wm.damage.core.web.Devices.FILE)')
        code, out = run()
        case('S1-1 P6: a tool that names the device table\'s file is a FAIL line (exit 1)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '',
                          'said %r' % said(out, 'FAIL') if not said(out, 'FAIL  the device table (Devices.FILE) is named by') else ''] if n])
        os.remove(tool)

        # build S1-1, P3: the working copy closed with each stack is named
        svc_path = os.path.join(root, 'phone/src/main/kotlin/wm/damage/phone/ShellService.kt')
        svc_kept = open(svc_path, encoding='utf-8').read()
        anchor = '    private fun stopStack() {\n'
        assert svc_kept.count(anchor) == 1, anchor
        open(svc_path, 'w', encoding='utf-8').write(svc_kept.replace(anchor, anchor + '        closeWorkingCopy()\n'))
        code, out = run()
        case('S1-1 P3: a working copy closed with each stack is a FAIL line (exit 1)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '',
                          'said %r' % said(out, 'FAIL') if said(out, 'FAIL') != ['FAIL  ShellService keeps the working copy, its core '
                          'executor and its app lane for the service: built in onCreate, closed in onDestroy, neither in startStack nor in '
                          'stopStack (S1-1 P3): per stack: closeWorkingCopy('] else ''] if n])
        open(svc_path, 'w', encoding='utf-8').write(svc_kept)

        # build C1-P R1 §1: a first stack told what the pickup returned (null on a start loop's "the same again" path)
        step = 'startStack(Prefs(this).target, c1StepDown = lastRunEndedByError)'
        assert svc_kept.count(step) == 1, step
        open(svc_path, 'w', encoding='utf-8').write(svc_kept.replace(step, 'startStack(Prefs(this).target, c1StepDown = lastRun != null)'))
        code, out = run()
        case('C1-P R1 §1: a first stack stepped down on the pickup\'s answer, not the pending file, is a FAIL line (exit 1)',
             [n for n in ['exit %d, not 1' % code if code != 1 else '',
                          'said %r' % said(out, 'FAIL') if said(out, 'FAIL') != ['FAIL  ShellService.onCreate hands its first stack '
                          'c1StepDown = the pending record, read before the pickup (C1-P R1 §1): its startStack(…) is '
                          '(Prefs(this).target, c1StepDown = lastRun != null)'] else ''] if n])
        open(svc_path, 'w', encoding='utf-8').write(svc_kept)

        # 11. the token. The two dex files are D8's output for a stand-in BuildConfig (tools/fixtures/apk_wiring/: its
        #     source, a made-up token; one with the token empty); the PC's config is written here, never read from ~/.damage
        source(real, T - 3600)
        fixture = open(os.path.join(FIXTURES, 'BuildConfig.java'), encoding='utf-8').read()
        known = re.search(r'DAMAGE_TOKEN = "([^"]+)"', fixture).group(1)
        same, other, empty = (os.path.join(root, n) for n in ('same.json', 'other.json', 'empty.json'))
        json.dump({'token': known, 'contentPort': 7401}, open(same, 'w'))
        json.dump({'token': known[::-1]}, open(other, 'w'))
        json.dump({'contentPort': 7401}, open(empty, 'w'))
        for title, dex2, kw, want, code_want in (
                ('no BuildConfig in the APK, no flag: said, and it passes', None, {}, 'ok    no token: not for his phone', 0),
                ('an empty token, no flag: said, and it passes', 'BuildConfig-empty.dex', {}, 'ok    no token: not for his phone', 0),
                ('a token, no flag: present, not compared', 'BuildConfig-token.dex', {}, 'ok    token: present (compared', 0),
                ('--for-staging, the PC\'s token: present, matches', 'BuildConfig-token.dex', {'for_staging': True, 'config': same},
                 'ok    token: present, matches', 0),
                ('--for-staging, another token: differs, FAIL', 'BuildConfig-token.dex', {'for_staging': True, 'config': other},
                 'FAIL  token: present, differs', 1),
                ('--for-staging, an empty token: absent, FAIL', 'BuildConfig-empty.dex', {'for_staging': True, 'config': same},
                 'FAIL  token: absent', 1),
                ('--for-staging, no BuildConfig at all: absent, FAIL', None, {'for_staging': True, 'config': same}, 'FAIL  token: absent', 1),
                ('--for-staging, a PC config with no token: FAIL', 'BuildConfig-token.dex', {'for_staging': True, 'config': empty},
                 'FAIL  token: the PC\'s config', 1),
                ('--for-staging, no PC config: FAIL', 'BuildConfig-token.dex', {'for_staging': True, 'config': os.path.join(root, 'none.json')},
                 'FAIL  token: the PC\'s cannot be read', 1)):
            outputs(dex2=dex2)
            code, out = run(**kw)
            shown = [l for l in out if known in l or known[::-1] in l]
            case('token: ' + title,
                 [n for n in ['exit %d, not %d' % (code, code_want) if code != code_want else '',
                              'said %r' % [l for l in out if 'token' in l] if not said(out, want) else '',
                              'a token\'s value is in the output: %r' % shown if shown else ''] if n]
                 + ['said: ' + l for l in said(out, 'FAIL', 'NOT JUDGED') if 'token' not in l])
        with open(os.path.join(FIXTURES, 'BuildConfig-token.dex'), 'rb') as f:
            fields = build_config(f.read())
        case('token: D8\'s BuildConfig is read whole (the token, the server\'s host, a port, a boolean)',
             [] if fields and fields.get('DAMAGE_TOKEN') == known and fields.get('SERVER_HOST') == '192.0.2.1'
             and fields.get('CONTENT_PORT') == 7401 and fields.get('DEBUG') is False else ['read %r' % sorted(fields or {})])
        outputs()

        # the reader of Kotlin text itself: what must stay, what must be blanked, and nothing may move
        q3 = '"' * 3
        for title, text, kept, blanked in (
                ('a line comment and a block comment are blanked; a string that holds their openers is not',
                 'val a = "x // y /* z"  // gone1\nval b = 1 /* gone2\n gone3 */ + call()\n', ['"x // y /* z"', 'call()'], ['gone1', 'gone2', 'gone3']),
                ('an escaped quote does not end a string', 'val a = "x\\"// y"; call()  // gone\n', ['"x\\"// y"', 'call()'], ['gone']),
                ('a quote in a character literal opens no string', "val q = '\"'; call() // gone1\nval e = '\\''; more() /* gone2 */\n",
                 ['call()', 'more()'], ['gone1', 'gone2']),
                ('a raw string holds quotes, slashes and lines', 'val r = %s a "b" // c\n /* d */ %s; call() // gone\n' % (q3, q3),
                 ['a "b" // c', '/* d */', 'call()'], ['gone']),
                ('a template is code: a string inside it is a string, and the outer string goes on after it',
                 'val t = "a ${f("b // c")} // d"; call() // gone\n', ['"b // c"', '// d"', 'call()'], ['gone']),
                ('block comments nest', 'val n = 1 /* gone1 /* gone2 */ gone3 */ + call()\n', ['call()'], ['gone1', 'gone2', 'gone3']),
                ('a raw string whose text ends with a quote closes at the last three of the four (Fetchers.kt holds one)',
                 'val re = Regex(%s"(x)"%s); call() // gone\nval s = "kept // too"\n' % (q3, q3), ['call()', '"kept // too"'], ['gone']),
                ('braces inside a template belong to it: the template goes on after a lambda\'s closing brace',
                 'val t = "a ${f { 1 } + "x // y"} // d"; call() // gone\n', ['"x // y"', '// d"', 'call()'], ['gone']),
                ('a "…" string never passes a line end, whatever the line before left open',
                 'val a = "left open\nval b = call() // gone\n', ['call()'], ['gone']),
                ('a quote inside a comment opens no string', '// it said "hello\nval c = call() /* gone "x */ + more()\n', ['call()', 'more()'], ['hello', 'gone']),
                ('a template in a raw string is code too: a comment inside it is one',
                 'val t = %sa ${\n    f() // gone1\n} // kept%s; call() // gone2\n' % (q3, q3), ['// kept', 'call()'], ['gone1', 'gone2']),
                ('a name in backticks holds no string and no comment',
                 'fun `it says "x`() = call() // gone1\nfun `a // b`() = more() // gone2\nval s = "kept // too"\n',
                 ['`it says "x`', 'call()', '`a // b`', 'more()', '"kept // too"'], ['gone1', 'gone2']),
                ('a backtick left open never passes a line end',
                 'val a = `open\nval b = call() // gone\nfun `later`() = more()\n', ['call()', 'more()'], ['gone'])):
            open(scrap, 'w').write(text)
            got = kotlin_code(scrap)
            breaks = lambda t: [i for i, c in enumerate(t) if c == '\n']
            case('reading Kotlin: ' + title,
                 ['its length or a line break moved'][:len(got) != len(text) or breaks(got) != breaks(text)]
                 + ['%r was blanked' % k for k in kept if k not in got] + ['%r was kept' % b for b in blanked if b in got])
    finally:
        shutil.rmtree(root, ignore_errors=True)
    print('selftest: %d of %d' % (cases - missed, cases))
    print('not covered here: a real build\'s outputs (run the gate after %s), and a Kotlin text no compiler would take' % BUILD_TASK)
    return 1 if missed else 0


if __name__ == '__main__':
    a = sys.argv[1:]
    if a == ['--selftest']:
        sys.exit(selftest())
    staging = '--for-staging' in a
    a = [x for x in a if x != '--for-staging']
    config = PC_CONFIG
    if a[:1] == ['--config'] and len(a) == 2 and staging:
        config, a = a[1], []
    if a:
        sys.exit(__doc__)
    sys.exit(check(for_staging=staging, config=config))
