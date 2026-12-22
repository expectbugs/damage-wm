# The daily driver — G2 all day from the phone, fed by beardos

The default configuration (`DESIGN.md` §10.1 row 1 as read by `HANDOFF.md` §19, 2026-08-31): **the PHONE
SHELL drives, always; the PC is the DATA PROVIDER.** This file is the ops crib. **`aphone` has not resolved on
beardos since 2026-09-21 (DNS moved from Tailscale to the VPN): wherever a line below says `aphone`, use the
phone's Tailscale address (`tailscale status | grep aphone`).**

**As built.** `REPLAN.md` §14 rules the PC the owner of every window's state, with the phone keeping a working copy,
and PC-direct BLE a manual choice, never automatic: the service never drives by itself (`HANDOFF.md` §79). Reader,
Torrents, Files, the notices, Feed, Tmux, Music, Games and Settings run on a record on the PC with the phone's working
copy, and browser pages read them, Music's from its second half (the section below; `core/…/app/Windows.kt`,
`HANDOFF.md` §80, §84, §89, §97.5); each device's own store keeps only its view.

## The moving parts

| piece | job | kept alive by |
|---|---|---|
| **phone APK** (Target = glasses) | THE driver — owns the BLE radio and runs the shell; serves the seam :7402 (status probe + explicit dev claims) and the replica :7403 | foreground service + wakelock + Doze exemption + `BootReceiver` (reboot/update) |
| **beardos `damage` service** | data host: books, tmux, the window channel :7401 (Files · Torrents · Music · Feed · `bastion`, theme icons), the media endpoint :7404, the PC replica :7403, the setup page :7300 (`/setup` + `/damage-apk`, G2CC's URL and token kept); the bus alert watcher (the hub read every 10 s when `haUrl` is set), `damage.phone` once a minute, the nightly copy at `backupAt` into `backupDir`, and the reach gate on every listener; the windows' record (`record.json` + `oplog.jsonl`) and the web listener :7405; probes the phone's seam every 5 s for its status line and never drives on its own — PC-direct BLE only by hand (`drive=ble` / `drive=auto`, below); a busy port is retried every 5 s; the JVM exits on its first OutOfMemoryError and supervise-daemon restarts it (`-Xmx2g`), and a stop that hangs is ended with SIGKILL after 30 s (`retry`, §72) | OpenRC `/etc/init.d/damage` (supervise-daemon, `default` runlevel, `--no-preview`, `--transport auto` = the data host; after `postgresql-17` / `qdrant` / `qbittorrent`, `~/.local/bin` on PATH for the Ask lane's `claude`, `--enable-native-access` for the Postgres socket driver — 2026-09-10) |
| **beardos `qbittorrent` service** | the Torrents backend: `qbittorrent-nox` on Adam's own profile (`~/.config/qBittorrent`), Web API `127.0.0.1:8090` | OpenRC `qbittorrent` (Gentoo's script + `/etc/conf.d/qbittorrent`, `default` runlevel, 2026-09-10) |

**Who drives when** (automatic, event-driven, pacing not timeouts): APK up → the phone shell drives — home,
work, LTE; PC reachability decides how CAPABLE it is (live library, tmux, the record), never who drives, and
gestures and frames never leave the phone. PC unreachable → nothing changes on glass; content degrades to
the caches, staleness is said (`PC <age>`), the working copy catches up on reconnect (the latest input wins); the bus
alerts say "home unreachable" after the phone's set minutes. APK unreachable → **nothing takes the glasses by
itself**: the status line says "phone unreachable … PC-direct BLE is manual (drive=ble)". The phone's shelf answers
from its cache at once while the PC is out of reach. Reboot either machine → both restart themselves. **State:**
every window's shared state (the settings; Reader's places, bookmarks and rows; Torrents, Files, the notices, Feed,
Tmux; Music's queue, place, output and rows; Games' world, table and rows) is the PC's record; the phone sends its
changes as ops, queued while the PC is out of reach.

## One-time setup (for a re-pair or a fresh phone; done 2026-08-31)

(1) Sideload from the setup page; grant Bluetooth ×2 + notifications + the battery exemption. (2) Keep the
G2CC bridge app Disconnected (a second central). (3) Phone first light with NOTHING on beardos holding the
pair (`sudo rc-service damage stop`), flip Target → glasses. (4) `sudo rc-service damage start` → the log
says `data host up (auto: the phone drives; …)`. Keep the APK current with the PC (`REMINDER.md` says which build is
installed and staged).

## Music (2026-09-02, `MUSIC.md`) — the phone or the PC plays, the PC serves and holds the queue

| piece | job |
|---|---|
| **beardos `damage` service** | the LIBRARY: Postgres `g2cc` over the Unix socket (peer auth), Qdrant `g2cc_music`, the transcode cache (`~/.g2cc/media-cache` read in place as the Standard profile, `~/.damage/media-cache/<profile>/` for the rest), art + viz, the resolver lanes (`claude -p` for Ask, `audio/enrich/embed_query.py` on G2CC's venv), yt-dlp, enrichment; the **media endpoint :7404** (`GET /track/<id>?token=&profile=`, Range-capable) |
| **phone APK** | the PLAYER: ExoPlayer + a media session (bud taps: single = play/pause, double = next, triple = previous, from anywhere), catalog/art/viz/lyrics cached on disk, the next 3 tracks prefetched, hold-my-volume, boost, sleep, Spotify as the fallback |

**One-time phone grants:** open the app → `music access` on the strip → allow *Damage music*
notification access (Spotify's session and the OS volume-lowered notice ride on it). No RECORD_AUDIO is
asked, ever. Then Settings → Music → Output (Auto follows the buds; the speaker plays only when chosen).

**The PC as an output:** Output → **PC** moves the music to the PC at the same place (Output → a phone route
moves it back). The PC plays to PipeWire's default device until `musicPcDevice` in `~/.damage/config.json` names one,
in the player's own form `pipewire/<node name>` as `mpv --audio-device=help` lists it (the listing opens no device;
copy the quoted name). Any other form is refused at the next Play with the reason on the glasses, never played
elsewhere. `musicPcPlayer` is the player program (default `/usr/bin/mpv`). A service restart while the PC plays stops
it: "Play resumes at 2:13".

🔊 **Playing but silent? Check the phone's media volume first** — the 2026-09-02 report was the level at 8 %
with the whole chain working (`HANDOFF.md` §24.4). Now Playing shows the level HOT at or below 10 %, a start
that quiet raises a notice, and **scrolling on Now Playing IS the volume**. Damage never sets the system level.

**Checks owed on the phone** (`HANDOFF.md` §24.1, `MUSIC.md` §12): the first real hearing-limiter trigger
(every volume change and system notification is logged, so `MusicListener.rules` can be corrected from
evidence); the Spotify cold start; the Bluetooth lyric offset (Lyrics → scroll nudges ±50 ms per output); the
visualizer rate on glass; the buds' taps reaching the media3 session (it lives in the shell service, not a
`MediaSessionService` — check logcat first).

**The venv:** enrichment runs on G2CC's `/home/user/G2CC/audio/venv` until Damage owns one;
`audio/requirements-frozen.txt` is its `pip freeze` (224 pins). `--music-check` runs every read-only probe
against the real database and computes one viz blob. **Adaptive playlists (2026-09-10, `MUSIC.md` §9.8):**
the 25 rule-managed playlists refresh at service start, after a grab's enrichment and after a rescan (the
window's Rescan row); the log's `music-adaptive` lines say what moved; `--music-check` shows a refresh
without writing a row.

## Feed + comics (2026-09-09, `FEED.md`) — one engine, on the PC (since APK 0.70)

- **Nothing to configure for day one.** The service fetches the five sources (Reddit popular, Slashdot, xkcd,
  SMBC, the 8-Bit Theater archive) into `~/.damage/feed/` and serves the phone over the content port. Own
  sources: `feedSources` in `~/.damage/config.json` (copy `SourceCfg.DEFAULTS` and add; `kind: "rss"` + `url`
  [+ `"image": true` for a webcomic]); `feedUserAgent` is the one string every fetch carries. No credentials.
- **The phone never fetches for itself:** with the PC out of
  reach Feed shows what it last loaded under "PC unreachable since H:MM"; reads, flags, pins and places apply and go
  to the PC on its return; refresh, browse and anything not loaded say "PC not answering". The phone's old `feed/`
  folder in the app's files is no longer used (its size is in the service log once); deleting it is his.
- **Feed and Tmux are on the PC's record and have a page each** (`HANDOFF.md` §89): `/w/feed` on any
  approved browser; `/w/tmux` only on a browser at level full (at the desk a real terminal that never resizes his
  session; on a phone the colour text with the quick keys). Tmux alerts still pop on the glasses only.
- **Reddit is paced to one request a minute** (bursts get 429s): `reddit.com rate-limited · retry N s` on the
  lens; comments opened within a minute of the feed's own fetch wait out the pace and say so on the title
  (`FEED.md` §8.3 item 1 — the first polish item).
- **Slashdot comments come from the story page** (the rest by id through `ajax.pl`). A story showing `no
  comments yet` while the feed counts some came without its tree — not understood (`FEED.md` §8.2 item 3,
  grade S); note the time and the story.
- **Comics:** the bar under a strip (`next · prev · random · first · latest · menu`) — a notch up from the top
  lands on it, a tap presses; xkcd flips through its whole archive by number. `Settings → Feed → Comic
  levels` (16 / 8 / 4) is the byte knob for 8-Bit Theater.
- **Checks:** `bin/damage --feed-check` (offline fixtures); `bin/damage --feed-check live` (one paced fetch
  per configured source, read-only, a temp directory deleted after — about a minute).

## Ops crib

- `sudo rc-service damage start|stop|status` — the PC side. **Stop it before any `./gradlew :desktop:run` dev
  session** (one set of ports; `ble`/`remote` dev modes are a second central/driver); start it again after.
  A shell or `--host-only` start while another process holds the data directory exits **4** with
  one stderr line naming `~/.damage/instance.lock`; under the supervisor a refused start repeats every 5 s (one
  `damage.log` line per 5 s) for as long as the other process lives. The start banner prints `?token=…` and names
  `config.json`. With the service stopped, a dev `:desktop:run` on the real data directory is a start all the same:
  it renames the service's journal past 64 MiB and picks up the service's pending uncaught-error record.
  `qbittorrent` is the other Damage-side service; both in `default` (`rc-update show default`). **G2CC's
  server is RETIRED** (`HANDOFF.md` §44) — never start it by hand: it would take :7300 from the setup page
  and rewrite the adaptive playlists. ⚠ :7401 is a framed channel, not HTTP — an HTTP probe ends a session
  loudly (`frame length … out of range`); probe :7403 for liveness.
- Logs: `~/.damage/damage.log` (the service: the data host's narration; the watcher under the tag
  `bastion`, `damage.phone` under `presence`, refused connections under `reach`), `~/.damage/journal.jsonl` (the PC's
  flush journal while a PC stack drives; also the `reach` and `presence` notes), phone `adb logcat | grep ' damage/'`
  (the tags are `damage/<tag>`) + the on-phone status line.
  **On both hosts the journal is renamed at a process start once past 64 MiB** to
  `journal-YYYYMMDD-HHMMSS.jsonl` beside it, and the fresh live file starts with a `journal` note naming the archive;
  nothing is deleted. The phone serves the archives (`/journals`, and `/journal?…&name=` for one);
  `python3 tools/journal_pull.py --live` copies them and the live file to `~/.damage/phone-journal/` (it keeps no
  `journal-live-…` copy whose lines an archive there holds, and names the archive) and stops at a `/journals` 404.
  The phone also keeps its LOG for 10 days, one file a day with date and time on every line
  (`/logs` lists them, `/log?name=log-YYYYMMDD.txt` streams one; `python3 tools/journal_pull.py --logs` copies them;
  a day stops at 32 MiB with a line saying so). **Pull before an uninstall.** `journal_report.py` reads a pipe or
  `<(…)` alone or as `-` (refused among several, exit 2).
- **The phone's journal, no adb** (`HANDOFF.md` §32): `curl -s 'http://aphone:7403/journal?token=…&tail=2000000' | python3
  tools/journal_report.py -` (the lines in the last ~2 MB). **An APK before 0.61 reads the whole file into memory
  without `&tail=` and its process ends (`HANDOFF.md` §71): drop `&tail=` only on 0.61+.** It shows the ack curve by
  hour (with the connection parameters in force per hour: `105/4` is the slow set, `15/1` the fast) and radio path, CPU
  per flush, the cache's account, **time to first visible change per gesture** (the number a window is judged
  by), the `link`/`keeper` notes. The daily driver's real curve; the PC journal's is a manual PC stack's. It also
  prints the glasses' battery by state (lit, the shell's silent, rest, the firmware's Silent Mode) and a candidate
  block, "panel transfers against frames counted"; the notes list shows `wear`, `case`, `sid`, `rest`, `lowbatt`.
- **The phone's log, no adb** (§42): `curl -s 'http://aphone:7403/log?token=…&tail=400'` (the last
  400 of the 4,000 lines kept; without `&tail=`, all of them). The keeper's transitions (`start failed: …`, `link ended: …`) are also `keeper` journal notes.
- **The glasses show NOTHING and the temples do nothing** (`HANDOFF.md` §36): the firmware's Silent Mode is
  probably on; the shell handles it (a phone notice, frames stop, the lease is dropped, the page traffic stops)
  and the both-temple long-press wakes everything as a session REBUILD (§38: ~20 s of blank, then the
  keyframe). Not back within a minute (2026-09-09 15:06, §42.3 — cause not yet named): Target → SIM in the APK,
  then Target → glasses; temples dead: phone Bluetooth off, both-temple long-press ("Silent Mode Off"),
  Bluetooth on. Then read the journal's `silent`, `restart`, `keeper`, `event` notes and `/log`.
- **Global rows** (`HANDOFF.md` §40–§41, §66): `Page staging` (default `on` — with cached text on and a Damage build, the
  focused document's next strips go to the cache's reserve and a notch is one draw; `stage` notes say what was staged,
  proven or dropped; off for the A/B); `Slide frames` (default `auto`); `Cached text` (default `off` — on, it
  uploads fonts and icons in idle chunks (`atlas` notes) and ships text and icons on EVERY plane as cached
  draws; a refused cache write switches it off for the session; every flush line carries `cached`/`cacheMiss`;
  a face is uploaded with the characters it has drawn (`HANDOFF.md` §73) and gains the rest as they
  appear — a first-seen character is pixels for one flush, the `atlas` notes say "N face(s) gained glyphs", the
  flush line's `unpacked` counts what the host drew meanwhile — and the row also sets the layout metric, so
  switching it re-wraps every page);
  `Depth` moves everything, the selection bar one notch nearer, each app's `Depth` row (`global` by default)
  only that app's content (§41.2); `Slide fill` `auto` (default) blanks-then-fills a big strip only while the
  cache is off, `whole` never, `split` always (§41.9). The watchdog rebuilds a session quiet for ~22 s
  (`watchdog` notes); every session start writes a `build` note, every link edge a `link` note.
- **Drive the glasses from the PC** (`HANDOFF.md` §33): `python3 tools/glassdrive.py aphone TOKEN --pace 2.5
  double wait:3 snap:/tmp/a.png down down tap …` sends ring gestures through the phone's replica and saves
  both lenses at 1× — snap before every tap (§29.2: one step per snap near an irreversible row; never scroll
  in Music's root).
- **Phase 0 probes** (`HANDOFF.md` §49; dev only — the shell never sends them): `python3
  tools/glassdrive.py aphone TOKEN probe:NAME=VALUE`. `diag=show` (blanked the display on a5d1c31 until a rebuild, `HANDOFF.md` §54.8, and has not been run on the fork's build — not without Adam) puts the firmware's diagnostic line at the
  top-left of both lenses (`OK w…us p…us f13/20/27=…k`: flags, the last message's worker and copy time, free KiB
  per heap arena) — `diag=hide` removes it. `logger=on` streams the glasses' own log lines into the journal as
  `glasslog` notes (RAM-only on the glasses; re-sent after every session start; `logger=off` stops it) — read
  with `journal_report.py - --since … --glasslog`. On a Damage build (`FIRMWARE.md` §3/§4): `telemetry=read`,
  `cache=info`, `flags=clear|probe|0xNNNN`, `selftest=begin|end|step:HEX`, `cachesize=KiB` (op 5) and
  `selftest=live:HEX` (a vector's cache write to the live cache; `glassdrive.py selftest:FILE` drives a whole vector:
  its live writes drop the shell's atlas for the session and nothing presents during a step, so a quiet minute; it
  exits non-zero on a step that differs — read the status, not only the lines; `HANDOFF.md` §64.4, §65).
  Also `cache=miscount`, `wear=query` and `rest=on|off` (each his word only on glass), and on the SIM target
  only `sim=battery=N|charging=on|off|worn=yes|no|wearswitch=on|off|case=docked|out`. The new notes: `wear` (every
  sid-0x10 frame; op 7's answer; the READ's field 10 and field 14's presence), `case` (sid 0x81), `sid` (a service
  with no handler, once a session), `lowbatt` (where the low-battery notice went), `rest` and `power`.
  `phy=2m` asks the radio for 2M PHY (`link` notes carry the answer; `phy=1m` goes back; the fork's build offers 2M
  and the APK asks at every session start, `PHY after the link request: 2M/2M`). `telemetry=read` and
  `flags=probe|clear` answer only on a Damage firmware build (an upstream build ignores them and the `probe` note
  says so). The glasses' battery changes are `battery` notes (the report's battery section).
- **The text-rate probe** (0.86; `HANDOFF.md` §103.4): `probe:txbench=<list>` (`global`, `main`, …) plays six test
  programs on the glasses, about 35 s, and writes `txbench` notes and `motion` reports (tags 0x9…) to the journal.
  On his word each time: stage 5, Main in front and quiet, Main's `Scroll effect` not Scramble, the named list
  opened once in the session. Any input, notice or window ends the run, said.
- **The timed rest hour** (his word on glass): start below the gauge's top band (it reads 100 from raw 97
  up, `HANDOFF.md` §74 A3: an hour begun at 100 % reads low); note whether the pair is worn (with the lease released
  the stock head-up dashboard and the temples are stock's); rest from the host that owns the radio; `probe:rest=on`;
  one hour with no ring touch (any input ends it — the `power` notes show an early end); `probe:rest=off`; then
  `python3 tools/journal_report.py … --since <start>` and read the `rest` row (both figures; a rest under half an
  hour or 2 % prints `-`).
- **A BTSnoop capture** (the recipe verified from the stack's source, `captures/README.md`): Bluetooth off → Developer
  options → HCI snoop log = Enabled → ten seconds → Bluetooth on → the session → a full bug report with Bluetooth on;
  the zip must hold `btsnoop_hci.log`, not only `btsnooz_hci.log`. Mailed reports are read from the phone's Sent folder
  on beardos (`~/Mail/marzello.net/Sent`) when the inbox copy does not arrive.
- Remote tmux hosts ride one multiplexed ssh connection (`~/.damage/ssh-*` control sockets, 60 s persist) — a
  stale socket there is safe to delete.
- Views while headless: the phone screen or replica (`http://aphone:7403/?token=…`); the PC replica
  (`http://beardos:7403/…`) shows the data host's status, a live mirror only while a manual PC stack drives.
- **Deploying a new PC build:** `./gradlew :desktop:stageJar && sudo rc-service damage restart` — never touches
  the display (the PC claims nothing). The service runs the stable `~/.damage/damage.jar`; never replace the
  jar under a running instance. **When the lane protocol or the record changes, the PC deploy and the APK install
  are ONE sitting** — the section "Deploying APK 0.70" below.
- **Deploying a new APK:** bump versionCode/Name, `./gradlew :phone:stageApk` (it builds and stages the `release`
  variant; the debug type stays buildable) **in a tree that holds the gitignored `damage-secrets.properties`** — a
  worktree does not, and an APK built without it holds no token and cannot reach the PC (2026-12-14); `stageApk` runs
  `tools/check_apk_wiring.py --for-staging` first and stops unless the APK holds the PC's token; download from the setup page
  (`http://beardos:7300/setup` on the tailnet, `SetupServer.kt`), install over; `MY_PACKAGE_REPLACED` restarts
  the phone service by itself. Before any uninstall, pull the archives first (`python3 tools/journal_pull.py
  --live`).
- **The mutation runner** (`research/mutate_core.py`): `?? <file>.kt.mutate-orig` in `git status` = that file holds
  a mutant; any start of the runner puts it back and says so; `<file>.kt.mutate-left` is what the file held — look,
  then remove (none is written when the source already held the original's bytes). One run per tree: a second
  start, a `--check` included, is refused (exit 2) while one lives (`--selftest` beside a live run runs on its
  scratch root). Exit 143 / 129 = ended by SIGTERM / SIGHUP with the source put back; a signal that arrives as the
  list ends stops nothing and the report is printed; a stop before the first entry says so. 29 entries print
  `NO PIN (declared)`; a `NOT RUN` makes the run exit 1. **The wiring gate** (`tools/check_apk_wiring.py`, after
  `:phone:assembleRelease`, the staged variant): judged by content — an output older than the manifest that agrees with
  it is a `note` line; exit 2 only for a missing output or one that is older and differs.
- Tmux knobs: `~/.damage/config.json` (`tmuxHosts` — add slappy back when it is actually on — `tmuxQuickKeys`,
  `tmuxSnippets`, `tmuxWaitPatterns`); on-glass settings in Settings → Tmux. The wait alert works for ANY pane,
  a TAP on it opens the session's live view, a quiet host says so on EVERY level and in Main's row (§28–§30).
- **Hand-editing `config.json`** is safe (§28): an unreadable file (a stray comma) is left as it is and the
  service runs on defaults for that start with a loud log line; fix and restart. The bus watcher's keys default off
  (`haUrl` and `backupDir` empty; its section below). Every HOST-need window on the
  phone (Tmux, Files, Torrents, Reader content, Music, Feed) rides this service — :7401, plus :7404 for Music.
- "Scans forever" while the phone says Connected → the stale-ACL recovery is still **toggle phone Bluetooth**
  (the scan fails loudly and rides the ON edge back in).
- **The status cell says a STATE, never an error** (`DESIGN.md` §4.4, `HANDOFF.md` §69): `no link · silent ·
  rebuild · no lease · halted · fault · link slow · ok`, the first that holds, and it clears itself. Every error
  is a NOTICE with its whole text (tap or double-tap dismisses it; it then stays gone until that class of fault
  has been quiet for a minute); `fault` in the cell = a fault episode is open — read the notice, or the journal's
  `fault` / `error` notes if it could not be shown.
- **`link slow` in the status cell** (§47): the glasses moved the link to their idle parameters (105 ms /
  latency 4); the APK is re-asking for the fast set every 5 s per arm — the `link` notes count the re-asks.
  If it never clears, the firmware keeps winning: that is the ask to Babcock (gate the idle request on the
  lease). Global `Link` = `balanced` is the experiment for the ~50-minute rebuilds. **An `atlas` journal note `full`**: a face
  stayed pixels even after evicting what the window is not drawing — the cache is genuinely full (a latency
  condition: no box, no word in the cell).
- **The phone ↔ PC path** should be DIRECT (`tailscale ping aphone` → "via <ip:port>", ~30 ms). "via DERP"
  means the bypass is not in force (`sudo /etc/local.d/tailscale-bypass.start`, then `sudo rc-service
  tailscale restart`) or the phone's network blocks it; either way the windows still work, slower.
- **Torrents (`TORRENTS.md`):** qBittorrent's Web API at `http://127.0.0.1:8090` (loopback only;
  `LocalHostAuth=false` = no credentials in our path) and the TorrentLeech account from `~/.damage/config.json`
  (`torrentleechUser` / `torrentleechPass`; `qbtUrl`, and `qbtUser`/`qbtPass` only if localhost auth is ever
  turned back on). qBittorrent's own Web UI login is `admin` + `~/.config/qBittorrent/webui-credentials.txt`.
  Down, the window says `qBittorrent unreachable Ns`. ⚠ The GUI shares the profile: launching `qbittorrent`
  while the service runs hands over to it and exits — `sudo rc-service qbittorrent stop` first, or use the Web
  UI. The tracker cookie is `~/.damage/tl-cookies.json`; the announced set `~/.damage/torrents.json`.

## The bus watcher (APK 0.66, `HANDOFF.md` §79) — it reads the hub, never writes to it

- **Config keys** (`~/.damage/config.json`, read at start; a restart picks up a change; all off until set):
  `haUrl` (the hub's base URL, `http://<hub>:<port>`; empty = the watcher is off, said at start) · `haTokenFile` (the
  PATH of a file holding the hub's token, read once, trimmed, never logged — no token goes into `config.json`) ·
  `haRulesFile` (default `<dataDir>/bastion-rules.json`) · `haPollSec` (10) · `haSilentMin` (5: "hub not answering"
  after this many minutes) · `backupDir` (the nightly copy's folder; empty = off; it must already exist) ·
  `backupKeep` (14) · `backupAt` (`03:30`) · `reachOpen` (false; `true` turns the listeners' reach gate off — the way
  back if it ever refuses his own network; said at start).
- **The rule file** (`bastion-rules.json`, gitignored data, never under a tracked path; read once at start; a missing
  file = no rules, said; a bad rule refuses only itself and raises `watcher.rule.<id>`). With made-up ids:

  ```json
  {"rules": [
    {"id": "fresh-low", "entity": "sensor.fresh_tank", "kind": "below", "at": 20, "clearAt": 25, "forMin": 5,
     "text": "Fresh tank low", "repeatMin": 120},
    {"id": "fresh-change-away", "entity": "sensor.fresh_tank", "kind": "change", "at": 4, "forMin": 10,
     "when": {"entity": "damage.phone", "equals": "away"}, "text": "Fresh tank changed while away"},
    {"id": "level-quiet", "entity": "sensor.example_level", "kind": "unavailable", "forMin": 30,
     "text": "Level sensor not reporting", "severity": "urgent"}
  ]}
  ```

  Every rule: `id` (lower-case letters, digits, `_ . -`; not `watcher.…`), `entity`, `kind`, `text`, `forMin`,
  `repeatMin` (0 = said once), `severity` (`normal` · `urgent`: every 10 min until acknowledged, passes quiet hours),
  `note`, `when` (`{entity, equals | notEquals}`: a hub entity, or `damage.phone` = `home` / `away`). By kind: `above` /
  `below` take `at` and `clearAt` (the band); `equals` / `notEquals` take `value`; `unavailable` needs `forMin` above
  0; `change` takes `at` (the size of a change from the baseline taken at arming, in the entity's units — it fires at
  a difference of `at` OR MORE, so "more than 3" is `at: 4`; a sensor that reports in steps of 3 and flickers between
  two neighbouring steps needs `at` above one step, Adam's correction of 2026-11-18) and
  `direction` (`any`, the default · `up` · `down`). There is no kind `stale` and no option `withinMin`: a rule that
  names either is refused (said, `watcher.rule.<id>`). An edit applies at the next start; a severity edit from the
  alert's next episode. The token file alone is read again once a minute while it cannot be used or its token is
  refused.
- **The leak rules and `away`** ("tanks change by more than 3 % while I'm at work or away from the bus", his ask of
  2026-11-13): `change` rules with `"when": {"entity": "damage.phone", "equals": "away"}`; a rule that should fire only
  on a rise takes `"direction": "up"`. The connection path alone has read `away` on his days out since ruling R3.1
  (the PC's log: relayed, or direct to a public address, then `unknown -> away` after 15 min); at the bus it reads
  `home`. The live rule file holds the four `…change-away` rules (armed 2026-11-18). While `damage.phone` reads
  `unknown` (the phone's peer offline) a guarded rule has no reading: it neither raises, clears an alert nor drops
  its baseline.
- **Reading the state:** Settings → Bastion → `Watcher` on the glasses or the phone (the PC watcher's state line — a
  rule with no usable reading for `haSilentMin` says so there — or "home not answering · PC unreachable since H:MM");
  `grep -E ' (bastion|presence|reach): ' ~/.damage/damage.log`; the alerts themselves in `~/.damage/alerts.json`. The
  phone: `Position` (the location state, words only), `place` notes in its journal.
- **The glasses from the PC by hand** (his call, like every `glassdrive.py` line): set the phone's Target to Sim
  first (nothing warns when both want the radio); beardos's adapter is rfkill-blocked on purpose — unblock it for the
  session and block it again after; then `python3 tools/glassdrive.py localhost TOKEN probe:drive=ble` against the PC
  replica (:7403); back with `probe:drive=auto`. Each use is a `keeper` note and a log line.
- **The nightly copy:** into `backupDir` as `damage-YYYYMMDD-HHMMSS/` (state files only: `state.json`, `torrents.json`,
  `alerts.json`, the rules file, the feed's sources and binge lists, the pending uncaught record, `record.json` and
  `devices.json`); 14 kept; a failed run raises a notice on the glasses and phone. A restore is a manual copy back with the service stopped.
- **The phone:** channels "Bus alerts", "Bus alerts · urgent", "Home unreachable" (Android settings → Damage →
  notifications); the Acknowledge button on a bus alert; the app's "location" button (precise location, then "Allow
  all the time") turns on presence from the phone; `Presence · location` turns it off. Global `Quiet hours` (default
  off) holds normal bus alerts and releases them at the end.
- **Journal notes:** PC `reach` (a refused connection, once per source per minute) and `presence` (each change
  of `damage.phone` and which signal decided); phone `place`, `heap3` (free memory at four points of a start), `cue`,
  `slow`; a line marked `late` was written a second or more after its event. The PC also writes `devices`
  (an approve, deny, rename or revoke: who, what, its answer; the desk browser's own approval as `this PC's browser`),
  `usage` (`<device> web <window> open|leave <scope>`: a page taking or leaving a scope) and `program` (an op into the
  torrent client or the filesystem): `grep '"kind":"usage"' ~/.damage/journal.jsonl`.

## The record and the web pages (APK 0.67, cleaned up in 0.68; `HANDOFF.md` §80, §84)

- **The desk browser:** on the PC itself open `http://localhost:<webPort>/` (or `/w/reader`). It is approved at full
  by itself, no command needed, and listed as `this PC's browser`. Opened under the machine's name or a network address
  it waits for approval like any other browser. **Never put a proxy on the PC in front of the web port:** its requests
  arrive on loopback, and the self-approval could then reach a remote browser.
- **A phone or TV browser:** open the PC's name or its tailnet address with the `webPort` (a name the listener does not
  know as its own is answered 403: `webHosts`); the page shows a code. Approve it on the desk browser's Devices page
  (pick the row and a level: `view`, `control` or `full`), or from a terminal: `java -jar ~/.damage/damage.jar
  --devices` (the waiting codes with the address and tailnet name, the approved devices with their ids), then `…
  --approve CODE LEVEL`. Also `--deny CODE` (the page is told) and `--revoke ID` (its connections end, the page says it
  was removed). The commands ask the RUNNING service over loopback with `local.secret` and start nothing; exit 0 done,
  1 refused (the reason printed), 3 the service not reachable or no usable local secret. A page left open across a
  deploy reloads itself (no hand needed, the TV included); "PC not answering since 14:02" carries the day when it is
  not today.
- **A set-aside device file:** if `devices.json` cannot be read or decoded at a start, it is moved to
  `devices.json.bad-<ms>` (kept, never deleted), the log says so and the Devices page says when; every browser is then
  approved again (the desk browser approves itself at once; the others from it). Nothing waits on a restart. If the
  file cannot even be moved, that is said and the next approval writes a new table over it.
- **Config keys:** `webPort` (0 = off, said at start) · `webHosts` (names a page may use beyond `localhost`, this
  machine's own name and the arriving address — the tailnet's full name goes here). `Host` and `Origin` are checked on
  every request; a page opened under another name is refused 403.
- **Files in `~/.damage`:** `record.json` (the PC record: Reader's places, bookmarks, the book read most recently, the
  glasses rows; Torrents', Files', Feed's and Tmux's own rows; the notice record), `oplog.jsonl` (one line per op; set
  aside whole as `oplog-YYYYMMDD-HHMMSS.jsonl` at a start once past 64 MiB or holding a bad line, never deleted),
  `record.seq` (left by 0.67; no longer read or written), `reader-index.json` (a cache of each book's length, chapters
  and cover; deleting it costs one walk of the shelf at the next start), `devices.json` (the approved browsers),
  `local.secret` (mode 600; a file others could read is refused; no command rotates it — stop the service, remove it,
  start, and a new one is written). The nightly copy takes `record.json` and `devices.json` only. A `record.json` that
  does not read is kept as `.bad` (then `.bad.2`, …).
- **Health:** `/w/health`, where home's top line leads (the diagnosis below at level full); the worst line is also in
  the phone app's status line and notification, an alarm's tag in the glasses' link cell (`PC 4m`, `PC no`, `disk 98%`).
- **Reading the record's state:** the `record` line at each start in `damage.log` (`opened: epoch E (kept | new: why),
  seq S, N line(s) replayed past C, …`) and its journal note; `migrate` lines at the first start of a build that
  brings windows onto the record (0.68, 0.70: the rows written from their old records; a later start writes none);
  `web` lines (the local secret's state, the device count, the port); the Health page's diagnosis (epoch, seq,
  contracts, connections, the log's last 300 lines; level full); built-in alerts `record.log`, `record.save`,
  `record.replay` on the glasses and phone. A `record.log` alert (the log did not open at a start) clears by itself:
  the log is tried again on every pacing tick, and the pages and the phone get their snapshots once it opens. The
  service owns `record.json`: read it, never edit it by hand. Which input stands: the latest, by its time (an older
  input changes nothing and nothing is said).
- **The phone:** `workcopy/copy.json` and `workcopy/queue.jsonl` in the app's data directory; `workcopy` journal notes;
  a `queue.jsonl.bad-<ms>` beside them is a queue file that could not be read, moved aside and said. Against a PC on
  another build, Main's row for a window says "PC and phone on different builds for <window>" and that window waits:
  the PC deploy and the APK install go together.
- **A Files job that seems stuck:** any other Files action answers "busy — one operation at a time (<job> is running;
  no progress for N min)". A Stats is ended by the PC after 10 minutes with no progress, an upload whose body never
  began after 2 minutes, each said ("ended by the supervisor"), and the slot is free again. A paste, move, trash,
  restore, delete or rename is never ended by the PC: it is writing his files. If one shows no progress for long, look
  at the drive it writes to first (a stalled or unmounted data drive); stopping the service ends it, and a cut-off move
  across drives leaves at most a hidden `.damage-move-*.part` beside the destination, his original whole. An upload
  from a phone that left the network ends in about two minutes ("the connection was lost"). A trash row marked "not in
  the trash" is a trash cut off before its file arrived: Delete forever clears it. An upload never replaces a file: a
  taken name is placed as `name (1).ext`, and the page says the name it got.

## Deploying APK 0.70 (build S1-3, `HANDOFF.md` §89) — ONE sitting, with his install

The way a deploy that changes the lane protocol or the record is done (0.70's, 2026-11-18, `HANDOFF.md` §91, is the
worked example; a build that changes neither goes the ordinary way: stage both, restart the PC, he installs).

The PC is not restarted onto the new build until he is about to install the APK: marks made on the old phone after
the new PC's first start are not carried (a migration runs only at that start), and the old phone's converted
windows do not work against the new PC (its lane is ended `proto`). In order, at the PC, from the repository on the
new build's commit:

1. **Back up the running build** (the service still running it): the jar and the APK into `~/.damage/backup/`
   (`damage-<version>-<commit>.jar`, `damage-wm-<version>.apk`), and `record.json`, `oplog.jsonl` and `state.json`
   into `~/.damage/backup/pre-<new version>/`, each with `cp -p`.
2. **The PC:** `./gradlew :desktop:stageJar && sudo rc-service damage restart`. Read its first start: `grep -E '
   (record|migrate): ' ~/.damage/damage.log | tail` — the record opened with its epoch kept, the `migrate` lines
   naming the rows written, and none at any later start.
3. **The APK:** `./gradlew :phone:stageApk` (the `release` variant; versionCode and name already bumped), then **he installs** it from the
   setup page; `MY_PACKAGE_REPLACED` restarts the phone's service.
4. **Check:** the moved windows' state on the glasses as he left it, then their pages on the desk browser.

**The way back:** stop the service, put the backed-up jar back as `~/.damage/damage.jar` WITH the three files from
`pre-<version>/` (anything written after the deploy is lost; downgrades are not built), start it, and install the
backed-up APK (an older versionCode does not install over a newer one: it needs an uninstall first, which clears the
phone's working copy and queue — pull the phone's journal before, `python3 tools/journal_pull.py --live`).

## The firmware ladder and local input (C1 since 11-18; C2's phone half in APK 0.77, `HANDOFF.md` §91, §92)

- **The ladder's stage** is kept on the phone (`c1-stage` in its files) and armed at each session start: 0 nothing ·
  1 ZWRITE · 2 and the 256 KiB cache · 3 and ENGINE · 4 and BIND (local input; only on a build that reports
  DamageCaps bit 10 — on the C1 image a stored 4 arms stage 3's bytes) · 5 and EFFECTS (C3; only on a build that
  reports bit 11 — on the C2 image a stored 5 arms stage 4's) · 6 and text rows (C4; stage 5's flags, what it adds is
  the phone's: lists may be staged as text rows, `FIRMWARE.md` §8.9 — only on a build that reports bit 12; elsewhere a
  stored 6 arms 5) · 7 and PULSE (C4: the Global row `Pulse` may send swells of the display's level on the beat of the
  music playing on Damage's own player; off by default — only on a build that reports bit 13; elsewhere a stored 7 arms
  6). Set by hand only: the replica WebSocket's
  `{"t":"probe","name":"c1","value":"N"}`; it changes the STORED stage, and the next session start arms it (rest on,
  then off, starts one). A lens reset after an arming steps the stage down by itself and says so (`holdback`; a stored 4 to 7 stays
  stored, and what is armed goes to 3, then lower with each further reset within two minutes of a start): RIGHT's
  by its uptime, LEFT's by its link's end when the next start comes under 60 s after it. The glasses out of the phone's
  reach for longer cost nothing; the `keeper` note of that start says "an absence, not a restart" with the seconds.
- **The session's cache size** is the stored last one after an app install or restart; it rises to the
  stage's 256 KiB only at a start after about 103 s with no lease renewal — in daily use the first start after a
  night in the case.
- **Without a Claude session:** `python3 tools/ladder.py state` says what RIGHT reports now; `python3 tools/ladder.py
  4` (or `0`, `5`, `6`, `7`) stores the stage and starts a session so it arms — the display blanks for about two
  seconds; `0` with its session is `FORK.md` §7 step 7 before a flash. **`5`, `6` and `7` from stage 0** (RIGHT's newest
  flags in the phone's log are 0x4) keep the display dark for 105 s instead and say why first: a session started inside
  the old lease keeps stage 0's 160 KiB cache and binds no list, so nothing scrolls on the glasses. A touch of the ring
  ends that rest early. Where the log does not tell the stage the tool says so and rests 4 s. Read the start's `cache
  size:` note in the phone's journal: still 160 KiB means that the last renewal was under about 103 s old; the next
  start after a longer rest asks for 256. Stage 5
  (EFFECTS: the transitions, the ring list, the fast DRAW path) is stage 4's bytes plus one flag; 4 is the way back.
  Stage 6 sends exactly stage 5's bytes; 5 is its way back. Stage 7 is stage 6's bytes plus one flag; 6 is its way back.
- **Other probes** (same door): `local=state` (what is armed and why not), `local=rearm` (the Settings row `Local
  input`'s re-arm: lifts a hold-back, keeps the stored stage), `taps=phone|report|glasses` (also the
  Settings row, shown on a C2 build), `hold=on|off` and `motion=NAME` (test pictures; both refused while BIND is in
  force, stages 4 and 5),
  `flags=0xNNNN` (refuses a bit `FIRMWARE.md` does not define, and any ladder bit beyond the stage), `rest=on|off`.
- **After stage 4 is armed, read in the phone's journal:** `local` (reports, answers, what was not sent and why),
  `mainstage` (what was staged, its bytes, "not staged — why"), `snapback` (with its cause), `tapdrop`, `repair`,
  and the telemetry fields 35–39. `tools/journal_report.py` prints them. A `local` note "reported N steps against
  T M: above it, not a period sample" is a body counted above the T in force: N equal to an earlier T is ordinary
  (a body of the pans a switch to a smaller T retired); N = T + 1 is the case `FIRMWARE.md` §5.8 excludes.
- **The flash** is `FORK.md` §7, on his go per lens, never otherwise. Each image, the installed one and its rollback
  included, is kept in `fws/2.2.6.10-cfw-<pin8>/`; which is installed and the stage: `REMINDER.md`.

## What was verified vs what awaits glass

The §13 hardware pass ran 2026-08-31 (`HANDOFF.md` §13); the §19 re-shape (the phone drives, the PC never claims)
is test-pinned (`StandbyPolicyTest`). **Games (`HOLDEM.md`) needs nothing from ops** — no host, no provider, no
channel; its state is on the PC's record (`rec.games.…`: the table, the bankroll, the world, the characters and its
rows). ⚠ Its layouts and card art have never been seen on the glasses — only on the simulator at true 1×.

## Outside accounts

Damage uses these and nothing else: his TorrentLeech login (Torrents; credentials only in the gitignored
`~/.damage/config.json`), three keyless lyric services, YouTube via yt-dlp and the local `claude` CLI under his own
login (Music), the public sites Feed reads (no account), and his own Home Assistant hub, which the bus alert watcher
only reads.

## System changes made for this project

- Fonts: `/etc/portage/package.accept_keywords/damage-fonts` (`~amd64`, eight packages), 56 `media-fonts/*`; locked
  faces Clear Sans, Fira Sans, Alegreya, JetBrains Mono (`design/fonts.json`; `lint.py` checks coverage against them).
  `net-p2p/qbittorrent-5.1.4` USE `webui` (`/etc/portage/package.use/60-qbittorrent`), OpenRC `qbittorrent`.
- `/etc/init.d/damage` (§44.1): after `postgresql-17` / `qdrant` / `qbittorrent`, `~/.local/bin` on PATH,
  `--enable-native-access=ALL-UNNAMED`; since §72 `-XX:+ExitOnOutOfMemoryError -Xmx2g` (respawned after 5 s, no limit),
  `retry="SIGTERM/30/SIGKILL/5"`; the original is `~/.damage/backup/init.d-damage.pre-72` (never in `/etc/init.d`).
- `/etc/local.d/tailscale-bypass.start` (§47): Tailscale's marked traffic (fwmark 0x80000) via the LAN gateway (table
  100, pref 5200), not the VPN; after a change `sudo rc-service tailscale restart`. `~/damage-cfw` (`FORK.md` §10 and its
  remotes; `origin` = upstream, fetch only, never pushed to) is from `reference/g2flash` at `a5d1c31`, branch `damage`
  (then one per build: `c1`, `c2`, `c3`); its `g2_2.2.6.10.bin` links to `fws/2.2.6.10/e287…bin`. `~/.local/bin/yt-dlp` updates itself (`-U`).

## Running builds on this machine

On 2026-11-16 a build stage's test process allocated without bound and the PC stopped responding for five hours.
These rules followed. (Agents are Claude Opus at xhigh effort only: `CLAUDE.md`.)
- **Memory:** sessions run inside the cgroup `claude-work` (no swap; 16 GiB is a soft cap since 2026-12-02 — nothing
  new starts over it, what runs may finish — and the kernel's ceiling is 20 GiB); `cat /proc/self/cgroup` must say so
  before anything heavy starts (`/usr/local/bin/claude-cg-session` enters it). The cap is the backstop, not the rule.
- **A run with a guard disabled** (a pin watch, a mutation sweep, a fuzz case) goes ONE variant at a time, under
  `ulimit -v` in the command itself and an external bound; one ended by the limit, the bound or a signal is reported
  as "ran away", never as caught.
- **After any oddity a stage reports about the machine** (a file's time changed, swap in use, a slow run, a process
  ended with no reason): read `/var/log/kern.log` for `oom` before ruling anything.
- **Scratch, worktrees and briefs live under `private/`** (gitignored), never `/tmp` (wiped at boot); work in
  progress is committed at every stage boundary. Every JVM job goes through `private/tools/jvm`: the build lock
  has five slots (on measured memory), and whole-suite runs take at most two of them (Adam, 2026-12-22: "Yes two at
  a time is ok. However many is optimal, just don't run out of RAM and freeze the PC"; a whole core suite measured
  2.3 GiB that day, on the PC); `jvm alone` keeps the machine for the battery's desktop checks. A count is raised only
  on a measured figure.
- **Working ahead:** building and reviewing ahead on branches is wanted (Adam, 2026-11-19: "you should be working on
  whatever future work is safe to start working on regardless of C2"): while a build waits on him, the next planned
  work that does not depend on it starts. What goes onto his devices stays at most one build ahead of what he has
  used (`CLAUDE.md`).
- **His subscription is a budget, watched all the time.** Before a run: its size in percent of his week and what he
  will see or be able to do for it; "nothing he would notice" goes to him first. Both meters are read before and
  after every run and the change reported; a build over its budget says so and goes on (his word, 2026-11-17: no
  stop for budget). **The aim is the least usage per task, never a week that lasts** (Adam, 2026-11-24: "wasting
  time to stretch the usage until Monday is backwards … We want to both keep usage low AND get a lot done quickly,
  even if I run out of my allotment prior to Monday"): as many lanes run as the work's dependencies and the machine
  safely allow, each kept lean, and none is held back to pace the week. On his ask for a taper, lanes stop with their
  work committed, the records are written and the build is staged; work resumes on his word after the reset. The
  lead's own turns cost several times an Opus lane's: when the meter is tight, reading and editing go to a lane.
- **Usage is turns × context** (measured 2026-11-24: two thirds of the lanes' cost was re-reading their own context,
  a quarter re-writing it after a wait outlived the cache; the lead was a third to a half of everything). So the
  lead's window is capped (`autoCompactWindow`, `.claude/settings.local.json`; it stays at 375k) and
  `private/RESUME.md` is current before any long wait. Lanes are the project's agent types (`.claude/agents/`:
  `damage-builder`, `damage-reader`, `damage-packer`), which hold the standing lane rules. A builder gets a PACK
  (`private/packs/<stage>.md`, about 300 lines, every line cited), not a reading list, and a stage is cut so that its
  builder ends well under 400k tokens. Long runs go through `private/tools/gate` as ONE background job; a lane ends
  its turn only with a result, waiting for its own short chain inside its turn (`private/tools/waitdone`). The whole
  suite runs once, at the merge, as the lead's job, over every branch that is ready; a finished branch lands through
  `private/tools/land` (merge, rows, gate, `main`) as one job. The lead does not answer interim notices. Not used: a
  one-hour cache for lanes (measured: no net saving).
- **No session is woken, and none is left open** (Adam, 2026-11-29; measured that day: most whole-context re-writes
  after a session's start were sessions woken after their turn had ended, and foreground commands past five
  minutes). A lane is one turn: it waits inside it (`waitdone`), runs nothing in the foreground that can pass five
  minutes, and where it must stop it leaves a state file beside its report. The lead starts each lane as a background
  task of its own, never chained in front of a gate inside one job: a lane's last message must reach the lead when
  the lane ends (2026-12-14: a lane's "needs your ruling" sat unread for four hours behind a chained gate). What follows — a fix stage, a re-run,
  the result of a long job — goes to a FRESH lane with that file, never to the old session resumed. No lane leaves a
  background wait behind, and at its start and before a long wait the lead lists the other open sessions and says
  which are open (a session left open for twelve days once woke eight sub-sessions and used the rest of his credits
  in two minutes).
- **On his usage credits the cache lasts five minutes** (his week at 100 %): each return after a pause writes the
  lead's whole context again. The lead ends every turn with `private/RESUME.md` current; before stepping away from a
  long session he compacts it or starts a fresh one (`/compact`, `/clear`: his keystroke).
- **A lane's calls are batched, and no model waits in the build queue** (Adam, 2026-12-01). Independent tool calls
  go out together and a sequence of shell steps is one command. A builder runs the compile and the classes it needs,
  writes the gate's steps to its scratch and ends; the job that started it runs the stage's gate
  (`private/tools/stagegate`) and, on a red, the triage count, and a fresh lane takes the red. A run expected to pass
  about an hour (a whole mutation sweep, a count of a slow class, a long fuzz) is left as `runs.sh` in the lane's
  scratch for the same job, and a fresh lane takes its result. **A lane's context is not trimmed to save usage** (the
  same ruling: "context matters, I don't want to risk poorer results"): its fixed prompt stays whole, and a stage is
  not cut smaller for the meter's sake.
- **A review pass has a second reader only where a count says it finds things** (Adam, 2026-11-29): each reader's
  accepted findings over the last ten reviewed stages are counted first (counted 2026-12-01: in the two-reader passes
  the second reader alone raised 33 of 51 accepted findings — it stays).

## Rule detail (the long form of `CLAUDE.md`'s rules)

`CLAUDE.md` states each rule in short; this section holds each rule's full text, scope and reason, and binds as
written. Which gate a change gets (the lean path, the full path, the whole suite at a merge) is `CLAUDE.md`'s; the
notes below say what each step must show.

**Reading notes.** `FORK.md` holds the fork's protocol, decisions and the design of each firmware piece; its §5 phase
order no longer governs. `final_form.md` §0.3 sets the scope of the glasses' rulings. `IMPLEMENTATION.md`'s "Review
hardening" lists the load-bearing mechanisms; `README.md` lists the windows and their records. `CLAIMS.md` grades
every load-bearing claim V/M/C/I/S/U.

**Gates.**
- `tools/lint.py`: the repo run exits 0 and `--selftest` passes (the rules: `DESIGN.md` §9.2b); RO001: `core/…/bastion/`
  only reads the hub. The runtime rules (stereo pairs, the rect budget, fid order, the frame walls) are `core`'s
  `geom` package, checked on every emit (`GeometryTest`, `EmitRulesTest`).
- `design/render_shots.py`: read the numbers. Render at true 1× 640×480: a 2× view flatters delicate type.
- The battery's steps: `./gradlew :core:test` alone (a repeat answers FROM-CACHE: `:core:cleanTest :core:test
  --no-build-cache` for a rate) · `./gradlew :desktop:test` · `desktop --selfcheck` (the truth oracle on every
  settle, both contracts; more than once, twenty times for a rate) · `desktop --snapshot DIR` (look at the renders;
  run it, and any harness you suspect, more than once) · `--epub-check ~/books` · `--music-check` · `--games-check` ·
  `--feed-check` (`live` fetches the real sites once, read-only) · `--motion-check DIR` and `--local-check DIR` (ALL
  HOLD) · `--popover-check DIR` (its FAILED lines exactly the open set on file: `REPLAN.md`, Open, not ordered) · `tools/lint.py` ·
  `./gradlew :phone:assembleRelease` in its own gradle invocation, then `python3 tools/check_apk_wiring.py` (exit 0) ·
  `node --test 'core/src/test/js/*.test.mjs'` · the `--selftest` of `research/mutate_core.py`,
  `tools/journal_report.py`, `tools/journal_pull.py`, `tools/check_apk_wiring.py` and `tools/snapdiff.py` · after a
  card-art change `--card-render` · after a change to the local rules or a list's holder `LocalSequenceFuzzTest` at
  its three timings (the default, `LOCAL_FUZZ_TIMING=stage4`, `=stage5`). `REMINDER.md` carries the current counts.
- The battery between releases: `private/tools/battery TREE OUT TAG` (the lead's) runs the steps above on a clean tree
  as one machine job inside the capped group and writes one result file (`OUT/TAG-battery.txt`, a line a part, closing
  `RESULT green|red`); it does not start under 8 GiB available. The lead runs it on `main` at the close of a session
  that landed code on the full path.
- `tools/verify.py` for the installed fork image (`REMINDER.md` names it and its rollback in `fws/`) and any
  candidate (`python3 tools/verify.py`; before any flashing conversation also `python3 research/verify_cfw.py`,
  offline), run in a tree at the candidate's branch (a worktree; `~/damage-cfw`'s own checkout may sit on another):
  the pin, reproducibility with our clang, the Thumb-bit audit, the size guard, and the changed sites reviewed against
  `FORK.md` §3.1 (no new site on a boot-time path).
- A firmware fact: `python3 research/fwread.py dis|fn|word|refs|calls|strings`.
- Stop the `damage` service before any `:desktop:run` dev session; never rebuild the jar under a running instance.

**The full-path protocol, in full.**
1. Scope includes the failure envelope: the design pass answers `FORK.md` §3.8's six questions for every new piece
   of state, wait and guard BEFORE a line is written. A plan that lists only features gets only features; "be
   thorough" adds nothing a plan left out.
2. A build ends with a "Not built" list and the two instruments' numbers: the differential fuzz
   (`firmware/fuzz_vectors.py`) and the mutation sweep (`~/damage-cfw/tools/mutate.py`); on Damage's side
   `LocalSequenceFuzzTest` and the mutation list `research/mutations-c2.json` (run by `research/mutate_core.py`). A
   test written in the same pass as the code encodes the same model; the sweep says which guards a gate proves.
3. A fix sweeps its class, not its site: name the class (the v1 twin of a v2 op, the reader and the writer, both
   lenses, every second pass, every start gate) and list the sites checked.
4. A gate is measured on the thing it names; a pin is watched to fail on the unfixed tree: ask what observable would
   change if the feature were absent, and whether the gate reads it.
5. Two general review passes, then stop reading. Then: one focused read of any mechanism a review itself invented,
   one pass per defect class across the neighbourhood (a review's scope is the neighbourhood the diff touches, not
   the diff), the instruments, then hardware. The last pass is unreviewed by construction; only an instrument or the
   glass ends that regress.
6. Records short: one place per fact, pointers elsewhere; a review's record does not restate its diff. State (the
   installed image, what is deployed and staged, what is next, the counts) is in `REMINDER.md` and no other document
   (one pointer at most); at the close of every build, deploy or flash a search of the other documents for the old
   build's name comes back empty. A session's gate is the fast set and the classes its change touches; the full
   battery runs once at its end.
On the lean path: no mutation list, and a pin only where a defect was found; the one look at the real thing is a
browser or the glasses. A build over its planned size says so, with what the extra lines are for, and goes on (Adam,
2026-11-18: "Absolute size is irrelevant to me (within reason), as long as it has purpose and isn't just useless bloat
or abstractions that will never realistically be useful"). Size is reported; purpose is judged.

**Who it is for, and what is worth building.**
- Adam, 2026-11-23: not for sale and not for release; no money ("I don't even take donations"); not altered for
  anyone else's use. The repository is public "in case anyone is inspired by it and wishes to fork the repo and make
  it their own", and so that he can show "the kinds of things I can make in my spare time with no programming skills
  and a Claude Code subscription". Nothing is built, polished, worded or held back for an audience, and no concern is
  raised on an audience's behalf.
- His third sentence of 2026-11-17 in full: "It is important for the system to be robust and stable. I'm not too
  worried about security specifically, but stability and redundancy to improve stability and reliability is also
  worthwhile."
- Who uses it and how: one person, on several surfaces at once (the glasses, the phone, the PC, a kitchen TV that is
  always on, a voice box later), doing different things on different surfaces and one thing in one place: "whichever
  page I'm really on is the one I'm really on" — the latest real input wins; nothing is built to detect, report or
  arbitrate conflicts beyond that. Where it is going: LLM agents running constantly on real usage, updating what is
  shown, predicting needs and problems and acting on them; not built yet; its design is `final_form.md`.
- Robust means it keeps running or comes back by itself after what really happens: a process ends, the PC restarts,
  the network drops, a disk fills, a surface goes away. Worth building: state that survives an unclean stop,
  reconnect and catch-up without him, a surface that shows its last state with its age, a supervisor that ends a
  stuck job and says so, one plain health view, redundancy that keeps the core up. Outside the radio, render, input
  and flashing paths, a supervisor ending a stuck job is the "supervise externally" of the first absolute rule, not a
  timeout on a path.
- Security in proportion: private networks, one user: no further work on defence against outsiders beyond what
  stands (listeners gated by interface, the device approval as built). The limit that matters is on ACTORS — him, a
  display, an agent — for irreversible actions and bus actions. Not built: handling for phone and PC on different
  builds beyond saying so (they are deployed together), downgrades, both deploy orders, two tabs of one browser, any
  pairing or policy ceremony that blocks a thing he would use.

**Windows.** A new window is built once, glasses-first: a headless core with its glasses presenter, the other
interfaces' presenters added when those interfaces exist (Adam, 2026-11-29). His per-window verdicts first
(`EXPLOSION.md` §20), then build against `DamageWindow` (`core/…/shell/WindowContract.kt`; a core plus a glasses
presenter, `CONTRACT.md` §11) per `WINDOWS.md` (its precedents name the window to copy), reading the G2CC original
(`/home/user/G2CC/server/src/windows/`, read-only) for interaction facts only. Global keeps only `Notify · Damage`,
the one shared `Quiet hours` row and the APK-wide `Phone notifications` switch; the shell never gates an app's source
on a hidden field.

**From the whole-codebase reviews.**
- A rect a paint returns is a promise: size every band from the face's MEASURED ink (`ascent + descent`), never a
  line height or a constant; ink outside a declared damage rect is never sent and no check can see it. The truth
  oracle is a standing gate (`--selfcheck` on every settle; `OracleWalkTest`, a seeded walk at all four heights).
- The harness is part of the system under review: a wait decides on ONE evaluation, a scripted scene pins its seed, a
  sample compared to the glass is taken ON the loop (`Shell.sampleIdle`), a rate is measured twenty times, not three.
- Live-drive the real program before calling a round done: `tools/glassdrive.py` drives the phone's shell and
  snapshots the mirror; one step per snap in any window with an irreversible row.
- Never answer a refused image with more images: in Silent Mode every frame is refused; the shell sleeps with the
  glasses, drops the lease on purpose, and the page traffic sleeps with it (no keepalive or carrier refresh into an
  ended page, no release into a link that is gone). A lost ack is released by a later ack, never held for a msgId
  cycle.
- Never re-introduce nominal-only seam guessing in the compositor: a pixel simulation against the firmware model is
  the only judge of stereo output (`LensOracleTest`, `CompositorConvergenceTest`, `RollbackAndBatchCapTest`, `PlaneDamageSplitTest`).

**Shell tests on the stepped clock** (`core/src/test/kotlin/wm/damage/core/VirtualRig.kt`).
- A shell rig reads ONE clock, `RigTime`: `VirtualTime`, the test's scheduler, which moves only when the rig steps it
  or the body suspends in a `delay`, or `RealTime`, the system's clock and real threads. A new shell test is written in
  `virtualTest { … }`; its rig takes
  `vt: RigTime = RigTime.current()` and hands that clock to the shell, its transports and their event stamps, the
  model's wake loop and the window cores it builds (`io`, `persistence`, `recordExecutor`), so a wait of 30 s costs
  what its work costs.
- The waits: `until` evaluates, steps 4 ms and evaluates again until the condition holds or its bound on the rig's
  clock is past; `onLoop` reads once on the shell's loop (a throw inside comes back as itself; unanswered in 10,000 ms
  of the clock, it fails); `waitIdle` is `until` with each evaluation taken on the loop while the shell is idle apart from it (and its `beside`
  holds); a helper that
  waits by a `delay` of its own calls `checkRunning` before it samples the loop again. Never `advanceUntilIdle()`:
  with the shell's periodic jobs it returns at once or never. A wait looks once a step: a state that begins and ends
  inside one is never seen.
- Two guards end a stepped test that would never end. The first: a shell running without pause reads the clock without
  end at one virtual instant; past 1,000,000 reads there each further read throws, the rig's scopes end, and the
  running wait fails with "the shell is running without pause …" and a clause saying its own message is not built:
  what that message reads (a journal, a log) may have grown without bound in the spin. The second: a body suspended on
  something outside the rig's waits lets `runTest` run the shell's periodic work, and the clock runs on; at 4 h of it
  the test's job and the rig's scopes are cancelled and the test fails with "the stepped clock ran 4 h ahead …". Each
  limit is about 96 times the most a green test reaches (measured on the PC). A trip is a finding in the code under
  test or in the test, never a limit to raise.
- On real threads, each such test with a one-line comment saying why: by design, `LocalSequenceFuzzTest` and the
  classes with a socket, a real server or a real process (a race shows only on the shipped shell's thread pool); work
  on a second real thread the rig does not supply (`LensLinesTest`: Torrents' and Games' work on `Dispatchers`); a
  state that lasts no virtual time, until a hook it can await exists (`WindowListShellTest`'s two D6); a second
  coroutine that steps the clock, since a stepped wait may not run inside a task the scheduler runs
  (`OverlayCachedPaintTest`'s rig-rest tests); a test that times the loop or a handler, or bounds a loop of pumps
  (`MainLocalShellTest`'s BI); a test whose row is caught on real time only (`OracleWalkTest`'s contract-2 walk). A class that was not moved stays
  on real time as it is: the small ones (a move gains seconds) and the ones that compute (a stepped clock gains them
  nothing). Three product defaults still read the wall clock on a stepped rig (`listBind.changed`, `Persistence.put`'s
  stamp, `CfwTransportBase`'s `FlushDone`): a stepped test asserts on none of them.
- From the first stepped test in a JVM on, `kotlinx-coroutines-test` keeps every coroutine failure no handler took
  and fails the test running then, or the next one to start: such a red names the wrong test, and its suppressed
  trace names where the failure came from. A test that fails a coroutine on purpose takes its own out
  (`UncaughtRecordTest`). This shows only in a whole run, so a moved batch's gate is a whole run of the suite.
- Moving a test onto the stepped clock: a red there is counted twenty times on both trees before anything is read; an
  expected value never changes to make a moved test pass (a race the real threads usually won is cured by waiting for
  the state the test assumed); a mutation row caught on real time and not on the stepped clock, or left unjudged,
  sends its test back unless the rig can be made to judge it.
- A product class takes a clock or an executor only as a last parameter whose default is the old value (no production
  call site changes), and a class that takes one starts its loops after every field they read is set: a loop started
  first reads them at their defaults (`LocalTmuxProvider`, pinned by `TmuxProviderStartTest`).
- A comment-only change: `python3 tools/comment_only_diff.py BASE`, then compile, lint and `:desktop:test`
  (`NoticeActionsTest` reads main sources); a mutation row whose text runs through a changed comment is re-pointed
  (`mutate_core.py --check` names it).

**Topology** (`CONTRACT.md` §2). The PC owns every window's state and every interface connects to it; the phone keeps
a working copy, draws the glasses and carries on when the PC is out of reach. The phone APK drives (radio and shell);
the OpenRC `damage` service on beardos holds every window's state and serves the content, never driving the glasses by
itself. PC-direct BLE only by hand: the replica probe `drive=ble` (back with `drive=auto`), the PC shell's `Target`
row, `--transport ble`; `--transport remote` is the dev override.

**Clean-room** (decided 2026-08-20). Damage borrows protocol knowledge from `g2flash` / `faceclaw` freely (wire
formats, constants, mode semantics, the lease protocol, tuning values); it must not contain their code. Facts about a
wire protocol are not copyrightable; Babcock's implementation is GPL-3.0. The fork is its own GPL-3.0 repo
(`~/damage-cfw`); Damage stays clean-room and holds only the contract (`FIRMWARE.md`). Reading `reference/faceclaw` or
`reference/g2flash`: extract facts into our own words and implementation, never paste, cite the source file in a
comment. Why: the repository is public; keeping Babcock's GPL-3.0 code out keeps it Adam's own work under his own
terms, and keeping other people's work out of it is what a public repository owes them.
- A Reddit comment saying Damage would use "borrowed code from FaceClaw" is retracted; do not act on it.
- G2CC is Adam's own: borrow from it heavily.
- Never redistribute someone else's work, but the WINDOW that drives it may ship (Adam, 2026-09-02): distribution is
  the axis, not implementation. Universal Paperclips = fetch-not-vendor (the engine pulled at run time,
  SHA-256-pinned, never committed — G2CC `games/paperclips/fetch.mjs`; Damage generates the DOM from a list of element
  ids, not Lantz's markup). FF1 = the emulation posture (the user rips their own cartridge; only the bridge ships;
  ROM-derived output counts as the work — ship `gen_data.py`, gitignore `data/*.json`; check the vendored `reference/`
  disassembly's licence before republishing). Unconditionally out: Even's SDK, third-party fonts with unclear terms,
  any faceclaw/g2flash code.

**G2CC** (`/home/user/G2CC`) is a shipped system. Read it freely (the BLE reverse engineering, the pre-pivot
rasterizer, 20+ windows, render scripts — `overview.md` §10); never edit, refactor or fix anything in it. Its server is
retired: never start it by hand. Its phone app stays disabled: enabled, it takes the glasses' Bluetooth link. The
glasses run the CFW: G2CC's stock-firmware display path does not apply; stock 2.2.2.20 is gone and not in the public
archive.

**Permission and irreversibility.** "Investigating ≠ permission" is load-bearing here more than anywhere.
- Never flash firmware without explicit, in-the-moment authorization from Adam — not on momentum, not because a plan
  said so. Read the patch source before flashing it (g2flash has shipped one HardFault, `overview.md` §9).
- Always dry-run first, one lens at a time (`--lens left|right`; the ritual is `FORK.md` §7). `g2flash.py
  --stop-before heartbeat` (connect and discovery, nothing sent) and `--stop-before file_check` (notifications and the
  stock authentication, nothing stored) are safe at any time. `--stop-before flash` WRITES on the glasses (its begin
  step writes and removes a 4 KiB test file on the storage chip, formatting that filesystem if the test fails; its
  file check leaves `firmware/codec.bin` empty): run it only for the lens about to be flashed, directly before that
  lens's full flash. If the sitting ends after it, or a full flash is interrupted, finish a full flash of that lens
  (the installed image will do) before the glasses are restarted.
- Before any flash run on a lens on C3 or later (a rollback, a fix flash, the last dry-run rung) read that lens's heap
  figures first (`FORK.md` §7): the flash tool's storage test allocates from the heap the larger context uses.
- There is no way back to stock 2.2.2 (left 2026-08-30; no read-back path); the CFW is revertible to any archived
  version. State the reversibility picture before any flashing conversation.
- His, never done on momentum: installing an APK; pushing the fork; staging and deploying; any probe that changes the
  phone's or the glasses' state (the ladder's stage `c1=N`, `rest=on|off` — `tools/ladder.py` is his own tool for
  it); `tools/glassdrive.py` only when he has asked or is there to watch. A go for one of these is spent when it is
  used.
- He never restarts the glasses by hand (no button; he wears them all day and charges them at home): nothing may need
  a hand action after the overnight charge.

**Verify before execute.**
- Never guess a CFW display mode byte, rect encoding or batch layout — a guess draws garbage on the lens, silently.
  The mode contract: `g2flash/patches/zlib_glue.c`'s header (modes 3/5/6/7/8/9/10/11/12/13/14/15 and the high-bit
  "lenses differ" flag); `patches/texture_cache.c` for 12–15; `FIRMWARE.md` §3 for 16 (the self-test), §4 for 17–24,
  §5 for 25 (the deflated cache write) and 26 (motion control), §6.3 for 27 (lists and bindings), §7 and §12 for the
  effects' verbs, §8 for C4's text rows and Pulse.
- Never gate a feature on a capability token that could be dropped for space (a5d1c31 dropped `img576` and
  `compass10` from the 127-byte string; both features remain). Require only `SettingsMsg.REQUIRED_CAPS`; check
  `EVENCFW/<n>` for anything version-shaped; parse field 100's length as a real varint; field 104 trails it.
- The CFW path always sends `CompressMode = 0`, never nonzero — the mode byte in the data field is the compression
  signal (the evidence on values 1 and 2: `overview.md` §8).
- Never guess the BLE wire format from the vendor SDK or demo app. Sources, highest first: (1) Even's own protobuf
  schemas — the vendor `FileDescriptorProto`s embedded as base64 in `g2-kit/ble/gen/*_pb.ts` (pad before decoding);
  (2) `faceclaw/` + `g2flash/` source; (3) `/home/user/G2CC/docs/G2_BLE_PROTOCOL.md` (capture-derived; authoritative
  for stock 2.2.2); (4) `g2-kit-unofficial` `ble/*.ts` code; (5) `g2-kit-unofficial` `ble/docs/*.md` — DO NOT USE
  (wrong in ~8 places; contradicts its own code).
- Prose describes; code runs. Every significant error so far (the RLE value, the ~1000 B wall, the "single image
  container", the mode-8 rect cap) was documentation disagreeing with working code.
- Never guess firmware addresses: every address traces to openCFW's Ghidra corpus; cite it.
- Claude CLI flags, library APIs, tool flags: `--help` or the source, never memory.

**The simulator lies.** Every high-frame-rate claim we investigated traced to the EvenHub simulator (≈6 image
containers where hardware holds 4; no BLE bottleneck). Never cite a performance number without knowing whether it
came from hardware; keep `overview.md` §5's measured-vs-modeled labels. Its §5.2 `ms ≈ 60 + bytes/50` is PC-direct
and four hours of one session; the daily path is the phone's (the latency standards below). Price with
`CLAIMS.md`'s table (Measured on glass). The model's agreement with the firmware's C on the conformance vectors is about bytes and
pixels, never time: a step's time on the glasses is what RIGHT reports; the simulator's is modeled.

**Testing safety.** Anything touching the wire needs real glasses; mocks catch state-machine bugs only. Never trigger
real outbound side effects from tests — no BLE writes, no flashing, no audio. Verify bytes, not intentions: decode
what you actually sent. Disposable directories only; never pollute `/home/user/G2CC`.

**Forbidden patterns, with their reasons.**
- `f1=9` on the EvenHub channel (shutDown/exit).
- msgId over 255 (1-byte field; the glasses stop acking). Cycle it.
- Writing to `sid=0x80` (`dev_config`): one early session non-terminally disabled a pair. Stay on `sid=0x09`.
- Dithering of any kind: roughly halves compression; the 4-bit downsample looks better without it.
- Per-pixel or per-row scroll steps: cost is ack-dominated; scroll in coarse steps.
- One message per damaged region: batch a frame's damage into one mode-8 flush (the thesis).
- Interleaving multi-fragment messages on the characteristic (one reassembly buffer per `seq`).
- Strictly serial ack-gating where a sliding window exists (Faceclaw runs 3 in flight on the CFW path).
- Capping a mode-8 batch at ~1000 B: that wall is for layout/CREATE frames (`f1=0`/`f1=7`) only; `f1=3` image chunks
  run 4096 B. Keep CREATE/REBUILD under ~1000 B.
- Firmware patches that change image length without bumping the preamble length: the bootloader programs
  `preamble[0]&0xFFFFFF` bytes with no bounds check; past MRAM end is SWD-only recovery. Safety is that bump,
  `check_mainapp_fits_mram()` and the headroom `tools/verify.py` prints (`overview.md` §3: the CFW is enlarged).
- Re-sending an already-written flash block (no block index, no dedup; the offset double-advances).
- Hard-coded wire constants or firmware addresses without a source comment.

**Compositor discipline** (the specs: `DESIGN.md`, `FIRMWARE.md`, `overview.md`).
- The canvas is 640×480, not 576×288 (the EvenHub container). The safe area is fit-dependent: keep load-bearing UI
  centred; outer rows are bonus. Height is a setting: four TOP-aligned sizes 288/352/416/480, Global default 480,
  per-app `preferredHeight`; Adam's fit loses the bottom. The 64 columns of width headroom are the stereo-shift budget:
  full-640-wide spends depth on pixels.
- No off-panel scratch space. Overlays repaint the covered region with mode 3.
- The texture cache (modes 11–14 and the v1 record: `overview.md` §4; modes 17–24 and u16 records: `FIRMWARE.md` §4)
  is lease-scoped: 64 KiB on contract 1; on contract 2 op 5 sets 64..160 KiB, up to 256 KiB from C1 on (the session's
  size at ladder stage 2 and above, `FIRMWARE.md` §5.9). Freed on expiry, FB_RELEASE, a fresh acquire and mode 11;
  kept across a renewal (the atlas is written through the lease). READ IT BACK before drawing from a new upload: the
  ack precedes the decode, and the read-back shows the cache present with its size and flags, not that one write
  applied. Never emit mode 15 (the firmware's own font; no offline model predicts its pixels).
- One mode-8 flush per frame, capped at the fid budget: 5 mode-3 rects at the 3-deep pipeline (`Geometry.rectBudget`;
  the duplicate-fid ring is 16 deep, a collision silently skipped). `fid` in `[1,0xFFFE]`, +1 per delta; only mode 3
  burns one. A batch accepts sub-modes 3/6/9/13/14/15 (contract 2's list: `FIRMWARE.md` §4). The batch's count is one
  byte; the compositor gives out 254 and keeps one for the hint (`Compositor.subsLeft`). `CFW_RECT_MAX = 16` is
  diagnostic only.
- The carrier layout is an image container plus a full-screen dummy TEXT container (`content=" "`,
  `isEventCapture=true`); image-only layouts ack but never paint.
- Hold the framebuffer lease or lose the screen: sid 0x09 field 101 op 5, both arms, renew every 45 s against the
  firmware's 90,000-tick (87.9 s) expiry; it fails open. Exception: in Silent Mode the shell releases the lease on
  purpose and the wake rebuilds the session. `cfw_fb_lease_active()` also gates modes 12–15 (12–24 on a contract-2
  build; the later modes' gates: `FIRMWARE.md` §5.5, §6.3), long-press forwarding (events 9/10) and suppresses the
  stock quit dialog.
- A mode-3 delta requires a prior mode-6 keyframe. Never emit a delta against an unseeded shadow; the simulator raises
  any sticky flag it models (`f_reorder`, `f_skip`, `f_dup`; never the firmware's `f_snap_of`) as a hard error.
  Nothing sends mode-7 sub-2. v1 modes 3/6 stream into the shadow: a refused stream leaves the runs it wrote.
- Push a sacrificial warmup frame after container creation (the first burst is dropped); re-send it on the pacing tick
  like every other start gate.
- Endless scroll = mode 8 { mode 9 copy + mode 3 fill }, DETECTED: `CanvasShift.detect` compares the frame before and
  after a repaint. Never add a "shift by N" field to a window contract.
- Fixed cursor, panning content for lists. Anti-alias text across the 16 levels.
- There is no quit path (`DESIGN.md` §1.6): the WM runs always; the both-temple long-press → Silent Mode is the
  hardware escape.
- A long-press is UNATTRIBUTED: never build grammar on its source. `Sys_ItemEvent.EventSource` is absent for event
  types 9/10 (verified at instruction level on 2.2.6.10 and 2.2.4.34).
- Depth: horizontal offsets only, small, never different content per eye. Content far back; notifications, modals and
  popups FORWARD (Adam, 2026-08-17). Global `Depth` moves everything, the selection bar one notch nearer, a per-app
  `Depth` row only that app.
- The glasses play motion themselves (programs, mode 26; bound lists, mode 27: `FIRMWARE.md` §5–§8, §12;
  `IMPLEMENTATION.md`, "The phone's halves of C1–C4"). A program's bytes come only from the Motion DSL
  (`motion/Motion.kt`, written from the contract's text); a new program shape gets a conformance vector the fork
  fills, and a disagreement is a finding. Four instances on fixed slots: 0 the bound list, 1 the wrap, 2 a
  transition's out half or the notice, 3 the in half.
- The ladder (stages 0–7: the firmware ladder section above): the phone stores the stage and arms it at each session
  start; it changes only on his word.
- His rules for motion (`MOTION.md` §7 with its amendment): five tiers, each with None; one Scroll effect per app,
  never random; checkbox-random in the other tiers; a transition always plays in full at the tier's length — the
  length holds, frames give; what moves, moves together; the selected row comes forward in depth; he judges
  sequences, not single plays; a tier's options live in that tier's sub menu.

**Latency standards** (`WINDOWS.md` §6 binds every window and surface). The daily path is the phone's radio: ~70 ms
per flush plus ~120 ms per KB on 1M, the per-KB term about halved on LE 2M (`CLAIMS.md`, Measured on glass).
- A gesture is priced by its FIRST flush: its bytes plus one floor. Make it small (a mode-9 translation ~40 B, or a
  strip); the heavy fill follows. Measure with `tools/journal_report.py` and price against its WAIT column, not the
  ack; a list notch at 0.8 s is a defect.
- Where a list is bound on the glasses the notch does not wait for the phone: the glasses draw it at once and the
  phone's flush follows RIGHT's report, adopted by its rules (`FIRMWARE.md` §6.7, §7.11). The phone never draws over a
  local motion whose end it has not been told.
- Text and icons go through the texture cache when Global `Cached text` is on: every rasterizer is a `CachedText`
  recorder, every icon crosses `IconPaint.blit`; the journal says why a rect went to pixels (`cacheMiss`). Never
  repaint a whole list because one cell changed.
- Chrome never justifies its own flush (`DESIGN.md` §8.3).
- A live window may keep the link busy only while ACTIVE (Adam, 2026-09-05); inactive, park the poll.
- The phone's CPU is a term of its own: never wrap, parse or lay out what did not change; never network or disk on
  the loop; read the journal's split (`handlerMs`, `slidesMs`, `chromeMs`, `textMs`, `truthMs`, `compressMs`).
- Animation adapts to the link (`Slide frames`, default `auto`). A window never adds frames. The engine's tiers have
  their own length and frames (`Animations`); `Slide frames` and `Slide fill` drive what the phone still draws.
- Every new window ships with its latency profile measured through `tools/glassdrive.py`.

**Hardware and environment.**
- No power switch on the glasses; the case is the only power control and lives at home. At work the recovery is
  phone-side: "scanning forever" while the OS shows Connected is a stale ACL; toggle phone Bluetooth.
- Subscribe to RIGHT for async events (Left is silent; only RIGHT can send). Bulk pixels → LEFT, control + events →
  RIGHT (Faceclaw's split; runs daily; graded strong, not proven optimal).
- BLE: MTU 247, ~232 B per AA fragment; LE 2M on both arms since the fork's Phase 2 build (the phone asks at every
  session start; 1M on stock and a5d1c31). Measured: 7–13 KB/s end-to-end PC-direct (~10× under spec, cause unknown,
  `overview.md` §5.1); the phone path ~8 KB/s on 1M.
- Phone: Pixel 10a. PC: beardos (Gentoo, OpenRC, Portage). PC-direct BLE is hardware-proven (BlueZ 5.86 via
  `bluez-dbus` + `dbus-java`, both MIT: `desktop/BlueZLink.kt`). Flashing goes through `reference/g2flash/g2flash.py`
  PC-direct.

**Communication.** Adam's global rules (`~/.claude/CLAUDE.md`) apply. Distinguish measured from modeled every time, unasked. A time written
into a record is read from the clock, never estimated.


## Standing rules and traps (moved from `REMINDER.md`, 2026-12-14)

Moved from `REMINDER.md` at 3a67f734 ("Standing rules (pointers)"), unchanged but for its lead-in ("The rules are
`CLAUDE.md`'s. Not there:"); § numbers are `archive/HANDOFF.md`'s.

`handleMs` in the journal INCLUDES the assemble (§35.1); in a live walk never
scroll in Music's root, and the tmux pane's SECOND tap is the keys list (a third sends a key); the report's per-gesture
section judges every window (§42). **Not to be undone:** `IMPLEMENTATION.md` "Review hardening" (builds W's, S1-1's
and L1's lists included) and its cache's §73 list; `FORK.md` Phase 2's envelope (a)–(f); the phone's and the PC's own firmware
model is told the build's contract (§62.3 item 1); the atlas recovers from the lapse itself, never from a status string
(§64.2 item 3); op 5's success from op 5's OWN reply, never the sticky status register (§63.3 item 3); only statuses 2
and 3 answer a flag arming (§62.3 item 2); a mode-24 partial refresh only while the panel shows the whole previous frame
(§62.1); `make_vectors.py`'s `arm` takes the lease and arms DRAW2 BEFORE the keyframe (§63.4). §73's traps: a pin that
WAITS lets an unrelated cue do the mutated code's job — decide by frames; the desktop has no kerning; **a `--transport
sim` instance is NOT isolated** (the service's ports, the real qBittorrent, music database, tmux, files): beside the
live service only by §73's recipe. §79.8's: a wait on a side effect written under a lock does not order a value decided
after it. §80.9's: a judge's base carries the command behind its shelf hash; a clock-relative age is a declared live
cell. §89.6's: a judge's world is pinned whole — a scene that reaches a real provider reads the machine. **The repository is public:** nothing of his home (the hub's address, entity ids, rules, devices, positions) or
his shelf's titles in a tracked file (a Tailscale address is not such a detail — Adam, 2026-12-15: "it being public risks nothing"); tests use made-up ids such as `sensor.fresh_tank`. **Upstream** (§58, §67–§68, §74): **D1 stands, the fork stays on 2.2.6.10**;
**never update the R1 ring past 2.2.x while the glasses are on 2.2.6.10; never move `reference/g2flash` (a pull breaks
`verify_cfw.py`).**

### How to resume (moved from `REMINDER.md`, 2026-12-14, unchanged)

**`aphone` does not resolve on beardos: use the phone's Tailscale address (`tailscale status | grep aphone`). Every
`glassdrive.py` line drives or writes to his glasses through his phone: only when he asked or is there to watch. The
`curl` reads are read-only.** "Scanning forever" while the OS shows Connected: toggle the phone's Bluetooth. Gates:
`CLAUDE.md`; the ops crib, the watcher, the web listener and the drive lines: `DAILY.md`. Kept builds: `~/.damage/backup/`
(the jar and APK of each deploy since 0.62–0.63; the data files as they stood before 0.68's first start in `pre-068/`;
from the 0.70 sitting the 0.69 ones and `pre-070/`). **`private/RESUME.md` is the working handoff;** the briefs,
rulings and reports of every stage are in the gitignored `private/` folders (`build066` … `build085` — C2:
`build072/C2-decisions.md`, S1-4: `build078/`, K1: `build081/K1-spec.md`, S1-5: `build084/` —, `lean`, `c1-design`,
`c2-design`, `c3-design/C3-decisions.md`).

```
ps -C java -o pid,lstart,rss,args | grep damage.jar   # the service's JVM — never `pgrep -f 'java.*damage.jar'` (it matches your shell)
TOKEN=$(python3 -c "import json;print(json.load(open('/home/user/.damage/config.json'))['token'])")
curl -s "http://aphone:7403/journal?token=$TOKEN&tail=2000000" | python3 tools/journal_report.py -   # --since DATE, --glasslog; keep &tail=
python3 tools/journal_pull.py --live                  # the archives and the live file → ~/.damage/phone-journal/
grep -E ' (bastion|presence|reach|record|web|migrate): ' ~/.damage/damage.log | tail -40   # the watcher, presence, refusals, the record, the web listener, the migration
java -jar ~/.damage/damage.jar --devices              # approved browsers and waiting codes (asks the running service)
python3 firmware/fuzz_vectors.py OUT 40 25          # §64's fuzz; its header gives the C's and the simulator's steps
(cd ~/damage-cfw && python3 tools/mutate.py --list)   # the refusal guards and which gates prove them (the whole sweep ~12 min)
python3 research/perevent.py  ·  python3 research/flushdecomp.py   # packets per event (§54.4) · flush decompression (§68)
```
