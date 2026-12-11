# HANDOFF — the build record

Newest first. A fresh session starts at `REMINDER.md`; this file holds the decisions, lessons and
measured facts behind the current state. Precedence: `overview.md` on facts, `CLAUDE.md` on rules,
`DESIGN.md` on shell design; `IMPLEMENTATION.md` says what runs; `DAILY.md` is the ops crib.

| § | what |
|---|---|
| 42–44 | Journals read, page traffic asleep (§42) · Feed built (§43) · G2CC's server retired (§44) — 2026-09-07 → 09-10 |
| 37–41 | The latency plan (§37) · the Silent-Mode wake rebuild (§38) · the showdown line (§39) · the plan built (§40) · the cache on every plane + the depth ladder (§41) — 2026-09-05/06 |
| 31–36 | Canvas shift (§31) · the latency pass (§32) · live measurement from the PC (§33–§35) · the silent glasses (§36) — 2026-09-05 |
| 27–30 | Whole-codebase reviews with live walks; the truth oracle a standing gate — 2026-09-04/05 |
| 24–26 | Music (§24) · the 2026-09-03 review (§25) · Hold'em (§26) |
| 19–23 | **The topology contract (§19)** · §16 settled (§20) · Files (§21–§22) · Torrents + the keyboard (§23) — 2026-08-31 → 09-01 |
| 0–18 | Pre-flash era, install, first light, the launch-day arc — 2026-08-24 → 08-31; facts and traps only |

## 0–7. The pre-flash build era (2026-08-24/25) — compressed

Kotlin core/desktop/phone built against the byte-exact firmware model, five review rounds (~70
defects); `IMPLEMENTATION.md` (module map, "Review hardening": per-lens truth/shadow, session-epoch
sweeps, fid-wrap and msgId discipline, the lease as correctness) and the code are the record.
Adam's target: *"a fully working DamageWM that only needs me to flash the glasses firmware and
install the app and poof it works"* — with a pixel-perfect replica on PC and phone, never Even's
simulator. Achieved (the mirror-sim tee). G2CC (`/home/user/G2CC`) is read per `WINDOWS.md` (facts only, never edits);
its BLE docs remain wire-source #3.

## 8. The finishing build (2026-08-25) — decisions that still govern

1. The connect prelude is the CFW reference's single sid-0x01 app-launch (own implementation);
   G2CC's sid-0x80 `AuthSequence` is never used.
2. Arbitration, Adam (§8.1 d3+5): *"The default will be phone app + Home PC over internet to
   phone, if internet to phone is lost fall back to phone app only, if phone app is not up fall
   back to Home PC over BLE directly … Home PC is always the best case to constantly be trying
   for…"* The build read "best case" as "the PC SHELL drives"; corrected 2026-08-31 — best case =
   the PC AVAILABLE TO PROVIDE DATA. **§19 is the standing contract.**
3. Decision 6: a notification arriving while the wheel is open waits behind it; a shown box
   requeues unread. Extended 2026-09-01: the context menu and the keyboard defer the same way; an
   EMERGENCY cancels any of the three (§22, §23).
4. MIT dependencies are fine for PC-direct BLE (`bluez-dbus` + `dbus-java`); the clean-room rule is
   about GPL code.
5. Arbitration decides by ENGAGEMENT; capability refusal is the only terminal condition; everything
   else reconnects forever with pacing, never timeouts.

## 9. The first install plan (2026-08-30) ⛔ SUPERSEDED

Written against g2flash `877c8d9` and the archived 2.2.6.11 image; §10 replaced it. Its one lasting
artifact is the offline `verify_cfw.py` discipline.

## 10. The firmware install — DONE 2026-08-30

Stock 2.2.2 left the glasses 2026-08-30; it is not in the public archive. Every other version (the
CFW included) remains installable.

- **Installed:** g2flash `a5d1c31`'s own build (sha `d4054ab1…`), the image Faceclaw 0.6.1 ships
  (26 pinned patches), with the texture cache and a fix for a latent context-pointer defect in the
  older archived image. Both unrecoverable-failure classes (unbounded MRAM program, Thumb-bit
  interworking) checked clean; `research/verify_cfw.py` proves it reproducible offline — run it
  before any flashing conversation.
- 🔴 It reports `2.2.6.10`, indistinguishable from stock: detect the CFW by `EVENCFW/`, never the version.
- **The flasher was patched first** (Adam's call): `recover_session()` ran `authenticate()` before
  `_reset_seq()`, so a recovery magic ≥ 128 emitted a malformed varint (~a coin flip per recovery).
  One line moved; proven offline; reported upstream; never fired (zero resends).
- **Dry-run staircase** (`--stop-before heartbeat` → `file_check` → `flash`) ran clean first; it
  proved an unbonded Linux host connects and authenticates with no pairing prompt and the sid-0x80
  auth exchange works as captured.
- **The write:** both lenses, all six components, 4,339,457 B in 171 s per lens, zero resends, exit
  0; every END verify returned status 8 (UPDATING, in the OK set); OTA goodput ~25 KB/s PC-direct
  (`overview.md` §5.1).
- **Arm addresses (Adam's pair, serial 32):** left `D8:AE:E7:C1:FA:4D`, right `E4:87:77:65:CD:50`,
  both public. The `C4:…` addresses in `overview.md` §9.2 are a third-party user's.

**§10.13 The R1 ring updated the same day** to 2.2.6.0009 via `research/r1_dfu.py` (Nordic Secure
DFU; facts from SybilSight's MIT `r1Dfu.js`); zero retries. 🔴 The DFU cleared the ring↔glasses
BOND, which a re-flash would not restore; the Even app re-registered it (the `91-20` message) —
any future DFU on a paired device counts re-pairing as part of the cost, confirmed possible BEFORE
starting. The bootloader advertises `B210_DFU_<suffix+1>` at MAC+1 — match by UUID `0000fe59` + a
`DFU` substring, never a fixed name. The running ring version was never read back; the signed-image
acceptance is strong evidence, not a version read.

## 11. First light — 2026-08-30

The PC drove the glasses within an hour: scan → both arms → MTU 247 → prelude → capability gate
(`EVENCFW/16`) → carrier → lease → warmup → `driving via ble`. Closed on hardware: PC-direct BlueZ
first try; link-drop recovery (two unplanned LEFT drops, keeper resumed both); the
ring→glasses→`e0-01` event hop. **Measured:** CFW ack floor ≈ **50 ms** against the 176 ms stock
figure. (The next day's curve `ms ≈ 60 + bytes/50`, n=1,488, describes four hours of one PC-direct
session — price with §31.1 / §33.1.)

Three defects, all ours: (1) **the ack status enum** — `ImgResCmd` f8 is a per-operation STATUS
(4 = image success), not "non-zero = error"; the transport refused the glasses' own success ack;
the sim modeled success as an absent field; `AckStatusTest` pins both sides. (2) **The journal
write pileup** — a reopened-after-stop stream failed EVERY line; unrecoverable errors report once.
(3) **Input was unobservable** — no inbound gesture was logged; an input path you cannot observe is
a silent failure.

🔴 **Event semantics:** event 10 (`LONG_PRESS_RELEASE`) fires after almost every swipe; event 9 is
the actual long-press. `gesture_fwd.c`'s names describe hook sites. `DESIGN.md` §1.2's
bare-long-press no-op keeps stray 10s harmless.

## 12. The refinement wave — 2026-08-31, live deploys

The whole `archive/REFINEMENT.md` queue deployed while Adam wore the glasses (verdicts there; rules in
`DESIGN.md`): chrome depth inset, coarse scroll (5 lines/notch, acceleration off — later reversed
for the Reader, `archive/REFINEMENT.md` §3b), Reader folders/chapters/images/reset/descenders, per-app
height, the digital clock top-right (an analog/top-left attempt reversed), Settings as directories,
brightness + glasses battery on the wire, the 4× preview.

- **The eaten-gate class.** A single-send await in flight while the firmware tears down a PREVIOUS
  session's context is never answered — the capability query, then the carrier CREATE. Both re-ask
  on a 2 s pacing tick (`CfwTransportBase`); any gate that parks the same way gets the same
  treatment. The deeper cause (sessions ending without FB_RELEASE/mode-11 cleanup) is the standing
  argument for mode 11 in `stop()`, deliberately unadopted.
- **The switcher was inoperative from first light because of OUR source filter**: events 9/10
  arrive with `EventSource` ABSENT (source 0) and the ring-only check discarded them;
  `LongPressTest` passed because the harness supplied the source. Rule: **a test default that
  supplies what the wire omits is a model erring permissive — supply what the firmware sends.**

## 13. The APK mission (2026-08-31) — DONE

Adam: *"Make sure it can do everything the PC system can do, including connecting to the PC system
and using both, as well as falling back to phone-only and PC-only, just like in the design."* All
`DESIGN.md` §10 configurations run daily. Shipped: the seam heartbeat (a lost path hands back in
~20 s), the pocket-liveness trio (PARTIAL_WAKE_LOCK, battery-exemption ask, boot auto-start), scan
hardening (BT-off loud; re-issue under Android's 30-min downgrade), `./gradlew :phone:stageApk` →
`~/.damage/damage-wm.apk` → the `/setup` page's `/damage-apk` (G2CC's page then; Damage's own since §44).

**ONE CENTRAL AT A TIME.** Stop the `damage` service before any `:desktop:run` dev session
(`ble`/`remote` are a second central); G2CC's bridge stays Disconnected.
`le-connection-abort-by-local` on connect means another central holds an arm.

## 14. Tmux on glass — designed and built in one day (2026-08-31)

`TMUX.md` (scroll-up IS scrollback; typed text behind a confirm; multi-host over ssh). The GRID it
shipped was retired the same night — §18.

## 15. The daily driver prepped (2026-08-31) — `DAILY.md`

`--no-preview`; the staged `~/.damage/damage.jar` (`:desktop:stageJar`, temp + ATOMIC move — an
in-place truncation broke the running service's lazy class loads); OpenRC service **`damage`**
(supervise-daemon, default runlevel). Deploy = `stageJar` + `sudo rc-service damage restart`. Two
defects: a `polling` field declared after the init block racing it; a down ssh host serializing
every other host's status poll (parallel + skip-if-in-flight).

## 16. The session outlives the driver (2026-08-31) — zero-blink handovers

A WiFi→LTE edge cost two visible teardowns; Adam: *"the whole point of this hybrid adaptive system
is to stay connected."* The BLE session's lifetime is decoupled from the driver's (G2CC's
ConnectionManager did the same): `Shell.stop(stopTransport=false)` yields; `start()` ADOPTS a live
session (one wide flush); the seam server grants adoption, treats a driver's "stop" as claim
release, never ends the owner's session on driver loss. `HandoverTest` pins `preludeAcks == 1`
across claim → release → re-claim, silent driver loss and the WiFi edge. Mixed versions degrade to
tear-and-rebuild.

## 17. User typography + per-app depth (2026-08-31, late)

`core/text/Style.kt`'s `StyleTransform` rewrites every `FontSpec` at the rasterizer seam — chrome +
Main through the global transform (a recorded REVERSAL of §Type's fixed-system-face lock,
`DESIGN.md` §0/§Type), each window through its per-app transform (`styledText()`). Per-app depth
(revised §41.2). Two tmux fixes: a bottom-row AA bleed guard; a failed history capture no longer
strands `histLoading` (falls back to LIVE, loudly).

## 18. The tmux grid is retired — the FLOW view (2026-08-31, night)

Adam: *"The whole unpleasant way it looks is entirely because of the grid. Lets kill the grid
entirely."* Measured cause: `fitFor` compensated any Font-size change to exactly zero on a fixed
pitch. Built (`TMUX.md`): `FlowRender` + `Sgr.parseRuns` — panes captured `-J`, wrapped at content
width through the per-app transform, SGR as styled runs, rules as rules, tail anchoring;
`TermRender` survives ONLY for `#{alternate_on}` panes; history is the same flow over a frozen
capture; capture pacing 1 s (`tpace`, additive on the wire). Cost: column alignment survives only
for lines that fit unwrapped. The same night's deep-review build fixed keeper-restart loop
accumulation, a stale glyph-coverage cache, a reassembler malformed-fragment throw.

## 19. The arbitration correction + last-write-wins sync (2026-08-31, night)

Adam, correcting §8.1's reading: *"When I said the best path should always be home PC I meant
having it available to provide data to the apk so that DamageWM is fully functional with all its
apps."* The intent: *"the apk on the phone to be the primary driver, with the PC server pushing
data to it when available, with the ability to fall back to apk-only when PC unavailable, and in
the rare case the PC is available via BLE but the apk is not, the PC can drive the glasses
directly. … data that can differ between apk and PC should be automatically synced as soon as both
systems can communicate, with the most recent data having priority."* This restores `DESIGN.md`
§10.1 row 1 (transport=phone, shell=phone, content=PC); the build's inversion is retired.

### 19.1 The corrected contract

1. The phone shell is the PRIMARY driver, always, while the APK is up with Target=glasses.
2. The PC is the data provider (content host + sync); its reachability decides how CAPABLE the
   phone shell is, never who drives.
3. APK-only fallback when the PC is unreachable — cached content, staleness said (`DESIGN.md` §10.5).
4. PC-direct BLE only when the APK is not available (seam unreachable, or Target≠glasses); the PC
   hands the radio back when the APK returns.
5. State that can differ syncs automatically, most-recent wins (`EXPLOSION.md` §16.4).

### 19.2 Design (fixed — do not re-derive after a compaction)

All of it is code (`SyncTest`/`SubstrateTest`; `IMPLEMENTATION.md`).

- **Seam status probe (`RemoteTransport.kt`):** `Ctl(t="status", token)` on :7402 →
  `Ctl(t="status", ok=<wantsRadio>, connected=<driving>, detail)`, then close; no claim (`RemoteTransportServer.statusFor`).
  `SeamProbe.probe()` → `Unreachable` / `Reachable(wantsRadio, driving)`; an OLD server answers
  `busy "bad token"` → `wantsRadio=null`, treated as wants the radio. The probe's bounded
  connect/read is a liveness decision of the seam-heartbeat class, not a work-abandoning timeout.
- **Desktop standby (`Main.kt`):** `auto` builds no driving stack; probe the phone seam every 5 s;
  phone wants the radio (or unknown) → no PC stack (the lease fails open ≤90 s); phone absent or
  Target≠glasses for **2 consecutive probes** → start a plain `ble` DesktopStack. `--transport ble | remote | sim`
  stay explicit manual modes (`remote` keeps claim/adopt as the dev override).
- **Sync store (`Persistence.kt`):** schema v2 `{"__v":2, "records": {key:{"v":blob,"t":stampMs}}}`;
  a legacy file migrates with stamps = its mtime. `put()` re-stamps ONLY when the value changed
  (max(now, old+1), monotonic per key) — otherwise LWW degenerates to "whoever saved last wins
  everything". `tryApplyRemote(key, v, t)`: strictly-newer → store silently + save; equal value,
  different stamp → adopt the higher stamp silently; else refuse. Stamps compared after
  per-connection skew normalization (each handshake carries the sender's clock).
- **Sync wire (`core/sync/SyncNet.kt`):** on the CONTENT port; a connection sending
  `{"t":"sync","stamps":{…},"clock":…}` after the hello becomes the sync channel; the server
  (`SyncNet.serve`, `ContentHostServer(sync = SyncPeer)`) answers `syncok`; both sides live-push
  `syncrec`. The client (`RemoteSync`, phone) reconnects at 15 s pacing and re-handshakes every
  5 min. Synced: `shell.settings` + `window.<id>`; `shell.state` NEVER syncs. An old host closes on
  the unknown request — the client logs once and keeps its pacing.
- **Shell live-apply (`Shell.postSync`):** on the loop, freshen the key first (LWW compares against
  what the user sees), then `tryApplyRemote`; if accepted: settings → `applySettings`;
  `window.<id>` → `restoreState` (+ `syncLayout()` and repaint when focused with the wheel closed).
- **Hosts:** PC — ONE process-wide store (`~/.damage/state.json`); phone — `RemoteSync` joins
  `startStack`. A PC `sim` session shares the PC store by design; harnesses use scratch dirs.

### 19.3 Notes that outlived the build

All of §19.2 is CODE.

- An EQUAL value never reports "applied" whatever its stamp.
- The startup micro-race is CLOSED (2026-09-01, §22): `startLocked`'s tail posts a reconciliation
  pass (`SubstrateTest`); §22 added stamp-0 baselines, per-session `subReported`, per-item re-apply.
- **Ring battery: CLOSED (2026-08-31, Adam's call), probe reverted.** The stock sid-0x91 relay
  never fills RingRawData, the ring offers no standard Battery Service, its vendor link uses a
  custom checksum, Faceclaw does not read it anywhere — only the closed Even SDK does. The R cell
  stays blank (`CLAIMS.md`/`archive/CAPABILITIES.md`). Lesson: cost/benefit a cosmetic gauge at the FIRST
  finding; check the reference implementation first.

## 20. The general-contract session (2026-09-01) — §16 SETTLED, recorded, no code

- **`EXPLOSION.md` §16 rewritten with statuses + the build order:** 16.1/16.2 the deep-link verb
  (`open(target)`, opaque per-window targets, push-on-hand-off, never on preview); 16.3 per-window
  user config in the SYNCED store; 16.4 **Adam's top priority** — *"an always-active session that
  can be continued seamlessly from every device … 100%"* — per-item sub-records, the §19.3 closure,
  a per-window continuity test, content continuability before the first conversion; 16.5 the
  notification signature (source, coalesce key, body, target, urgency); 16.10 ONE generic window
  channel with multi-backend providers (switch only if actively playing, switchback deliberate,
  summary names the live backend); 16.11 the shared kit (fit-with-▸); 16.12 Title short-by-design
  + the NO-TRUNCATION wording (content vs handles); 16.13 scheduled work (LWW `fired` stamp —
  duplicate notification possible, missed fire never).
- 🔴 **B612 is NEVER a default — final.** Adam: *"It looks like shit, let it go."* Advocacy notes
  neutralized (`DESIGN.md` §Type ×3, `EXPLOSION.md` ×4); a curated font-library expansion stays
  option-only (`DESIGN.md` §Type).
- Main's focused lens icon goes band-height (56 px class), `DESIGN.md` §4.5b; the icon-quality pass
  moves to the front of the app wave; watch Main-resting ≤ 5 % ink.
- `WINDOWS.md` created.

## 21. The live refinery + Files chosen (2026-09-01, later)

`EXPLOSION.md` §20 (supersedes §18's counts): 🪓 axed Deliveries · Calendar · Timers (§16.13 with
it) · Search · Weather (phone app preferred; the §4.5 emergency promise rides the WEA/CMAS probe
alone) · Health (aria retired). ✅ Added: the TORRENTS window (his "Yes!"), Feed comic sources
(11.12), caller ID as a §16.5 source, the Info useful-stats steer, the Games 10b block
(cards/Minesweeper/Chip's clone; emulation gated on a ROM pace-screener; the Balatro seam —
LÖVE/Steamodded state-export beats screencap vision). The rejected pile is in §20; the wow order stands.

🔴 **Adam chose FILES first.** Binding: G2CC-like + the graphical wave; a locations root list; **tap
= context menu with Open first** (two taps to enter a folder, uniform for every entry); viewers for
text, PDF, images; the popup **floating** (a hole in the content, not a card); the This-folder row
at the wrap end; clipboard Copy/Cut → Paste-here; **lens thumbnail AND per-row file-type icons**;
PDF dual-mode, auto default; trash with Restore + permanent delete behind a double confirm; typed
rename/mkdir; Open-on-PC; EPUB→Reader hand-off; locations include the damagewm dir. **Theme
icons:** his XFCE Papirus-Dark set, grayscale, *"for everything in DamageWM that uses icons"* —
third-party assets, personal-lane only (rendered locally at runtime, never in the repo, APK assets
or a release; the drawn set is fallback + release path). His standing instruction: *"run a heavy
review … double check and verify it is really a problem … then for every confirmed issue, fix it.
Do those review-then-verify-then-fix steps until a full review passes with no more issues found at
all, in a loop."*

## 22. The overnight build: §16 machinery + FILES + the review loop (2026-09-01, overnight)

Autonomous; zero radio/glasses/phone interaction; G2CC untouched.

### 22.1 What was built (commits `b93d7e0` docs · `fa80bdf` substrate · `b715a18` Files · `8f0dfe2` review round 1)

- **State substrate (§16.4):** sub-records `window.<id>.<subKey>` with
  `saveSubState()/restoreSubState()`; tombstones = empty objects, only for keys the window has
  ever reported; merge-on-load (strictly-newer in-memory wins; an unreadable store keeps memory);
  the post-start reconciliation Run; `freshen` skips absent keys; `applySettings(persist=false)`.
  `SubstrateTest` continuity.
- **Window channel (§16.10):** `WinNet.kt` — `{"t":"win","win":…}` on the content port,
  `WinService` / `RemoteWin` (keeper reconnect, id-correlated request/response, raw-blob answers,
  `stateLine`). Push frames and multi-backend arbitration came with Music.
- **Deep links + notifications (§16.1/§16.5):** `open(target)`; `services.openWindow(id, target)` records the
  CALLER so back returns to it; the signature grew source/thread/appId/target/urgency.
- **MenuSurface (§16.11):** the floating context menu — 248 px hole at plane 0, under-content captured and
  restored, pan-window for long menus, detail capped at half-box via `fitEnd`; decision-6
  deferral; emergencies cancel and requeue. `Draw.kt` (`fit` marks cuts with ▸, `right`, `dynamic`
  — '?' for uncoverable glyphs, warned once); `Exec.kt` (stderr drained on a daemon thread).
- **Theme icons:** core `IconSource/IconNames/IconPaint/IconRaster`; desktop `ThemeIcons.kt`
  (xfconf detect, Inherits-chain BFS, rsvg-convert / magick, cache keyed by theme); phone
  `RemoteIcons.kt` (content-port `icon` op, Semaphore(4)). Main's lens icon ink re-measured
  9.0 %/4.8 %. A missing tool or theme degrades loudly to drawn.
- **FilesWindow (~1,150 lines) + `LocalFilesProvider` + `FilesNet`:** the §21 design whole —
  locations (Root/Home/Downloads/Books/damagewm/live mounts with capacity bars/Trash when
  non-empty), text viewer (UTF-8 boundary-safe chunked reads), image viewer (strip DocView), PDF
  (pdftotext/pdftoppm, auto by extractable-text ratio), clipboard (NOFOLLOW copies, copyTree
  rollback), trash/Restore/purge, rename/mkdir, Open-on-PC (xdg-open), `open("book:<id>")`.
  Deviations in `EXPLOSION.md` §5's banner (per-row thumbnails not shipped; `appSettings()` empty).

### 22.2 The review loop

Findings per round **79 → 20 → 28 → 9 → 3 → 3 → 2 → 0** (converged at round 8); every finding
verified before any fix; the battery green after every round.

- **Round 1** (`8f0dfe2`, ~55 fixed): the seam-start ordering race (the one flaky core test from
  launch night); timed notices; paced viewer/thumbnail retries (5 s); `parseAck` per-subfield
  tolerance; `restampMsgId` loud refusal on fixed-width; inflate refusing needsDictionary. Verified
  as DESIGNED: dual-live-shell LWW alternation (inherent to LWW).
- **Round 2** (`ead19a3`, `5d7ba5e`): a compositor defect — an unpaired seam strip's fallback
  painted black on the opposite lens OUTSIDE the repair area, silently (1,920 px in the probe;
  `L2ProbeTest`) — seam strips bounded to the scanned area. LWW: **stamp-0 baselines** (a virgin
  device cannot stamp defaults over the fleet); the settings re-encode echo closed; `subReported`
  per-session (a failed restore after a keeper restart cannot tombstone real data).
- **Round 3** (`d0a74aa`): content-channel liveness (keepAlive everywhere, the tmux subscription
  re-assert, the win host greeting); the cross-version law on every lane (in-band `err`, never a
  closed session); undisturbed-guards on every async completion (openPdf, four tmux `busy()`
  sites); per-item LWW re-apply; `restoreStateLive`; an emergency cancels the wheel.
- **Rounds 4–8:** round 4 (`10db318`) the pdfpage restore cancelled ITSELF and a freshen mid-window
  re-stamped BROWSE, closing the peer's PDF (`pendingOpenView`); round 5 (`119d6dc`) the R4
  mechanism un-applied on one path; round 6 (`b33253b`) the subscription keys to the TARGET not the
  level; round 7 (`d2945eb`) the wrong-file class's last doors; round 8 nothing real.

Left un-taken (latent, unreachable today): `LocalFilesProvider.list("")` lists the working
directory rather than refusing; Files `nameArmed` survives restoreState. Take with the next Files change.

### 22.3 State at hand-off

Battery: core 191 · desktop 9 · selfcheck 61 · snapshots 18 · epub 380/404 · lint 0 · APK 16/0.16
(observed installed later that day, `37cf9b0`). Reader writes transitional legacy offsets beside
sub-records — removable now that the installed APK is ≥ 0.16 (with it `restoreStateLive`'s map-authority and
`liveMapApply`). Limits recorded as designed: the
reset-progress picker matches by TITLE; a Settings double-tap revert applies its whole snapshot;
the "+N" badge counts already-read entries; the content-port pre-auth hello read has no time bound
(tailnet-only); no app-level ping on the win channel (bounded by keepAlive); the L2 seam repair
rides the next flush via `residual` under exact budget exhaustion.

## 23. Torrents + the keyboard (2026-09-01, evening) — `TORRENTS.md`, `DESIGN.md` §4.8

Adam's rule from here on: **no v1/v1.5 staging — complete and polished before the next app.**

- **qBittorrent's Web API was not compiled in.** `net-p2p/qbittorrent-5.1.4` rebuilt with `webui`
  (`/etc/portage/package.use/60-qbittorrent`); config: `WebUI\Enabled=true`, `Address=127.0.0.1`,
  `Port=8090` (8080 is Caddy), `LocalHostAuth=false`; `admin` + a random PBKDF2 (format verified
  in `src/base/utils/password.cpp`), plaintext in `~/.config/qBittorrent/webui-credentials.txt`
  (0600), unused. Verified: API 2.11.4, 38 torrents, loopback only, no auth from localhost. (The
  OpenRC `qbittorrent` service since §44.)
- **TorrentLeech probed live, read-only, one login** (`TORRENTS.md` §2). ⚠ The profile page shows
  the passkey and e-mail in plain text; the dump was deleted; the adapter reads five stats.
  Credentials only in `~/.damage/config.json`.
- **Verdicts** (`TORRENTS.md`, `DESIGN.md` §4.8, `WINDOWS.md` §1): TorrentLeech only; browse and
  search; delete keep-files behind one confirm, with-data behind two; done = the finished edge,
  announced for every torrent, toggles in Settings → Torrents; no magnet/URL typing, no Files
  hand-off, no categories, no shelf glue, **no RSS ever**; `~/Downloads`; 2 s / 15 s polling; Stats
  + a seeding-under-a-week list. Keyboard: row-then-key, stay in the row after typing, QWERTY + an
  abc option, no history row, the draft kept on cancel, outlines — *"an image of an actual keyboard
  wireframe-style where I can move the highlight to select the key."* **Each app's notification
  toggles live in its own Settings category, never Global.**
- **Built:** `KeyboardSurface` + shell wiring (`openKeyboard`, planes, depth rail, cancels with the
  draft kept, replica commit), Settings → Global → Keyboard, Tmux "Type…", Files rename/new-folder;
  `QbtClient` (API 2.11, keys read from source), `TorrentLeech` (+ a stdlib `Html` reader; every
  parse refuses drift loudly), `LocalTorrentsProvider` (poll loop, event diff, persisted announced
  set, epoch + sequence), `TorrentsNet` (version-cursor snapshots, event replay), `TorrentsWindow`
  (five levels, three menus, two documents, six filters, speed history), `ScriptedTorrents`,
  `IconKind.TORRENTS`, the Files `path:` deep link. The unused Global notify rows (SMS/Mail/Music)
  are gone.
- **Harness catch:** the transfers cursor was a bare index into a LIVE list; it follows its row's
  identity (hash, or the menu row).
- **Measured (selfcheck):** transfers list 9.0 % ink, details 6.4 %, the open keyboard 9–11 %.
  Battery: core 220 · desktop 9 · selfcheck 89 · snapshots 26 · lint 0; APK 18/0.18.

### 23.1 The review loop — round 1 (2026-09-01, night)

Five reviewers, ~55 findings, all re-verified; fixed: the provider listener leaked on every desktop
stack swap (a stopped shell's queue fed one snapshot per poll for the life of the service →
`TorrentsWindow.detach()` from `DesktopStack.stop()`); the tracker's NFO landmark matched a
commented-out template (comments stripped first; a row without `fid`/`name` refused loudly; `+`
not decoded as a space; HTML on the JSON endpoint = a refused session); the announced stamp kept
across a removal (a qBittorrent restart would have announced all 38 finishes), "done" keyed on the
completion stamp, a host restart replays its log to a phone connected before, `truncated` when the
ring no longer reaches back; the categories list called the provider from a paint (a blocking
channel request on the phone's loop → static table); `restoreStateLive` reloads the open document;
the unrecoverable delete at index 2 behind a spacer; live keys wrap onto a second row up to twelve,
more refused loudly (Tmux's fourteen defaults silently lost Tab and q); uncovered glyphs display as
`?` per UTF-16 unit; a shell stop / keeper restart / window commit drops the keyboard with the
draft handed back; a refused qBittorrent login latches (five failures ban the address an hour);
`Fmt` locale-fixed; the cookie jar 0600; `Max-Age=0` deletes a cookie; `.kotlin/` untracked.
Exemption: a replica-typed line searches without a confirm (read-only). Pins:
`TorrentsTest` ×4, `KeyboardTest` ×18.

### 23.2 Round 2 — the round-1 fix diff, fresh eyes (2026-09-01, late)

Over `28997a8..73fdf81`. Two HIGH: **the listing fetched every page of a category while the cursor
rested on row 0** (the panning list wraps its tail rows above the cursor, so the Loading row's
paint-time demand re-fired on every repaint — paging follows the CURSOR now; the row list cached);
**a restored transfers cursor was steered by a stale details hash** (`cursorHash`, one-shot). Also:
a live-synced record reloads only while focused; the `tl:` deep link enters a clean listing; MenuSurface sanitizes with its own rasterizer;
the keyboard's pan bound accounts for the shifted text; a too-long live row is refused BEFORE the
surface opens; `pollOnce` serialized; a maintenance page reported, re-logins paced to one a minute.
Accepted: one "remote" focus key per channel; the keyboard's 576 px key field assumes the
full-width content area. Battery: core 219 · selfcheck 89.

### 23.3 Round 3 — the round-2 fix diff (2026-09-01, late)

Over `73fdf81..4f5e6e0`. One HIGH: **a listing whose only content row was the loading row could
never re-demand its page** (the list kit paints the cursor row through the lens, never the row
painter) — the demand runs from the window's `view()` on the loop and from the paced retry, never
unfocused (a switcher preview must never issue a tracker request). Also: a keeper's same-instance
restart registered the listener again (idempotent now); a pending cursor resolves against the
snapshot at hand; logins paced to one a minute on every branch, a refused login latches for the
process; a zero-result search says `no results`; the pan start never splits a surrogate pair. Battery: core 220 · selfcheck 89.

### 23.4 Round 4 — the round-3 fix diff; the loop's last round for now (2026-09-01, late)

Over `4f5e6e0..980d832`. Adam: *"this is the last review for now."* Fixed: the tracker's empty-jar
login path was the one unpaced way in (pacing lives in `login()`); the refusal latch fired on ANY
200 HTML answer (a maintenance page would have latched a healthy account) — only on the login form
now; a save before the first snapshot outranked the saved cursor index; a restored listing cursor
beyond page 1 never fetched its page; the phone rasterizer's coverage check iterated UTF-16 units
(every emoji counted uncovered) — code points now. **Accepted:** the status bar's op word has no
owner (a window's "idle" on a live apply can blank another's op word — a shell-side owner is a
later item); one "remote" focus key per channel; the 576 px key field.

Battery: core 221 · desktop 9 · selfcheck 89 · snapshots 26 · lint 0; APK 18/0.18. Rounds 1–4:
~55 · ~30 · ~15 · ~14; round 4 still found real defects in round 3's fixes — a PAUSED loop; resume
from the round-4 diff `980d832..390a25c` (then `..HEAD`). Next steps superseded by §24.

## 24. Music — designed, built and reviewed (2026-09-02)

Verdicts in `MUSIC.md` §1 (29 rows); facts verified read-only (§2: G2CC's music system taken over
whole — Postgres `g2cc`, Qdrant, the 8.1 GB cache, the enrichment package, yt-dlp; the phone plays,
the PC serves); the plan `MUSIC.md` §5–§13 (the `MusicLibrary`/`MusicPlayer` contracts, `mediaPort` 7404). Reversals: volume adjustable and synced; the phone
speaker an allowed output; every window works at all four heights (`WINDOWS.md` §1); the APK stops
posting errors to the phone (Global toggle, off). Run with Adam's go: `REINDEX DATABASE g2cc` +
`ALTER DATABASE g2cc REFRESH COLLATION VERSION` (2.42 → 2.43; other databases untouched).

### 24.1 The build (2026-09-01/02, overnight, autonomous — six commits, the battery green at each)

| milestone | commit | what landed |
|---|---|---|
| M1 host | `36343dc` | `MusicModel`, the `Db` seam + `PgDb` (pgjdbc 42.7.13 over the Unix socket via junixsocket 2.11.1, peer auth), `MusicDb` (+ the additive `lyrics.source/track_id` migration in `damage_schema`), `Qdrant`, `MediaCache` + transcoder, `MediaServer` (:7404, Range), `Art`, `LibraryScan`, `LocalMusicLibrary`, `MusicNet`, the `WinNet` PUSH slice |
| M2 window | `2acf432` | `MusicWindow` (four heights), `QueueEngine`, `PlayerCore` + `SimMusicPlayer` + `MirrorMusicPlayer`, `LyricsSync`; `ScriptedMusic`, scenes 30–37; six delegated leaf modules (Resolver + ClaudeOneShot + EmbedQuery, LyricsFetch, YouTube, Viz, `audio/` + viz.py + Enrich, MusicListener + SpotifyRemote) |
| M3 shell | `fc2fa99` | `Mode.EXCLUSIVE` (`DESIGN.md` §4.9) + Music Mode's per-height stack; `MusicModeTest`; scenes 38–39 |
| M4 APK | `67d65b8` | `AndroidMusicPlayer` (ExoPlayer + media3 1.5.1 over a ForwardingPlayer), `TrackCache`, `Prefs.mediaPort`, the Global **Phone notifications** switch, the `music access` grant; APK 0.19 (→ 0.23 through §25) |
| M5 host features | `72cae3d` | the lyric-sources choice on the host (a source FAULT throws, a MISS stands until the sources widen), `Enrich` + `LyricsFetch` wired, `musicAudioDir` |
| M6 docs | `178603f` | records, `IMPLEMENTATION.md`, `DAILY.md`, `REMINDER.md`, `WINDOWS.md`; jar + APK staged |

Battery at M5: core 315 (221 before Music) · desktop 9 · selfcheck 134 · snapshots 36 · lint 0 ·
`--music-check` against the real `g2cc` (2,981 tracks, catalog 1,440 KB in ~70 ms, legacy cache
20/20, Qdrant 2,981 points).

**Delegation:** six Opus agents in isolated worktrees against fixed interfaces (`Plugins.kt`,
`MusicModel.kt`); findings that changed the plan: `claude --bare` cannot authenticate an OAuth login
(measured); LRCLIB's search returns whole rows with lyrics inline; NetEase's search is rate-limited
per address and needs its three cookies; the Musixmatch route answers a captcha 401 (behind the
toggle, off); `PlaybackState.getLastPositionUpdateTime()` is an `elapsedRealtime` instant.

**Decisions inside the plan (not to be re-litigated):** Postgres through a `Db` seam, the JDBC
driver :desktop-only; `MediaServer` a ServerSocket HTTP/1.1 server in core (no `com.sun.net.httpserver`; a malformed
Range answers 200 whole); profiles High = Opus 128 k mono / 192 k stereo, Standard 96 k, Saver 48 k,
Lossless passthrough, cache dirs `<quality>-<mono|stereo>-<loudnorm|flat>`, the legacy G2CC cache
IS `standard-mono-loudnorm`; `--music-check` applies the one additive migration, otherwise
read-only plus one viz blob; the catalog is one JSON blob cached on the phone, versioned by a SHA-1
over its SHAPE (counts, newest stamps, the count of FOUND lyrics, which flips `hasLyrics` — never play history); the card
repaints on a 5 s pace while focused (1 Hz would be ~10 % link duty), Music Mode's card every 5 %
of progress, lyrics on line change, every surface one rect; track-change notices only while Music
is NOT on screen; Seek rests on "+10 s", Replace-queue-while-playing confirms, Save-over asks
twice, Delete playlist is Cancel-first with the unrecoverable row at index 2, a replica-typed line
is an Ask behind a confirm; yt-dlp grabs `opus` with
`--embed-metadata --max-filesize 300m --newline --progress --print after_move:filepath`, the URL
after `--`; media3 next/previous route
to OUR queue (ExoPlayer holds one item); Auto output refuses to start with no external output, the
speaker only when chosen; Boost = `LoudnessEnhancer` 2000·log10(pct/100) mB capped at 1200, off on
every open and stop; the desktop mirror hands the phone's record back byte-equal and refuses every
transport command ("playback needs the phone"); exclusive mode restores only when its window is
registered on the restoring host; the scripted viz data spans seven minutes.

**Measured vs modeled:** Music Mode ink 10.9 % at 480 (Bars), 6.3 % at 288 (Scope) and every
latency are from the sim. The Bluetooth lyric offset, the visualizer rate, the limiter's notice and
the Spotify cold start are the phone's measured items (`MUSIC.md` §12, `DAILY.md`).

### 24.2 The review loop — round 1 (2026-09-02, morning, autonomous)

Docs sweep (`17a9a9b`), then `/code-review high` over `8d5e30b..HEAD`: 10 ranked findings + 17
one-liners, re-verified, 2 declined; nine of my own first (the `runOp(verb, then, op)` signature
binding a trailing lambda to the wrong parameter; a code-set cursor re-read as the user's; a deep
link clearing the stack before validating). By weight:

- **The APK could not have played at all**: targetSdk 35 refuses cleartext HTTP
  (`http://beardos:7404`). `usesCleartextTraffic` declared (token-gated, tailnet).
- **Boot**: Android 15 refuses a foreground service started from `BOOT_COMPLETED` with
  `mediaPlayback` in its types. Starts as `connectedDevice`; adds `mediaPlayback` when playback
  engages (`AndroidMusicPlayer(onEngaged)`).
- **The player record**: `persist()` forced `play = STOPPED` and wrote a `stamp`, so the truth never
  travelled; it writes the real state + `posAt`, no stamp; `restore()` never auto-plays, never
  overwrites the sink's volume.
- **Lyrics**: a track change in Music Mode never reloaded them; the scheduler armed a flush
  `LYRIC_DISPLAY_MS` early but the painter chose by the raw position (old line painted, re-armed);
  plain lyrics paged as 12 raw lines left wrapped lines unreachable.
- **The catalog**: `hasArt` keyed with mtime 0; the version fingerprint included lyrics and
  play_history max timestamps (a 1.4 MB re-download per play) — shape-only now; RECENT a loaded
  frame (`MusicLibrary.recent(n)`); an EMPTY host catalog throws; the viz blob async
  (`Listener.vizReady`); remote caches bounded (`evict()`: viz 150 / art 3,000 / lyrics 3,000).
- **Phone**: the listener rule `com.google.android.` matched EVERY Google app; route loss fired on
  ANY external audio device removal (checks 500 ms later whether playback stopped);
  `preferredHeight ?: 480` made the Size row's "global" unreachable (global is stored as 0, `MUSIC.md` §8).
- **Small**: `requestRepaint` in exclusive mode flushed the full canvas; `PgDb.tx` skipped rollback
  on an `Error`; a 0-byte file answered 206 `bytes 0--1/0`; `MediaCache` could lose a transcode
  thread (`CountDownLatch` per output); `LyricsFetch.kt` carried NUL bytes; `viz.py` normalized
  silence to 15 instead of 0.

Battery: core 315 · selfcheck 134 · APK 0.20.

### 24.3 Ultrareview — two cloud runs over the whole build (2026-09-02, afternoon)

`/code-review ultra` caps the diff at 8,000 lines; the build is 128 files / 17,149 lines from
`pre-music` (`8d5e30b`). Two synthetic pairs (a base commit holding everything EXCEPT the files
under review; a review branch byte-identical to main): run 1 (31 files / 6,854 lines: window,
player, exclusive mode, phone, desktop wiring, viz.py), run 2 (24 files / 6,396 lines: DB, net,
library, cache, media server, leaf modules, PgDb). Branches deleted.

**Run 1 — 3 findings (`d6bb08b`):** Spotify cold start could never work (no `<queries>` for
`com.spotify.music`; Android 12+ package visibility); a Play-from during a pending Radio /
Library-random fill was stepped past when the fill landed carrying "advance when you land"
(`PlayerCore.pickGen`; `SimMusicPlayer.deferAsync`/`flushAsync`); a constant-true `takeIf` in
`applyBoost`. **Run 2 — 5 nits:** `viz.py` re-spawned forever for a permanently failing track (a
`.miss` marker, the `Art` pattern); `LibraryScan` descended into hidden directories (`pruned()`
checks every segment); `setLyrics`'s `(unknown)` vs the legacy raw empty string (both accepted);
`Rules.exclusionNote` blamed "sound effects" for the spoken-word filter; the remote's cache writes
not atomic (`atomicWrite`).

**Docs audit:** `noticeAllowed` still gated `music` on the Global `notifyMusic` field, rowless since
Torrents — APKs ≤ 0.17 carried it, so a persisted "off" would have silenced every Music notice
with nothing to turn it back on. Gate removed; the window owns its six Notify rows (`WINDOWS.md`
§1). Every Music commit is stamped 2026-09-02 (built 03:08–04:44); "09-03" datings fixed.

Verdict: fresh eyes found what the author's review had not; none of the eight touched a design
decision; three passes converged on nits. It lists findings only (fixes opt-in via `--fix`, not
used); it reads `CLAUDE.md` and `archive/REVIEW.md`. Battery: core 317 · APK 0.21.

---

## §24.4 The silent-playback session, and the NOW PLAYING root (2026-09-03)

Adam: Music *"did not play music. It seemed to think it was playing, but no sound came out of my
earbud."* Measured: `~/.damage/media-cache/high-mono-loudnorm/` held ten tracks transcoded
18:22–18:38, the last three 3.5 and 5 minutes apart (song-length gaps); the synced
`window.music.player` record (18:50:30) read `play: PAUSED`, `engine.index: 3` of a 55-track
queue, `posMs: 146651`, `output: 'auto'`, `profile: high-mono-loudnorm`, `holdVolume: true`, **`volume: 8`**. The chain worked;
**the phone's media stream was at 8 %** (~step 1 of 15) against −16 LUFS content. Damage never
sets that level (`PlayerCore.restore` never applies a persisted volume). The defect was that
nothing said so. Fixes: (1) `PlayerEvent.QuietStream` — playback at or below `PlayerCore.QUIET_PCT`
(10 %) raises a notice once per RUN; the latch clears on stop, queue end, or the level rising.
(2) Output restored by STABLE identity — `onRestored()` matched by `AudioDeviceInfo.getId()` (a
per-connection handle, reused) and ignored `setOutput`'s `false`; the record carries `outputName`
+ `outputKind`; a miss raises `PlayerEvent.OutputGone`, falls back to Auto. (3) The media endpoint
logs nothing on success (had to be inferred from cache mtimes). Noted, not fixed.

### The root is NOW PLAYING (verdict 4 reversed)

Adam: *"lets put the queue as a menu option rather than the main screen … the main screen should
be a useful, really nice looking Now Playing screen."* `Kind.NOWPLAYING` is the root; `Kind.QUEUE`
a pushed level from a **Queue** menu row (a **Track info** row joined it). The root is a Canvas:
scroll = volume live, tap = the Music menu, no cursor. Four TOP-aligned bands: identity with art
at 160/120/88 px by height · elapsed/progress/total · the level with the queue position, **drawn
HOT at or below 10 %** · the current lyric line when it fits. The queue is addressed by KIND
(`queueFrame`); a pre-2026-09-03 record with `QUEUE` at position 0 maps onto the new root;
`t:<id>` opens the queue level. **Harness lesson:** five tests and the selfcheck Music section
broke because they selected menu rows by COUNTING notches; `Shell.menuLabels` / `menuCursor` are
exposed and every harness picks rows **by name**; every harness wait is bounded, loudly.

Battery: core 319 · desktop 9 · selfcheck 139 · lint 0 · APK 22/0.22 (superseded by 23/0.23 with
§25). Snapshots renamed `30-music-nowplaying-480` / `36-music-nowplaying-288`.

### The review pass on the new code (same session)

1. The output restore matched ANY same-kind device as its second fallback (earbud vs glasses, both
   "bluetooth"). Now exact name+kind; a same-kind device only when the saved name WAS the kind
   label and exactly one exists; otherwise Auto, loudly, clearing `preferredDevice`.
2. The queue level opened on row 0 instead of the current track (`push()` had no QUEUE branch);
   fixed, seeding `cursorSetByMe`.
3. The Queue menu row could stack a second QUEUE frame. Guarded.
4. `QuietStream` / `OutputGone` were title notices only — invisible when playback starts from an
   earbud tap. Both follow the `Error` idiom (notice on screen, notification when not).
5. A doc comment displaced `LIMITER_DROP`'s. Restored.
6. The queue position was an unbounded right-align (the F2 class). Fitted.
7. An unreachable "stopped" empty-state arm; `npArtPx` started at 96 where 480 wants 160.

⚠ Now Playing measures **14.0 % ink** at 480 with synthetic art against the 15 % list budget; if
real art trips it: smaller art, or reclassify as a canvas (30 %).

## 25. The whole-codebase review (2026-09-03, late)

Adam: *"run a full, deep, thorough code review of this entire project top to bottom … then verify
each one is really an issue … then fix it … then double check each and every fix."* Every finding
reproduced before its fix; every pin in
`core/src/test/kotlin/wm/damage/core/Review20260903Test.kt` FAILS against the unfixed tree.
Commits `1f9fa4d`, `c400d0b` (APK 23/0.23).

### 25.1 The oracle — how the invisible ones were found

The mirror/divergence check (`DESIGN.md` §8.2) compares BELIEF to the glass; a defect that writes
wrong pixels into the shadow and sends them makes the two agree. The oracle recomputes the per-lens
**truth** of `comp.composed` under `comp.planes` — split the panel by every plane, keep the pieces
in a region, paint each at its own shift, far first, as `Compositor.renderTruth` does — and asserts
it equals `comp.expectedLens(left)` after every settle. A 900-step random walk found #2 below.
⚠ **Split by plane PIECES, not raw plane rects** — shifting whole regions reports ~32 false pixels
at the lens-band edges. Do not re-introduce it.

### 25.2 The ten findings

1–2. **A plane-0 delta could carry another plane's pixels** (`Compositor`): `partition()` step 1
   merged the two plane-0 GUTTER rects with a `{ true }` predicate into one full-width `d=0` box
   across the content plane; `coarsen()` unioned REMAINDER rects by row band with no plane map.
   Those pixels land at the wrong shift on both lenses outside the scanned `area`, and belief and
   glass agree on the wrong thing. `remainderPieces()`; rect economy 8 bytes cheaper over boot +
   open + 25 notches.
3. **The silent notice body was wrapped to the WINDOW box's width** (`Notifications`): the silent
   box is 200 px, `bodyLines` wrapped to 232 px, `paint` drew unbounded — up to 40 px past the box,
   cut with no mark, and undamaged ink in `composed` (240 lit px outside the box; the sim glass
   showed 110 of the 230). `Notifications.SILENT_W`, `bodyLines(n, l, silent)`, a drawn mark.
4. **The Reader shipped tofu for 14,315 characters of Adam's real shelf** (`Epub`): numeric
   references in 0x80–0x9F skipped the Windows-1252 remap HTML5 mandates, AND the files literally
   hold those code points (`C2 97` where an em dash belongs, beside correct `E2 80 99` quotes —
   transcoded cp1252-as-latin-1). `Epub.fold` maps C1 through `CP1252`, folds U+2011 (284×, missing
   from all four locked faces) to `-`, drops zero-width formatters (40×). Offsets unaffected;
   Adam's saved position lands on the same sentence.
5. **The Reader was the last window drawing dynamic text raw** (`ReaderWindow`): titles, authors,
   toc names and prose through `Draw.dynamic`; `paintBookLine` fitted. Measured on the 58-book
   shelf: 14,365 undrawable code points → 50 (2 Hebrew letters, 48 U+FFFD in the source).
6. **The flow renderer drew terminal output raw** (`FlowRender`): live panes carry U+23BF / U+23F5
   / U+2722 / U+273B from Claude Code's TUI; JetBrains Mono has none. Sanitized at LAYOUT time.
7. **A restored level below the top never loaded** (`MusicWindow`): `restoreState` set `needsReload`
   from `top.kind` only and `back()` loaded nothing (a restored `[NOWPLAYING, PLAYLIST, INFO]` backed into a bare menu
   row forever). `ensureLoaded()` on the way back.
8. **The desktop mirror published a removal TOMBSTONE for the player record**:
   `MirrorMusicPlayer.persist()` is `{}` until the phone's first record, and an empty blob IS the
   §16.4a tombstone on a syncable key. Fixed at the window and as a class in the shell (an empty
   sub-record is refused loudly, once per key).
9. **The quiet-stream latch ignored its own remedy** (`PlayerCore`): `setVolume` did not clear `quietWarned`.
10. **Two catch-and-swallow blocks** — `QueueEngine.fromJson`'s torn row and `PlayerCore.stop`'s boost reset.

### 25.3 What the review checked and found clean

Read in depth: geometry, compositor, `CfwTransportBase`, `Emit`, wire, gfx/codec, text/style, every
shell surface, Reader, Music, the phone's `ShellService` / `AndroidMusicPlayer`. Verified live: the
58-book shelf, the real tmux (4 sessions), the filesystem (9 locations), qBittorrent (39
transfers), the Postgres library. Not defects: no timeouts in the tree; every subprocess via
`ProcessBuilder(list)`; all `MusicDb` SQL parameterized (`$col`/`$order` from fixed lists); every
network surface token-gated; the `wide`-flush pipeline depth matches §8.2's intent; the 24 EPUB images failing to decode are SVG; `TermRender`'s tofu box
deliberate. Retracted after testing: a walk's transient belief/`composed` disagreement is chrome
waiting for the 5 s idle flush (§8.3). ⚠ Boundary: seam / replica / `RemoteTransport`, the
simulator and most of the phone module read at a SCANNING level (their own suites:
`SeamMirrorTest`, `SeamSessionTest`, `HandoverTest`, `PathTransportTest`, `ReplicaServerTest`,
`LensOracleTest`). Nothing tested on the glasses.

Battery: core 329 (+10 pins) · desktop 9 · selfcheck 139 · snapshots 36 · epub 58/58 · lint 0 ·
APK 23/0.23 staged; 0.16 the last observed installed.

---

## 26. Games · Hold'em — built, reviewed twice, live-tested (2026-09-04, overnight)

Adam: *"build it! This is an automated overnight build … build the whole thing completely and
correctly and polished all the way … run a complete code review … then do that a second time …
then test the full system in the live environment thoroughly, exactly as a user would."* Design
in `HOLDEM.md`; **`HOLDEM.md` §17 is the deviations list.**

### 26.1 What landed, milestone by milestone

- **M1 · the shell rule** (`d3da21d`). Verdict 35 is general: *"Going to Games from the switcher
  should auto-resume … from Main should present the Games List … this should be true of any window
  that has multiple base functions."* `ActivationSource` (`SWITCHER` / `MAIN` / `DEEP_LINK` /
  `RESTORE`) on `DamageWindow.onActivate`, `Shell.commitWindow(w, from)`, all six windows implement
  root-vs-resume. Trap: Reader's Main entry left a subfolder open (depth 2) — `goRoot` resets folder
  AND cursor; the test asserts `levelDepth() == 1`. Music is the exception (NOW PLAYING is its root).
- **M2 · the card kit** (`fdab57a`). `Rng` (counter-based splitmix64), `Cards`, `HandEval`, `Pots`,
  `Money`, `CardArt`, `HandFan`, `TableLayout`, `Seats`, `ActionLevel`, `Bankroll` — poker-agnostic.
  The side-pot oracle: `pokerkit` (MIT) in a scratch venv generated 3,000 side-pot scenarios and
  2,000 hand-ranking cases; the CORPUS (`core/src/test/resources/holdem/`, JSON we own) is what the
  repo holds. Four generator defects fixed first (`str(card)` vs `repr(card)`; sampling `st.bets`
  after the reset (the peak of `start − stacks` is the real contribution); a missing show-hole-cards step that scored every all-in hand as a chop; an
  `exactPayout` invariant 1 in 3,000 disproved → a strict rule plus an odd-chip drift bound).
- **M3 · the engine** (`14299c7`). The live table stores only `(seed, handNo, start stacks, busted order, button, actions)` and re-derives everything by replay — no second copy to drift.
- **M4 + M5** (`b9eb6b6`). The four-height table, action/sizing/confirm levels, the §4.8 keyboard
  for a custom raise, hand history; `Character` (nine traits), `Mood`, `Roster`, `Background`,
  standings, shared bankroll, Loser Count. `--games-check` found Unlimited's `canAfford` refusing
  the player his own table, fraction-of-roll stakes inflating the money supply 236 %, and an
  `ambition()` call inside a comparator (non-transitive; `sortedWith` may throw).
- **M6.** Registration in desktop `Main.kt` and phone `ShellService.kt`, Settings → Games, 20 selfcheck checks, 13 snapshot scenes,
  the GAMES icon, `--games-check`, `--card-render`. `gamesChecks()` extracted — the selfcheck
  method passed the JVM's 64 KB limit.

### 26.2 The two review passes (`8aa9910`, `20f01a8`)

Nineteen verified defects (`GamesReview20260904Test`). Classes: Monte-Carlo decisions returning
through `runOnShell` must be generation-stamped (`pacerGen`); **registration is not restore**
(`onRegistered` populating the roster minted 35 characters against a fresh seed — free money every
start); a finishing place is an ORDER not a flag (`bustedAt` 1-based, start-of-hand stack the
tie-break); the verb keys on `currentBet`, not the street.

### 26.3 The live session — the part that found what nothing else could

The desktop program under the sim in a scratch `$HOME`, driven over the browser replica, lens
panels decoded to PNGs. Thirteen findings (`HOLDEM.md` §17.2). Two general: (1) **cash out was
unreachable** — only on the action level (mid-hand), and the engine refused mid-hand; every unit
test called `cashOut` in a state the UI cannot produce. **A menu row's reachability is part of its
contract.** (2) **A drawn stack of horizontal bars beside a number is punctuation** (`$198 = $2`);
round overlapping chips instead — judge at true 1×.

⚠ Process: `HOME=… java …` does NOT change the JVM's `user.home` — a stray instance briefly shared
Adam's live `~/.damage` (three pristine `window.games.*` records, self-correcting); use
`JAVA_OPTS="-Duser.home=$SCRATCH"`. `pgrep -f` matches your own wrapper shell, which orphaned three
instances sharing one state file while only the oldest held the replica port.

### 26.4 The second cycle (2026-09-04, later) — eighteen more

Sixteen verified defects + two coverage gaps (no test walked cash-out to completion; no check
measured a type ladder against the real rasterizer), pinned in `GamesLive20260904Test`,
`GamesWindowTest`, the selfcheck; `HOLDEM.md` §17.2b. To carry past this window: 🔴 **the same
defect, one branch over** — §26.3's cash-out fix short-circuited on `contributed == 0` into the engine
call that refuses a live hand, and that is first to act, preflop, out of the blinds: four hands in
six (**walk every branch of the row**); 🔴 **`?: 1` as "no finishing order means first"** paid every
survivor of an early-stopped table the whole prize (`playOut` has two loud paths that stop one) — settlements RANK survivors by chips (**a
default right on the happy path is an assumption**); 🔴 **the build gate had a blind spot** —
`tools/lint.py`'s string walker did not know char literals, so `'"'` (three in `Journal.kt`)
flipped its parity for the rest of the line. Live re-drive: cash-out from the broken spot (bankroll
$790 → $802), tap to leave, the `Settings · games` deep link, a full restart resuming the identical
hand, the switcher resuming the table; "You checks" / "You wins $412" now in the right person.
Battery: core 418 · selfcheck 162 · snapshots 49 · APK 25/0.25.

### 26.5 The third cycle (2026-09-04, later still) — a measurement that deleted a window

Eleven verified defects + two test-quality fixes (`HOLDEM.md` §17.2c). 🔴 **`playOutWithoutMe`
handed the play-out to a background coroutine because of a number nobody measured** — its comment
said "takes seconds"; `--games-check` prints **13 ms for a whole 6-seat tournament** at
`CHEAP_ROLLOUTS`. The coroutine cost two defects (a new table's cast cleared by the old table's
settlement; a restart inside the window losing the prize pool). On the loop now (`maybeBackground`
already spends 16–80 ms there). **An asynchrony introduced to hide a cost nobody measured is a
defect generator.** Test fixes: a VACUOUS pin (identical with and without its fix) rewritten to
capture the log line that changes; a pin claiming a race it cannot reproduce now states the
invariant it locks. Live: cash-out, sitting back down, 20 hands with a bust drawn as `out`, the deep
link's back path landing on GAMES; one error line in the log (the scratch instance failing to bind
the media port the service holds). Battery: core 419 · selfcheck 162 · APK 26/0.26.

### 26.6 What is owed

On-glass verdicts (card art, hole-card plane depth, arc stagger, pacing). ✅ PC side deployed
2026-09-04 13:07 (`standby up (§19)`; the phone reattached to files, tmux, music, torrents, sync;
catalog 2,981 tracks, qBittorrent 39 transfers). APK 26/0.26 staged and verified (versionName
read from the manifest, md5 matches the freshly built `phone-debug.apk`); 0.16 still the last observed installed. The next window is
Adam's pick (`EXPLOSION.md` §20 has Feed at #5). Battery: core 419 · desktop 9 · selfcheck 162 ·
snapshots 49 (13 Games) · epub 58/58 · lint 0.

## 27. The whole-codebase review (2026-09-05) — the truth oracle, made a gate

The full cycle at Adam's ask: read, verify, fix, review the fixes, drive live at all four sizes,
repeat until clean.

### 27.1 What the reading found

- **A cash-out was booked as a total loss.** `GamesWindow.finishTournament` recorded net as
  `prize − myStake`; a cash-out (`HOLDEM.md` §10.2, verdict 11) has already moved the chips into the bankroll and `winner != seat`,
  so leaving with your stack read like busting; the entry FEE was left out too (every bot's net carried it since `castStake`). Now `prize +
  cashedOut − stake − fee`; `myCashedOut`/`myFee` persist with the table.
  `Review20260905Test.cashingOutCreditsTheChipsItTookOffTheTable` (−$200 where the truth is −$10).
- **Two gates measured nothing.** `--music-check` built its catalog through `MusicDb.catalog(v)`,
  whose default art predicate answers false for every track ("N likely have art" structurally 0);
  it builds through the library (which wires `Art.likelyHas`) and ASSERTS a flagged track extracts art. `--games-check` printed a
  money-supply "drift" as a head-to-tail ratio (large for any monotone series) and asserted
  nothing; it reports the growth RATE early vs late and FAILS when rising. Measured over 10,000
  tournaments: +387 % in total, the per-bucket increment falling ~$130 k → ~$95 k — the fee sink is
  winning slowly (`HOLDEM.md` §5.3).

### 27.2 What the LIVE run found — the truth oracle as a standing gate

The §25.1 oracle now runs in **`OracleWalkTest`** (a seeded random walk of the §1 grammar over a
real shell at all four heights, 240 steps each, belief = glass = truth after every settle, 12–18
distinct surfaces per height, asserting its own coverage) and in **`--selfcheck` on EVERY settle**
(279). Three defects no test had:

1. 🔴 **The Music Mode card inked past its own rect** (288 and 352): the progress row at
   `r.bottom − 14` under a face whose MEASURED ink is 20 — descenders 4 px below the card, outside
   the only rect `paintExclusive` reports; shipped on the full paint, never on a delta, so a later
   keyframe would produce a fragment of an older track. Card height and rows from measured ink (`music-mode-advance-288` reproduces it on revert).
2. 🔴 **Chrome text left its bar at the top of the font ladder.** §4.2's scale reaches 130 % and
   scales chrome, but §2.3's bars are fixed 32/28 px: at 130 % the title ran into the divider; at
   Alegreya (35 px of ink) and a reduced height the status descenders landed BELOW the safe rect.
   Every chrome line placed from measured ink (`Chrome.fitY`); the chrome's effective scale capped
   to what its bar holds (`Shell.chromeScale`) while CONTENT keeps the ladder.
3. **The status bar overflowed its bar at 100 %**: 24 px of ink at a 6 px inset in a 28 px bar ran
   2 px past since the bar was drawn. Same fix.

Hardened without a reproduction: the Music Mode queue peek stacked two 23 px lines on a 20 px
pitch in a 44 px band; the PC badge's 20 px rect held 20 px of ink drawn 2 px down. At 288 the
peek shows one row.

### 27.3 What the walk now covers

`--selfcheck` 162 → 189 checks: Music Mode with the queue ADVANCING (deltas), the window set at
130 %, and at the tallest face — at 480 AND 288 (at 480 an overflowing chrome line is clipped by
the panel edge and looks fine).

### 27.4 Battery

core 421 · desktop 9 · selfcheck 189 (oracle 279) · snapshots 49 · games · music · epub 58/58 ·
card-render · lint 0 · `verify_cfw.py` · APK builds.

### 27.5 What is owed

APK 27/0.27 staged; service restarted onto the build (`standby up (§19)`); 0.16 still the last
observed installed. Depth of reading: seam, replica, sync, window channels, simulator, transports,
shell line by line; the provider and desktop-harness leaves for their risk surfaces only. The
oracle sees settled surfaces only and the walk uses a fake rasterizer — font-metric defects are the
selfcheck's job.

### 27.6 The snapshot harness — three defects behind one intermittent failure

`--snapshot` run repeatedly failed about one run in four, never in the same place ("wait 'the
hand finishes' never became true", "did not settle at 'commit-games'" / "'back-to-main'" / "'?'
[in=torrents]"):

1. 🔴 **The settle re-tested its condition after the wait loop had passed it** — `while
   (!isQuiescent() && !expired) delay(20); if (!isQuiescent()) fail`: the second call races every
   periodic tick, and its diagnostic printed an EMPTY pending list (which identified it). **One
   evaluation decides** (the shape `SelfCheck.settle` always had); same fix in `waitFor`.
2. **The showdown scene assumed one action ends a hand**: Check and Fold are ONE contextual row
   (verdict 12), so with no bet to call the script CHECKED and the table waited forever. The scene
   acts every time it is Adam's turn, picking the row BY NAME, and says so after twelve actions.
3. **The world was seeded from the wall clock.** `--snapshot` and `--selfcheck` pin
   `gamesWin.roster.worldSeed = 20260905L` as `GamesCheck` already did (`Roster(worldSeed = …)`).

Harness bounds raised (settle 15 s → 60 s, waitFor 30 s → 120 s; both print anything over 5 s) —
backstops against a state that can never arrive, not budgets (every bot runs
`Equity.LIVE_ROLLOUTS` = 2000 rollouts per decision). Eight consecutive clean runs after. ⚠ PNGs
are not byte-identical run to run — the chrome clock is live (48 of 49 differ in that cell);
pinning the clock would freeze the pacer.

### 27.7 Where the next session picks up

1. Read `CLAUDE.md` → `REMINDER.md` → `HANDOFF.md` §19–§27.
2. The battery is the entry check: `./gradlew :core:test :desktop:test`, `desktop --selfcheck`, `desktop --snapshot DIR`,
   `desktop --epub-check ~/books`, `desktop --music-check`, `desktop --games-check`,
   `python3 tools/lint.py`, `./gradlew :phone:assembleDebug`.
3. **Run the harnesses more than once** — every §27.6 defect was invisible in a single run.
4. Nothing from §25–§27 has been seen on glass; 0.27 carries it all — the four heights, the 130 %
   ladder, Music Mode, a Hold'em hand, in that order.
5. Open items: §26.6, §27.5.

## 28. The third whole-codebase review, and the first full LIVE walk (2026-09-04, late)

Eleven verified defects; every pin run against the UNFIXED tree and watched to fail
(`Review28Test.kt`, five classes, and the desktop `ConfigTest`).

### 28.1 What the reading found (and what it did not)

Covered `core/`, `desktop/` (harnesses included), `phone/`, the Python tooling end to end.

1. 🔴 **The Hold'em pacer STALLED after a back-and-return inside one bot's pace** (and after a
   window switch, and after a peer's table record replaced the live one): every invalidation
   bumped `pacerGen` and left the stale completion to clear `thinking`; that completion saw the
   bumped generation and returned without pumping, and the re-entry's `pump()` was refused by the
   still-set flag. `cancelPacer()` bumps AND clears together; a superseded completion never touches
   the flag; a replaced table re-pumps.
2. 🔴 **The Reader could not open a book at 115 % or 130 %**: a constant 30 px line box with a
   guard REFUSING any layout whose ink exceeded it. Alegreya 17 inks 28 rows at 100 %, **34 at
   115 %, 36 at 130 %** — two rungs threw `LintError` off-loop ("could not open …"). `lineBox()`
   follows the face, carried in the loaded layout.
3. **Tmux's staleness line inked past its content rect**: `rect.bottom - 20` under JetBrains Mono
   14 (ink 20 / 22 / 25 at 100 / 115 / 130 %). Placed from measured ink.
4. 🔴 **An unreadable `config.json` was REPLACED with defaults**: one stray comma → `Config()`, a
   minted token, STORED — TorrentLeech credentials, tmux hosts and the phone's token gone. Defaults
   run for that start only; the file is left for the person (`audio/enrich/damage_config.py`
   already refused outright).
5. **Main described scans nobody had started** ("library loading", "0 locations" until each window
   was first opened). Both scan at registration, quietly; the activation re-scan skipped while the
   registration scan is in flight.
6. "1 hands", "1 tournaments", "1 lines" — the "You checks" class, on four surfaces.

Left alone: Music's scroll-up = quieter (the shell's grammar); the transport's narrow
late-FlushDone race (harmless); the silent small clock (already `fitY`).

### 28.2 The live walk — the instrument, and what only it found

**The instrument.** The desktop program in `--transport sim --no-preview` under a SCRATCH home
(`java -Duser.home=<scratch> -jar desktop/build/libs/damage.jar`, ports 7501–7504, a throwaway
token, `tmuxHosts` with a deliberately unreachable host), the real shelf, tmux server and library
behind it. A 150-line dependency-free Python driver on the replica's WebSocket (`/ws?token=…`):
`{"t":"input","ev":"tap|double|up|down|hold|release"}`, typed lines as `{"t":"text"}`; the binary
panel frames (`[arm][y0][rows][rows×320]`) decoded to true-1× PNGs, every surface LOOKED AT.
Lessons: **snap between steps** (a script that assumes where a cursor rests drifts; blind runs
changed five settings); **the scale ladder is where the constants hide** — every drawing defect
below was invisible at 100 %.

7. 🔴 **Every chrome surface with a hand-picked vertical rhythm broke at the top of the font ladder
   — the MENU, the NOTIFICATION BOX and the SWITCHER.** The menu's 18 px title band and 24 px row
   pitch put the title's baseline below its rule and the last row's ink past the box (220 px
   outside the damage rect at 120 % chrome); the notification's 16 px source band and 24 px pitch
   did the same (three body lines no longer fit the 104 px ceiling); the wheel's 88 px centre band
   dropped the name below the lower rule and the neighbour's descenders past the panel (440 px
   outside). All three measure the chrome face (`MenuSurface.titleH()/rowH()`,
   `Notifications.srcH()/pitch()/roomFor()`, the wheel's `bandH`), the design numbers as the floor
   — 100 % pixel-identical. ⚠ **All three measured the ASCENT, half the promise** — §30 #1, #2, #11
   found each still striking its own text with its rule at 100 %. Ink is `ascent + descent`.
8. 🔴 **Tmux never alerted for a pane that had not filled its screen.** The status script took
   `capture-pane -p | tail -5`, and `capture-pane -p` prints the whole visible pane, trailing empty
   rows included — five blank lines for any short session; only full-screen Claude sessions ever
   worked. Blank rows dropped before the tail.
9. 🔴 **The Hold'em status line was CUT by the hole-card plane under a per-app scale**: a 24 px
   constant band; at 130 % its 33 px line ran into the `holePlane` region (plane 0, unshifted) — a
   horizontal cut at 480/416/352. `TableLayout(statusH, lineH)` from measured ink (30 at 100 % —
   Clear Sans 17 bold inks 25; the seat strip gives up six rows); a seat line that would run past
   its cell is dropped.
10. The notification box at 130 % — item 7's third member.
11. The switcher at 130 % — item 7's second member.

Covered clean: Main, Reader (480/288, 130 %), Tmux (a session created from the glasses, a typed
line behind its confirm), Files, Torrents, Music, Games (a full hand through the sizing ladder and
the Custom keyboard, showdown, cash-out, play-out), Settings, silent mode with both clocks, the
switcher, the keyboard, a notification taking focus, 130 % and Alegreya as chrome — zero
divergence reports across four instance logs.

### 28.3 Pins, and the vacuity check

Every pin run twice (fixed → PASS, fix stashed → FAIL). `Review28Test` (the pacer stalls),
`Review28ScaleTest` (the book at 130 %, the tmux line — on a `ScalingText` whose ink follows the
size, the blind spot `FakeText`'s constant 12+4 metrics leave), `Review28MainLensTest`,
`Review28PaintTest`, `Review28SwitcherTest`, desktop `ConfigTest`.

### 28.4 Battery

core 430 · desktop 11 · selfcheck 189 (oracle 282) · snapshots 49 × three clean runs · games ·
music · epub 58/58 · card-render · lint 0 · APK builds.

### 28.5 Where the next session picks up

✅ Deployed 2026-09-04 18:16 (`standby up (§19)`, nothing on glass touched); APK 28/0.28 staged;
0.16 still the last observed installed. The live-walk driver is a standing instrument — the only
one that runs the REAL providers under the real grammar; rebuild it in ten minutes rather than
script blind (§28.2). Open: §26.6, §27.5, the install.

## 29. The fourth whole-codebase review, and the second full LIVE walk (2026-09-04, evening)

Eleven verified defects, each pinned against the UNFIXED tree (`Review29Test.kt`, one pin each in
`TmuxTest.kt` and `MusicWindowTest.kt`).

### 29.1 What the reading found

1. 🔴 **The list rhythm was the last constant of the §27/§28 class — already cutting ink at 115 %.**
   Clear Sans 18 (every list's row face) inks **27 px at 100 %, 32 at 115 %, 34 at 130 %**; the
   design's 32 px row held the 27 under the rows' 5 px offset EXACTLY, so one step up the row above
   the lens lost its descenders (the lens band clears itself over the rows painted first — live:
   the `$` and comma of "$1,000" cut flat). The oracle is blind to it (the ink lands inside the
   damaged rect). Now `Layout` carries `rowH` / `lensH` (floors 32 / 64); `Shell.listRhythm()`
   derives them from the row face's measured ink through the transform on screen (rows `5 + ink`,
   lens `2 × ink + 10`); `ContentKit` hangs the rows above FROM the lens; every second lens line is
   placed by `Draw.lineBelow` (Main, Settings, Reader ×3, Tmux ×3, Files ×4, Torrents, Music,
   Games). Consequence: a window whose per-app scale differs from the chrome's has a different
   rhythm — switching to it is a relayout with a keyframe.
2. The Font size row read "114%" for 115 % (`(1.15 * 100).toInt()`); `ShellSettings.scaleLabel` rounds.
3. **A failed transport start released the lease into a race**: the rollback enqueued the FB RELEASE
   and called `disconnectLink()` at once (the write never reached the wire, or hit a link being torn
   down and logged a "control lane error"). The rollback awaits its release through one shared
   `awaitReleaseWrite`.
4. The seam client's `stop()` closed the socket outside the try, skipping the state update and the
   outstanding-flush sweep on a throw. Guarded.

Left alone: `commitWindow` under EXCLUSIVE is unreachable; the throughput cell's idle repaints are
paced by the 5 s idle tick (§8.3); the Torrents "not configured" paced retry is the R4-P5 design;
Tmux keeping 480 under a global 288 is its own Size row. ⛔ "The wheel's centre-name descenders
cross the lower rule by design" — **WRONG, reversed by §30 #11.**

### 29.2 The live walk — what only it found

The §28.2 instrument (unreachable `ghost.invalid` tmux host, a copy of the shelf, the real tmux
server, qBittorrent, the music library). Lessons: **the replica's pings are not frames** (a
quiet-detector counting them waits 20 s a step); **a blind gesture run in a window with
irreversible rows is a real risk** — one assumed cursor rest started a stopped torrent on the real
qBittorrent (stopped again via its API) and reached the first of two delete confirms; **never
rebuild the jar in place under a running instance** (lazy class loads fail — how #6 was found).

5. 🔴 **The tmux alert was app-less: a tap on "g2-1 wants input" only dismissed it** — no `appId`,
   no `target`, no `open(target)` — `TMUX.md` §3.5's "glance → tap → `y`" ended at the glance. The notice names window and session (`session:<host>:<name>`),
   coalesces per SESSION; the deep link opens that session's live view.
6. 🔴 **The shell loop caught `Exception` only.** An `Error` out of a handler ended the loop: the
   display froze while the transport kept renewing the lease and the keeper said "running"; the rebuilt-jar `NoClassDefFoundError` is not the only
   way (an OOM in a paint is another). The loop survives an `Error` loudly (log, journal, status cell ERROR).
7. **Brightness could never go back to auto**: a notch left auto at the stored level and the manual
   ladder ended at 0 %. One ladder, auto at its foot.
8. The custom-amount keyboard said "raise to" over a checked-through flop. The verb follows the bet.
9. Music's idle root at 130 %: the caption sat inside the descenders of "nothing queued" (a
   constant 48 px under a 36 px face). Placed below measured ink.
10. **The context menu under a bigger chrome face**: a fixed 248 px box read "Fold and ▸" at the
    120 % cap — it follows the row face (308 at 120 %, never wider than the content); a detail cut
    at its HEAD by the tail-keeping fit carried no mark — it gets the drawn mark.
11. (Item 1's crop is the walk's evidence.)

Covered clean: Main at 100/115/130 % and Alegreya; Reader at all heights and 130 %; Tmux with the
alert's deep link; Files; Torrents (browse without a tracker refused loudly, the search keyboard);
Music at 100/130 %; Games at 480 and 130 %; Settings incl. the brightness ladder; silent mode; the
wheel; 288/352/416/480 for Main, Settings, Reader, Games — zero divergence reports across three logs.

### 29.3 Pins, and the vacuity check

`Review29Test` (the row above the lens keeps its ink at 130 % — inked rows counted against Clear
Sans's measured metrics; a grown rhythm grid-legal at every height; the ladder labels; the
failed-start release reaching both arms before the disconnect; brightness returning to auto; the
keyboard's verb; the loop surviving an `Error`; the menu box following the face and a head-cut
mark), `TmuxTest.anAlertNoticeDeepLinksIntoItsSession`,
`MusicWindowTest.theIdleCaptionSitsBelowTheBigLinesInk`. Every one failed against the unfixed tree.

### 29.4 Battery

core 440 · desktop 11 · selfcheck 189 · snapshots 49 × three · games · music · epub 58/58 · lint 0
· APK builds.

### 29.5 Where the next session picks up

✅ Deployed 2026-09-04 22:00 (Adam's word; `standby up (§19)`); APK 29/0.29 staged
(byte-identical to the build output); 0.16 still the last observed installed. The live-walk driver:
snap between steps; one step per snap in any window with an irreversible row; count only panel
frames as activity. Open: §26.6, §27.5, the install.

---

## 30. The fifth whole-codebase review, and the third full LIVE walk (2026-09-05)

Nineteen verified defects, each pinned against the UNFIXED tree (`Review30Test.kt`, plus one each
in `TorrentsTest.kt`, `MusicWindowTest.kt`, `Review28Test.kt`).

### 30.1 What the reading found

Five of seven are §27's rule one layer down:

1. 🔴 **The notification box's source band was a 16 px constant under a face that INKS 20** (Clear
   Sans 13 bold: ascent 16, descent 4): the rule at 16–17 struck through the source line, the `+N`
   badge and the timestamp — visible in `snapshots/08-notification-focused.png` all along. Band
   measured; each line placed from its own ascent.
2. 🔴 **The context menu's title band, the same defect** — and the rule was painted LAST, overwriting
   whatever it crossed. Rule first, title over it.
3. 🔴 **The chrome clock's AM/PM marker sat at a constant `cell.x + 52`** — a ZERO gap at 100 %
   ("10:20PM"), INSIDE the last digit at 115 % (53 px). `Chrome.clockWidths()` measures the widest
   `h:mm` (22 measures, checked against all 720 real times); `Layout.clockW` with §2.3's 80 as the floor.
4. The medium seven-segment readout's minute pair sat at 56 and 84 (a 28 px pitch where every other
   pair is 24 — "10:2 1"). 80 now; every gap 6.
5. 🔴 **The Games documents sized their line box from `metrics().lineHeight`, which is not the ink**
   — one to two rows SHORTER than ascent+descent for Clear Sans; a 17 px bold heading in a 13/16 px
   body drew 3–8 px past its line rect, and `Shell.paintDocSlice` renders each line into a buffer
   one line box tall, chopping descenders on the first scroll. `docLineH(vararg faces)`.
6. **The Files locations and trash lenses drew NOTHING for an empty list**: a one-row list is drawn
   ONLY by the lens, so the row painter's placeholder was unreachable. Both lenses say what is empty
   and why; a tap asks the host again.
7. **`TableLayout`'s "the bottom bands give way" claim was false** — it floored the seat strip and
   pushed the bottom band past `content` — an escape only `check()` would have caught, and nothing
   on the paint path calls it. The optional bands give way, bottom first, loudly;
   `showsYourLine` / `showsHistory` answer from the BAND.

### 30.2 What the second reading found — in the fixes, and in the gates

8. 🔴 **A line box is the LARGER of the face's line height and its MEASURED ink.** AWT ceils ascent
   and descent separately and the height once: JetBrains Mono 16 inks 25 rows against a 24 px line
   at 115 %, 29 against 28 at 130 %. Fixed in `FlowRender.lineH`, `TermRender`'s cell, the
   keyboard's centring and caret, the Hold'em history's pitch.
9. 🔴 **The standing `--selfcheck` truth oracle failed about one run in ten, and had for as long as
   it existed** — MEASURED 2 in 20 on the unchanged tree. A whole-surface difference (16,963 px at
   `scale130-reader-in`) with the plane map one region short: the SAMPLE was torn — `isQuiescent()`
   answers about one instant from another thread, then the oracle read `comp.composed`,
   `comp.planes` and both panels across a window the shell can repaint inside. `Shell.sampleIdle`
   takes the whole reading ON the loop with nothing queued; `SelfCheck.runOracle` and
   `OracleWalkTest.assertOracle` go through it. **20/20 clean after.**
10. **The selfcheck's oracle kept pointing at the STOPPED shell after the restart scene** (sim2 /
    shell2 never re-registered) — a free pass. It follows the live pair (282 → 283 oracle runs).

### 30.3 The live walk — what only it found

The §28.2/§29.2 instrument, unchanged.

11. 🔴 **The switcher's centre band was sized from the name's ASCENT**: the name at `bandTop + 64`
    inks `ascent + descent`, the lower rule at row 288 while "Settings" inked at 290–292 — at 100 %
    as well as 130 %. §29 recorded the opposite after measuring the wrong half. Band = measured ink
    plus two rows; the upper neighbour clamped off the rule.
12. 🔴 **The tmux staleness surface (§10.5) reached the live pane and nowhere else**: `ghost` failed
    its poll for half an hour and the sessions list read clean (`provState` painted only by
    `paintLive`). It rides the TITLE on every level and the summary carries it into Main's row.
    **Torrents had the same shape** and takes the same fix.
13. 🔴 **The Hold'em seat strip painted its stack line through the board**: at 288 with the global
    scale at 130 % the status band grows to 38 and leaves the strip a 120×34 cell while the 15 px
    name and 14 px stack want 52 rows. The seat FACES step down until two rows fit; failing that
    the strip goes COMPACT (one row per seat, money right-aligned and placed first). ⚠ The first
    fix DROPPED the stack row — money gone from a poker screen; the walk's second look caught it.
14. A STAGED settings row said "scroll adjusts live". Staged rows say "scroll picks · tap applies ·
    double-tap reverts".
15. Music offered Resume / Next / Previous with an empty queue (the §26 trap). Dim now; **a menu
    opens its cursor on the first row that can act.**
16. The notification box was anchored to its design box's TOP edge. Centred on its own height; 100 % untouched.

### 30.4 What the ORACLE WALK found — the one no reading and no walk would have

17. 🔴 **A wheel closed mid-spin never stopped spinning.** `Switcher.spinning` is `spinPos !=
    cursor`, the drum steps only while OPEN, and `close()` left `spinPos` short — a scroll then a
    commit or cancel inside the four animation frames left the flag true for ever; the frame loop
    posts `Msg.Pump` while it is true and `isQuiescent()` reads the same flag: an unbounded loop of
    empty frames on the glasses and a shell that never reports idle. Caught as `h=288 step 180
    (LONG_PRESS_RELEASE): queued=1 reports=0` after a 120 s bound — looks like load until the worst
    clean settle is measured at **46 ms**. `close()` stops the drum; `spinning` is `open &&`-gated.
    Pinned twice (the shell-level pin posted from the loop — from the test thread it races and
    passes either way).

### 30.5 Pins, and the vacuity check

`Review30Test`: the notification rule does not strike its source line; the menu rule does not strike
its title (an order-independent DIM-pixel count — the naive pin passed against the unfixed tree);
the Games documents hold their ink; Files says why an empty list is empty; the clock marker never
touches the time (time and marker rendered into SEPARATE surfaces, compared by lit-column extent —
the first attempt passed with the old constant because the fake's uniform advance made the time
narrower); the medium clock's spacing; the switcher band; the seat strip inside its band AND still
drawing the money; tmux quiet on every level; a staged row's wording; the flow line box; a wheel
closed mid-spin stops; the shell settles after it.
`TorrentsTest.aDetailsPageSaysTheHostHasStoppedAnswering`,
`MusicWindowTest.theTransportRowsAreDimWhenNothingIsQueued`. Two caught vacuous and rewritten.

### 30.6 Battery

core 456 · desktop 11 · selfcheck 189 (oracle 283, **20 consecutive clean runs** where the
unchanged tree failed 2 in 20) · snapshots 49 × three · games · music · epub 58/58 · card-render ·
lint 0 · APK builds. What legitimately varies between two `--snapshot` runs: the wall clock, the
throughput/ack readouts, Files' free-space figures, Music Mode's visualiser.

### 30.5b The pass after that — sweeping §30's own classes across the tree

18. 🔴 **The Reader's library level drew nothing at all for an empty shelf** (§30.1 #6 one window
    over): `ContentKit.paintList` returns on ZERO rows and the library's count is `folders.size +
    books.size` — before the first scan, for an empty library, and for a FAILED scan the window
    cleared its band and drew nothing while Main's row said why. It has the row that says so
    (`libraryState`'s words under it) and a tap that scans again (op cell "rescanning" — "reading
    the shelf again" arrived as "reading the ▸"; the cell is 128 px). The sweep: every
    `ListView`/`DocView` checked for a zero count — Files coerces to one row; Torrents' lists carry
    a tail row (R3-P11); Music's end in `Row.Menu`; the chapter picker carries "From the beginning".
19. The snapshot harness took its picture the way the oracle used to — §30.6a.

**Rejected on verification:** the two three-line lens guards (`GamesWindow.lensThirdFits`, the
Torrents listing lens) admit their third line by ASCENT; tightening to whole ink DROPPED the line in
five scenes at 100 %, and the render measured says the guards are right (in `42-games-tables` the
band rules sit at 210 and 272, the third line's ink at 262–271 — one row clear). Reverted. A fifth
pass found nothing further.

### 30.6a The snapshot harness takes its picture the same way

`--snapshot`'s `save()` read the sim panel from the script thread too; it goes through
`Shell.sampleIdle` now. Measured over consecutive-run pairs: six scenes differed before, four after;
the one that stopped differing was `18-torrents-categories` (the theme's arrow in two runs of
three, the drawn fallback in the other). What still differs is live data only.

### 30.6b One thing left open, honestly

`OracleWalkTest` failed ONCE more after the wheel fix — `h=288 step 198 (SCROLL_UP): queued=1
reports=0` — and not in eight consecutive full-suite runs since. `queued=1` with everything idle
means a handler running for the whole 120 s or a message the loop never took; a clean run's worst
settle is 46 ms, so "load" does not explain it. Not closed. `settle` prints the stack of every
thread inside `wm.damage` when it gives up; `GamesWindowTest` and `ActivationTest` print
`quiescenceReport()`. Read the stacks first (continued §31.8).

### 30.7 Where the next session picks up

**Not deployed**: the service runs the §29 build; APK 29/0.29 staged; deploying is Adam's call.
**The harness is part of the system under review**: two of the nineteen were in the gates, and the
sharpest defect came out of a test bound firing — when a bound fires, measure the normal case
before calling it load.

---

## 31. Canvas scrolling ships the translation (2026-09-05, Adam's report)

Adam, on glass: *"scrolling text in apps like Tmux is really slow, like 1-1.5 full seconds between
swiping on the ring and seeing the text actually jump to the new position."*

### 31.1 What it measured, at both ends

**What a tmux scroll sent** (MEASURED, the sim's encoded bytes): one mode-3 delta covering the WHOLE
content area — 7,395 / 8,380 / 9,942 / 10,225 B on four consecutive scrolls. A list scroll in the
same session: mode-9 copies plus small deltas, 72–2,215 B.

**What that costs on the glasses** (MEASURED, 11,210 flush pairs in the production journal, flushes
with nothing queued ahead):

| flush size | n | median submit→ack |
|---|---:|---:|
| < 500 B | 3,137 | **65 ms** |
| 0.5–1.5 KB | 456 | 152 ms |
| 1.5–3 KB | 220 | 196 ms |
| 3–6 KB | 240 | 526 ms |
| **6–12 KB** | **277** | **1,193 ms** |

10 KB ÷ the ~6.9 KB/s those flushes imply ≈ 1.45 s — Adam's number from the other direction.

### 31.2 The mechanism

`Shell.scrollFocused`: `ListView` → `startListSlide`, `DocView` → `startDocSlide` (mode-9 copy +
the exposed strip); `CanvasView` → `h(delta); composeContent()`, and `paintContentOf`'s canvas arm
was `paint(); damage(content)` — every row moves, so the truth diff correctly found the whole area
changed. Tmux's pane and scrollback, Music's lyrics/volume/Now Playing and the Hold'em table are
canvases. The damage rect is a scan hint, not a payload (a live pane's own updates cost ~2 KB); the
translation simply was not declared.

### 31.3 The fix, and why it is a DETECTOR

`CanvasShift.detect` compares the frame before the repaint with the frame after, finds the vertical
translation, and the shell declares it — not a field on `CanvasView`: every canvas window gets it
(including a pane the terminal itself scrolled, and windows not written yet; exclusive mode goes
through the same helper), and the block is verified byte for byte before declaring. And
`Compositor.declareShift` replays the copy onto the per-lens SHADOWS and diffs them against the
truth, so a wrong shift costs bytes to repair, never correctness.

Load-bearing details: `declareShift` gained `movePending` (the slide path records damage THEN
shifts, so its pending rects travel; a canvas repaint's damage is already the new frame's — canvas
and exclusive pass false); uniform rows get no vote in choosing the offset (a blank half-pane would
elect a shift that saves nothing); the detector refuses a region off the compositor's 4×2 CELL grid
— ⚠ NOT a firmware rule: mode 9 takes full uint16 coords (`zlib_glue.c`) and `rect_copy_4bpp` has
a nibble path for an odd left/width; the constraint is OURS, because `moveCells` moves the per-lens
`unknown` marks cell-quantised (`CW`/`CH` are `X_STEP`/`Y_STEP`).

### 31.4 The bug inside the first draft of it

The byte verification advanced its cursors AND indexed by the loop variable (`pix[a + 2i]`), so it
declined every shift there is (a probe showed it finding real translations — `dy=-110`, 278 rows
matching — then failing verification on the first row); the first live measurement after the "fix" was unchanged. It failed
SAFE — only a measurement found it; the positive case of the unit pin is the pin for it.

**A second on a re-read:** the offset sweep runs `dy = -h + 2` stepping by 2, so for an ODD region
height every candidate offset is odd and the copy lands on an odd row. `detect` requires an even
height. 🔴 The first write-up (and the code comment) said the firmware refuses an unaligned mode-9
rect in silence — **false, asserted without reading `zlib_glue.c`**; mode 9 has no alignment
requirement. The real consequence is confined to the `unknown` cell map (matters only after a lost
flush); bookkeeping hygiene, not a wrong frame. Unreachable today (`layout.content.h` is even; no
window returns an odd exclusive rect). Pin lessons: the failing combination is odd height AND an
odd shift (the first pin used the 40 px shift and passed with the guard removed; watched to fail
only with an odd shift, `src=(16,81 608x368)`); the pin holds the guard to PARITY, not size.

### 31.5 What it costs now

| | before | after |
|---|---:|---:|
| entering history (not a translation — correct) | 8,405 B | 7,962 B |
| steady-state history scrolls | 9,756 / 11,086 / 11,216 B | 3,815 / 5,583 / 5,401 B |

**~11.1 KB → ~5.4 KB**; through the table above ~1,193 ms → ~526 ms (MEASURED bytes, MODELED ms).
What remains is the exposed strip: `HIST_STEP` is 5 lines, the strip 106 px, five dense lines
encode to 3–5 KB; the only other lever is the step size (a design decision). Also `Gray8.blit`
copies whole rows with `System.arraycopy` when nothing clips (pinned in eight clipping shapes).

**How "no rendered surface changed" is checked:** the 49 snapshot scenes are NOT byte-comparable
between runs (the live throughput readout). Keep BOTH installs on disk (build, copy
`desktop/build/install/desktop` aside, `git stash`, build, copy, `git stash pop`) and run them
within a minute: **46 of 49 differ only inside the status readout** (x∈[240,400], ≤16 rows),
`10-silent.png` byte-identical, three are live data (`11-files-locations`,
`38-music-mode-480-bars`, `39-music-mode-288-scope`). ⚠ A plain `diff -rq` always reports all 49.

### 31.6 🔴 A separate finding: the documented latency curve describes four hours

`overview.md` §5.2's `ms ≈ 60 + bytes/50` (n=1,488; 6–15 KB at a median 201 ms) is one session:

| when | n | < 500 B | 2–6 KB | 6–12 KB |
|---|---:|---:|---:|---:|
| 08-30 | 1,130 | 60 ms | 142 ms | **196 ms** |
| 08-31 00:00–03:00 | 3,038 | 55–74 ms | 113–142 ms | **198–265 ms** |
| 08-31 13:00–19:00 | 7,025 | 73–78 ms | 465–812 ms | **1,087–1,286 ms** |

A step change between 03:00 and 13:00 on 2026-08-31: the FLOOR barely moves (55–78 ms) while the
TRANSFER term collapses ~6× (~50 KB/s → ~7 KB/s, the §5.1 stock figure). 10,063 of 11,210 flushes
are on the slow side; Adam's 1–1.5 s agrees. Cause: the radio PATH (§32.2). `CLAIMS.md` regrades it.

### 31.7 Pins

`Review30Test`: `theCanvasShiftDetectorFindsATranslation` (right offset, grid-legal,
byte-identical; unchanged / unrelated / under-floor / unaligned declined; the sub-band form
exclusive mode uses); `aCanvasScrollShipsTheShiftNotTheScreen` (a real shell over the sim: a scroll
costs under a third of a full change of the same window — no absolute byte number; it also reads
both SIMULATED PANELS through `sampleIdle`, asserts the panel is not blank first, watched to fail on
one flipped pixel); `theWholeRowBlitAgreesWithThePerPixelOne`. All failed against the unfixed tree.

🔴 **A coverage gap closed:** `paintExclusiveDelta` had NO coverage — the walk's
`SurfaceWindow.paintExclusive` returned an empty list for `full = false`, and exclusive mode
SWALLOWS every ring input (§4.9), so nothing ever asked for a delta. The walk's window now paints a
translating band (a strict SUB-rect of `safe`) and asks for four renders on entering exclusive
mode: 52 exclusive deltas, ~50 declared translations, oracle green. **A paint arm that returns
nothing, or a mode that never invalidates, is a function the oracle cannot see.**

### 31.8 A second, unfinished thread: the intermittent `queued=1` settle

`:core:test` failed roughly one run in four with `shell did not settle: queued=1 reports=0
status='ok'` across five classes (`OracleWalkTest`, `GamesWindowTest`, `ActivationTest`,
`LongPressTest`, `MusicModeTest`), never the same twice; reproduced on the unmodified tree.
Established: `OracleWalkTest.busyThreads()` reported **no thread with a `wm.damage` frame** — the
loop is parked or ended, not busy; no `Dispatchers.Default` starvation by our own code explains it; `msgs` is `Channel.UNLIMITED` and
never closed; `loopLaunched` is never reset but `startLocked` launches the loop unconditionally. Instrumented: `post()` undoes its own count on a refused
`trySend`, loudly; `loop()`'s `finally` drains what is left and decrements for it;
`quiescenceReport()` says `LOOP-ENDED` or `in=<Msg>/<ms>ms`. ⚠ Eight clean runs after is roughly a
1-in-10 outcome if nothing changed — **not fixed.** The next failure names which case it is.

### 31.9 Battery

core 459 · desktop 11 · selfcheck 189 (ALL PASS ×11) · snapshots 49 × two builds back to back ·
epub 58/58 · music · games · lint 0 · APK builds. `:core:test --rerun-tasks` ×14 with no failure
(still not proof for §31.8).

## 32. The latency pass (2026-09-05, Adam's ask) — the survey, twelve changes, and the joint plan

Adam: *"tell me all of the things that can be done across the whole scope plus each individual
window to optimize it for latency and quick response and quick loading with minimal impact on
design aesthetic or good looks or features and usefulness"* — *"do all the things you can do
without me."* The phone APK driving the glasses is the priority.

### 32.1 What the survey found

Where link time goes (MEASURED, 11,206 acked flushes):

| flush size | share of flushes | share of ack time |
|---|---:|---:|
| < 500 B | 67 % | 35 % |
| 0.5–3 KB | 24 % | 24 % |
| ≥ 3 KB | 9 % | 41 % |

Op mix: 25,863 deltas, 4,708 copies, 420 stereo pairs, 94 keyframes. Wheel flushes (`+switcher` labels): median
0.8–0.9 KB, p90 2.5–3 KB, median ack 119–133 ms.

Levers, ranked: (1) the radio path (§32.2); (2) the texture cache for text — a list row ~1–2 KB of
pixels today, 8 bytes plus the string as mode 14, no fid (built §40.6/§41.4); (3) a reserved window
slot for input — the pump filled all three slots, so a tap's first flush could wait behind three
150–1,200 ms frames (shipped, §32.3); (4) motion adapted to the link — the wheel's 4 repaint frames at
~0.9 KB are ~0.8 s of link per notch through the phone (modeled; shipped for the wheel); (5) host
CPU on the loop — `price()` recompressed every candidate per pair, every drawn string a fresh
bitmap, the state file written on the loop (shipped, pixel-identical; the numbers in §32.4); (6) wrap cost — the Reader
measured one platform measure per WORD: 13–80 ms per book on the PC (MEASURED, three books, AWT),
seconds on Android (MODELED) (shipped); (7) per window: Reader extraction 24–226 ms per book
(MEASURED, all 58), no layout cache across height/scale, a book opened first on the replica is a
full EPUB transfer; tmux 1 s polling averages 500 ms of lag (control mode `tmux -C` is the
redesign), a fresh `ssh` per poll (shipped: multiplexing); Torrents' `Http` `disconnect()` after
every request (shipped: keep-alive); Music Mode's visualizer (off by default, 8 fps on) a flush per
frame; the rest nothing significant.

### 32.2 🔴 The slow regime is the phone's radio path — and the captures said more than we read

§31.6's step change is a change of RADIO PATH, not time (grade **C**): the fast hours are the
PC-direct sessions of §11–§12; the slow hours carry stall notes naming `aphone` and `damage.log`
reads `driving via remote:aphone` — the PC shell through the PHONE's BLE (the pre-§19 mode). Not
**M** because the journal carried no transport field (it does now, `via`); confirmed **M** in §33.1.
The ~6× is inside the phone's BLE stack, not the glasses.

**The captures:** `overview.md` §5.1, `CLAIMS.md` row 44 and `captures/README.md` all said handle
65's connection setup was outside both windows and no `LE_Connection_Update` was ever issued.
`research/linkparams.py` (new, offline, stdlib) says otherwise (grade **M**): both captures hold the
Enhanced Connection Complete for all three handles; handle 65's peer address equals the RIGHT lens;
it runs at **30 ms** while active and the **glasses** move it to **90 ms / slave latency 4** when
idle (three L2CAP 0x12 requests in `allbutimages.log`, each granted with an
`LE_Connection_Update`); DLE on (247 B); no PHY updates. What stays true: the official app never
asks on its own initiative for 65. All three documents corrected. At 30 ms and ~1.6 packets per
event you get 7–13 KB/s; whether `CONNECTION_PRIORITY_HIGH` (11.25–15 ms) is granted is answered in §33.2.

### 32.3 What shipped — twelve changes, each self-contained, no rendered surface changed

1. The journal carries `via`, `handleMs`, `assembleMs` per submit (`Journal.flushSubmitted`,
   `Shell.pump`); `tools/journal_report.py` reads by hour, `via`, size band, and prints every
   link/fault/panic note.
2. `Compositor.compressCache` memoises `compress(rect)` for one assemble.
3. Both rasterizers cache measures and coverage (`core/text/GlyphCaches.kt`, `AwtText`,
   `AndroidText`): keyed by text + RESOLVED font; wholesale clearing at 16 k measures / 8 MB of masks.
4. `Wrap.wrap` decides from an additive estimate outside a ±24 px band and measures exactly inside
   it; each distinct word measured once. `WrapEstimateTest` pins equality with the every-candidate
   loop for an additive rasterizer and one kerning a full pixel tighter at every space.
5. One window slot reserved for input (`Shell.pumpPriority`): the pump after a ring event or typed
   line may fill the window; every other pump stops one short.
6. `LinkState.floorMsEma` (flushes < 400 B) and `transferMsPerKbEma` (≥ 1 KB) tell the regimes
   apart (~20 and ~125 ms/KB measured); **the wheel spins in 2 frames instead of 4 above
   50 ms/KB**; nothing adapts until a ≥ 1 KB flush has been timed. `DESIGN.md` §6.3.
7. The state file is written off the loop (`Persistence.saveAsync`; the shutdown save synchronous).
8. `Http.request` keeps connections alive (`disconnect()` only on failure; POSTs never retried).
9. Remote tmux hosts multiplex one ssh connection (`ControlMaster=auto`, `ControlPersist=60`,
   `ControlPath=~/.damage/ssh-%C`; falls back to plain with a warning).
10. The APK reports its connection parameters and PHY (`BleTransport`, Nordic 2.7.5's
    `setConnectionParametersListener`, the priority request's `.with` callback, `readPhy()`) into
    `LinkState.linkParams`; journaled as `kind: "link"`.
11. Every host serves `GET /journal?token=T[&tail=N]` on the replica server (200 with the token, 403 without).
12. `research/linkparams.py`.

Not touched on purpose: scroll step sizes, list/doc slide frame counts, the 5 s idle chrome tick,
Main's rest repaint, the visualizer rate.

### 32.4 What it measured

No rendered surface changed (the §31.5 method with a Java comparer): 49 scenes — 2 byte-identical,
45 differ only inside the status readout, 2 live-data. First compose/assemble numbers, PC, sim: the
Main keyframe handle 30 ms / assemble 21 ms; a delta 13 / 9 ms; over a 22-flush scratch session
median 4 / 2 ms, p90 13 / 9 ms. Reader, PC: extraction 24–226 ms per book (all 58); the wrap
13–80 ms (three books, 3k–33k lines). The scratch sim journaled `transfer 61 ms/KB — SLOW regime`
(the sim models the stock curve), so the wheel spins in 2 frames under `--transport sim`; the
harnesses run instant timing and stay at 4.

### 32.5 Battery

core 462 · desktop 11 · selfcheck ALL PASS (283 oracle runs; ×10) · snapshots 49 × three · epub
58/58 · music · games · lint 0 · APK builds · `/journal` live.

### 32.6 What is owed — the joint plan, in order

Superseded by §33.7 → §37.3 → §40. For the record: deploy + APK 30/0.30; read the phone's journal
after a day (`curl -s 'http://aphone:7403/journal?token=…' | python3 tools/journal_report.py -`);
the radio work (if HIGH is refused, re-request; if granted and still ~125 ms/KB, a phone BTSnoop via
the bug-report mail path); the texture cache on glass then adopted; verdicts on the 2-frame wheel
and the reserved slot; per window: tmux control mode, the Reader's phone-side wrap + layout cache,
prefetching the open book, a persistent content channel, cold-start timing (parallel arm connects,
the 800 ms prelude settle, the 2 s capability re-ask).

## 33. The live measurement, driven from the PC (2026-09-05, Adam: "I don't have a day")

APK 30/0.30 installed and driving; the PC drove the phone's shell through its replica WebSocket
(`tools/glassdrive.py`, a mirror snapshot between phases) and read `/journal` back. Ten minutes,
456 acked flushes, gestures 2.5 s apart so every flush is ISOLATED. Walk: wake → Main ×6 → Reader
→ Classics → Frankenstein → 6 notches and back → Tmux live pane → 4 notches of history → the
switcher chord, 3 notches, cancel → Torrents ×8 → Main → silent. No irreversible row tapped.

### 33.1 The daily path, measured on the phone itself (grade **M**)

| flush size | n | median ack | p90 ack | median handle | median assemble | p90 assemble |
|---|---:|---:|---:|---:|---:|---:|
| < 500 B | 283 | **72 ms** | 231 | 74 ms | 53 ms | 79 |
| 0.5–1.5 KB | 93 | 203 ms | 815 | 81 | 29 | 90 |
| 1.5–3 KB | 38 | 358 ms | 851 | 107 | 78 | 112 |
| 3–6 KB | 33 | 667 ms | 838 | 114 | 78 | 111 |
| 6 KB + | 9 | **1,036 ms** | 1,543 | 127 | 84 | 105 |

Five days of the phone's journal (28,657 flushes, 08-31 → 09-05): 68 · 200 · 390 · 641 ·
**1,237 ms** by the same bands. **The phone path IS the slow regime**: ~120 ms/KB above a ~70 ms
floor, ~8 KB/s on big flushes. Largest of the walk: the Torrents list opening, 11,050 B, five
deltas, 1,543 ms; the Main keyframe 9,226 B, 1,276 ms; a Reader notch through the cover image
8,427 B, 1,170 ms. (⚠ handle/assemble here double-count — §35.1.)

### 33.2 🔴 HIGH priority IS granted — and it does not help

The `link` notes at 15:48:11: **`L 15.00ms/1/5000ms phy 1M/1M · R 15.00ms/1/5000ms phy 1M/1M`** —
15 ms interval, slave latency 1, 1M PHY, both arms — `requestConnectionPriority(HIGH)` is honoured;
the transfer term still ~120 ms/KB. The
interval is not the wall. Candidates left: packets per event (the phone's write path, one write per
callback), BT/Wi-Fi coexistence, the glasses' receive path. The regime EMA flipped to SLOW at
15:51:52 (69 ms/KB); the wheel spun in 2 frames from then.

### 33.3 🔴 The phone's CPU is now a term of its own

PC: ~4 ms handling + ~2 ms assembling. Phone: a median 74–127 ms handling and 53–84 ms assembling
per flush (⚠ §35.1: `handleMs` INCLUDES the assemble). Splitting the loop time is the next instrumentation.

### 33.4 Lost acks, and what they cost

At 15:54:05 three fragment acks were lost together (`msgId 3/4/5 pending across a full counter
cycle`) and the shell raised the fault notice over the book. A lost ack held its window slot until
the msgId cycle came round (249 messages). Five days: 49 lost acks (31 on 08-31), 2 full-window
stalls of 25 s and 48 s, 55 control-lane "write characteristic gone" edges, 5 failed flushes
(supervision timeouts). ⚠ §34.3: 45 of the 53 were session-start control pendings, not image
losses. The references slide the window through up to ~3 missed acks (`overview.md` §5);
releasing an earlier pending image ack on a LATER msgId's ack was built in §34.1.

### 33.5 What the walk also showed

The switcher from Main centred on the most recent window (§1.3, as designed); Frankenstein's first
open went to the chapter picker; the tmux quick-keys list sits one tap below the pane; every
snapshot matched the mirror.

### 33.6 Instruments

`tools/glassdrive.py HOST TOKEN [--pace S] STEP…` — gestures, `wait:`, `pace:`, `snap:PATH.png`
(both lenses at 1×), `status`; the chord is `pace:0.3 hold release double pace:2.5`.
`tools/journal_report.py` from a file or `-`.

### 33.7 What is owed, re-ordered by what this measured

1. Release pending image acks on a later ack (built §34.1). 2. Split the phone's loop time (built
§34.1/§34.4). 3. The radio wall above the interval: a BTSnoop with the APK driving (bug-report mail
path) to count packets per event; a Wi-Fi-off session for coexistence — still open. 4. Mode 14 text
(built §40.6/§41.4).

## 34. The pending-ack release, the CPU split, and the re-walk (2026-09-05, evening)

Adam: *"Build the pending-ack release and the CPU split, then re-walk."* APK 0.31 installed; the
§33 walk repeated, 341 isolated flushes; a second cut staged as 0.32.

### 34.1 What was built

- **A later image fragment's ack releases every earlier image pending as lost**
  (`CfwTransportBase.releaseEarlierImagePendings`): the permit comes back at once, the flush fails
  with a named reason and the compositor re-sends from the truth; control-lane pendings never
  compared; a late ack that does arrive is reported as late. `PendingAckReleaseTest` drops one ack
  (`SimTransport.notifyFilter`) and pins the prompt failure, the freed slot, the fault, the repair;
  a second case pins nothing released without a loss.
- The journal's split: `handlerMs` and `mirrorMs` inside `handleMs`; `truthMs`, `compressMs`,
  `compressN` inside `assembleMs`.

### 34.2 What the re-walk measured (APK 0.31, isolated, grade M)

| flush size | n | ack med / p90 | handle | handler | assemble | truth | compress (misses) | diff + plan |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| < 500 B | 205 | 77 / 221 | 43 | 0 | 34 | 9 | 0 (4) | 22 |
| 0.5–1.5 KB | 91 | 206 / 411 | 98 | 9 | 27 | 6 | 1 (6) | 20 |
| 1.5–3 KB | 25 | 329 / 495 | 102 | 10 | 73 | 10 | 8 (7) | 49 |
| 3–6 KB | 17 | 543 / 708 | 126 | 27 | 75 | 8 | 8 (5) | 55 |
| 6 KB + | 3 | 1,140 / 1,295 | 176 | 103 | 83 | 10 | 18 (5) | 45 |

The wire unchanged from §33. Host totals: handle 26.4 s = handler 8.9 + mirror 0.0 +
pump-before-assemble 17.5; assemble 15.4 s = truth 3.3 + compression 0.8 + diff and plan 11.4;
against 67.5 s of ack. Compression ~2 % (the memo works); truth render 8 %; diff and plan 27 %
(20–55 ms per flush); "painting ~63 %" — ⚠ overstated, §35.1 corrects. The mirror scan is zero (it
skips while anything is in flight). The wake from silent: 7,454 B, 194 ms painting + 107 ms
assembling before a 1,140 ms ack.

### 34.3 🔴 §33.4's "lost acks" were mostly not image losses — a false alarm fixed

The re-walk's four "lost ack" faults were msgIds 3–6 at session start, reported only when the
counter cycled; the release rule never fired because they are not image pendings. Five days
recounted: **45 of 53 faults are msgIds 3–8 at session start** in 16 episodes; the four real image
losses are the clusters 56–58, 114–117, 198–202, 245–248. The session-start ones are the carrier
CREATE's re-sends of the eaten-message class (§12): the first copy lands in the previous session's
teardown, the 2 s re-ask is answered, and the eaten copy's pending sits until its msgId comes round
— no slot held, nothing lost, but a `Log.e` the phone turned into an error notice on the glasses
("msgId 3 reused while its ack is still pending") six minutes into every session. Fixed: a control
pending reaching the cycle is a **fact** (`Log.w`, `TransportEvent.Note` journaled as
`kind: "control"`, saying whether a re-send was answered); an image pending reaching the cycle is still a
fault. Also: three eaten CREATEs per start ≈ 6 s of cold start per link edge, of which the phone
had 55 in five days. `CAPABILITY_REASK_MS` is a radio constant — an experiment with Adam, not a
blind change.

### 34.4 The second cut, staged as 0.32

Inside the pump per flush: `slidesMs`, `chromeMs`, `overlaysMs`; across the message `textMs` (time
inside the rasterizer's `draw`, both platforms feed `TextProfile`).

### 34.5 What is owed

Read the paint split on 0.32 (§35); the release rule has not yet met a real loss on hardware (it
will show as `ack lost — msgId N (sent after it) acked first`, or `late ack` if it fired early);
§33.7's radio item.

## 35. The paint split read (0.32), and what it corrected (2026-09-05, evening)

0.32 walked (368 isolated flushes), then a WARM second pass without reinstalling (32 flushes).

### 35.1 🔴 `handleMs` includes the assemble — §33.3 and §34.2 counted it twice

The split's "unaccounted" remainder matched `assembleMs` band for band (49/46, 83/83, 81/79,
91/90): `handleMs` is measured at SUBMIT, after the assemble. Corrected totals over the 0.32 walk:

| term | total ms | share of host time |
|---|---:|---:|
| the compositor's **diff and plan** | 13,232 | **50 %** |
| the message handler's paints (window opens, wakes, pane frames) | 6,165 | 24 % |
| the per-lens truth render | 3,498 | 13 % |
| chrome sync | 1,203 | 5 % |
| compression (memo misses) | 844 | 3 % |
| slide steps | 539 | 2 % |
| overlays (wheel, notice) | 193 | 1 % |
| text drawing, inside all of the above | 954 | 4 % |

Host time 26.2 s against 88.6 s of ack time. `Journal.kt`, the report and `CLAIMS.md` carry it.

### 35.2 What the two passes said

- **The diff scan**: `dirtyCells` visited every cell of the scan area with a boxed hash lookup per
  cell (~31k cells per lens per iteration, up to six iterations).
- **The tmux pane, live: ~130 ms of handler per pushed frame**, cold OR warm (handler 104–163 ms,
  text 1–2 ms): a pushed frame is a new list, so `FlowRender`'s slot cache missed on every one.
- **The 631 ms Torrents open was cold code**: 41 ms warm for the same 10,945 B list; Reader open
  94–119 ms cold, 72 warm; Main 20–56 either way — ART's first execution of each paint path.
- The wire unchanged (73 · 275 · 352 · 660 · 1,100 ms by band).

### 35.3 What was built (APK 0.33 staged)

`Compositor.dirtyCells` is a tight mismatch scan (each cell-row's two pixel rows as one loop over
the raw arrays; the map touched only for cells that differ or are unknown; `DirtyCellsTest` pins it
cell for cell against the old loop). `FlowRender` memoises the wrap per line text (width and epoch
the identity; 4,096 lines bound it; `FlowRenderMemoTest`). The `handleMs` definition corrected.

### 35.4 What is owed

Walk 0.33 (the diff term should fall by most of its 13 s; the pane frame from ~130 ms to its
changed lines); then the truth render (13 % — both lenses re-rendered every assemble). §34.5, §33.7.

## 36. The silent glasses (2026-09-05, 19:53) — the incident, its cause, and the fix

Adam, wearing the glasses for the first time all day: *"no display whatsoever … I tried touching
both touchpads to activate or deactivate the firmware-level Silent Mode … that doesn't do anything
either … is this something you did?"*

### 36.1 What happened, from the phone's journal (grade M)

Until 19:52:00 every frame acked (the shell in its own silent mode, one clock flush a minute). At
19:53:00 the glasses answered a 37-byte clock delta with `ImgResCmd UPGRADE_IMAGE_RAW_DATA_FAILED
(5)`, and every frame after it — the 860-byte silent keyframe accepted thousands of times, then
20 KB window keyframes once Adam woke the shell. The recovery rule (round 6: three failures → panic
→ keyframe; three failed keyframes → halt until content changes) met live content and became a
loop: **266 keyframes, 105 panics, 40 halts in fifteen minutes, one 20 KB refusal every 3.5 s.** A
session restart at ~19:55 (six eaten CREATEs) did not clear it; the link never dropped; the
both-temple long-press did nothing while the lease was held. Recovery (Adam's hands): Target →
SIM (20:12:37, the repeats stop), phone Bluetooth off, both-temple long-press → **"Silent Mode
Off"** (so it had been ON), a double-tap brought the firmware menu, another dismissed it, Bluetooth
on, Target → glasses, first accepted frame 20:17:07.

### 36.2 The cause

**The firmware's Silent Mode refuses every image** (status 5, measured). The glasses push the state
on change: sid-0x09 `commandId = DeviceSendToAPP (3)` with `DeviceSendInfoToAPP` in root field 5,
`silentModeSwitch = 2` (Even's schema, V; Faceclaw's `parseSilentModePush`, C), and the settings
READ response restores it in the device-info block's field 14 (V). Our transport parsed neither
(the push logged at debug as "a settings frame outside the capability gate"). The shell did not
know the glasses were asleep; its reaction was the loop — the likeliest reason the temples could
not get through — and the lease we kept renewing is why the stock firmware could not paint. What
put the glasses into Silent Mode at 19:53 is not in the journal (the push is journaled now). Was it
the software? The refusal is the firmware's; the reaction was ours and predates the day — but 0.30
was the first APK on glass since 0.16: a shell that cannot recognise a sleeping display is the
defect, whichever build shipped it.

### 36.3 The fix (APK 0.34 staged; the service on the same core)

- Wire: `SettingsMsg.parseSilentModePush` / `parseSilentRestored`, `TransportEvent.SilentMode`,
  `LinkState.glassesSilent`; the seam carries it.
- **The shell sleeps with the glasses** (`Shell.enterSilentGlasses`): nothing is sent; the **lease
  is released on purpose** (`Transport.setLeaseWanted(false)`) so the stock firmware owns the
  display and the temples; one phone notice names the both-temple gesture. Fallback for a missed
  push: three consecutive ImgResCmd refusals; the 60 s settings poll's READ carries the state. (The
  black-keyframe probe built here was retired in §38.)
- Rule amended (`CLAUDE.md`, `DESIGN.md` §1.6): the lease is held while the glasses are awake and
  dropped on purpose while they are silent.
- The simulator models it (`GlassFirmwareSim.setSilent`: refusals, the push, field 14; a knob
  withholds the field). `SilentGlassesTest` ×3, run eight times clean — after its own settle was
  corrected to decide on ONE evaluation (§27.6's trap fired again in a new test).

### 36.4 What is owed

1. On glass: toggle Silent Mode with the APK connected; read `/journal`'s `silent` notes; check the
   temples respond while the shell is asleep (the wake measured in §42.0; the temples question stands).
2. Whether the firmware enters Silent Mode on its own (wear detection, idle) — the journal will say.
3. §33.7, §34.5, §35.4 stand.

## 37. The latency plan for the next session (2026-09-05, evening) — Adam's rulings and the order

Adam, after 0.33 on glass: *"scrolling the list of apps in Main takes one full second between the
scroll action and a visible response … while scrolling within Reader is twice as fast. I wonder
why. Similarly, Tmux scrolling once within History mode is a little faster than before, but not
much."* Rulings: slide frames become a Global setting with the default where it is; the texture
cache is adopted as far as it goes; a live window may keep the link busy while it is active.

### 37.0 🔴 FIRST THING IN THE NEW SESSION: the wake from Silent Mode must REBUILD the session

> **Built in §38.** Kept as the design record.

**Measured on glass with 0.34 (2026-09-05 22:04):** both halves of §36's wire fact work (the READ's
restored state put the shell to sleep at 22:04:02; the push OFF parsed at 22:04:28 and the shell
woke) — then the glasses **kept refusing every image** for more than a minute after saying they
were awake (three 136-byte frames refused at 22:04:28; probes refused at 22:04:43, 22:04:44,
22:05:28). **Leaving Silent Mode ends the firmware's EvenHub page; nothing paints until it is built
again.** Faceclaw resets its layout on the foreground-exit events; G2CC (*"remarkably robust with
its connection"* — Adam) recovered by a response-gap watchdog that RECONNECTED. Grade: the refusals
M; the cause I, corroborated by both references.

The design (built in §38): wake = rebuild the session (`Transport.restartSession` + the keeper);
retire the raw-image probe (no image is accepted until the rebuild), the 60 s READ as the fallback
for a missed push, a refusal-streak sleep whose READ says "not silent" retrying a restart per pacing
tick (60 s) and on the first ring event; journal system events 4/5/7 (`FOREGROUND_ENTER`/`EXIT`,
`SYSTEM_EXIT`, dropped unseen in `handleInput` until then); the simulator models the teardown
(`carrierLost`); skip the mirror-agreement check while asleep (the release painted the mirror's
stock pattern: `DIVERGE: RIGHT: 5468 px differ` at 22:04:02, a false alarm). Recovery on 0.34 =
§36.1's (Target → SIM → glasses).

### 37.1 The two defects the walks measured but did not fix

- **Chrome-only flushes** (`DESIGN.md` §8.3 violated): the throughput readout changes after every
  ack, and every content-neutral repaint set the chrome dirty and shipped the digits alone — **149
  of the 0.32 walk's 320 flushes** (11.4 s of ack, 23 KB), each a 70 ms floor and a window slot,
  sometimes between a gesture and its first frame. Built §40.1.
- **The first flush of a list notch is the heavy one**: `Shell.startListSlide` damaged the whole
  lens band in the same flush as the first slide step, so the first visible change waited for
  3–6 KB; Reader notches send the copy and a 1–4 KB strip first — why they feel twice as fast. Built §40.2.

### 37.2 What the 0.32 walk measured per notch (grade M, phone path)

| surface | flushes | first flush | first visible change | total bytes | wall |
|---|---:|---:|---:|---:|---:|
| Reader page notch | 3–5 | 1.2–4.3 KB | 221–625 ms | 1.8–8.8 KB | 234–1,209 ms |
| tmux history notch | 1 | 2.4–4.3 KB | 352–645 ms | same | same |
| Torrents list notch (Main is the same shape) | 3 | 5.9–6.0 KB | 830–860 ms | 7.4–7.7 KB | 1,020–1,221 ms |

**Time to first visible change is the metric** (`DESIGN.md` §8.6); bytes in the first flush decide it.

### 37.3 The order of work

> **Items 1–4 and the watchdog were built in §40; the walk is §41.0.** Adam's order:

1. The chrome-only flush defect (§37.1).
2. First-visible-change ordering for list notches: first flush = the two band copies + the strip
   (< 500 B); the lens repaint one pump later; a canvas notch copy first, fill second when the fill
   is over ~1 KB. Target: Main/Torrents ~850 → ~150 ms; tmux history ~500 → ~100 ms with the strip
   ~400 ms later.
3. The `Slide frames` Global setting (`DESIGN.md` §4.2, §6.3): `off · 2 · 4 · auto · 8 · 12`, `auto` the default.
4. The texture cache on glass, then adopted behind a setting — chrome and list rows (mode 14 text,
   mode 13 icons), then tmux lines; lease-scoped.
5. Walk 0.33's rewrites (the diff scan, the tmux memo); then the truth render (13 %).
6. §33–§36's remaining items: the cold-start re-ask (`CAPABILITY_REASK_MS`), the radio's slave
   latency (a firmware-side ask), the wheel as a translation, the silent-mode push on glass.

Every step: build → battery → `installDist` → selfcheck ×3 → walk with `tools/glassdrive.py` →
`/journal` through `tools/journal_report.py` → record the per-gesture first-flush numbers.

### 37.4 What is settled and must not be re-argued

Slide frame DEFAULTS stay; only the setting is new (Adam). Live windows (tmux, Music, Torrents)
keep their cadence while active (Adam); parked windows hold no loop (`DESIGN.md` §4.6). The wheel
spins in 2 frames on a measured slow link (§32) — an on-glass verdict still owed. The lease is
dropped on purpose while the glasses are silent (§36). New windows meet `WINDOWS.md` §6 and ship
with their measured latency profile.

## 38. The wake from Silent Mode is a session rebuild (2026-09-05, late) — §37.0 built

Adam: *"fix the handling so that DamageWM can recover from a firmware silent mode turning on and
then off … G2CC handles this well, so DamageWM should recover from it in a similar way. G2CC's
connection to the glasses was remarkably robust all the way around, so we should definitely use it
as an example to follow where-ever it makes sense (and does not increase latency or cause other
problems)."*

### 38.1 What the phone's journal said (grade M, read through `/journal` at 22:23)

| when | what |
|---|---|
| 22:04:02.617 | the new session's first flush (SILENT, 136 B) submitted |
| 22:04:02.685 | `silent: glasses asleep` — the READ at session start (field 4.14) |
| 22:04:02.689 | that first flush **acked OK** (67 ms) — the fresh session's warmup had passed too |
| 22:04:02.789 | `divergence: RIGHT: 5468 px differ` — the released lease painted the mirror's stock pattern; false alarm |
| 22:04:03.764 | the probe (msgId 10) refused, status 5 — one second after the same session accepted two images |
| 22:04:28 | the push OFF parsed, the shell woke, took the lease back — three 136-byte frames refused (msgIds 18–20); asleep again on the streak |
| 22:04:43 → 22:08:28 | every probe refused, on input and on the 60 s pacing |
| 22:09:16 → 22:09:25 | Adam's Target → SIM → glasses: a fresh session; first flush acked at 22:09:25.461 (42 ms), then a 5 KB Main frame at 745 ms |

Two facts: **a fresh session opened while the glasses are silent gets its warmup and first flush
accepted, then everything refused** (n=1); after the push OFF nothing is accepted until a fresh
CREATE. Reading (grade I, consistent with Faceclaw's *"silent mode blocks app launches"*): **Silent
Mode ends the firmware's EvenHub page**; a page created while silent lives about a second; a page
ended under Silent Mode stays ended after it. No exit event (5/7) was in the journal because none
was journaled.

### 38.2 What G2CC does — the pattern followed, and what was not taken

G2CC's `ConnectionService` (read-only): a response-gap watchdog (no response for 3 s, six bad ticks,
then a cheap acked probe write to tell an ended slot from a keepalive-ack wedge — the 2026-07-21
lesson, 1,639 reconnects in a day before it) → `recoverSession()` = teardown + reconnect (direct to
cached lens addresses, no rescan) + cold-launch, one recovery per 10 s; a lens dropping while live
is re-launched (`COLD_INIT`) when autoConnect brings it back. It never knew Silent Mode by name.

- **Taken: the rebuild** — a fresh session through the keeper (connect, prelude, READ, CREATE,
  lease, warmup, keyframe). Faceclaw's lighter in-session re-CREATE is unmeasured on our glass; the
  full rebuild is measured to work (22:09:25). Cost: the reconnect's seconds, once per wake.
- **Taken: paced recovery** — a rebuild at most once per pacing (60 s), only when the glasses say
  they are awake.
- **Not taken then (built §40.5): the response-gap watchdog** — our refusals are explicit (status 5).
- **Not taken: the direct reconnect to cached addresses.** Our phone transport always scans
  (filtered on the remembered pair); against a pair not advertising a direct connect would sit in
  the platform's own connect wait. Unmeasured either way.

### 38.3 What was built

- **`Transport.restartSession(reason): Boolean`** — in `CfwTransportBase`: `running`/`started`
  false FIRST (so the disconnect is ours and reported once), `disconnectLink()` under
  `NonCancellable`, then `onLinkDown("restart: …")`. Refused (false, logged) when no session is
  started or one is mid-start. A `restart` journal note. `PathTransport` delegates; the seam client
  forwards `t="restart"` (unverified over the seam — the dev override only).
- **`Transport.probe` is gone**; `ImgWork.Raw` stays for the warmup.
- The wake (`wakeGlasses` → `requestRebuild`) calls `restartSession`; this instance stays asleep
  until the keeper restarts it. `silentTick` (every 60 s and on a ring event): if
  `LinkState.glassesSilent` says silent, wait; if awake and the shell still sleeps (a refusal streak
  with no push — the 22:04:28 shape), ask for the rebuild once per pacing.
- **`Shell.start` adopts the glasses' state** from the new session's READ before its first frame (a
  same-instance restart carried the old sleep over before).
- No mirror-agreement check while asleep (`checkMirrorAgreementInner`).
- System events 4/5/7 reach the journal as `event` notes (`CfwTransportBase.routeEvent`); nothing keyed on them yet.
- The simulator: `GlassFirmwareSim.carrierLost` set by `setSilent(true)` (with `layoutCreated`
  cleared), cleared only by a CREATE; images refused while silent or lost — except a fresh CREATE's
  warmup (the stricter side of the n=1 observation). Against it the §36 wake is refused, which makes
  the test non-vacuous.
- Tests: `SilentGlassesTest` on a keeper rig (the push OFF rebuilds exactly once — attempts 2, a
  second prelude and CREATE, `carrierLost` cleared, lease back, belief = glass, zero refused
  flushes; three refusals with no push and no field 14 sleep the shell and the next check rebuilds;
  the system events are journaled and not inputs); `ShellKeeperTest.aRestartRequestRebuildsTheSessionOnce`. Both ×3 clean.
- Docs: `CLAUDE.md`, `DESIGN.md` §1.5b, `IMPLEMENTATION.md`, `DAILY.md`, `REMINDER.md`. APK 0.35.

### 38.4 What is owed — on glass, with 0.35

1. Toggle Silent Mode with the APK connected; read `/journal` (`silent: glasses asleep`, the lease
   release, `silent: glasses awake … rebuilding`, `restart: …`, the keeper's `link ended: restart: …`).
   **Record the blank stretch** from the
   push OFF to the first `done ok` (scan + connect + 800 ms settle + READ + CREATE + any
   eaten-CREATE re-asks + lease + warmup + keyframe); if long, the direct reconnect (§38.2) and
   `CAPABILITY_REASK_MS` are the levers. (Measured §42.0: 19 s on 0.38.)
2. The `event` notes: do 5/7 arrive when Silent Mode begins, ends, or when a CREATE-while-silent's
   page ends? If an exit event reliably precedes the refusals, the rebuild can key on it.
3. The temples while asleep (lease released) — §36.4.
4. The refusal-streak path with the glasses AWAKE (a page that ends for another reason): the
   rebuild should follow within a pacing or on the next ring event. Unobserved on glass.

### 38.5 A proposal, not built — G2CC's response-gap watchdog

(Built in §40.5 at Adam's word.) A session whose acks simply stop was reported (`stall`, after 10 s)
and not acted on — round 4's *report, never act* under the no-timeouts principle. It is the first
place the transport ends a session on elapsed time rather than evidence from the glasses; the
`restart` machinery is the action side, only the trigger new; §34's lost-ack release already covers the
commonest single-ack loss.

## 39. The showdown sentence named the top earner and described the best hand (2026-09-06)

Adam, of his last hand on the Regular table: *"it said I won the hand with a pair of 9s and a pair
of 4s. But my pocket was a pair of 8s, there was only one 9 on the board, and my opponent had a 9
in their pocket … Am I wrong, or did they fold or something? Or is that some kind of bug?"* Right
on every card; a bug in the sentence, not the money.

### 39.1 The hand, replayed from the record (grade M)

The table record persists `(seed, handNo, stacks, button, log)` and the deck is
`Deck.shuffled(Rng.hash(seed, handNo))`, so hand 8 reproduces exactly (a Python re-implementation
of `Rng.mix`/`hash` and the Fisher–Yates against the synced `window.games.table` record): You (3)
8c 8s · Bea L. (5) 10c 9d · board 9s 7s 3h 4h 4s. Bea: nines and fours; Adam: eights and fours.
Actions are not persisted; the betting is inferred: Bea all-in short, a third seat in for more and
folded, Bea took the main pot, Adam the larger side pot.

### 39.2 The defect (grade M, from the code)

`HoldemTable.resultLine` chose `best = s.won.entries.maxByOrNull { it.value }` (the seat that
COLLECTED THE MOST) and described `bestScore = live.maxOf { scores }` (the best hand) — one player
only when there is one pot. `Pots.build`/`settle` paid correctly; the only test on the line checked
its grammatical person.

### 39.3 The fix

The best hand leads; every other paid seat follows as a side-pot clause in the right person ("Ann R.
wins $90 with 9s and 4s · You take the $140 side pot"). One pot reads as before. The side-pot
winner's hand is not spelled out (one `Draw.fit` line, `fStatusBig` 17 px bold, ~550 px at 100 %;
under ~60 characters where the old worst case was ~48). **Width at 130 % unverified on glass.**
`HoldemEngineTest.theShowdownLineDescribesEachPaidSeatsOwnHand` scripts the shape and searches the
seeds for a deal where the short seat is best and one where You are. APK 0.36.

### 39.4 Left as it is

The record holds no hand history; persisting the last hand's result (line + scores + shown cards)
beside the table record would make this a ten-second check. Adam's call.

## 40. The latency plan built — §37.3 items 1–4 and the watchdog, against the simulator (2026-09-06)

Adam: *"the order is fine, the 70ms longer but start quicker is fine, watchdog thing is fine. go
ahead and build it all up front, using the sim where needed. and we will do the tests and walk and
such at the end."* — *"make sure to double check your work carefully when done."*

### 40.1 Item 1 — the chrome-only flush defect (§37.1)

The pump's chrome gate let chrome sync whenever content had pending damage, and a content-neutral
repaint counts as pending. `Chrome.sync(allowTelemetry)`: the readout and the link cell repaint only
on a gesture's own flush, an animation frame or the idle tick; otherwise they keep their last
painted text, which survives `invalidate()`. The sync also runs on every flush telemetry may ride
(a repeated gesture with the same echo used to leave the readout stale). `ChromeFlushTest`.

### 40.2 Item 2 — time to first visible change

- **List notch**: the optimistic lens repaint (3–6 KB measured) is posted one message on
  (`paintOptimisticLens`), so the first flush is the two band copies and a half-row strip; the Run
  paints from the model as it is then (a fast spin repaints the newest cursor); overlays skip it.
- **Document and canvas notches — copy first, fill second.** `Slide.step` blanks a strip worth a
  flush of its own (`SPLIT_FILL_PX` = 12,000 px, ~1 KB of text) and damages the blank (a uniform
  run, a dozen bytes); the content lands on the next pump (`fillDeferred`, at the band's CURRENT
  displacement). The canvas path (`paintCanvasOf`) does the same with the strip the detector exposed
  (`applyCanvasFill`). A list row's first half-step (16 px) stays under the threshold.
- **Measured in the simulator** (`FirstFlushTest`): list notch first flush < 500 B with no delta
  touching the lens; document notch 55 B then a 265 B fill; canvas the same; belief = glass after
  every notch, spin and reverse.

### 40.3 🔴 A planner defect the split uncovered — proportional shares starved a plane

The first document notch after a window opens shipped **1,590 B for 24 B of change**: the
partitioner gave each plane a share of the rect budget PROPORTIONAL to its rect count, and the
status bar's input echo (eleven glyph-sized pieces on the chrome plane) left the content plane a
share of ONE — its scrollbar thumb and the blank strip forced into one union, the whole band.
`Compositor.partition` takes the globally cheapest within-owner merge first. Pre-existing; plausibly
part of why a list notch carried 6 KB where the lens is 1–2 KB. `FirstFlushTest` pins the first AND
second notch after an open.

### 40.4 Item 3 — the `Slide frames` Global setting

`ShellSettings.slideFrames`: `off · 2 · 4 · auto · 8 · 12`; `auto` (default) = the halving rule with
its 8 px floor; N = the ease-out on the 2 px grid resampled to at most N steps (`Slide.frames`, reset per
retarget); `off` = one copy and
one strip. Measured: 32 px auto `16, 8, 8`; off `32`; 2 `16, 16`; 4 `16, 8, 4, 4`; 100 px auto
`50, 26, 12, 8, 4`. Persisted and synced; the Global row after `Silent clock`.

### 40.5 Item 5 — the response-gap watchdog (G2CC's), and the prelude re-ask it needed

`CfwTransportBase.watchdogTick` (the 1 s tick): every inbound packet on either arm stamps
`lastInboundAtMs`; ten seconds without one, held for three ticks, sends a PROBE (the carrier text
refresh, acked); ten ticks more without any packet, `restartSession`. Never while the glasses say
they are silent, never before a session is up. **The premise, measured:** a healthy session never
goes quiet — 34 unacked-control notes over five and a half days against ~120,000 keepalives. Its
test found a real gap: **a session rebuilt into the same silence sent its prelude, lost the ack, and
parked forever** — the two gates below it re-asked every 2 s, the prelude did not; it does now
(`CAPABILITY_REASK_MS`). Grade: a repeated sid-0x01 launch is what G2CC's `COLD_INIT` sent all day
on stock — C for the mechanism, the second launch's exact answer unobserved on 2.2.6.10.
`WatchdogTest` ×2. The instant transport's quiet bound is 500 ms (a 40 ms bound restarted healthy
sessions under the battery's load — §30's lesson).

### 40.6 Item 4 — the texture cache, adopted behind a setting (`Cached text: off · on`)

**The firmware fact** (`zlib_glue.c`, `texture_cache.c`): modes 13/14 ignore the "lenses differ"
bit — **a cached draw is always at disparity 0.** At this stage cached text applied only on plane 0
(the lens band, menus, notifications, the switcher; everything at Depth 0); §41.4 extends it. A
per-lens variant is a firmware-side ask worth making.

Built (`core/comp/CachedText.kt`, `Compositor.emitCached`, the shell's atlas lifecycle):

- **`GlyphAtlas`** renders glyphs 32..126 of a resolved font through the host's rasterizer into an
  advance-width box the face's ink height tall (mode 14 advances by image width), 4-bit, packed
  with a 96-entry table by `TextureCache.Builder` (tofu for what the face lacks), first come first
  served until the 64 KiB is full.
- **`CachedText`** wraps the platform rasterizer on every host. A string in a font the glasses HOLD
  is blitted from the same glyph images the firmware draws from — source 0 skipped, every other
  level through the LUT `s × top / 15` (`cfw_texture_render` and `GlassFirmwareSim.renderCached`
  agree) — and recorded as a `TextDraw`; `measure` follows the blit.
- **`Compositor.emitCached`**: for a dirty rect at disparity 0, grow it to the glyph boxes it
  touches, refuse over 24 draws, re-render black plus those draws and ship one clear delta (one
  fid) plus the mode-14 draws (no fid, 9 B + the characters each) ONLY when the re-render equals
  the composed pixels byte for byte — otherwise pixels.
- **The upload** rides its own flushes: `DisplayOp.CacheWrite` (mode 12 is not a batch sub-mode;
  the seam carries it as `cw`), one ≤ 3 KB chunk at a time, ON the loop, only when nothing is
  pending or in flight — after the session's keyframe, yielding to every gesture. Fonts go live on
  the batch's last ack. A lease lapse forgets the upload; a refused write switches the feature off
  for the session, loudly.
- **Measured in the simulator** (`CachedTextTest`): the lens flush of a notch as mode-14 draws under
  400 B; text on a grey box stays pixels; a cache write can never ride a batch.
- Visible change: integer advances with no pair kerning; a level's ramp is the LUT's integer one.
  OFF by default pending the eye.

### 40.7 What the walk has to measure (with 0.37 installed)

Measured in §41.0: a Main/Torrents notch's first visible change (~150 ms modeled, was 830–860),
a Reader and tmux notch (the trailing blank edge), the chrome-only flush count (was 149 of 320);
with `Cached text` on the `atlas` notes, the `drawtext` flushes, the look at 100 % and 130 %;
`Slide frames` at each value (Adam's feel); the watchdog silent; the §38 wake on glass.

### 40.8 Battery and builds

`:core:test` 484 · `:desktop:test` 11 · selfcheck ×3 · snapshot ×2 · epub · music · games · lint 0
· APK 0.37 staged. New pins: `ChromeFlushTest`, `FirstFlushTest` ×5, `WatchdogTest` ×2,
`CachedTextTest` ×4. Two review passes over the diff found three defects in the atlas lifecycle:
the reset ran after the first compose and dropped the fonts it had just seen; a lease lapse
re-queued chunks before the lease was back; the plane lookup took the outermost region instead of
the innermost.

## 41. The cache on every plane, the ladder as Adam sees it, and the walk's numbers (2026-09-06, evening)

Adam walked 0.37 for two hours (16:20–18:16): *"definitely a bit faster and more responsive"*;
`Slide frames` 4 as the middle ground (auto stays the default — his call); *"I can't see any
difference"* with `Cached text` on or off. Then: *"go ahead with the atlas fixes and journal notes,
and everything else that might improve latency across the board and use the cache better and more
usefully … While you're at it, fix the depth option."*

### 41.0 What the 0.37 walk measured (phone path, grade M)

Time to first visible change, 133 gesture bursts over 1,225 flushes, median / p90:

| gesture | first flush | first visible | 0.32 (§37.2) |
|---|---:|---:|---:|
| list notch in a window | 292 B | 155 / 227 ms | 221–645 |
| Main notch | 1.1 KB | 257 / 409 ms | 830–860 |
| back to Main from a window | 5.7 KB | 704 / 984 ms | — |
| window switch with a height change | 7.8–19 KB | 1.1 / 2.7 s | — |

Chrome-only flushes 122 of 1,225 (was 149 of 320). The watchdog never fired. A Main notch's first
flush was 1.1 KB, not the sim's 500 B: the two 16 px strips are real row text at 240–650 B each, and
the status-bar rect (40–316 B) rode the first flush too.

**Why `Cached text` showed nothing:** (1) **off → on left the cache dark** — `atlasDisable` cleared
the live set and detached the compositor; `atlasGrow` on re-enable found nothing to upload and
returned before re-attaching (journal: on 18:00:57 — 11 fonts, 58 KB, 20 chunks in 12 s; off
18:01:20; on again with no note and no draws; twenty flushes carried cached draws all session).
(2) **A font that did not fit left its glyphs behind** — the twelfth font's `addFont` wrote every
glyph that fit before the table check threw: 7 KB of orphan images in three flushes. (3) **Only the
lens band was ever eligible** (content at depth 8, chrome at 12, draws flat): the cache touched the
SECOND flush's lens rect (300–900 B → 12 B + draws), never the first flush Adam was feeling; and for
12 s after each flip-on the link carried the upload.

**Also in the journal:** one arm's link dropped about every 50 minutes, alternating LEFT and RIGHT,
13 times that day, each a session rebuild with a keyframe (140 B on the silent clock; 7.8–19 KB in
a window), reason unjournaled (§42.2); one `submit before start()` at 07:51:06; the regime
classifier flipping fast/SLOW 22 times in 70 s at 17:59; a keyframe on every height change carrying
the whole nominal frame AND the depth planes again as stereo deltas.

### 41.1 The atlas, fixed

`TextureCache.Builder.addFont` sizes the whole font before a byte is written (`TextureCacheTest`);
`GlyphAtlas` keeps an ACKED watermark (`ackedBytes`) and `Shell.atlasGrow` puts every acked font
live at once (`atlasLive`) — the off → on flip resumes draws with nothing uploaded; fonts pack
heaviest-first by the pixels they draw (`CachedText.usageOf`).

### 41.2 The depth ladder as Adam sees it (`DESIGN.md` §3.1 revised)

Global `Depth` D moves EVERYTHING: both bars with their dividers at D, Main at D, every app's content
at D unless its own row says otherwise, and the selection bar one notch (4 px) nearer than the plane
it selects on — never nearer than the screen plane. The per-app `Depth` row is `global · 0 · 4 · 8 · 12 · 16`, default `global`, and moves only that app's content. Before: the bars rode one step
behind content capped at 16 and app content parked at 8 whatever the row said — on glass 8, 12 and
16 moved only the bars and 16 changed nothing. `Shell.updatePlanes`, `ShellSettings.appDepthOf`,
`DepthLadderTest`. Overlays stay on the screen plane (popups forward).

### 41.3 The keyframe seeds the screen plane only

`Compositor.seedFrame`: the mode-6 carries the composed frame with every depth plane's area black;
the diff then paints each plane once, per lens, from the truth. Before: 7.8–19 KB and 1.1–2.7 s per
window switch between Reader (288) and Main or tmux (352). Modeled: 3–8 KB less per switch.
`PlaneCacheTest` pins a rows window's keyframe under 400 B at depth 8; `Round6Test`'s
oversize-keyframe pin puts its grain on the screen plane. The vacated-strip cleanup a nominal
keyframe needed (`Planned.Black`) finds nothing to do.

### 41.4 Cached draws on every plane

A cached draw is flat, but mode 9's stereo form carries two rect-sets and `draw.c` `rect_copy_4bpp`
copies overlapping rects correctly (reverse iteration when the destination is past the source). So
a text rect `r` on a plane at disparity `d` ships as: (1) **one flat delta over `w`** = `r` widened
by |d| on both sides, whose payload is the BASE — the composed pixels with every draw's box black
(a rule, a divider, a margin ride it), one fid; (2) **the draws at nominal x** (mode 14, no fid);
(3) **one per-lens copy** (`DisplayOp.CopyPair` → `CfwModes.copyStereo`): left `(r.x, r.w+|d|) →
r.x−d`, right `(r.x−|d|, r.w+|d|) → r.x`.

**The proof is in lens space.** `Compositor.emitCached` builds the firmware's result per lens
(base, flat draws, the staged copy) and compares it byte for byte with that lens's truth over `w`;
anything else (a neighbouring plane, a grey box, a font no longer held, a box off the panel) ships
as pixels. No plane-0 requirement remains.

**What feeds it:** every draw everywhere; a slide's strips painted into a temp are recorded through
a RELAY (`CachedText.via` / `viaInto`); a translation moves the records (`moveRecords`); a string
with a character the cache cannot hold (the status line's "·") is drawn as its cacheable RUNS plus
the odd character by the host. `MAX_CACHED_DRAWS` is 96 (a Reader page ~30 lines, a pane ~40).

**Measured in the simulator** (`PlaneCacheTest`): rows at depth 8 ship as draws plus one copy,
belief = glass at every rung and for an app on its own plane; a settled notch's pixel bytes are
bases and blanks (under 600 B). On glass every flush carries `cached` and `cacheMiss`
(`reason=count`: no-records, no-draws, growing, too-many-draws, edge, planes, font-not-live,
image-not-live, layout, proof, budget); `tools/journal_report.py` totals them.

### 41.5 Icons as cached images (mode 13)

`IconPaint.blit` is the one seam every icon crosses (the drawn set renders once per kind and size
and blits through it — `IconPaint.drawKind`; eight direct `Icons.draw` call sites moved).
`CachedText` implements `IconRecorder`: an icon is quantised once, packed once it has been drawn
twice, after the fonts, within `GlyphAtlas.IMAGE_BUDGET` (16 KiB of the 64); held by the glasses it
blits through the firmware's LUT (`CachedText.blitImage`) and ships as a mode-13 draw in the same
base + draws + copy shape. `PlaneCacheTest` pins it.

### 41.6 Two more latency levers, and a journal that answers

Telemetry never rides a gesture's FIRST flush (`Shell.inputFlushPending`); the input echo still does
(§1.7). The link regime has hysteresis and a dwell (`Shell.linkSlow`: slow above 1.3× the 50 ms/KB
line, fast below 0.7×, never twice within ten flushes). The journal carries the build (`build` note
per session start: `apk 0.38 (38)` or the desktop's git stamp, `damage-build.txt` from gradle), the
link's edges (`link` notes: `up:`/`DOWN: <arm> disconnected: <reason>`), and a submit into a stopped
transport is a `link` note with a rollback, not an error.

### 41.7 What 0.38 has to show on glass

Measured in §41.9 / §42.0: a Main notch's first flush with the cache (modeled ~150–300 B, was
1.1 KB); a Reader notch (no kerning now — Adam's eye); a tmux history notch; `cached`/`cacheMiss`
per flush; the depth ladder at 0/4/8/12/16 and the per-app row; a window switch between heights
(modeled 3–8 KB less); icons; the `link` notes at the next arm rebuild; still owed from §40.7: the §38 wake, the watchdog silent.

### 41.8 Battery and builds

`:core:test` 494 (new: `DepthLadderTest`, `PlaneCacheTest` ×6, atlas pins in `TextureCacheTest` and
`CachedTextTest`; `ChromeFlushTest`, `Round6Test`, `StyleTest` re-pinned) · `:desktop:test` 11 · selfcheck ×3 with a §41 phase (`cachedTextChecks`, its
own function — the script method hit the JVM's 64 KB limit) turning the cache on with the REAL
faces across Main, Files, Torrents, tmux, Settings and a book at every rung: **180 rects served as
cached draws, belief = glass = truth on every settle, three runs of three** · snapshot ×3 · epub ·
music · games · lint 0 · APK builds. ⚠ One battery run of three reported `OracleWalkTest` "did not
settle" at h=480 step 145 under parallel load; standalone passed — a rate to keep watching (§27.6).
A 30-hour-old sim instance from a previous live drive (ports 174xx) was found running and ended.

### 41.9 0.38 on glass (2026-09-06, 20:44–20:55) — the cache's first account, and the black strip

Adam installed 0.38 with `Cached text` on (grade M, 795 flushes):

- **The atlas:** 11 fonts and 18 icons, 63 KB, up in 20 s of idle chunks; off→on at
  20:46:13/20:46:27 resumed at once (`held — 11 font(s) and 6 icon(s) live`) — the §41.1 defect is gone.
- **457 rects shipped as cached draws** (1,010 `drawtext`, 451 `copypair`, 36 `drawimage`), the
  status bar's echo and readout among them (108 flushes). Refusals: `no-draws` 521, `proof` 491,
  `planes` 280, `no-records` 260, `growing` 8.
- **Per gesture:** a window list notch 171 ms median / 264 p90 to first visible change (first flush
  485 B); a window delta gesture 126 / 579; all flushes median 433 B, ack 124 ms.
- **The keyframe seed is 17 B** (was 4–9.7 KB); a list window's switch 4.3–5.4 KB in all; a page
  window's 10.6 KB because the page went as PIXELS.
- **Depth 16 is the cache's worst case, and he was at 16.** The copy leaves |d| columns on each far
  side that must be shift-invariant; at 16 that is 32 px, and the Reader's rail sits 20 px past a
  line's end — every page strip failed the proof; the 280 `planes` refusals were full-width rects
  whose widened box left the region's 16 px inset.
- **The black strip (Adam's question).** The §40.2 split on 35 true copy-then-fill notches (the
  Reader at 288): first flush 62 B / 60 ms, the fill 2.4–4.2 KB 430–680 ms later, **the black band
  visible ~610 ms median**. It buys motion ~0.4–0.6 s earlier when the fill is pixels and nothing
  when the fill is draws (~200 B). Ruling → §41.10.

**Built on it (0.39):** the `planes` pre-check is gone (the lens-space proof is the judge); a
depth-plane rect whose proof fails on its context is **retried once at its row's full width inside
its region** — the rail rides the base delta (`PlaneCacheTest`: rows beside a rail at Depth 16 ship
as draws + copy); font and icon refusals are `atlas` notes; fonts go live mid-upload only once.

### 41.10 `Slide fill = auto`, and Files gets its Size row (2026-09-06, late)

Adam: *"Auto."* Built for 0.40: **`Slide fill`** Global row, `auto · split · whole`
(`ShellSettings.slideFill`, `Slide.splitFills`, `Shell.splitFills()`); `split` is §40.2; `whole`
paints the strip in the translation's flush; **`auto` (default) splits only while the cache is not
serving**. `FirstFlushTest` and `PlaneCacheTest` pin both directions. **Files** has the per-app
`Size` row (`global · 288 · 352 · 416 · 480`, persisted as `height`) and a `preferredHeight`.

### 41.11 Upstream check: g2flash and faceclaw since our pinned build (2026-09-06, late)

`reference/g2flash` pinned at `a5d1c31`. Fetched, NOT moved: five commits upstream (to `b20bfb1`,
2026-09-03), all on a **new stock base, 2.2.9.22**:

1. **Rebase on 2.2.9.22** (`baf6bc4`, `317081f`): every address re-derived; the contract string is
   **`EVENCFW/18`**, exactly 127 bytes (`… micctl taplong11`). Our five `REQUIRED_CAPS` are still in it.
2. **A lost-ACK fix 2.2.9 NEEDS** (`784846b`): stock 2.2.9 sends the image ACK from a deferred
   callback through ONE unguarded slot, so pipelined images (window ≥ 2) lose an ACK. **Our base
   2.2.6.10 acks before the deferred path: our measured lost acks (§33.4) are NOT this mechanism.**
3. Compass mode 10 gains `[10][2][interval16][min-change16]` — additive; Damage sends no mode 10.
4. **Ambient light sensor, mode 16 + settings field 105** (`als_sensor.c`): a QUERY and a PASSIVE
   mode where the stock auto-brightness never steps the panel; reports only when asked. ⚠ Faceclaw
   gates its demo on a caps token `als16` the 127-byte string does not carry — the `img576` lesson.
5. **2.2.9's tap-then-long gesture is forwarded as private event type 11**; our decoder would echo
   `ev11` and act nowhere. The rewritten `gesture_fwd.c` passes the RAW SOURCE (0/1 temple, 4 ring)
   for 9/10/11 — if it holds on hardware, a long-press is ATTRIBUTED on the 2.2.9 CFW (grade I,
   unverified), which `CLAUDE.md`'s rule and §1.2's no-op were built around.
6. The flasher performs the stock control-channel auth before BEGIN (2.2.9 closes an idle GATT
   connection after ~30 s without it), gains `--reconnect-attempts` / `--reconnect-delay`, restarts
   a component from FILE_CHECK after a lost ACK instead of replaying a block.

**Faceclaw** (`c1d70ab` → `9b70880`, 49 commits, 0.6.4/0.6.5): app-level only; nothing in its
protocol layer changes a constant we share.

**For us:** nothing on the installed build. Moving to the 2.2.9 CFW = a re-flash through the NEW
flasher (dry-run first, `--stop-before flash`), `research/verify_cfw.py` re-pinned to 2.2.9.22 + `b20bfb1`, every
address-bearing claim re-derived; it would bring the attributed long-press (if real), event 11, the
light sensor, the OTA fixes. Not owed; `reference/g2flash` stays at `a5d1c31` (a pull would break
`verify_cfw.py`).

## 42. Two journals read, the page traffic put to sleep, the keeper in the journal (2026-09-07 → 2026-09-09)

Adam installed 0.40 on 2026-09-09: *"significantly faster and more responsive"* — and after turning
Silent Mode off *"it took me some doing"* to get the display back.

### 42.0 What the phone journal said (grade M, phone path)

**0.38, 2026-09-06 20:44 → 09-07 04:00.** The §38 wake worked on glass at 20:45:25 → 20:45:44
(asleep on the push, awake + `restart` on the push OFF, a new session 19 s after the sleep note,
mostly the reconnect). The watchdog never fired. Six arm rebuilds overnight (22:08 L, 23:47 R,
00:34 L, 01:30 R, 02:21 L, 03:14 R), every one `<arm> disconnected: supervision timeout` (Nordic's
`REASON_TIMEOUT`: nothing heard from that arm for 5 s). A LEFT drop is preceded by ~1 s by
SYSTEM_EXIT (type 7) on RIGHT; a RIGHT drop shows FOREGROUND_ENTER/EXIT 8 s after the rebuild. Both
arms reconnect at every rebuild (`connectLink` ends the survivor first), so the alternation is not
connection age. Each rebuild: ~9 s down, a keyframe, the atlas uploaded again (16 KB in 6 chunks on
the silent clock; 63 KB in a window), a `fault: control: <arm> write characteristic gone`.

Adam's evening at Depth 16 with `Cached text` on (20:44–22:08, 2,157 flushes), median / p90:

| first flush of the gesture | bursts | first bytes | first ack | burst total |
|---|---:|---:|---:|---:|
| window notch | 469 | 359 B / 2.3 KB | 92 / 358 ms | 2.4 KB |
| Main notch | 17 | 1.0 / 5.7 KB | 195 / 816 ms | 5.5 KB |
| window switch | 22 | 1.7 / 2.9 KB | 282 / 471 ms | 9.2 KB |
| back to Main | 1 | 3.3 KB | 526 ms | 6.9 KB |

Only 170 of 511 bursts had cached draws in their FIRST flush; `proof` 1,372, `planes` 1,038 —
Depth 16 before the 0.39 retry.

**0.40, 2026-09-07 04:00 → 09-09 15:46 (Adam's use):**

| first flush of the gesture | bursts | first bytes | first ack | burst total |
|---|---:|---:|---:|---:|
| window notch | 151 | 540 B / 2.1 KB | 108 / 229 ms | 1.6 KB |
| Main notch | 59 | 716 B / 1.9 KB | 117 / 247 ms | 1.2 KB |

The cache served 1,075 rects over 2,235 flushes; refusals `no-records` 1,587, `no-draws` 464,
**`proof` 126** (was 1,372 on 0.38: the §41.9 retry works), `planes` gone. Phone CPU per flush:
handle 17 ms median / 66 p90, assemble 11 / 43. 40 session starts in 2.5 days, 41 supervision
timeouts (20 LEFT, 21 RIGHT), `Request failed with status 8` once.

**The Silent Mode stretch, 09-08 12:41 → 09-09 15:06.** The glasses slept (SYSTEM_EXIT a second
after the push), and for ten hours the transport sent an EvenHub keepalive every 4 s into a page
that no longer existed — **8,641 `control … never acked` notes** — and the shell wrote an identical
`still silent (pacing)` line every minute (676). Nothing broke; the radio and the journal paid.

**The wake, 09-09 15:06:41 → 15:09:30 (Adam's "some doing").** The previous session had ended
09-08 22:25 (RIGHT, supervision timeout); NO session started for 16.7 hours (the pair in its case).
At 15:06:41 a session started whose READ said Silent Mode was on (the shell slept, one `build`
note). Then for three minutes: `up: ble link up` every ~1.5 s (121 times), a `control … never
acked` note per cycle with msgIds stepping by 3 (140, 143, 146 …), a burst of five `silent
(pacing)` notes per cycle for the first 15 s, **no `build`, no `DOWN`, no `restart`, no `fault`** —
then a normal start at 15:09:30 that painted. `Link(true)` is emitted in exactly one place
(`CfwTransportBase.start` after `connectLink`), so the transport's start ran ~120 times without the
shell reaching its `build` note; the keeper narrated each failure to logcat, unreadable here. **The
mechanism is NOT in the journal**; §42.1 items 5–6 add what would say it; §42.3 the candidates.

### 42.1 Fixed and built (0.41; the service on the same core)

1. **The page traffic sleeps with the glasses** (`CfwTransportBase.pageTrafficWanted`): the 4 s
   keepalive and the 30 s carrier-text refresh go out only while the shell wants the lease and the
   glasses do not say they are silent; the 60 s device-info READ stays (the wake poll).
   `SilentGlassesTest.noKeepaliveWhileTheShellSleepsWithTheGlasses`.
2. **No lease release after a link loss** (`stop()` reads `connected` before the sweep): the write
   into the dropped arm was the `control` fault at every rebuild, and the release reaching the
   surviving arm freed that lens's texture cache for nothing — the keeper re-acquires within
   seconds, which the firmware treats as a RENEWAL and keeps the cache (`settings_ext.c`
   FB_ACQUIRE: released only when the deadline is 0 or passed; RELEASE, expiry and mode 11 free it;
   Damage never sends mode 11). A deliberate stop still releases both arms, best effort per arm.
   `ShellKeeperTest.aStopAfterALinkLossReleasesNothing…` (0 releases across a link-loss rebuild, 2
   at the stop).
3. Atlas chunks journaled as flushes (`ATLAS`, with `via`) — the report had them as a 32 KB `via ?` "gesture".
4. Silent checks counted, not journaled one each (`Shell.silentChecks`): the first, a ring event,
   every 60th; the wake note carries the count.
5. **The keeper's transitions are `keeper` journal notes** (`Shell.journalNote`): `starting`,
   `reconnecting (attempt N)`, `start failed: …` with the exception's text, `link ended: …`,
   `retrying in N s`, `driving via …`, `stopped`.
6. **`GET /log?token=T[&tail=N]` on every host's replica** (`Log.recent`, a 4,000-line ring at INFO
   and above, `HH:mm:ss.SSS L tag: message`). `ReplicaServerTest.theLogRouteServesRecentLines`.
7. **`tools/journal_report.py` prints time to first visible change per gesture**: bursts of flushes
   less than 1.2 s apart keyed by the first flush's label at SUBMIT time; silent clock and atlas
   chunks excluded; `keeper` notes listed. `WINDOWS.md` §6 item 7 points at it. (An earlier cut keyed
   bursts on completion time and read a window notch as 1.3 KB / 213 ms.)

### 42.2 The arm rebuilds — the pattern, and ten explanations (none tested)

Every explanation must fit (grade M): the phone's controller classifies each as a supervision
timeout (5 s without a PDU from that arm); the arms alternate; 47–98 min apart (median ~52); both
arms reconnect at every rebuild, so both connections are the same age; a LEFT drop is preceded ~1 s
by SYSTEM_EXIT on RIGHT; drops happen idle on the silent clock and during use alike; parameters
15 ms / latency 1 / 5,000 ms on both.

1. A per-arm firmware **reboot** on its own ~100-min clock (watchdog, scheduled reset): offset uptimes take turns — the cleanest fit; the other lens sees the inter-lens link go and ends the page first.
2. A per-arm firmware **stall** longer than 5 s without a reboot (a flash write of settings/logs, a sensor calibration, the wear-detect self-test).
3. **The inter-lens link**: a periodic resync that parks one arm's phone-facing radio; the leading lens alternates.
4. **The phone's controller**: two 15 ms / latency-1 links plus Wi-Fi coexistence leave one anchor unserved for 5 s. Fits SYSTEM_EXIT-first poorly.
5. A **connection-parameter update** the glasses request periodically that the phone applies at the wrong instant — the `updated` lines now reach `/log`.
6. A **deep sleep** on a latency-1 link with almost no traffic on LEFT — weak, daytime drops happen under traffic.
7. **RF**: attenuation by the case or the head — weak overnight, arms inches apart on a desk.
8. The glasses' own **battery-saver duty cycle**, per arm.
9. A **CFW-side timer or buffer** (the snapshot FIFO, `seq_timer`, the wake lease) faulting an arm periodically — G2CC's stock-era logs would show whether the cadence predates the CFW.
10. A **BLE-stack buffer leak** per arm (unacked notifications, lease responses) that stalls the arm after ~100 min and clears on reconnect.

Cheapest discriminators, in order: `/log` and the `link` notes around the next drop (item 5); G2CC's
stock-era logs for the cadence (9 vs hardware); the sid-0x0F logger for a boot banner (1 vs 2); the
battery READ's per-arm level across a drop; one bug-report BTSnoop across a drop (`REMINDER.md` row 5).

### 42.3 The wake loop — ten explanations (none tested; 0.41's notes decide)

Fits: ~120 transport starts at ~1.5 s, each past `connectLink`, none reaching the shell's `build`
note; msgIds advancing by 3 per cycle; a never-acked control message per cycle; the five-note
`silent (pacing)` bursts in the first 15 s; no `DOWN`/`restart`/`fault` notes; a normal start ended
it after Adam's intervention (Target → SIM → glasses, or Bluetooth).

1. The attempt failed INSIDE `Shell.start` after `transport.start()` and before the `build` note (a window's RESTORE activation or `setBrightness` throwing), the keeper retrying with a fast filtered reconnect.
2. `transport.start()` failed at the prelude or the READ with the write refused ("write characteristic gone" on an arm the OS still called connected — a stale ACL, the `DAILY.md` class); the one `Request failed with status 8` is a cousin.
3. Two stacks alive after a Target switch (`stopStack` under `synchronized`, but a keeper stop that returned early would leave the old
   loop running): two ~3 s cycles interleaved read as one 1.5 s cycle; the five-note bursts as several shells' ticks.
4. The warmup frame refused under Silent Mode (status 5) failing `start()` each time — the 15:06:41 start got through because a fresh CREATE's warmup is accepted once (§38.1).
5. The capability READ eaten in the previous session's teardown (§12's class) with the 2 s re-ask and a failing something else — three msgIds per cycle fit prelude + READ + one more.
6. The Nordic manager's `connect()` resolving at once on a cached connection whose peer had dropped, `linkUp` true, the first write failing.
7. Android's stack rejecting a second GATT client on the same address while the previous one was still closing — a connect-refuse-retry cycle.
8. The keeper's `retryPauseMs` (2 s) never reached: an exception in `stopShell` between attempts throwing straight into the next.
9. The sleeping shell's own `restartSession` calls (the READ said silent, the glasses in fact awake) with the `restart` note lost to a full event buffer — weak, every other note arrived.
10. The phone's seam server or the PC's standby probe driving a second transport start — weak, the PC's log shows only channel attaches.

With 0.41 `keeper: start failed: <exception>` is written per attempt and the transport's lines are
one `curl` away (`/log`). Until then the manual recovery stands (`DAILY.md`).

### 42.4 Kept for the next optimization: the atlas across a rebuild (grade: read from the source)

With §42.1 item 2 the firmware keeps the texture cache on BOTH lenses across a supervision-timeout
rebuild (the re-acquire is a renewal). The shell still throws its atlas away at every session start
(`atlasReset`) and uploads it again — 16 KB on the silent clock, up to 63 KB (~20 s of link) in a
window, a dozen times a day. Skipping the re-upload needs one fact: **what a mode-13/14 draw into a
released cache returns** (`texture_cache.c` returns −1 into `image_dispatch`, which fails the
batch; whether the ImgResCmd status is distinguishable from Silent Mode's 5 is unknown). Three such
refusals put the shell to sleep (§36), so it cannot be guessed; measure it once on glass (release
the lease on purpose, send one cached draw, read the status), then keep the atlas when the previous
session ended by a link loss and the re-acquire was written within 35 s of the last renewal.

### 42.5 Battery and builds

`:core:test` 497 · `:desktop:test` 11 · selfcheck ×3 (200 checks) · snapshot ×2 (49) · epub
(380/404 images decode) · music · games · lint 0 · APK 0.41 staged; the service restarted on the
same core. Docs: `REMINDER.md` rewritten, `DAILY.md` (the `/log` line, the recovery),
`IMPLEMENTATION.md`, `WINDOWS.md` §6 (the 0.40 bar), `CLAUDE.md`.

## 43. Feed + comics designed and built in one session (2026-09-09)

Adam picked Feed + comics (`EXPLOSION.md` §20 #5) and answered fifteen verdicts (`FEED.md` §1):
Reddit popular anonymously, Slashdot, xkcd, the 8-Bit Theater archive and SMBC; the source list as
the root; the phone fetching for itself when the PC is unreachable; OUT: Hacker News, YouTube, Open
on PC, a Reddit login, manga, a 1:1 zoom. Every source probed live and every strip priced through
the firmware's RLE (`FEED.md` §2); M1–M5 with the battery green after each.

### 43.1 What the probes settled (grade M unless said)

- Reddit's JSON listings refuse non-browser clients; the Atom feeds work but three anonymous fetches
  in a burst drew two 429s (recovered in ~2 min) — the engine holds Reddit to one request a minute.
  Headless Chromium (`~/aria/fetch_page.py`) is refused by Reddit ("blocked by network security")
  and challenged by Slashdot's Cloudflare check — it solves neither.
- Slashdot's comments load client-side (`D2.ajaxFetchComments` → `POST /ajax.pl op=comments_fetch`,
  per-comment HTML for a `cids` list), but the anonymous page carries no id list, `fetch_all=1`
  answers empty, `comments.pl` answers a challenge page. (Revised §43.4: the story page renders the
  thread server-side.)
- 8-Bit Theater is WordPress: the REST category lists 1,313 posts, 1,218 episodes (`Episode NNN: …`), one image per
  page; early years JPEG (about twice the PNG years on the wire). xkcd: a JSON record per strip, 2×
  images for recent ones. SMBC's RSS carries the strip and hovertext; the bonus panel is in a hidden div.
- One Punch Man: Viz holds the English licence, MangaDex has none; a manga page prices at 57 KB per
  screen, three screens a page. Out on both counts.

### 43.2 What was built, by milestone

- **M1 the engine** (`a66f2c8`): fetchers for the five kinds + a generic RSS/Atom adapter, the paced
  http seam, our own jsoup scorer (Readability4J dropped for its Jackson 2.9 pull), strips, a file
  store with retention, `--feed-check` over fixtures and live; 14 tests on captured bytes.
- **M2 the window** (`95fe6c8`): nine levels in the Reader grammar, synced records with the union
  rule, the endless archive with the keyboard jump, Browse a subreddit / a section with recents and
  Pin, Mark all read behind a confirm, the Flagged list, deep links, twelve Settings rows, notices
  default off with a first-sight baseline; `IconKind.FEED`; six window tests; the selfcheck walk and
  eight snapshot scenes. Both harness scripts crossed the JVM's 64 KB method limit and were split.
- **M3+M4 the channel and the phone** (`3ecba02`): `FeedService`/`RemoteFeedProvider` with strips
  as deflated 4bpp rows, `changed`/`state` pushes, a status cache; `SwitchingFeedProvider` — the
  phone engine after the `PC loss` threshold, back only by hand; the phone adopts the PC's source
  list; APK 42/0.42.
- **M5 the record**: `FEED.md` §8, `IMPLEMENTATION.md`, `REMINDER.md`, `WINDOWS.md` (a seventh
  precedent), `EXPLOSION.md`, `DAILY.md`, `CLAUDE.md`, memory.

### 43.3 Decisions made inside the plan

- Strips fit the shell's document column (564 at full width), not the design's 596.
- Three per-comic `art` rows instead of a global `Line art` row plus overrides.
- The article's images are demanded from the loop's `view()` (the Torrents page-demand rule) and
  re-demanded after a relayout; a restored actions/comments level is restored after the list
  re-opens the item; a restored reading position waits for the article.
- Harnesses walk to source rows by identity (`rootRowId()`); the MAIN entry keeps the root cursor
  on the last source.
- The oracle walk's one failure came under a concurrent APK build; twice green alone. **Batteries
  and the APK build run separately from now on.**
- **The harnesses raced the page load** (found by running each more than once): "the xkcd list" is
  true the instant the level opens, the click landed on the loading row, the walk one level off —
  selfcheck failed 2 of 4 runs, snapshot 3 of 5. Both wait on `FeedWindow.itemsLoaded()` before any
  click on a list (`WINDOWS.md` §5).

### 43.4 The first evening on glass — five findings, fixed the same night (`fa3747d`)

Adam installed 0.42 (`FEED.md` §8.2 has each mechanism): Reddit posts with a body showed none of it
(the builder kept it only for TEXT posts — the poster's words lead every kind now); a Slashdot story
showed the summary and nothing of the article (the source link lives in the story page's prose —
summary, then the source under `from <domain>`); Slashdot comments (the story page renders the
thread server-side after all — 100 of 176 on a big story, the rest by id through the `comments_fetch` call §43.1 had found;
why the morning's page had none is unexplained, grade S); the reading text at 20 px where the
Reader uses 17 (17 now; the per-app `Font size` row scales it); comics wanted xkcd's own bar —
`next · prev · random · first · latest · menu` under the strip on a canvas, a tap pressing the
highlighted button, one notch up from the top wrapping onto the bar, xkcd flipping by number. The
first canvas painted over the list it replaced (the snapshot showed it, no check did) — a canvas
clears its rect first now; `WINDOWS.md` §5 carries the trap. Live that night: a 176-comment thread
as 100 threaded comments; a story behind the NYT's 403 falling back to the summary with the reason.

### 43.5 The state at the end of the session (2026-09-09, ~23:00)

- Tree: `main` at `fa3747d`, pushed; clean.
- Service: beardos on the same core (`~/.damage/damage.jar` staged 22:51); fetches the five sources
  into `~/.damage/feed/`, the 1,218-page archive indexed, `feed` served on the content port.
- Phone: **0.42 installed**; **0.43 staged** with the window-side fixes (the font size and the comic
  bar need it; the post text, source articles and Slashdot threads reach 0.42 from the PC's engine).
- Battery: core 521 · desktop 12 · selfcheck 230 (3 of 3) · snapshot 57 scenes (2 of 2) ·
  `--feed-check` fixtures + live · epub · music · games · lint 0.
- Not measured: everything in `FEED.md` §2.6 and §3.8 is modeled; no journal read with Feed in it.

### 43.6 Where the next session picks up (the polish session)

1. Read `REMINDER.md` → this section → `FEED.md` §1 (the verdicts stand), §8 (§8.3 numbered) →
   `WINDOWS.md` §5–§6 → `IMPLEMENTATION.md` "Feed".
2. Confirm what is installed (the journal's `build` field): 0.43 is the first build with the bar
   and the 17 px text.
3. **The measured walk first, before any change** (`FEED.md` §8.4): `tools/glassdrive.py` through
   every level, one step per snap around Mark all read; `tools/journal_report.py`'s per-gesture rows
   into `FEED.md` §3.8; the comic canvas is the case to watch. Then Adam's verdicts on 16 vs 4 gray
   levels for 8-Bit Theater, the bar's feel, the text size.
4. Then `FEED.md` §8.3 in order, each item priced first: the Reddit comments pace (1), the honest
   line for a Slashdot page without its tree (3), the by-number restore (6); ask Adam before an SMBC
   archive (5) or a bar on the 8-Bit archive (7); one deliberate fallback try with the service stopped (8).
5. The battery after every change; the APK build in its own gradle call; every harness more than
   once; look at every canvas scene.
6. **Do not** re-open `FEED.md` §1's verdicts, re-probe `comments.pl`, re-pitch a headless browser,
   HN, YouTube, Open on PC, a Reddit login, or manga.

After Feed, the next window is Adam's pick from `EXPLOSION.md` §20: Mail (#6), SMS (#7, with the
caller-ID source), Info (#8), Notices (#9).

## 44. G2CC's server retired: the setup page and the adaptive playlists are Damage's (2026-09-10)

The PC rebooted at 04:06 after the 2026-09-09 world upgrade (kernel 6.18.48; JDK 25.0.3 → 25.0.4
replaced under the running JVM at 23:37, whose spawn helper then refused every `sh` until the
reboot — the tmux status poll errors in the log). Adam asked for every part of Damage up and coming
back at boot, then ruled: *"G2CC is replaced by DamageWM"* — off boot, stopped, the adaptive
playlists kept adaptive under Damage, the setup page served from Damage with the same URL and token.

### 44.1 What the reboot showed (measured, `DAILY.md` updated)

- **A boot-order race.** `damage` started in the same second as Postgres and five seconds before
  Qdrant; `startMusic` returns null for the whole run when the Postgres open fails. The init script
  says `use net bluetooth tailscale postgresql-17 qdrant qbittorrent`; resolved order dbus →
  bluetooth → tailscale → postgresql-17 → qdrant → qbittorrent → damage.
- **The service's PATH lacked `~/.local/bin`**, so the Ask lane's `claude` (`ClaudeOneShot`) was
  unfindable under the service (0 log hits). `export PATH` in the script;
  `--enable-native-access=ALL-UNNAMED` added (junixsocket's restricted call is a warning on JDK 25,
  a refusal later).
- **qBittorrent was a GUI app in the X session** — no X after a reboot, no Torrents backend. It is
  the OpenRC `qbittorrent` service (`qbittorrent-nox` on Adam's profile via
  `/etc/conf.d/qbittorrent`; the window logs `40 transfers`). The GUI shares the profile.
- **G2CC's server** got a service (`/etc/init.d/g2cc`) for an hour, then was retired at Adam's
  call. What it cost: its Parakeet speech daemon held **10.2 GB of the 3090's VRAM and 6.2 GB of
  RAM** (measured, freed on stop); it rewrote the 25 adaptive playlists at every boot and ran its
  own migrations on the shared `g2cc` database — against `MUSIC.md`'s "Damage is the only writer".
  🔴 **Never start it by hand again**: it would take :7300 from the setup page and write the
  playlists under Damage. `gaming-mode-on/off` used to do exactly that; both now stop and start the
  `damage` service (ON stops it with the other dependents — the phone keeps driving on its caches
  and says `PC gone` until OFF; delete `damage` from ON's list to keep the data host up while gaming).

### 44.2 The setup page — `desktop/SetupServer.kt`

Same URL (`http://beardos:7300/setup` on the tailnet), same token (G2CC's `authToken` copied into
`~/.damage/config.json` as `setupToken`; `setupPort` 7300; an empty `setupToken` means the replica
token), same gate (Tailscale interface or loopback, a loud 403 elsewhere; `/damage-apk` wants
`?token=` or `Authorization: Bearer`), the same mtime-stamped download name. Only the DamageWM box
remains. Started next to the content host in `runShell` and `--host-only`; a bind failure is loud,
never fatal. `SetupServerTest` ×3. Verified: loopback and Tailscale 200, `HEAD /damage-apk` 200 as
`damage-wm-20260909-2251.apk` (26,798,092 B — the staged 0.43), no token 401, the LAN address 403.

### 44.3 Adaptive playlists — `core/.../music/AdaptivePlaylists.kt` (`MUSIC.md` §9.8)

The G2CC mechanism re-stated as our own code from the facts in its `playlists.ts` and `resolver.ts materializeRule`: materialize = `MusicDb.planCands` uncapped, sound effects out, one member per dupe
cluster, spoken word in, ordered artist → album → path; refresh = retained members keep their
order, new ones append, non-matches drop, duplicates collapse, ONE transaction per playlist with the
`playlists` row locked first, **no write when nothing changed**; at host start, after a grab's
enrichment, after a rescan; an unreadable rule skipped loudly. `--music-check` runs the derivation
read-only. **Measured: the Kotlin derivation reproduces all 25 memberships (6,637 rows) exactly —
`0 would change` in 614 ms — and the service's first refresh wrote nothing** (`25 adaptive · 0 changed`). `AdaptivePlaylistsTest` ×4.

### 44.4 Also

- `bin/damage` pins the versionless `/opt/openjdk-bin-17` link (the upgrade removed 17.0.19_p10);
  `local.properties` (gitignored) names the Android SDK so the APK builds from a non-login shell
  (`ANDROID_HOME` lives in `/etc/profile.d/g2cc-android.sh`).
- The content port :7401 is a framed channel: an HTTP probe ends a session loudly (`frame length
  1195725856 out of range` is the bytes `GET `). Probe :7403.
- Battery: core 525 · desktop 15 · selfcheck ALL PASS ×3 · snapshots 57 ×2 (differ only by the live
  throughput readout) · epub 380/404 images · games 400 tournaments · feed fixtures · lint 0 · the
  APK builds. Service deployed 16:46 (invisible on glass, §19); the phone reattached to every
  channel. APK 0.42 installed, 0.43 staged — the same file, now served by Damage.

### 44.5 Next

1. Install 0.43 from the same bookmark (it is Damage's page now), then §43.6 as planned.
2. A new adaptive rule is an `UPDATE playlists SET rule = …` — a window row to create one is not
   built (G2CC had none either); price it only if Adam asks.
3. `slappy` (tmux host) has been offline 22 days.

## 45. The documentation de-bloat pass (2026-09-11)

Adam: the docs and the memory index were "ridiculous" (`MEMORY.md` sat at its 24.4 KB cap; the
project `CLAUDE.md` was 44 KB, loaded every session). One pass over every `.md` and the memory
directory, seven parallel agents plus the project `CLAUDE.md` by hand, with one rule set: keep every
number, grade, date, decision, rule, trap, path and section number; cut narrative, repetition,
restated rules, superseded next-step lists.

- **Repo docs 1,174 KB → 866 KB.** CLAUDE.md 44 → 24 KB · HANDOFF 290 → 177 · IMPLEMENTATION 93 → 56
  · HOLDEM 82 → 58 · MUSIC 62 → 47 · EXPLOSION 56 → 43 · DESIGN 172 → 151 · overview 125 → 105.
  Zero headings lost against HEAD, zero qualified `§` references newly dangling (a checker diffed
  both), lint 0, core 525 / desktop 15 green. DESIGN's §2.3 and §4.2 tables (lint reads them) byte-exact.
- **Memory 35 files / 211 KB → 15 files / 61 KB; `MEMORY.md` 23 KB → 2.9 KB** (fourteen one-line
  pointers). Five review memories → one lessons file; the per-window design memories → one verdicts
  file; the latency series → one record. Backup: `~/.claude/projects/-home-user-damagewm/memory-backup-20260911.tar.gz`.
- **Facts corrected in passing:** battery counts everywhere = the measured 525 / 15 / 230; overview
  no longer says Damage needs its own quit path (§1.6 superseded it); MUSIC §12 no longer says modes
  12–15 are unused; overview §13's "next window" is a pointer to `REMINDER.md`; HOLDEM §10.3's
  sizing ladder reads `1/3 1/2 3/4` (what the code draws, SYM002).
- **Left for Adam:** overview §3 / `CLAIMS.md` say the two CFW images differ by 15 bytes; today's
  `verify_cfw.py` reports 19,489 differing bytes from different fork points — true at different
  g2flash revisions, wants a look. Several DESIGN quotes were trimmed to their operative phrase.
- Files stopped short of their percentage targets on purpose: what remains is tables, verdict
  quotes, numbers and rules.

## 46. The popover family and the Claude path — designed, not built (2026-09-11 → 12)

Adam proposed a way for any Claude Code session to put content on the glasses; over two sessions it
became a shell surface. **`POPOVER.md` is the spec; `DESIGN.md` §4.11 the design summary; §0 records
the reversal.** The rulings, in order:

1. His first shape — a results window fed by an image-generation pipeline — was priced and dropped
   (`POPOVER.md` §2.3: a photo 49–76 KB per screen, an image of text 8.4 KB against ~1.5 KB as
   cached text; a generated chart draws plausible glyphs, not the numbers). A structured deck
   rendered by the shell replaced it; this is G2CC Scout's return, display half only
   (`EXPLOSION.md` §8).
2. **Not a window: a popover** over the active window (tmux), scrollable, double-tap dismisses, tap
   toggles check rows, Done on the wrap, saved to a directory Files lists.
3. **No dimming behind it** — a dim-in-place op does not exist; the repaint costs ≈ +0.5 s each way.
   *"We want less latency, not more."*
4. **A general tool for every window; notifications are one type; stacking with proper depth; banners
   OUT; width per app (default, Settings row, spawn value); built all at once.**

What the spec fixes: one modal stack replacing the ~30 three-flag gates in `Shell.kt`; the focused
popover on plane 0 with the one beneath receding by a per-lens copy; at most two visible; height
always from measured ink; the migration order MENU → NOTICE → CONFIRM → PEEK → DECK/ASK inside one
build; the `deck.v1` format, `damage-show`, the user-level skill, `~/.damage/decks/`; six milestones
(`POPOVER.md` §8). Open on glass: the disparity step, the default width, the per-type latency.
Queue position: Adam's call (`REMINDER.md`).

## 47. Latency hardening without touching the firmware (2026-09-12)

**The day's finding (measured, the phone's journal and `/log`):** at 12:00:02 the glasses moved BOTH arms
from 15 ms / latency 1 to **105 ms / latency 4 / 6 s supervision** — 23 s after a stock-UI foreground
excursion (`FOREGROUND_ENTER` 11:59:31, `EXIT` 11:59:39) that followed no rebuild. The APK asks for
`CONNECTION_PRIORITY_HIGH` once, at connect, and the platform applies a peripheral's parameter request
without asking the app, so the link stayed there for three hours: the 0-byte flush median went from
55–76 ms to **531 / 537 ms** (12:00 / 13:00), a 500 B–1 KB flush from 130–240 to ~590 ms, a 6 KB+
flush from 868 to ~3,150 ms — every gesture ~470 ms slower, the modeled worst case of five 105 ms
intervals. The captures already describe the firmware moving the link between an active 30 ms and an
idle 90–105 ms / latency 4 (`overview.md` §5.1). One data point for §42.2, n=1: **zero
supervision-timeout rebuilds in the 3 h on the slow set** against one every 50–80 min on the fast set
that morning (06:20, 07:40, 08:30, 09:22, 10:14).

**The second finding (measured):** the phone reached beardos through a Tailscale relay in Chicago —
62 / 147 / 420 / 1,108 ms per ping, no direct path — because ProtonVPN pushes a gateway redirect and
beardos's tailscaled reached every DERP through France (172–300 ms to each). The PC's standby missed the
phone for two consecutive 5 s probes nine times in two days and started its BLE stack each time, handing
back within a minute. Adam's mosh sessions come from the phone over the same path. Also found: the
texture cache full from 12:59 (62–64 KB of 64 KB; the tmux mono faces "stay pixels" with only a journal
line to say so); Music's YouTube grab failing with a 403 (yt-dlp 2026.06.09, no JavaScript runtime).

Adam's ruling: everything on our end, no firmware change; qBittorrent MUST keep the VPN; Tailscale need
not; no router access. Eleven changes, built and verified together:

1. **The radio asks for its priority again** (`phone/BleTransport.kt`): every parameter update on a
   live arm above the target's ceiling (high: 30 ms; balanced: 60 ms) schedules ONE paced re-ask per
   arm (`PRIORITY_REASK_MS` = 5 s), sent only if the link is still slow when the pacing is up (the
   connect passes through 48.75 ms on its way to 15 and must not be answered). Each re-ask is logged
   and journaled with its count. The parameters also reach `LinkState` as numbers
   (`linkIntervalMs`, `linkLatency`).
2. **Global `Link` row** (`high · balanced`, high the default; `ShellSettings.linkPriority`,
   `Transport.setLinkPriority`, over the seam as `Ctl t="linkpriority"`): pushed to the transport
   before every start and on change. `balanced` is the on-glass experiment for the §42.2 rebuilds.
3. **The regime flips on the parameters at once** (`Shell.linkSlow`: interval × (latency + 1) ≥ 100 ms
   is slow, no EMA dwell), **`LINK SLOW` in the status cell and one notice per episode**, both cleared
   on recovery; re-evaluated on every flush, on `link` notes and on the minute.
4. **The floor watch**: two minute ticks with the ack floor above 250 ms raise one notice with the
   parameters in force; the fall below it another. A pacing decision on a measurement, never a timeout.
5. **Settings writes are answered** (`CfwTransportBase`): the brightness write registers its msgId;
   the firmware's `09-00` (G2CC §3 row 15; faceclaw awaits the same ack) completes it; a LATER
   sid-0x09 answer releases an earlier unanswered write as lost (the §34 rule on the control lane) and
   it is **re-sent once**; a second loss is a `settings` fault. The session-start push is the eaten
   class of §34. `GlassFirmwareSim` answers writes and has an `eatSettingsWrites` knob. A push with no
   session is logged, not dropped.
6. **The standby claims only when both arms advertise to the PC's adapter** (`desktop/Main.kt`
   `StandbyScan`): six probes (30 s) of APK absence, then BlueZ discovery — a phone that is merely
   unreachable over the network still holds the arms (they do not advertise while connected). Every
   claim, refusal and return is logged and journaled as a `keeper` note. If BlueZ cannot scan the
   debounce alone decides, said once.
7. **Atlas eviction and repack** (`GlyphAtlas.repack`, `Shell.atlasEvictFor`): a full cache evicts
   every resident face not drawn in the last 12 frames (`ATLAS_RECENT_FRAMES`) when together they free
   the new face's price, repacks the survivors and the recently drawn icons, and rewrites the glasses
   from the guard up with every font off the live set meanwhile (the lapse path's discipline). Paced
   45 s, never with a chunk in flight; a refused face books a retry a window of frames ahead; a stale
   face never re-enters over a recent one. `atlas full` in the status cell only when a face is still
   pixels after that. `AtlasRepackTest` pins it with belief = glass throughout.
8. **Files shows the cached folder first** (`ListingCache`, `RemoteFilesProvider(cacheDir)`,
   `FilesWindow`): the phone keeps the last locations and listings as JSON under
   `wincache/files` (200 listings, atomic writes, a torn file dropped); the window shows them under
   `cached · refreshing` and the live answer replaces them — or stays under the error line.
9. **Torrents keeps its last snapshot on disk** (`wincache/torrents/snapshot.json`): the list is up
   the moment the window opens after an APK restart and the first poll sends the disk's version.
10. **`tools/journal_report.py` prints the parameters in force per hour** (from the `link` notes) next
    to the ack medians they explain.
11. **Tailscale around the VPN** (`/etc/local.d/tailscale-bypass.start`, OpenRC `local`): tailscaled
    marks its sockets with fwmark 0x80000; one rule ahead of its own sends that traffic to table 100,
    whose default is the LAN gateway. Applied and measured the same afternoon: the phone answered
    **direct in 32 ms** (was 62–1,108 ms via the relay), beardos's relay connections leave from the LAN
    address, qBittorrent's 256 connections still leave from the tunnel, the default route unchanged.
    The one transient: the relay connections opened from the tunnel address were black-holed by the
    new rule until `rc-service tailscale restart` re-dialled them. Also: yt-dlp updated to 2026.08.19
    and `--js-runtimes node` on both yt-dlp calls.

Not done, by design: the atlas skip across a rebuild (§42.4 — one glass measurement gates it), glyph
subsetting (the recorder's all-or-nothing rule would send more strings to pixels), anything on the
firmware. The `balanced` experiment and the re-ask's behaviour against a firmware that keeps asking are
what the next `/log` answers.

## 48. The CFW fork decided: all other work suspended (2026-09-12, evening)

A discussion-only session (nothing built, nothing flashed) on what a fork of the custom firmware
could give Damage. Adam's ruling at the end: **fork it, rebuild all of Damage on it, every existing
window fully animated, all other work suspended until that is complete, tested and in daily use;
new windows after.** The plan is `FORK.md`; the contract is `FIRMWARE.md`; both written this session.

### 48.1 What was read, and what it settled (grades in `CLAIMS.md`)

Every g2flash patch source, openCFW's subsystem recovery docs and its 2.2.6.10 decompile corpus
(7,449 functions), the phone's journal (61,292 flushes, read-only through `/journal`), AOSP's GATT
priority table, and the repo's own records.

- **The image ack precedes the panel refresh** (V): in the chunk-complete branch of the EvenHub
  dispatcher `FUN_004da834`, the status-4 sender `FUN_004da4a4` runs before `FUN_004da382` queues the
  deferred decode/present. The journal's ack times are a lower bound on what the eye waits for.
- **One AA packet per ATT write** (C): openCFW's reconstruction of `TPL_ReceivePacket` reads one
  packet's length and ignores the rest of the write.
- **The panel-refresh queue carries a rect** (V): stock callers pass 576×288, the CFW passes 640×480
  (`FUN_00474066(0,0,0,0,w,h)`; the display task `FUN_00473c44` hands the four words to the ULED
  manager's async refresh). Whether the panel driver refreshes only that rect: U.
- **Stock's display-position / near-far offsets live in the copy the CFW replaces** (V): `FUN_0046ca14`
  positions the 576×288 buffer inside 640×480 with offsets capped at 64 and 192 and calls the GPU
  preprocess; both of its call sites are redirected to `display_copy_hook`. Nothing stacks on Damage's
  depth (closes `DESIGN.md` §3.3's (U)).
- **The two arms sync over a UART carrying TinyFrame, master/slave** (I): openCFW `uart_sync.c` and
  the sync-framework recovery. Latency unmeasured.
- **The ring's own link ends at the glasses** (V): `app_ble_central.c`'s RingLink states; the phone
  sees ring input only as the glasses' SysEvents (RIGHT).
- **The connection-parameter policy is a mapped first-party object** (V): `app_connect_params.c`,
  14 functions, fast/slow classification at 25 and 72 units, profile table via `_connectParamReq_impl`.
- **Android HIGH priority asks 11.25–15 ms at latency 0** (V, AOSP config). Where the measured
  latency 1 comes from is unknown — an earlier "the glasses' choice" was a guess and is withdrawn.
- **Journal, 0.40 onward (M):** window notch first ack 105 / 204 / 522 ms median / p75 / p90; whole
  gesture 342 ms median, 3.0 s p90; the tail is pixel bytes (large content boxes); a flush under
  100 B acks in ~60 ms and each KB adds ~140 ms; 5,949 rects served as cached draws over 7,960
  flushes; `proof` refusals 179.

### 48.2 Corrections to earlier statements in the same session

The ring already reaches the glasses directly (the earlier "glasses handle the ring themselves"
meant: act on the event locally, as stock's own UI does). The atlas re-upload after an arm rebuild
needs no firmware (§42.4 already plans the skip); only persistence across sessions does. Headroom
for appended code is ≈337 KB under g2flash's conservative ceiling, not 350–400.

### 48.3 The decisions (proposed, in force until the Phase 0 close)

D1 base 2.2.6.10 + `a5d1c31` · D2 the fork is its own GPL-3.0 repo, Damage stays clean-room ·
D3 popovers built in Phase 6 · D4 offline home in scope, last · D5 new windows after · D6 motion
answers input only · D7 the "instant" targets · D8 Damage-only. `FORK.md` §2 has the reasons.

### 48.4 What was written

`FORK.md` (the plan: phases 0–8, the flash ritual, the assumptions table, the log), `FIRMWARE.md`
(the contract skeleton), this section, `REMINDER.md` rewritten to start here, `CLAUDE.md`'s read
order and status, `CLAIMS.md` rows, memory (`damage-cfw-fork.md`, the state file, the index, and a
pointer in the global memory). `~/damage-cfw` created from `reference/g2flash` at `a5d1c31` on
branch `damage` with the §10 flasher fix carried over — a working tree, not committed. The repo's
own working tree (these docs) is not committed either.

### 48.5 Wording

Adam asked twice this session for plain wording: the model's safety checks tripped repeatedly on
firmware, radio and memory phrasing, and the build will be worse. `FORK.md` and `FIRMWARE.md` open
with a "Context for the reader" block for that reason; keep it in every new file.

## 49. Phase 0 begins: the reads, two plan corrections, the probe build, the host harness (2026-09-13)

A research and tooling session for the fork (`FORK.md` Phase 0), with Adam's go for everything that
needs no glasses ("do everything you can do without me"). Nothing flashed; nothing installed; APK
0.45 staged; both repos committed and pushed at the end (§49.8). Plain wording kept throughout (the
model's safety checks tripped once mid-session on firmware reading; Adam filed feedback).

### 49.1 Measured today (the phone's `/log` and `/journal`, read-only; grade M)

- APK 0.44 installed. Link parameters 15 ms / latency 1 in every hour since 09-12 15:00; no slow-set
  episode since §47.
- **Arm link ends:** 14 supervision timeouts, alternating RIGHT/LEFT, 47–55 min apart from 08:04 to
  18:07 (per arm ~100 min); **none from 22:35 to 05:05 or from 05:06 to 08:04**, with the session up
  throughout (the lease renewed every 45 s: 113 + 407 + 238 renewals). The display came back 8.2–15.3 s
  after each end; twice 35–38 s (the first restart ended on the other arm). A new constraint on
  §42.2's ten; no explanation is favoured by it alone. A free discriminator only Adam has: where the
  glasses were during the quiet windows.
- Time to first ack since 0.40 (bursts): WINDOW first flush 391 / 3,239 B (median / p90) → **89 / 494
  ms** (n=10,367); MAIN 106 / 228 B → **68 / 96 ms** (n=7,346).
- `/log` holds 4,000 lines ≈ 20 h, most of them lease renewals — a day's battery trace needs the
  journal (§49.4).

### 49.2 Read (facts graded in `CLAIMS.md`, "Firmware internals read for the fork")

- **Refresh path:** both panel drivers' async refresh clamps the end coordinates and then sends a
  fixed 153,602-byte frame; the rect never reaches the transfer. The rect-honouring blocking path
  writes per row on JBD4010 and moves no pixels on A6N-G. Panel selection: config key 1 byte 0x06;
  the active record at RAM `0x20074530`. The QSPI write waits on a semaphore on the display manager
  task; the gate take waits 1,000 ms.
- **The overlay's `p` is the copy only** — the panel transfer runs after the hook, timed by nothing.
- **Link policy:** a 60 s timer carrying the slow event is armed at connect and after every update;
  every parameter submit enters `FUN_00476CBC` (entry bytes `70 b5 88 b0 05 00 0c 00`). The profile
  words and the submit's own checks are unread; latency 1's origin stays U.
- **Inter-lens:** RIGHT forwards the image completion (id 0x0B, 16 B) with `FUN_00464BB2`, a queued,
  non-blocking send (refuses ≥ 10,241 B). UART rate U.
- **Heap:** the carrier's two 165,888 B buffers live in arena 13 or 20 (I); M0.1 decides.
- **Logger (sid 0x0F):** BLE_LOGGER_SWITCH_SET is a RAM switch, cleared at every app start; the
  file-list request moves the link to its fast profile and scans storage; two commands remove files.
- **Build:** our clang 22.1.8 builds the unchanged a5d1c31 sources into `1920dda6…`, not upstream's
  `d4054ab1…` (19 of 26 entries differ); the Thumb-bit audit and the size guard pass.
- Method note: the corpus decompile showed both async refresh entries taking no arguments; the
  instructions read two stack arguments. Instruction-level reads decide. The working detail (addresses,
  templates, the open questions per read) is `research/fork-reads-2026-09-13.md`; the tool is
  `research/fwread.py` (`dis`, `fn`, `word`, `refs`, `calls`, `strings`, `owner`).

### 49.3 Corrections to `FORK.md`

F1.7 rewritten (a smaller rect on the queue changes nothing; time the transfer, and on JBD4010 a
partial refresh against it). M0.1 amended (heap and copy time, not the tick ceiling) and F1.3 stamps
the transfer at the display task's refresh call (`0x00473CE4`). F1.2 adds the panel record and the
stock KV boot counter. F1.6 names its site. **§3.1 corrected:** a5d1c31 already has two sites on
boot-time paths (the primary heap arena's size; the display copy call, a pass-through from boot on) —
the rule is "no NEW site on such a path", reviewed from `tools/verify.py`'s site list.

### 49.4 Built in Damage (APK 0.45 staged, not installed)

- **Probes** (dev only, never the shell): the replica port takes `{"t":"probe","name","value"}`;
  `tools/glassdrive.py probe:NAME=VALUE` sends it. `Transport.devProbe`: `diag=show|hide` (mode 7 sub
  2/1 on the image lane — it burns no fid and draws only into the physical framebuffer), `logger=on|off`
  (sid 0x0F cmd 1 to both arms, re-sent after each session start while wanted; answers as `probe`
  notes, lines as `glasslog` notes — `LoggerMsg`), `phy=2m|1m` (phone only), `telemetry=read` and
  `flags=clear|probe|0xNNNN` (the Damage build's ops; an upstream build ignores them and the note says
  so). Every probe is journaled.
- **`battery` notes** on every change of the glasses' level (M0.6 reads the journal, not `/log`).
- **The simulator** models the overlay toggle, the log switch (cleared by a CREATE) and, behind
  `damageContract`, a Damage build's DamageCaps and control ops (`FIRMWARE.md` §0/§3).
- **`tools/journal_report.py`:** `--since`, a battery drain summary per discharging stretch, `probe`
  notes listed, `glasslog` lines counted (`--glasslog` prints them).
- **Conformance vectors (`FIRMWARE.md` §9):** `firmware/make_vectors.py` writes the v1 inputs
  (clean-room, from the documented formats); the fork's C wrote the expectations;
  `ConformanceVectorTest` runs them through the simulator — **it matches on all 35 steps, both
  lenses**, and fails when one expectation is altered.
- Tests: `DevProbeTest` (3), `ConformanceVectorTest` (1), `DamageMsgTest` (3). The inert Settings row
  "Diag overlay" stays inert (Phase 6a removes or wires it).
- **The battery at the end:** core 540 · desktop 15 · `--selfcheck` ×3 (0 fail, the oracle on 429 settled
  surfaces) · snapshots 57 (looked at) · epub/music/games/feed checks · lint 0 · `:phone:stageApk` alone
  (0.45, 26.9 MB, `~/.damage/damage-wm.apk`).
- `MOTION.md`: the explosion's candidate list (~89 candidates, 12 shell surfaces, 7 windows, the verb
  tally, five §0 re-put questions, two doc tensions flagged).

### 49.5 Built in the fork (`~/damage-cfw`, commits `6db86e2` `cd802ec` `a8f3610`, pushed to `github/damage`)

- The patch set pinned to our clang (`6db86e2`, `1920dda6…`, the no-feature baseline) and
  `tools/verify.py` (stock hash, pin, reproducibility, Thumb-bit audit, size guard, the site list).
- `host/`: the unchanged patch sources for 32-bit x86 with the firmware's addresses mapped at their
  exact values and a small jump at each firmware entry point; `run_vectors.py`; the two ARM-assembly
  shims under `#ifndef CFW_HOST` (the glasses build is byte-identical).
- `patches/damage_ext.c` (`a8f3610`, pin `b88eb6b9…`): DamageCaps, the control ops and the telemetry
  record, flags cleared at every texture-cache release point — no new patch site;
  `host/test_damage_ext.py` checks the bytes against the contract (8 checks pass); the block grows
  2,796 B, 382 KB stays below the OTA flag. **Not flashed; the Phase 1 candidate still lacks F1.3
  (transfer stamp), F1.5, F1.6, F1.7.**

### 49.6 A Feed test that misses in full suite runs (mechanism found; trigger not)

`FeedWindowTest.deepLinksResolveEveryForm` (a 20 s wait for the xkcd strip's title): **3 misses in 7 full core
runs of this session's tree** (runs 1, 3 and the last), 0 in 3 runs of the unchanged tree (a separate worktree),
0 in 6 targeted runs of the Feed classes (with and without `DevProbeTest` first). `OracleWalkTest` missed once
(run 2; its known load sensitivity). Run 3 also caught a race in the new `DevProbeTest` (fixed).

**The mechanism, from the last failing run's own log:** during the deep-link test the window flipped to comic #1
(`feed: comic 'Strip 1': no such item`) — the target of the bar's `first` button (`FeedWindow.flip`). The scripted
provider's `comicAt()` builds a numbered comic without storing it in `itemsBy`, so `comic(id)` cannot find it; the
load fails and the title never becomes `xkcd N`. **Not yet known: what presses `first` mid-test** (candidates: a
gesture from an earlier step processed late; a focus left on the bar by `comicFocus = firstEnabledButton()` meeting a
queued tap; a `pendingOpenItemId` path opening before the list lands; a restored comic position). No path from this
session's diff to Feed input was found (the new notes and probe replies raise no input events). 0/3 on the unchanged
tree does not exclude a pre-existing rate near 40 % (P ≈ 0.19). Owed: twenty full runs of each tree, and the trigger.
Feed work is suspended (`FORK.md`), so no fix was made.

### 49.7 Adam's side (the list handed over at the end of the session)

Install APK 0.45; the probe session (M0.1 overlay read, M0.4 PHY ask, M0.5 log stream through one arm
drop); a day on `Link = high` then a day on `balanced` (M0.6); the bug-report BTSnoop (M0.3); the 240
fps video (M0.2); where the glasses were in the quiet windows; the refinery on `MOTION.md`; D1–D8.

### 49.8 Documentation brought up to date, both repos pushed

At Adam's request the docs were checked for what this session made stale and brought current:
`CLAUDE.md` (the fork's gates: `tools/verify.py`, the vectors, instruction-level reads; Phase 0 in
progress; core 540), `README.md` (the fork and Phase 0 in the history, the start-here table, commands),
`IMPLEMENTATION.md` (module map, "The fork's Phase 0 pieces", the battery and test list), `FORK.md` (§4's
transfer-time wording, Phase 1's built/remaining list, §10's file table, §11), `FIRMWARE.md` (status, §5's
tick wording), `archive/CAPABILITIES.md` and `overview.md` (the logger handler read), `REMINDER.md`, memory. The
scratchpad's reading notes and helpers moved into the repo as `research/fork-reads-2026-09-13.md` and
`research/fwread.py`. Damage (`origin/main`) and the fork (`github/damage`; never `origin`, which is
upstream g2flash) pushed.

## 50. Review of the Phase 0 work: four corrections, nothing new built (2026-09-14, after midnight)

Adam asked for a review of the 2026-09-13 session's part of Phase 0 — errors, misconceptions, bad
assumptions — with every finding checked before it was fixed, no agents. Read: every Damage and fork
commit of the session (`a04cb17`..`d4b2c79`; `6db86e2`..`7e3ab53`), the plan, the contract, the
record, and the stock image itself at instruction level where the new code or a claim leaned on it.
Nothing flashed; nothing installed; both trees left uncommitted for Adam.

### 50.1 Re-read at instruction level and held (`research/fwread.py`)

The transfer count word `0x25802` at both panel templates; the display task's type-3 sequence (the
copy hook at `0x00473C8E`, the gate give at `0x00473C92`, the panel-on check, the refresh call at
`0x00473CE4`); the gate take's 1,000 ms; the slow-timer arm at `0x00477A5A`–`0x00477A62`;
`FUN_00476CBC`'s entry bytes; the logger clear's one caller and its two display-thread call sites;
the panel-record literal at `0x004CA664`. The stock settings sender copies a message body into its
own queue block before it returns (`FUN_00475B14` → `FUN_0047564E`), so a5d1c31's "stable storage"
reply buffers are conservative and one telemetry reply buffer per lens is enough. The heap walk the
telemetry reuses is bounded and range-checks every word before reading it (a5d1c31 `malloc.c`), so
running it from the settings context reads nothing it has not validated.

### 50.2 Found and fixed

1. **The telemetry record's field 4 contradicted the contract's own design rule.** `FIRMWARE.md`
   §1.2 says a refused op "records a status code the telemetry op returns as `last status`"; the C
   and the simulator both sent *this op's* status, so a TELEMETRY read always answered 0 and a
   refusal the phone missed was gone. Phase 2's drawing ops refuse without a reply (the image ack
   precedes the deferred step), so the register is the mechanism that rule exists for. Fixed on both
   sides: field 4 is the status register — FLAGS_SET, FLAGS_CLEAR and a malformed or unknown request
   record it, TELEMETRY records nothing, a lease lapse clears the flags and not the register, a
   malformed body records 1 even though it gets no reply (the simulator had not recorded that
   either). `host/test_damage_ext.py` 8 → 11 checks, `DamageMsgTest` extended (the register survives
   the lapse; FLAGS_CLEAR records 0); the journal names the field `lastStatus`. Fork pin
   `b88eb6b9…` → **`f9211ea2…`** (26 entries, no new site; the block 41,782 B; 382 KB below the OTA
   flag; `tools/verify.py` all pass; vectors 7/7).
2. **The boot count was read from a RAM word nothing in the image references.** `damage_ext.c` read
   `0x20074988` (openCFW's "`kvbooCount` value") as field 13. Instruction level (`FUN_004D96D8`,
   `0x004D99DE`–`0x004D9A38`): stock reads the counter through the KV get `FUN_0054116E` into a
   *stack temporary*, adds one, writes it back through `FUN_005411F2`; `fwread.py refs 0x20074988`
   finds no literal anywhere; the KV get takes a lock and has callers only in the KV module and one
   other subsystem — none in the settings path. A direct RAM read cannot source the count, and a KV
   call from the settings context has no stock precedent yet. Withdrawn: the record omits field 13;
   `FIRMWARE.md` §1.6/§3, `FORK.md` §3.2/F1.2 and `CLAIMS.md` say so and name the candidate (a cached
   read through the KV get, after its use from that context is checked). The hold-back rule keeps
   uptime, which detects a reset on its own.
3. **The transport read DamageCaps from any settings frame inside the capability gate**, so a frame
   arriving in that window after the READ's answer (a lease answer, a push) would reset it to "an
   upstream build". Now it is read from the same frame that carries field 100, and cleared only by a
   stock-firmware answer — the capability channel's own logic, mirrored.
4. **Arena 13 is 839,680 B (0xCD000), not 839,808.** The arena init `FUN_004842E6` passes 0x2D000
   (arena 27, the a5d1c31 site patches it to 0x2CC00), 0xCD000 (arena 13) and 0x400 (a third arena at
   `0x20378D9C`) to `FUN_0048413C`; a5d1c31's constant was right, the note was a slip. `CLAIMS.md`
   and `research/fork-reads-2026-09-13.md` corrected, the arena-size claim now instruction-level.

Smaller: `FIRMWARE.md` §3's prose said the record carries "the last N frames'" timings while the
wire shape (and both implementations) carry the last frame's — the prose now matches, per-frame
history is the presented notify's (F1.3); §0's example bytes now say which build they describe;
`MOTION.md` §0's CB row said cached blits are flat without saying that Phase 2's per-lens cached
draws lift that, which would have misled the refinery.

### 50.3 Checked and left alone

The C's reply from LEFT rides the same sender the image acks use (~~LEFT answers what is written to
it)~~ — **wrong, corrected in §51: that sender refuses on the left lens; nothing LEFT computes reaches the phone over its own link; the simulator handles field 112 and returns without the stock write path, as it does for the
lease (Damage never sends both in one message); `nextMsgIdLocked` never yields 0, so a `magic 0`
answer to a probe or lease write cannot match a pending settings write; the flag-clear points in the
C are exactly the four texture-cache release points; the response buffer holds the three appended
fields with room (≈193 of 256 B); mode 7 sub 1/2 semantics match `zlib_glue.c`; the Nordic PHY
request's masks and callback constants are the library's; `journal_report.py --since` pairs a `done`
after the cut with a missing `submit` safely. The plain-wording scan of every line added on
2026-09-13 in both repos found nothing to change.

### 50.4 The battery after the fixes

Run after every edit, in this order, on the fixed tree: `:core:test` **540**, 0 failures (the §49.6 Feed miss
did not show this run) · `:desktop:test` 15 tests, 0 failures, 0 errors · `--selfcheck` ×3: ALL CHECKS PASS each time, the truth oracle on
429 settled surfaces · `--snapshot` 57 scenes (Main, the notification over the Reader and the Hold'em table
looked at; nothing in the fixes touches rendering) · `--epub-check` 380/404 images · `--music-check` ·
`--games-check` · `--feed-check` (fixtures) all pass · `tools/lint.py` 0 findings · `:phone:assembleDebug`
in its own gradle call (recompiled the phone module against the new core; the APK packaged). The fork:
`tools/verify.py` all pass (pin `f9211ea2…`, 26 entries, the 41,782-byte block, 382 KB below the OTA flag) ·
`host/run_vectors.py` 7/7 · `host/test_damage_ext.py` 11/11. The staged APK 0.45 predates the two phone-side
changes (the DamageCaps gate read, the `lastStatus` label); both are harmless against the installed upstream
build, and the next staged build (with its version bump) carries them.

### 50.5 State

Both trees carry the fixes uncommitted (Adam's call). The fork's candidate is still not a candidate:
F1.3, F1.5, F1.6, F1.7 and the self-test op remain (`FORK.md` Phase 1). Adam's side (§49.7) is
unchanged. Nothing flashed. (Committed and pushed on Adam's word later the same morning: Damage
`c1c1017`, the fork `7377e0c`.)

### 50.6 Adam's answer on the quiet windows: the glasses were in the charging case (corrected below: the whole time)

Asked where the glasses were during 2026-09-13's two drop-free overnight windows (22:35→05:05 and
05:06→08:04, session up, lease renewed throughout), Adam: **in the charging case in the bedroom**. So
the case (charging, folded, lid closed, stationary, unworn) is the first variable that switches the
~50-minute arm drops off, while the night of 2026-09-07/08 — six rebuilds on the silent clock (§42.0),
the glasses out of the case (§42.2's RF line: on a desk; Adam to confirm) — had them on. Against §42.2's
ten (grade: an inference from two nights, n=1 each, not a proof):

- **Fits poorly:** item 1 as written (a free-running per-arm clock would keep ticking in the case for
  9.5 h); item 6 (a deep sleep on a low-traffic link predicts *more* drops overnight, and the case night
  had the least traffic and none); item 7's case half (a closed case attenuates more than a desk and had
  no drops).
- **Fits:** a task that runs only while the glasses are active — unfolded, on battery or out of the
  case (items 1 or 2 gated on that state: a reset clock or a periodic self-test that pauses when
  folded/charging); item 8 (a battery-saver duty cycle that is off while charging); item 7's worn
  half (the head and the pocket between an arm and the phone — but the desk night's drops need the
  desk to have been far from the phone, or this half is out too).
- **Neutral:** items 4 and 5 (the phone was idle on both nights); items 9 and 10 only if the desk
  night's silent-clock traffic differed from the case night's, which the journals can say.

**Open:** where the glasses were 18:07→22:35 on the 13th (no drop is recorded there either; if they
were worn at home with the session up, the work environment joins the variables). **The cheap
discriminator is placement, not tooling — `FORK.md` M0.7:** an evening with the session up and the
logger on: two hours unfolded on the desk on battery (drops expected, and M0.5's log lines across one),
then two hours folded on the desk on battery, then the case. Charging, the fold and the case detect
come apart in one evening.

**Corrected the same evening (Adam): the glasses were in the charging case the whole time from the
night of the 12th until 13:15 on the 14th — through the fourteen daytime drops of the 13th as well as
both quiet windows, untouched.** So the case switched nothing off: with the glasses fixed in the case in
the bedroom, the drops ran 08:04→18:07 (a Sunday; Adam and the phone up and about the house) and stopped
22:35→08:04 (night; the phone presumably in the bedroom, screen off, charging). The variable that moved is
the **phone's** state, not the glasses'. Everything above that reads the case, the fold or charging as the
gate is withdrawn, and M0.7 is redesigned below. Adam also never saw any of the drops, on the 13th or the
14th: the 8–15 s recoveries are the journal's, not a user observation. The desk night of the 7th/8th (six
rebuilds on the silent clock) is a night whose phone placement is unknown.

Against §42.2's ten, with the glasses' state constant across drop hours and quiet hours: a firmware task
gated on wearing, folding or charging (items 1/2/8 in the gated reading) **loses** — nothing about the
glasses changed at 08:04 or at 18:07; RF's head half loses (unworn), RF's distance-and-walls half **gains**
(the phone moved about the house by day and lay in the bedroom by night); the phone's controller and
coexistence (item 4) **gains**; a periodic phone-side event tied to the screen or to daytime activity
(Wi-Fi scans, Play services work, a classic audio device connected by day — `98:3A:1F:EE:84:77` was on
the phone's radio in the 14th's captures) is a **new** candidate; traffic-driven faults (items 9/10) gain
one specific form: daytime notifications pushed to the glasses are traffic the night does not have. The
50-minute regularity still fits a periodic phone-side event better than plain RF.

**M0.7 redesigned: vary the phone, fix the glasses.** Glasses in the case in the bedroom as on the 13th,
session up, `probe:logger=on`, the snoop Enabled: two hours with the phone beside the case, screen off;
two hours with the phone in another room in normal use; the journal's `link` notes say which condition
drops, the BTSnoop's vendor quality events say what the radio saw before a timeout, the log lines say
reset or stall. Three questions for Adam: where the phone was on the 13th by day (about the house, ever
out of range), whether the audio device `98:3A:1F:EE:84:77` was connected that day, and where the phone
was on the night of the 7th/8th.

### 50.7 The first bug report: a filtered ring, and M0.4 answered from the stack dump

Adam mailed a bug report from work (`bugreport-stallion-…-2026-09-14-16-44-22.zip`, read from the
Maildir on beardos). Not the capture: the zip holds only `FS/data/misc/bluetooth/logs/btsnooz_hci.log`
(85 KB, the in-memory ring every mode keeps, 16:43:05→16:46:41, 685 of 1,747 records with their bodies
stripped) and no `btsnoop_hci.log`, the file the stack writes in Enabled mode — June's captures
(`captures/README.md`) came out of bug reports on this same phone build with it present. The developer
option WAS Enabled (Adam's screenshot; the property `persist.bluetooth.btsnooplogmode=full`), and the
phone's log has the order right: Bluetooth off 16:15:41, the option changed 16:16:35, Bluetooth on by
16:16:49. (A first reading blamed a `SnoopLogMode=FILTERED` line and the order; that line is the NFC
service's, and the order is above — both withdrawn, `a75fa38` corrected.) Why the stack wrote no file is
open; the likeliest is the selection landing after the stack had started (14 s between the dialog and
Bluetooth on), and the two-minute test is a fresh Bluetooth off/on with the option already Enabled, then a
report — the check is `btsnoop_hci.log` of megabytes in the zip. What the report gave anyway (grade M,
the phone's dumps):

- **M0.4 answered without the request:** the stack's `shim::acl` dump records each lens's link-layer
  feature set from the feature exchange, `0x2f 0x4c 0x01 0x07 0xa8 0x19 0x00 0x00` — bit 8 (LE 2M PHY)
  clear, bit 11 (LE Coded PHY) set, bit 5 (data length extension) set. The 2M request would be
  refused; `CLAIMS.md`'s "1M PHY only" row now carries this.
- Both lenses connected at 16:17:05 (R) and 16:17:09 (L), after his toggle, and were still up at 16:46
  with no disconnect event — the ring spans no drop.
- The phone's controller: HCI 6.0, 251-octet LE packets, 13 LE buffers, suggested default data
  length 27; the negotiated length is the full capture's to say.
- A classic device tried to pair at 16:44:32 and failed authentication at 16:45:39; unrelated.

**The second report (16:55:07), read the same way:** again only the ring (`btsnooz_hci.log` 105 KB,
16:54:09→16:56:51, plus the first ring as `.last`), no `btsnoop_hci.log`. It could not have differed from
the first: the same Bluetooth stack instance (no toggle since 16:16; the connection list identical), and
the option had been set to Disabled at 16:54:16 (the property reads `disabled`; the event log has that
change) — so it tested "off before the report", which gives nothing. The first report's timeline is now
pinned by its event log (from 16:10:29, exactly one `bt_hci_snoop_log` change, 16:16:35) and the stack's
start (providers loading 16:16:49): the property was `full` before the stack started, no SELinux denial
touches the log directory in either report, and the file still was not written or not included. Cause
open (candidates: the property landing after the stack's read despite the event order; a GMS-pushed change
to the stack's snoop logger since June — `INIT_gd_hal_snoop_logger_socket`; a report-type difference). The
discriminating test is Adam's: option Enabled, a few seconds, Bluetooth off and on, a few minutes of use, a
report with Bluetooth on; then, if still nothing, Bluetooth off before the report.

**Settled from the stack's source and eleven earlier reports (grade V for the mechanism, M for the
history).** The Bluetooth stack's snoop logger (`packages/modules/Bluetooth/system/gd/hal/snoop_logger.cc`,
AOSP main, read 2026-09-14: `GetBtSnoopMode`, the `SnoopLogger` constructor, `DumpSnoozLogToFile`, `Start`):
- the mode is read from `persist.bluetooth.btsnooplogmode` **once, when the stack starts** (the module's
  constructor); nothing watches the property afterwards — the AOSP page says the same: "Restart Bluetooth
  for logging to take effect";
- in Disabled mode packets go to an in-memory ring only, and `btsnooz_hci.log` is written into a bug
  report **only in Disabled mode** ("btsnoop log is enabled, skip dumping btsnooz log") — so **a zip with
  `btsnooz_hci.log` proves the stack was in Disabled mode when the report ran**, whatever the property
  read by then; a zip with `btsnoop_hci.log` and no snooz file proves Enabled;
- a stack that starts in Disabled mode **deletes** the existing `btsnoop_hci.log` files; one that starts in
  Filtered deletes the unfiltered ones (the constructor); files rotate at 65,535 packets, keeping one
  `.last`.

Applied to the mailbox (eleven reports since June 1, all `BUGREPORT_FULL`, same build, same Google
flags): every report with `btsnoop_hci.log` (June 1, 3 18:04, 5 13:10, 7, 9) had the stack started with
the property already `full`; every report with only `btsnooz_hci.log` had the stack started while the
property still read `disabled` — including June 5 12:15 and today's first, where the property read `full`
by report time but the option's dialog had been opened only 6 and 14 s before the stack came up, so the
selection landed after the read. **Adam chose Enabled every time; the property says so in every failing
report. The June-era note blaming "Filtered", and this morning's, were wrong.** In every June success the
app's clean disconnects (0x16) came seconds before the report and the file kept growing afterwards, so
Bluetooth was on at report time: turning it off first is not part of the recipe.

**The recipe, verified by mechanism:** Bluetooth off → select Enabled → wait ten seconds → Bluetooth on →
the session → a full bug report, Bluetooth on. The check in the zip: `btsnoop_hci.log` present and no
`btsnooz_hci.log`. Never set Disabled while a capture is wanted (the next start deletes it). For a capture
that must span a ~50-minute drop, keep the glasses mostly idle: the file holds 65,535 packets before it
rotates, and one previous file is kept.

### 50.8 The first two-arm captures with the APK driving (M0.3, first pass)

Adam's third and fourth reports of the day (17:12:41 and 17:25:35; their mails never reached the inbox,
the phone's Sent copies carried them) hold the full unfiltered log: **0 truncated records** in both.
Kept locally as `captures/apk-20260914-1705-1712.log` (the 17:12 report's `.last`: the stack started
17:05:17 in Enabled mode, both lenses connected 17:05:22/24, the session ended by Bluetooth off at 17:12:16
— 9,188 records, 7 min), `captures/apk-20260914-1712-1731.log` (the same file the 17:54 report's `.last`
completed: 17:12:17→17:31:48, 6,571 records) and `captures/apk-20260914-1731-1756.log` (the 17:54 report's
live file, 15,187 records, 24 min, the busy one); `SHA256SUMS` and the README track them, the files
themselves stay out of git like the June corpus (`captures/` is ignored for the addresses it carries).
Earlier prefixes of the same files (the 17:25 and 17:44 reports) were not kept.

First pass (grade M, `research/linkparams.py` and a completed-packets count; the proper M0.3 read is owed):
- **The link as the journal says:** both lenses connect at their advertised interval (RIGHT 18.75 ms,
  LEFT 45 ms), the phone commands 30–50 ms then 11.25–15 ms, and both settle at **15 ms / latency 1 /
  5,000 ms** within two seconds; DLE tx 247 / rx 251 on both after the MTU exchange (247); no PHY
  update, no later parameter change in either session (the glasses' 60 s slow timer produced no request
  in 7 and 13 minutes on `Link = high`).
- **The arm split as designed:** in the 17:05 session 3,523 outbound ACL packets went to LEFT (the
  images), 80 to RIGHT (control); the keepalive (`f1=12`) every 4 s and the lease renewal (`f101`) to both
  arms at 45 s are in the frames.
- **Packets per connection event, first pass:** grouping the controller's Number-of-Completed-Packets
  events into 15 ms windows on the LEFT arm gives mostly **two** completed packets per window during a
  flush (1,519 of 1,956 windows in the 17:05 session; 1 in 390; a few 4s), and the host hands packets to
  the controller faster than that (median 5.7 ms apart), so the link, not the host, paces a flush at
  about two 247-byte packets per interval. A per-event read from the timestamps is the proper M0.3 answer.
- **No drop in either capture** (every disconnect is 0x16, Adam's Bluetooth toggles). The file rotates at
  65,535 packets keeping one `.last`: at the 17:05 session's rate (~1,300 records a minute in use) two
  files span about 100 minutes, more when the glasses are idle — a report taken within an hour after a
  drop, or at the end of the day, should hold one.
- **Vendor quality reports are in the log** (`persist.bluetooth.bqr.event_mask` is set): 475 BQR events in
  the 17:31 capture — 227 "A2DP audio choppy" reports for the classic audio device `98:3A:1F:EE:84:77`
  (RSSI −54…−74), which shared the phone's radio with both lenses throughout today's sessions; two
  "approach LSTO" reports for RIGHT's first connection attempt at 17:32:14 (RSSI −127, then 0x3e, then a
  clean retry). So a capture that spans an arm drop will carry the radio's early warning with RSSI.
- **The audio device is a new variable**: the journal's `SLOW regime` flips today (13:26, 17:11, 17:17,
  17:41; a 283 ms floor for two minutes at 17:10) happened with that device streaming; whether the
  §31 slow side is the phone's radio time-sharing with A2DP is now testable in this capture.
  **Tested the same evening (grade M):** the device is Adam's Pixel Bud (one earbud at work, music from
  Damage's Music window). Joining the capture's per-ten-second earbud packet counts to the journal's
  per-flush ack times: the bud streamed only ~3 of 24 minutes; while it streamed the glasses' tiny-flush
  floor rose (median 56 → 72 ms, p90 90 → 197 ms) and the transfer term did not move (1.5–4 KB flushes
  ~490 ms median with the bud busy or idle) — the slow side is not the earbud. The 227 choppy-audio
  reports all fall in those streaming minutes. Adam's ear: **no cut-outs, no choppiness** (the work floor is
  loud, so a lower bitrate would pass unnoticed, but drop-outs would stand out). So the reports are the
  controller's bookkeeping — missed slots and retransmissions above its threshold — that the earbud's
  buffer absorbs at today's traffic: a margin the links spend, not an audible defect. A design input for
  the link levers (F1.6's fast-link hold spends more of it), not a problem to fix.

### 50.9 Adam's two rulings at the end of the day: the drops are not the work; Phase 1 is

**The 7th/8th night, answered:** Labor Day; the phone was with him, the glasses in the case in the
basement bedroom, the phone upstairs with him a few times. So two nights in the case with the phone in the
room gave six rebuilds (the 7th/8th, APK 0.40/0.41) and none (the 13th, APK 0.44 with §47's link
changes); the 13th's day in the case with the phone about the house gave fourteen; today worn at work gave
none. The distance reading of §50.8 does not survive the 7th/8th; the APK version joins the candidates;
the cause stays **U**, and §42.2's ten stand with the constraints of §49.1, §50.6 and §50.8 on them.

**His ruling:** the connection feels solid, he never notices a drop while using Damage, and distance
measurements are not what he is here for. The work is the firmware: fonts, scrolling and animations as
smooth and quick as the stock ones. Asked whether more testing is needed first, the answer given (and
recorded in `FORK.md` Phase 0 and `REMINDER.md`):

- **Necessary before the first flash:** only M0.1, the overlay read (free heap per arena sizes the cache,
  scratch and staged content; the copy time bounds the tick) — one minute with `probe:diag=show`.
- **Answered or made unnecessary:** M0.4 (no 2M PHY); M0.3's questions bar the drop (both lenses at
  15 ms / 1, DLE 247, ~two packets per interval, the arm split as designed); **M0.5 and M0.7** — the
  reset-vs-stall question is what the drops mattered for (a reset clears anything uploaded to the glasses
  and would trip the hold-back rule), and F1.2's uptime answers it after the first flash for free, while
  the keeper re-uploads on every session start anyway. Both are dropped as pre-tests; the journal keeps
  counting.
- **Useful, not blocking, passive or at his pace:** M0.6 (day one on `high` is running; day two on
  `balanced` was the drop experiment and is optional now), M0.2 (the 240 fps baseline for D7's target),
  the `MOTION.md` refinery and D1–D8 — needed before Phase 3 fixes the verb set, not before Phase 1 or 2.
- **Scope trim proposed:** F1.6 (the fast-link hold) is dropped from the candidate unless the journal
  shows slow-set episodes again — the link held 15 ms / 1 all day without it, and it would spend the
  earbud's margin. Phase 1's candidate is then F1.3 (the transfer stamp), F1.5 (cache-keep), F1.7 (the
  JBD partial-refresh timing, if the panel is JBD), the self-test op, and the keeper's arm/hold-back
  protocol on uptime; the flash after M0.1 and the ritual, with his go.

**So: ready to proceed with Phase 1 in a fresh session.** The R0.1 input-path read and R0.5 run in
parallel, offline, for Phases 4 and 5.

**Today's journal (read over Tailscale at 18:02, grade M):** 0.45 installed at 13:25:43; both lenses at
15 ms / 1 all afternoon; **no supervision timeout in 4.5 hours worn at work** — every link end today is
Adam's Bluetooth toggle; the DamageCaps probe reports the installed build as upstream, as it should; the
eaten-control-message re-sends fire and are acked. Battery, day one on `high`: 100 % at 13:25 → 67 % at
17:50, about 7.5 %/h worn and in use. Put next to the 13th: fourteen drops in the case at home on a
Sunday, none in the case at night, none worn at work. **The picture is the phone's distance and
surroundings, not the glasses' state or wearing.** One reading unifies the 50-minute regularity with
that: a periodic per-arm pause on the glasses (a flash write, a calibration, a link-layer procedure)
that a strong link survives through retransmission and a marginal one does not, at the 5 s supervision
timeout — a candidate, not a finding; M0.7 with the phone in another room is the test, and the BQR
events would show the RSSI in the run-up.

## 51. Phase 1's candidate built on both sides while Adam was at work (2026-09-14, evening)

Adam's instruction for the session: continue the firmware work — "everything that you can do that does not
require me" — with care. Nothing flashed; nothing installed; the service not restarted; **both trees left
uncommitted for his review** (the diff is the deliverable; `git status` in each repo lists it). Plain wording
kept throughout.

### 51.1 Read at instruction level (rows in `CLAIMS.md`; the working detail in `research/fork-reads-2026-09-13.md`)

- **Only the RIGHT lens can send.** The stock response sender `FUN_00475B14` — which the image ack
  `FUN_004DA4A4`, the settings responder, a5d1c31's wake event and mic notify, and our telemetry reply all
  use — calls `FUN_0046F258` at `0x00475BB6` and answers 8 without sending when it returns 1;
  `FUN_0046F258` is `FUN_0045A568() == 2`, the left lens. The notify sender `FUN_00475C1A` has the same check.
  So a settings READ written to LEFT is never answered, LEFT's telemetry reply never leaves the glasses,
  and the image acks for images written to LEFT come from RIGHT (which the simulator has modeled since
  `overview.md` §7). **§50.3's "LEFT answers what is written to it" was wrong** and is struck there. The
  corpus decompile shows the call, but its "unreachable block" warnings come from a *different* check Even
  disabled (`movs r0,#1; nop` at `0x00475B6A`); the function bytes in our image equal the corpus's (sha256
  per function header, three functions checked — worth doing for any function a patch leans on).
- `FUN_004CA564`'s ABI: r0–r3 plus two stack words, re-staged for the active panel record's `+0x28`; the
  type-3 caller ignores its return; type 6 makes the same call and is left alone (Damage presents are type 3).
- No stock crc32 reachable by literal (the tables at `0x006987AC`… are orphan data; `FUN_0048ED00` writes a
  "TPF1" header) — the fork carries its own 16-entry table.

### 51.2 Built in the fork (`~/damage-cfw`, branch `damage`, uncommitted; pin **`5ff9159b…`**)

`patches/damage_ext.c` grew from the settings extension into the Phase 1 candidate:
- **F1.3** `damage_refresh_hook` replaces `bl FUN_004CA564` at `0x00473CE4` — **the candidate's one new
  patch site**, on the same from-boot path as the copy hook. It reads only a validated context
  (`peekCustomCfwContext`), allocates nothing, and is the stock call with its six arguments unchanged unless
  `display_copy_hook` marked a Damage frame just copied; then the DWT stamps the call (telemetry fields 15/16)
  and, under flag bit 0 PRESENTED, field 113 goes to the phone from RIGHT.
- **F1.5** the three lease release points in `settings_ext.c` route through `damage_lease_ended` /
  `damage_lease_fresh_acquire`: CACHE_KEEP (flag bit 1) is read before the flags clear and latched once per
  lease (`dmg_lease_settled` — a release after a lapse already noticed must not re-read the cleared flags and
  drop the latch; the model test found that), the fresh acquire spends the latch; mode 11 frees regardless.
  `texture_cache.c` counts the generation; op 4 CACHE_INFO adds the CRC-32 of the whole cache.
- **The self-test** as image mode 16 (`zlib_glue.c` dispatches it; `present_shadow` returns while a step
  runs): begin allocates a scratch shadow from heap 13 under the lease; a step runs any shadow message through
  the unchanged dispatcher on a stack-built container state whose buffer A is the scratch, with the self-test's
  own fid ring and sticky flags swapped in; the scratch CRC-32, count and refusal ride fields 20–22; end and
  every release point free the scratch. Both lenses run it; RIGHT reports.
- `cfw_context.h`: the fields at the tail, the magic bumped (`0xC0FFEE6A`). `patch_compress.py`: the site.
- The host harness models the lens rule (`h_send` refuses on lens 2), the refresh call (a 1,234 µs stamp on
  the cycle counter) and a `dmg` command that reads the context; `host/test_damage_ext.py` 35 checks;
  **`host/run_self_test.py`** runs the drawing vectors through mode 16 and gets the normal path's CRCs and
  return codes on both lenses with nothing presented; `run_vectors.py` 7/7 unchanged. `tools/verify.py` all
  pass: block 46,348 B (a5d1c31's was 39,098 with our clang; the morning's 41,782), 20 Thumb branches, 377 KB
  below the OTA flag, 27 entries, the site list one longer (`0x00473CE4 in FUN_00473C44`). A release of the
  self-test's scratch that lands from another task during a step (a lapse noticed by the input thread, a
  fresh acquire on the settings task) is deferred to the step's epilogue rather than freeing under it.
  `DAMAGE.md`, `host/README.md` current.

### 51.3 Built in Damage (uncommitted; APK 0.46)

`DamageMsg` (op 4, flags 0/1, features 0x1f, fields 15–22, field 113), `CfwModes.selfTest*` (mode 16),
`GlassFirmwareSim` (the presented notify from RIGHT, the generation, the latch and the settled marker at every
release point, mode 16 with the shadow swap and the diag swap, op 4, `uptimeOffsetMs` for a modeled reset),
`CfwTransportBase` (field 113 → `TransportEvent.Presented`; telemetry waiters by request id; probes
`cache=info`, `selftest=begin|end|step:HEX`; `flags=` now also sets the WANTED set; **`armFeatures`** — after
every session start on a Damage build: RIGHT's uptime first, the hold-back rule (`HOLD_BACK_MS` = 120 s, a
placeholder for Adam), then the wanted bits one at a time with each answer checked and journaled),
`RemoteTransport` (the `present` control across the seam; an older PC logs it as unknown, harmless — the
service was **not** redeployed), `Shell` + `Journal` (`{"ev":"present",…}` records), `journal_report.py` (a
transfer-time section), `tools/glassdrive.py selftest:FILE` (drives a vector through the glasses and compares
RIGHT's fields 20–22 from `/log`), `ReplicaServer`'s probe list, `phone/build.gradle.kts` 0.46. Tests:
`DamageMsgTest` (6: bytes, the presented parse, F1.3 + F1.5 through the transport, the keeper's re-arm and
hold-back with a modeled reset), `ConformanceVectorTest` (2: the normal path and the self-test form),
`DevProbeTest` (4).

### 51.4 Design calls made without Adam — for his review

1. **The self-test rides the image lane (mode 16), not chunked settings uploads.** The image lane already
   reassembles 4 KB fragments and delivers to both lenses; a settings-chunk upload would need its own
   buffer and ~300 writes per keyframe. The contract's §3 sketch is amended, not bumped (an added op).
2. **The lease and cache vectors have no self-test form** (a tick cannot be set on the glasses; a live
   cache write is refused). Modes 13/14 inside a step read the LIVE cache, so a vector using them would be
   atlas-dependent — the drawing vectors never do.
3. **A step that cannot run is refused and not counted** (no begin, the lease lapsed): the phone sees the
   step count stall, which is the better signal.
4. **CACHE_INFO is its own op** so the frequent TELEMETRY read never pays the 64 KiB CRC.
5. **Replies and the notify are gated on RIGHT in the C** (the sender refuses on LEFT anyway; the gate saves a
   pool block and a log line per call).
6. **F1.5's phone-side skip of the atlas upload is deferred.** Only RIGHT's cache can be verified; an eaten
   FLAGS_SET on LEFT or a one-arm lapse over 90 s would leave LEFT drawing from a missing cache with every
   cached draw refused in silence — the lens-mismatch class. Options for later: arm cache-keep through the
   image lane (symmetric by construction), a LEFT→RIGHT report over the inter-lens link (R0.1, Phase 4), or a
   bounded skip (only after a rebuild that completes inside the lease's remaining time on the arm that
   dropped, where the installed renewal rule already keeps the cache and the flag adds nothing). The
   firmware side is inert until armed. **Adam's ruling the same evening (§51.8): the bounded skip.**
7. **The presented notify's worker figure may lag a frame** (the display task can run before the worker
   stores its time); the telemetry record's field 5 is exact after the fact.
8. **`HOLD_BACK_MS` = 120 s** is a placeholder; M0.5 (which would have set N) was dropped.

### 51.5 What a flash would put at risk, plainly

The one new site runs from boot for every stock refresh; its pass-through path is one validated read and the
stock call. The block is 4.6 KB larger than the morning's; the preamble length is bumped by the same tooling as
before; the Thumb-bit audit passes. A send from the display manager task has precedents in a5d1c31 but is inferred, not
proven (`CLAIMS.md`, grade I) — the first soak with PRESENTED armed tests it, and the flag is off until armed.
The scratch shadow takes 150 KB of arena 13 only between begin and end; M0.1's readout says whether that is
comfortable. Rollback stays a reflash of the installed image (`fws/2.2.6.10-cfw-d4054ab1/`).

### 51.6 The battery

Run on the finished tree, gradle steps one at a time (the oracle walk is load-sensitive): `:core:test` **545**
(two full runs: run 1 with only the known Feed miss of §49.6, `deepLinksResolveEveryForm`; run 2 clean — the
class is untouched) · `:desktop:test` **15** · `--selfcheck` ×3: **ALL CHECKS PASS** each (230 checks) ·
`--snapshot` **57** scenes (Main and the Hold'em table looked at) · `--epub-check` 380/404 images · `--music-check`
· `--games-check` · `--feed-check` (fixtures) all pass · `tools/lint.py` 0 findings · `:phone:stageApk` alone —
**0.46 staged** at `~/.damage/damage-wm.apk` (26.9 MB, 19:40), served by the setup page; not installed. The fork:
`tools/verify.py` all pass (pin `5ff9159b…`, 27 entries, the 46,348-byte block, 20 Thumb branches, 377 KB below
the OTA flag; the site list one longer) · `host/run_vectors.py` 7/7 · `host/run_self_test.py` 5 vectors ×2 lenses
· `host/test_damage_ext.py` 35/35.

### 51.7 State and next

Nothing flashed. The candidate is complete on the firmware side bar F1.7 (needs the panel type, read after the
flash). Next: M0.1 (one minute, `probe:diag=show`), the site review (`tools/verify.py` step 6), Adam's go, the
ritual (`FORK.md` §7 step 9 names the on-glass self-test command), then features armed one at a time and a
soak day with PRESENTED on for the transfer numbers.

### 51.8 Adam's answers from work: the bounded skip; commit and push

Asked what was decided without him, Adam read the twenty calls and asked two things: the three ways forward
for the atlas skip, and whether the CRCs cost anything in daily use (they do not: the 64 KiB cache CRC runs
only on CACHE_INFO, the scratch CRC only in a self-test step, nothing on the frame path — modeled ~2–3 ms and
~6–8 ms when asked, unmeasured). **His ruling: option 3, the bounded skip** — the phone skips the atlas
re-upload only after a rebuild that completes inside the lease's remaining time on the arm that dropped
(§42.4's plan; no flag; both caches kept by the installed renewal rule). CACHE_KEEP stays unarmed until
LEFT's cache can be verified (an inter-lens report, Phase 4). Then: "update the documentation to reflect
the current state, then commit and push the progress so far" — done in this section's commit, both repos
(the fork to `github/damage`, never `origin`).

### 51.9 The queue for the next session (before Adam is home), and the state handed over

Adam's instruction at the end of the session: record the queue so a fresh session can run it. **The queue, his
order of preference:** (1) the bounded atlas skip — his ruling in §51.8, where and how in `REMINDER.md`'s
next-session section; (2) R0.1, the input path and the slave→master inter-lens send; (3) R0.5; (4) the per-event
M0.3 read of the four captures; (5) the core suite ×20 for the Feed miss; (6) optionally a stamp on CACHE_INFO's
CRC. None needs the glasses or a firmware change (6 excepted); the fork stays at pin `5ff9159b…`. **His part when
home** is the same section's part B: the source and site review, M0.1, the install, the flash ritual with his go.

**State handed over:** Damage `ca8fe4f` and the fork `2aded36` pushed (`origin/main`, `github/damage`); APK 0.46
staged and not installed; the `damage` service on 0.44's core, not restarted; nothing flashed. The battery of
§51.6 is the last measurement on this tree. The traps a fresh session should carry: gradle invocations one at a
time; never rebuild the jar under the running service; a core change bound for the phone is APK 0.47; only
RIGHT answers (a test that waits for LEFT's reply waits forever); the sim's `seeded`, the lease's `lapseSettled`
and the C's `dmg_lease_settled` are per lens; `FeedWindowTest.deepLinksResolveEveryForm` is a known rate; the
corpus decompile can hide a disabled check behind "unreachable block" warnings — `fwread.py sha` checks the
bytes.

## 52. Review of the evening's work: four defects found and fixed (2026-09-14, late evening)

Adam's instruction (from work): review everything done since the last Bluetooth logs were uploaded (the
captures banked in §50.8 at 17:55) — the fork's Phase 1 candidate (`2aded36`, §51.2) and Damage's side
(`ca8fe4f`, §51.3) — find every defect, verify each before changing a line, fix it, verify the fix. Method:
both sources read whole against `FIRMWARE.md`; the load-bearing sites re-read at instruction level
(`fwread.py dis 0x473c44 0x473d90`, `dis 0x4ca564 0x4ca5d0`, `dis 0x475b14 0x475c40` — the six-argument
refresh call, the senders' lens rule and the disabled check at `0x00475B6A` all read as §51.1 records); every
candidate defect demonstrated on the host harness or the simulator first; every fix pinned by a test watched to
fail on the unfixed tree. Nothing flashed, nothing installed, the `damage` service untouched; **both trees left
modified and uncommitted for Adam's review.**

### 52.1 Verified defects, fixed

1. **A self-test step could reach the BMP loader with the scratch state (fork, `zlib_glue.c`).** A
   `[16][1][message]` whose message is mode 3 or 6 with fewer than three bytes — alone, or as a batch's
   sub-message — passed `damage_self_test`'s mode check and fell through `image_dispatch` to `load_bmp_fast`,
   which (a) set the live `direct_active` to 0, so the next stock repaint would have overwritten the Damage
   frame on the panel, and (b) called the stock loader `FUN_004DC5AE` with the stack-built container state,
   which has no LVGL object behind it. Observed on the host before the fix: `direct_active` 1 → 0 and the
   loader entered (the harness's new `bmp` count) for `[03]`, `[06]` and a batch carrying `[03]`; the
   simulator refused the same inputs without side effects, so the two implementations disagreed. Reachable
   from the phone (`CfwModes.selfTestStep` checks the mode byte only; `probe:selftest=step:03`). Fix:
   `load_bmp_fast` refuses while `dmg_st_active` — the step is refused and counted, the scratch, the live
   frame and the stock loader untouched. Pinned in `host/test_damage_ext.py` (two checks) and in the
   simulator (`DamageMsgTest.aTruncatedStepIsRefusedAndCounted`).
2. **A stale F1.3 mark stamped a stock refresh (fork, `zlib_glue.c`).** `display_copy_hook` marks a direct
   copy; the display task skips the refresh call while the panel is off (`0x00473CCA`), so the mark survived
   to the next type-3 refresh. When that refresh followed a stock copy (the lease lapsed, stock content in the
   framebuffer) `damage_refresh_hook` stamped it as the Damage frame's transfer and — the lapse unnoticed by
   anything that clears flags — sent a field-113 notify for it. Observed on the host (`panel 0`, a keyframe, a
   lapse, `panel 1`, `refresh`: `transferUs` 1234 and a notify). Fix: the copy hook clears the mark on its
   stock-copy path; the preserved-frame path keeps it, so the first refresh after the panel is back — which
   does send the Damage frame — is stamped and reported once with the copy's sequence. Pinned by four host
   checks.
3. **The keeper's reset detection missed a reset once the new uptime exceeded the previous reading
   (Damage, `CfwTransportBase.armFeatures`).** The test was `uptime < previous reading`; after a reset the
   uptime climbs again, so a session rebuilt later than that reading's value read as "no reset". That is the
   case right after a flash — every uptime short — which is the hold-back rule's whole purpose. Fix: the
   reading is compared with what the previous reading plus the phone time since predicts; a shortfall past
   `RESET_SLACK_MS` (10 s) is a reset (a reset hides inside the slack only if the glasses reset within 10 s of
   booting). Pinned by `theKeeperSeesAResetWhenTheNewUptimeExceedsTheOldReading` (30 s up at the arming, a
   reset 20 s later, a rebuild three minutes after: hold-back), which fails on the old code.
4. **A refused bit blocked every bit above it and was asked for again on every start (Damage,
   `armFeatures`).** Arming lowest bit first, a bit the build refuses as unsupported (status 2) ended the loop
   with a fault and kept the wish: PROBE (bit 15) was never armed behind it, and the same fault fired on every
   rebuild. Fix: a status-2 bit is dropped from the wish with one fault and the loop continues; any other
   refusal (a lapse between the write and the reply reads as flags 0 with status 0) still stops and keeps the
   wish for the next start. Pinned by `theKeeperDropsAnUnimplementedBitAndArmsTheRest`, which fails on the old
   code.

### 52.2 Hardened without an observed failure

- `dmg_st_shadow`, `dmg_st_active` and `dmg_st_free_pending` are volatile (`cfw_context.h`): a step marks
  itself active and then reads the scratch pointer; a release from the settings task or the input thread
  checks the mark and then frees; the compiler may no longer reorder either pair. The window between a
  release's check and a step's mark remains and is the installed firmware's own for its texture cache (§51.2).
- The simulator's self-test keeps the scratch's own "seeded" state across steps (`stSeeded`), so the
  unseeded-delta diagnostic speaks of the scratch rather than the live shadow; no CRC or return code changes
  (the C has no such flag — its bytes are the state).
- `tools/glassdrive.py selftest:` compares the refusal field only for steps that carried a message (the field
  is the last step's).
- The host harness gained `panel 0|1` (the display task's panel-on word), `refresh` (a stock type-3 refresh
  with no Damage job pending), a BMP-loader call count on the `crc` line and `direct_active` on `dmg` — the
  observability the two fork defects needed; `host/README.md` names them.

### 52.3 Read and found sound

The refresh-hook site and its six-argument forwarding (the two stack words re-staged by `FUN_004CA564`, the
return ignored by the type-3 caller); the senders' lens rule and the RIGHT-only gates in the C; the reply
buffers against the record's worst case (98 B of a 160 B body, 105 B of the 192 B buffer; the notify 37 B of
64); `pb_append_bytes_field`'s unchanged-length return that `damage_send_package` relies on; the cache-keep
latch through every release order (the host's nine F1.5 checks); the diag swap covering every field
`cfw_diag` touches; the gate discipline (mode 16 is not a shadow message, `present_shadow` returns during a
step, `direct_submitted` stays 0, the host's gate balance holds); the DWT calibration already primed by the
copy hook before the refresh hook stamps; `DamageMsg`'s bytes against the contract; the `present` record
across the seam; `journal_report.py`'s transfer section. **Noted, not changed:** `flagsSet` waits on request
id 0, which a concurrent `probe:flags=` reply would also satisfy (a dev tool racing the keeper); CACHE_INFO's
CRC on the settings task can read a cache mid-write on the EvenHub task (one wrong CRC → one needless
re-upload); the tick's wrap at 49.7 days reads as a reset (a note, and a hold-back only within 120 s of an
arming); a `probe:flags=` with a `wantedFlags` read-modify-write racing `armFeatures` can lose a wish (a dev
tool).

### 52.4 The battery

`:core:test` **548** (545 + 3; the Feed miss of §49.6 did not occur this run) · `:desktop:test` **15** ·
`--selfcheck` ×3 ALL CHECKS PASS (230 checks) · `--snapshot` 57 scenes (Main looked at) · `--epub-check`
380/404 · `--music-check` · `--games-check` · `--feed-check` · `tools/lint.py` 0 · `:phone:stageApk` alone —
**APK 0.47 staged** (`~/.damage/damage-wm.apk`, 20:57; versionName 0.47 in the manifest; 0.46 was never
installed). The fork: `tools/verify.py` all pass — pin **`70e47938…`**, 27 entries, the same one new site
(`0x00473CE4` in `FUN_00473C44`), a 46,392-byte block, 20 Thumb branches, 377 KB below the OTA flag ·
`run_vectors.py` 7/7 · `run_self_test.py` 5 vectors × 2 lenses · `test_damage_ext.py` **41/41** (35 + 6).
Negative checks: with `zlib_glue.c` at HEAD the two new self-test checks and the lapse check fail (the flag
dropped to 0, three loader calls, the stale stamp and its notify); with `CfwTransportBase.kt` at HEAD the two
new keeper tests fail (2 of 9).

### 52.5 State and next

Both trees modified and uncommitted — the diff is the deliverable (`git status` in each). Nothing flashed;
the `damage` service on 0.44's core, not restarted; APK 0.47 staged over 0.46, not installed. The queue of
§51.9 stands unchanged, the bounded atlas skip first; Adam's part is the same section's part B, now with the
review's diff to read and commit first (the fork to `github/damage`, never `origin`).

## 53. A second review of the same work: one contract deviation, two guards (2026-09-14, night)

Adam's instruction for the session: orient, then review everything done since the last Bluetooth logs were
uploaded (the captures of §50.8, 17:55) — §51's candidate on both sides and §52's review of it — find every
defect, verify each before changing anything, fix it, verify the fix. Method as in §52: both sources read whole
against `FIRMWARE.md`; the refresh site and the refresh dispatcher re-read at instruction level (`fwread.py dis
0x473c44 0x473d90`, `dis 0x4ca564 0x4ca5d0` — the copy hook at `0x00473C8E`, the gate give, the panel-on check
at `0x00473CCA`, the six-argument call at `0x00473CE4`; the dispatcher's two stack words re-staged and the
record's `+0x28` called, as §51.1 and §52.3 record); every candidate demonstrated on the host harness or in the
model before a line changed; every fix pinned by a test watched to fail on the old code. The battery green
before the changes (core 548, desktop 15, lint 0, the fork's three suites and `verify.py`) and after (§53.4).
Nothing flashed, nothing installed, the `damage` service untouched; **both trees left modified and uncommitted
for Adam's review** — the §52 diff is still in them, so the two reviews' changes are one diff.

### 53.1 Verified defect, fixed on both sides

1. **The flags survived an FB_RELEASE that followed a lapse the glasses had already settled** (fork
   `damage_lease_ended`; the model's `leaseEnded` the same way). §51.2's once-per-lease settled marker — there so
   a release after a noticed lapse cannot re-read the cleared flags and drop the CACHE_KEEP latch — returned
   before the flag clear as well. A FLAGS_SET the glasses took after the lapse (no lease held; the op takes it
   whenever it arrives) therefore stayed in force through the FB_RELEASE, and the next telemetry reply reported
   it. `FIRMWARE.md` §3 has the flags clear at every release point. Observed on the host before the fix (lease,
   PROBE, `tick 200000`, TELEMETRY — flags 0 — then FLAGS_SET PROBE, FB_RELEASE: `dmg` flags 32768 and the next
   record's field 3 = 0x8000) and in the model with hand-built settings writes. Fix: the marker keeps only the
   latch; the C clears the flags on every `damage_lease_ended`, and the model's FB_RELEASE handler clears them
   after its once-per-lapse settle (its lapsed deadline is left standing on purpose, so the shared helper must
   stay once-only). Pinned by two host checks and
   `DamageMsgTest.fbReleaseAfterASettledLapseStillClearsTheFlags`, watched to fail on the old model. Reach:
   the keeper arms only inside a lease and the shell releases before it stops, so the sequence needs a
   `probe:flags=` after a lapse the phone has not seen — rare, and undone by the next fresh acquire either
   way. The deviation from the contract, not the reach, is why it was fixed.
2. **The model cleared the flags on a lease check that had no lease; the C never did.** `fbLeaseActive`
   treated "no deadline" like a lapse and ran the release helper, so a FLAGS_SET taken with no lease held read
   back as 0 from the model and as 0x8000 from the C (the host's `dmg` and the reply's field 3). Fix: with no
   lease there is no expiry to notice, and a check is none of the four release points, so it changes nothing.
   Pinned by `DamageMsgTest.flagsSetWithoutALeaseIsInForceUntilTheNextReleasePoint` (fails on the old model)
   and one host check. **Put to Adam, unchanged on both sides:** a FLAGS_SET with no lease held is taken and
   stays in force until the next release point. Refusing it would be a new status code — a contract addition
   he has not asked for.

### 53.2 Hardened without an observed failure

- **A begin (`[16][0]`) allocated and zeroed the scratch with no active mark** (fork `damage_self_test`): a
  release point reached from another task in that time — an FB_RELEASE on the settings task, a lapse noticed
  on the input thread — would have freed the scratch under the zeroing. A step already ran under the mark; the
  begin now does too (`damage_self_test_settle` ends both and honours a deferred release), and a begin the
  lease ended during is refused with the scratch freed. Not demonstrable on the single-threaded host; the
  window that remains is the step's (§52.2). 88 bytes more in the block.
- **A stale FLAGS_SET waiter could drop a newer session's** (Damage `flagsSet`): every FLAGS_SET reply carries
  request id 0, and the wait's cleanup removed key 0 unconditionally — a previous session's wait, failed by
  the sweep and resuming late, would remove the new session's waiter, whose re-ask loop then repeats the
  FLAGS_SET every 2 s until that session ends. Removed only while it is still the same waiter now
  (`remove(key, value)`); `telemetryRead` the same. Reasoned from the code, not observed.
- The reset detection's wall-clock assumption is written down in `armFeatures`: a forward jump of the phone's
  clock past the slack between two reads reads as a reset (a note; a hold-back only within 120 s of an arming).

### 53.3 Read and found sound (beyond §52.3)

The context struct is heap-allocated (`cfw_malloc(sizeof)`, 960 B on the host build); only its anchor word
sits in the reserved 1 KiB tail, so its growth is safe. The both-arms control writes register no answer, so
LEFT's silence raises no "unanswered" warning. The mode-8 sub-mode lists exclude 16 on both sides, so a batch
cannot carry a self-test op. The diag swap covers the nine fields `cfw_diag` touches, and the model's `DiagState`
the same nine. The reply and notify buffers against the record's worst case (§52.3). `parsePresented` runs
before the §47 response matcher, which ignores commandId 3. The §52 pins hold on the changed tree. The host
test's `dmg` keys match the shim's eleven fields. The docs' numbers against the code (`RESET_SLACK_MS` 10 s,
the block sizes, the counts). **Noted, not changed:** a `probe:selftest=` sent to the installed upstream build
reaches `load_bmp_fast` there, which drops the direct frame's stock-repaint guard until the next present (the
probe's note says "refused", not that); and if RAM kept a context with `dmg_st_active` set across a reset,
every present and BMP would be refused until the context is rebuilt — whether RAM survives a reset there is
not known (the installed firmware's magic check is the same guard for its own pending-job fields).

### 53.4 The battery

Before any change: `:core:test` 548 · `:desktop:test` 15 · lint 0 · the fork's `verify.py`, `run_vectors.py`
7/7, `run_self_test.py`, `test_damage_ext.py` 41/41. After: `:core:test` **550** (548 + 2; the Feed miss of
§49.6 did not occur) · `:desktop:test` **15** · `--selfcheck` ×4 ALL CHECKS PASS · `--snapshot` 57 scenes (Main
looked at) · `--epub-check` 380/404 · `--music-check` · `--games-check` · `--feed-check` · `tools/lint.py` 0 ·
`:phone:stageApk` alone — **APK 0.48 staged** (`~/.damage/damage-wm.apk`, 22:31; 0.47 and 0.46 were never
installed). The fork: `./build_cfw.sh --skip-venv --update-patches` regenerated the set; `tools/verify.py` all
pass — pin **`c5e4f8b7…`**, 27 entries, the same one new site, a 46,480-byte block, 20 Thumb branches, 377 KB
below the OTA flag · `run_vectors.py` 7/7 · `run_self_test.py` 5 vectors × 2 lenses · `test_damage_ext.py`
**44/44** (41 + 3). Negative checks: the two new model pins failed on the old model (the scratch run before the
fix: the "in force" and "FB_RELEASE clears" assertions); the host demonstration before the fix showed flags
32768 after the release and the record carrying 0x8000.

### 53.5 State and next

Both trees modified and uncommitted at first — the §52 and §53 diffs together were the deliverable; **then
committed and pushed on Adam's word the same night:** the fork `2935a66` (`github/damage`), Damage `ba70608`
(`origin/main`), the docs brought current for a fresh session in the commit after it. Nothing flashed; the
`damage` service on 0.44's core, not restarted; APK 0.48 staged over 0.47, not installed. The §51.9 queue stands unchanged, the bounded atlas skip first; Adam's part is §51.9's part B with the
two reviews' diffs to read and commit first (the fork to `github/damage`, never `origin`), plus one ruling:
whether a FLAGS_SET with no lease held should be refused (§53.1 item 2).

## 54. The queue run while Adam was at work: the bounded atlas skip, R0.1, R0.5, M0.3's per-event read, the core suite ×20 (2026-09-15)

Adam's instruction for the session: read the documentation, then run `REMINDER.md`'s queue (§51.9) as far as it
goes without him. Nothing flashed, nothing installed, the `damage` service untouched; the Damage tree left
modified and uncommitted for his review until he got home, then **committed and pushed on his word
(`940272e`)**; the fork untouched (pin `c5e4f8b7…` stands — none of this needed a firmware change). Plain wording
throughout.

### 54.1 The bounded atlas skip, built (queue item 1; Adam's ruling §51.8, §42.4's plan)

The shell no longer throws its atlas away at every session start when the glasses still hold it.
- **Transport (`CfwTransportBase`).** A per-arm lease log: the times of the ACQUIRE writes that left for
  the arm and are taken as having arrived, and whether a RELEASE left since. A write of the last
  `LINK_SETTLE_MS` (10 s) before a link end is struck at the end (`onLinkDown`, `stop()`, the failed-start
  rollback): the platform's write callback means its stack took the packet, the last exchange can predate a
  supervision timeout by 5 s (`5000ms` in every parameter set the phone has reported), and a lease write can
  queue behind a flush's fragments on the same arm. A RELEASE is never struck: one that may have arrived has
  freed the cache. At the session's first ACQUIRE (`decideLeaseCarry`, before the write joins the record)
  both arms must be inside `LEASE_CARRY_WINDOW_MS` = 90 s − `LEASE_CARRY_MARGIN_MS` (10 s, the two writes'
  own delivery); the answer and the per-arm facts go to `LinkState.leaseCarried` / `leaseCarry` ("L gap
  12.3 s, R gap 12.3 s" / "L released" / "R no lease on record"), forwarded over the seam (`WireState`, an
  older peer reads "not carried"). Both constants are derived, not measured — the journal's gaps will say
  whether they are loose or tight.
- **The writer tag.** A cache another shell wrote into through the same transport (a takeover over the
  seam) holds that shell's atlas: every cache write carries `FlushRequest.writer` (the shell's per-instance
  tag), the transport keeps the last writer in `LinkState.cacheWriter`, and the kept path requires it to be
  this shell's. Chosen over a write counter because the counter's copy through `PathTransport`'s state
  collector could lag the flush event by a dispatch and reset every rebuild on the standby host.
- **Shell (`atlasAtSessionStart`, in place of the unconditional `atlasReset()`).** Kept when: cached text
  is on, the session is not adopted (a takeover/handback resets — another shell may have uploaded into the
  same lease), the transport says the acquire was a renewal on both arms, and the last writer was this
  shell. Then (`atlasKeep`) the acked fonts and icons are live from the FIRST compose (the keyframe carries
  the same pixels), the chunk in flight at the link end goes again from the acked mark
  (`GlyphAtlas.rewindToAcked`: a mode-12 write is a copy at an offset, so a chunk that did land is rewritten
  with its own bytes), and the keyframe follows as always. Every other case resets as before. An `atlas`
  note either way: "kept across the rebuild (L gap 20.0 s, R gap 20.0 s): 6 font(s) and 0 icon(s) live,
  1214 B on the glasses, 0 B to go again" / "reset — the acquire was not a renewal on both arms — L gap
  200.0 s, R gap 200.0 s" / "reset — the last cache write through the transport was not this shell's
  (another-shell) (L gap 20.0 s, R gap 20.0 s)" / "reset — no atlas from a previous session (…)".
  `journal_report.py` lists them under "atlas at session start: N session(s), K kept, M reset".
- **A chunk whose ack a link end took is no longer a refusal** (`atlasDone`): a `FlushDone` without
  `ImgResCmd` in its error (a sweep, a link end) rewinds to the acked mark and re-queues instead of disabling
  cached text for the session with `setStatus("atlas refused")` — a misreport that had been there since §40.
- **Tests (`AtlasCarryTest`, 5):** a clocked `CfwTransportBase` over the model with the keeper: kept inside
  the window (the fonts live at once, no upload, the model's cache generation unchanged, the notches ship
  `drawtext` ops with no failed flush and glass = belief); reset past the window (the note's gaps, the
  re-upload, glass = belief); a foreign writer resets, then a release resets ("L released, R released");
  the lease log on its own (writes inside 10 s of a link end struck, a 79 s gap kept, an 86 s gap not, a
  release sticky); the atlas rewind. **Watched to fail on the old code:** the kept test failed at "the kept
  note" with the keep disabled (and at the first-session note on the untouched shell).
- **The premise on glass** is `CLAIMS.md`'s renewal rule (the four release sites in `settings_ext.c`); the
  bounded skip is the first thing that depends on it in daily use. After the flash `probe:cache=info`
  before and after a rebuild (RIGHT's generation and CRC unchanged) checks it; before the flash the journal's
  `atlas` notes and any `cacheMiss`/refusal after a "kept" note are the evidence. A wrong keep on LEFT would
  be the lens-mismatch class in silence — the 10 s settle and the 10 s margin are there for that.
- **Self-review after the twenty runs (§54.7), three small changes on the same tree:** the per-arm gap is
  formatted with `Locale.ROOT` (a journal fact spelt one way on every locale); the lease log keeps the newest
  `LEASE_LOG_DEPTH` (8) acquires instead of pruning by age — an age prune emptied the record when a renewal
  written at a jumped test clock was then struck at the link end, and the same shape (a renewal just before a
  link end, struck; the one before it needed) is the real case; and the re-send of an undelivered chunk is
  bounded (`ATLAS_UNDELIVERED_LIMIT` = 3 in a row switches cached text off with its own note, never a "refused"
  status for a link fault).
- **APK 0.49** staged (`~/.damage/damage-wm.apk`, 23:21, 26.9 MB; 0.48 never installed); re-staged after the
  self-review's changes at 01:40 on the 15th (27.5 MB; the same number: nothing was installed in between).
  **Installed by Adam at 03:45 on the 15th and the skip seen on glass the same night (grade M):** the first session
  noted "reset — no atlas from a previous session"; the six sessions of the night had drawn only the silent clock
  (LED digits, no text through the rasterizer), so no atlas existed until his ring tap at 04:05 packed 9 fonts and
  16 icons (60,114 B, uploaded in ~12 s); his Bluetooth toggle at 04:06:06 ended the links without a release and
  the rebuild at 04:06:24 noted **"kept across the rebuild (L gap 63.1 s, R gap 63.0 s): 9 font(s) and 16 icon(s)
  live, 60114 B on the glasses, 0 B to go again"** — then 16 flushes in a row all carrying cached draws (63 draw
  ops), none refused (RIGHT acks every flush, and a draw into a missing cache fails the batch), no chunk re-sent.
  LEFT's cache is his eyes' check (LEFT runs blind); the 63 s gap is the 45 s renewal cadence plus the toggle's
  ~18 s, inside the 80 s window with 17 s to spare — the margin is right for a toggle, tight for a slow reconnect.

### 54.2 R0.1 — the input path (queue item 2; `research/fork-reads-2026-09-13.md` "R0.1", `CLAIMS.md`)

Read at instruction level where it counts (every function SAME against the corpus header):
- The mapper `FUN_00442D86` is the display thread's `inputEventDataHandler` (its own log tag): a 10-byte
  record `{u16 devType, u32 eventId, u32 value}` at `0x2034DC30`, one UI event code per id (the table is in
  the notes; the long-press branch holds `gesture_fwd.c`'s two sites; ids 0xA/0xD post nothing).
- **Input reaches a display thread only through the sync framework, on both lenses**: the type-7 poster
  `FUN_004445A4` has exactly two callers — the master's `SlaveInputEventReplyListener` and the slave's
  `_MasterInputEventDataCmd_Listener` (a function the corpus missed). A hook there sees every event on both
  lenses, already de-bounced — Phase 4's place.
- The input manager `FUN_004C5DBC` runs on the non-LEFT lens only (`cmp r0,#2; bne` at its entry): the
  both-temple long press (ids 0xD on both temples within 2 s → a 1,000 ms timer), a 1,000 ms cross-device
  lockout, then the send to the peers `FUN_00465748(devType, eventId, value, 0)`.
- **Both lenses can send over the inter-lens link** (`FUN_00465748`, `FUN_00464772`: RIGHT posts to one
  queue, LEFT to another and wakes the UART worker with flag bit 2; a post that waits 2 s without room ends
  in `FUN_005FA0A4` and an unbounded loop — a shape any Phase 3 sender must respect). The slave→master
  direction the atlas option 2 (§51.4 item 6) would ride exists; it is Phase 4 work.
- Under the carrier layout the per-notch SCROLL is the EvenHub page's kind-2 container message with
  direction 1/2 and the CLICK its kind-1 item message (`0x00494A78`, `0x004949C0`) — the container path,
  which is why a scroll has no source; the SysEvent sender's source rule (types 0 and 3 only) reconfirmed.
- Still U: which event ids the temple slides and ring swipes carry (the touch processor
  `[0x00502D56,0x00503298)` and the ring service are the next reads); the TinyFrame role byte (RIGHT is the
  master by every other sign — I).

### 54.3 R0.5 — the stock helpers (queue item 3; the notes "R0.5", `CLAIMS.md`)

The KV get/set (`FUN_0054116E`/`FUN_005411F2`) are FlashDB `get_blob`/`set_blob` with **no lock of their
own** — the bracketing `FUN_004490CC` is the tick reader (the input manager uses it as "now"), which corrects
§50's "the KV get takes a lock"; FlashDB's installed callbacks serialize the store; no caller sits on the
BLE receive task (F1.2's precedent stays U). The fuel-gauge record `0x20073B18` is referenced from seven
literal pools (the offsets `+4` % / `+8` mV / `+0xC` mA / `+0x10` centi-°C are openCFW's, C — one store to
read before a patch uses them). The RTC setter is `DRV_RtcSetTime` at `0x0047EE78` over AmbiqSuite's
`am_hal_rtc_time_set`; the stock getter is still to name (openCFW's own reads the registers). App 3 is the
dashboard/home by three independent signs (I); the module registry (`0x20066230`, 16-byte entries, the
count at `0x200744D4`, the display manager at `0x200744D0`) per openCFW's recovered ABI (C).

### 54.4 M0.3 — the per-event read (queue item 4; `research/perevent.py`, grade M)

Over the three APK captures: **during a flush the controller gets two full 247-byte packets across per served
connection event on LEFT, and LEFT is served every 60 ms (four 15 ms intervals) in the two busy sessions,
every ~25–30 ms in the quiet one** — 2 × 247 B / 60 ms = 8.2 KB/s, the journal's daily-path number; the
host had more queued than the link took in 95 % of those reports (1,423 of 1,486; 1,458 of 1,522), so the
link paces, not the phone; the packets average 221 B (779,833 B in 3,523). RIGHT's control writes complete
one per report. **So F1.8 (bigger ATT writes) buys nothing and is dropped in that form** (`FORK.md`); the
lever is more served events or more packets per served event, and why LEFT is served every fourth event
in two sessions and every second in the third is U — the notes list the candidates (the lens sharing its
radio with the ring link, whose owner follows the dominant hand; the phone interleaving its two 15 ms
links and the classic audio link, whose packet counts do not follow the cadence; the peripheral's own
latency use; an LL cap). A capture with the ring asleep or unpaired separates the first from the rest.

### 54.5 The battery, and the core suite ×20 (queue item 5)

On the finished tree, gradle one invocation at a time: `:core:test` **555** (550 + 5; the first full run
had the known Feed miss of §49.6 AND one oracle-walk settle miss — `h=416 step 100 (LONG_PRESS): the shell
did not settle` — with `fwread.py`'s disassembler runs in parallel; alone, the oracle walk passed and the
second full run was clean) · `:desktop:test` **15** · `--selfcheck` ×3 ALL CHECKS PASS (429 surfaces) ·
`--snapshot` 57 · `--epub-check` 380/404 · `--music-check` · `--games-check` · `--feed-check` · lint 0 ·
`:phone:stageApk` alone (0.49). **The ×20 loop:** `./gradlew :core:cleanTest :core:test --no-build-cache
--no-daemon` (without `--no-build-cache` gradle restores the result FROM-CACHE in 0.4 s — the first attempt at the
loop measured nothing; without `--no-daemon` Claude Code's low-memory guard ended the loop in its third run with
the gradle daemon at 2.7 GB and the Kotlin daemon at 2.2 GB resident, `free` at 1 GB and `available` at 13 GB —
the machine was not short, the guard reads free). **22 genuine full runs today:**

| failure | runs | note |
|---|---|---|
| `FeedWindowTest.deepLinksResolveEveryForm` ("did not converge: the strip []") | 4 of 22 | the §49.6 rate, ~18 %; the finding below |
| `OracleWalkTest` settle miss (`h=416 step 100 (LONG_PRESS)`) | 1 of 22 | the first battery run, with `fwread.py`'s disassembler running beside it; passed alone and in every quiet run |
| `java.util.NoSuchElementException` in `AtlasCarryTest.aReleaseOrAnotherWriterResetsTheAtlas` (run 3), `SubstrateTest.virginStoreBaselinesLoseToRealRecords` (run 9), `TorrentsTest.persistenceRoundTripAndContinuityRestoreTheOpenDetailsAndTheRecents` (run 10) | 3 of 22 | never recorded before; the console frame is each test's `runBlocking` line, the XMLs were wiped by the next run's `cleanTest` — a targeted loop of the five classes with every failure's XML kept is the reproduction (§54.7) |
| `MusicModeTest.musicModeAt288` ("nothing moved: no rect") | 1 of 22 | same |
| `SeamSessionTest.aSeamThatEndsFailsTheOutstandingFlushOnceBeforeItsLinkDown` | 1 of 22 | same |

**The Feed miss, one step further (§49.6's "what presses `first`"):** the logged line is `loadComic`'s
(`FeedWindow.kt:1149`, "comic 'Strip 1': no such item") for an item titled "Strip 1" — an item only
`ScriptedFeed.comicAt` builds, for a number outside its stored list; the only caller that asks for number 1
is `flip("first")`, and `flip` is reached only from `comicTap()`, the comic view's tap callback, with
`comicFocus` on the bar's "first" button (index 3 of `next, prev, random, first, latest, menu`). The focus rests
on "first" only through `firstEnabledButton()` in one transient state: no comic range yet and a list of exactly
one item that is not the open one (`neighbours()`'s list branch: next/prev/random disabled, "first" enabled by
`items.isNotEmpty()`). In every failing run the line follows the session-start lines within a few 50 ms lease
renewals, i.e. during the deep-link steps. The test posts one gesture, the rig's start click (`Rig.start()`:
`shell.start(); postGesture(EV_CLICK)`), and waits for nothing after it — `title()` is already "feed" at the
root level — so the test's direct `open(...)` calls race that click. A click the shell routes to Main opens
Feed and `goRoot()`s it; a click that reaches the comic view is the flip. Which of the two the late click
becomes, and how the one-item list state arises, is not settled from the logs the XML keeps (WARN level only).
Grade **I**. The cheap experiment is a rig that waits for the start click to land (or a WARN line in `comicTap`
naming the focus and the source) — a change to Feed's test rig, so Adam's call (`FORK.md`: Feed is suspended).

### 54.7 Reproducing the five one-off failures (the targeted loop, then the final loop)

The five classes of §54.5's table ran 25 times each, alone, no daemon, every failure's XML kept: **one failure
in 25 runs** — `AtlasCarryTest.theAtlasIsResetWhenTheRebuildComesAfterTheLeaseWindow` with the note "L no
lease on record, R no lease on record" instead of the 200 s gaps: the test moves the clock 200 s and ends the
link; when the renewal loop (every 50 ms in instant mode) wrote an acquire at the jumped clock before the link
end, the age prune dropped the 200 s-old acquire, the strike then dropped the young one, and the record was
empty. A test race, but the fix is the transport's: the newest-eight rule above (nothing struck can take the
previous acquire with it). The three `NoSuchElementException`s, the Music-mode miss and the seam miss did not
reproduce in 125 class-runs; they need the full suite around them (its load, its order, its heap) — the final
loop on the reviewed tree keeps every failure's XML for the trace.

**The final loop, eight full runs on the reviewed tree (no daemon, no build cache, every failure's XML kept):
6 clean; run 5 the Feed miss; run 7 the seam miss, now with its line** — `SeamSessionTest.kt:82`,
`assertTrue(client.state.value.started)` right after `client.start()` returned: the seam client's state is a
copy of the server's, forwarded as a `state` message, and it can land a moment after the start's own reply —
a test that reads the state without waiting for it (2 misses in 30 runs today; the fix is a wait for
`started` in the test, one line, left for Adam with the rest of the diff). No `NoSuchElementException` in the
eight; the three of the earlier loop stay untraced — the loop scripts now keep every failure's XML, so the
next one that happens will carry its trace. **The day's total: 30 genuine full runs — the Feed miss 5, the
seam miss 2, the three untraced exceptions, the Music-mode miss 1, the oracle-walk settle miss 1 (under
parallel load); 18 runs clean.** The rest of the battery on the same reviewed tree: `:desktop:test` 15 ·
`--selfcheck` ×2 ALL CHECKS PASS · `--snapshot` 57 · `--epub-check` 380/404 · `--music-check` · `--games-check` ·
`--feed-check` · lint 0 · `:phone:stageApk` alone (0.49 re-staged, 01:40).

### 54.8 M0.1 read on glass, and two rebuilds while Adam handled the glasses (2026-09-15, 03:08–03:10)

**M0.1 (grade M, the installed a5d1c31 build, APK 0.45, `probe:diag=show` at 03:07:59 with the glasses in the
charging case, read by Adam once worn):** the overlay line read `OK w1719us p1173us f13/20/27=306/75/145k` (the
firmware font draws the `w` as a glyph Adam described as "an o with a comma inside"). So: worker 1,719 µs, the
shadow → framebuffer copy 1,173 µs (not the tick ceiling — the panel transfer is outside it), free heap **306 KiB
in arena 13, 75 KiB in arena 20, 145 KiB in arena 27**. Against the arena sizes (13: 820 KiB, 20: 450 KiB, 27: ~179
KiB): arena 13 has ~514 KiB in use — the two 162 KiB container buffers, the 64 KiB texture cache and the 150 KiB
shadow account for ~538 KiB, so **the containers live in arena 13** (I → the figures fit nothing else); arena 20 has
~375 KiB in use; arena 27 ~35 KiB. The self-test's 150 KB scratch fits in arena 13's free space with ~156 KiB to
spare; cache growth beyond 64 KiB has that same headroom, not both at once. `probe:diag=hide` sent 03:17:18.

**What happened around it (the phone's log and journal; grade M for the sequence, U for the causes):**
1. 03:08:49 the glasses pushed **Silent Mode ON** (the first such push since the journal began recording them on
   the 14th — the case-out at 13:15 the day before produced none); the shell released the lease (the lenses went
   blank; Adam saw the stock UI on the RIGHT lens only); 03:08:50 a SYSTEM_EXIT (the EvenHub page ended).
   03:08:58 **Silent Mode OFF** pushed → the shell's wake = a deliberate session rebuild (attempt 117), driving at
   03:09:08. The overlay came back on the LEFT lens only: RIGHT's diag state had been re-created (a reset, or the
   page exit's cleanup, which hides the overlay — undecided), LEFT's had not. Adam heard the glasses beep once
   just before the overlay reappeared.
2. 03:09:30–03:09:39 about twenty temple events (taps and double-taps from the right temple, long-press releases
   unattributed) — handling; the shell ignores non-ring gestures. 03:09:39 SYSTEM_EXIT again; **03:09:47 RIGHT's
   link ended with a supervision timeout**; the rebuild (attempt 118) drove at 03:09:56, RIGHT sending six sid-0x01
   status pushes outside the prelude as it reconnected (a state word 3 → 1), which the first rebuild did not show.
3. Afterwards: the clock on both lenses, the overlay on LEFT only, then hidden.

**Candidates that fit every observation (none tested; the ten-explanations rule):** (1) RIGHT reset once or
twice — the overlay's heap walk or string draw faulting on RIGHT's heap after 50 s of drawing it on every present
(the overlay had never run on this pair before); (2) a both-temple grip while taking the glasses out toggled the
firmware's Silent Mode (its detection runs on RIGHT before the UI layer and the phone sees nothing of it), the
second toggle nine seconds later; (3) the case-out transition itself (the charger state change, the wear sensor)
— weakened by the 14th's silent case-out; (4) the double-taps on the right temple exiting the EvenHub page (the
second SYSTEM_EXIT) and the exit path faulting RIGHT while the lease was held; (5) the input burst filling RIGHT's
sync queue — the send that waits 2 s and then stops in an unbounded loop (read today) — and a watchdog reset eight
seconds later; (6) an ordinary §42.2 link end coinciding with the handling; (7) the page exit's cleanup hiding
RIGHT's overlay with no reset at all, the RIGHT drop separate; (8) the shell's own wake choreography ending the
link with the release only reaching one arm, so only RIGHT repainted stock; (9) the beep as the stock touch
feedback or the Silent-Mode chime, unrelated to the drops; (10) the bulk lane's timing — LEFT paints first after a
rebuild, so "the clock on LEFT first" is normal. **The discriminating tests, each one command and one minute,
each provoking at most the daily arm-drop class (recovers in ~10 s):** worn and still with the overlay off (the
baseline); worn and still with the overlay on for three minutes (a RIGHT drop implicates the overlay); the right
temple tapped for ten seconds with the overlay off (a drop implicates the input or page-exit path). Adam's call.

**Adam's answers and a third event (03:17–03:19):** he toggled Silent Mode on and off himself with the both-temple
press because the lenses were blank when he first put them on (so candidate 2 explains the round trip, and the
blank came BEFORE it, ~40 s after the overlay probe); the glasses never beep normally; the beep came after his
taps, and again right after `probe:diag=hide` (03:17:20) — a few seconds later the clock disappeared, he tapped
the right temple (double-taps at 03:18:38 and 03:18:40), a beep, and the clock came back. The log: SYSTEM_EXIT at
03:18:42, two sid-0x01 status pushes, **RIGHT's supervision timeout at 03:18:50**, the rebuild driving at 03:18:58.
No link event between the hide probe and the taps: RIGHT's link was up while the display was blank. So two
chains, both seen twice tonight: **(a) a right-temple double-tap → the EvenHub page exits (stock behaviour the CFW
does not patch; it patches the long-press only) → RIGHT stops answering within ~3 s → its supervision timeout → a
rebuild** (03:09:39→47, 03:18:42→50); **(b) a mode-7 diag probe (show or hide) → the display goes blank within
seconds while the link stays up, with a beep at the hide** (03:07:59→~03:08:30 blank found; 03:17:20→~03:17:25),
recovered only by a rebuild (his Silent toggle, or the drop). The CFW's only buzzer use is image mode 5 (a UI
sound, `zlib_glue.c`), which Damage never sends; which stock chime fired and why is U. The diag probe is not to
be used again on this build; the mode-7 path on a5d1c31 is a defect candidate the simulator does not model
(it treats sub 1/2 as a flag) — one more `hide` while worn and watched would confirm (b); a controlled double-tap
would confirm (a). Both provoke a blank or a drop; Adam's call. **Read in the source the same night:** a5d1c31's
mode-7 handler only sets `diag_hide` and returns 0 to `image_worker`, which returns it to the stock deferred image
path as "loaded"; a mode-7 message takes no display gate and sets no direct frame, so what the stock container does
with a two-byte "image" it was told loaded — a repaint of an empty container over the Damage frame is the candidate
for the blank — is the next read (`image_deferred`'s caller, the container refresh); the host harness runs the
patch code only and cannot show it. Grade U.

**A third RIGHT stop, provoked on purpose (03:30, grade M):** with the clock on both lenses Adam tapped the right
temple. Single and double taps changed nothing and reached the phone as nothing; a burst of taps did: the log has
three DOUBLE_TAPs and nine LONG_PRESS_RELEASEs in 3.0 s (03:30:22.6–25.6 — the CFW forwards every touch RELEASE as
type 10, so a tap is two notifies from RIGHT), **no page exit this time, and RIGHT's supervision timeout at
03:30:30.9 — RIGHT's last packet at ~03:30:25.9, the end of the burst.** The clock vanished and the RIGHT temple
beeped at that moment; while blank, a double-tap brought the stock UI up on the RIGHT lens only (RIGHT was already
back in its stock launcher, i.e. it had restarted), another double-tap dismissed it, and the rebuild (driving
03:30:39.9) brought the clock back on both. **So: a burst of right-temple touches stops RIGHT within seconds, three
of three times tonight (03:09, 03:18, 03:30), with a beep from RIGHT at the stop and RIGHT back in stock a few
seconds later — a restart, by every sign short of an uptime read.** LEFT never stopped tonight. The page exit of
the first two events was incidental. Candidate mechanism from today's R0.1 read (U): RIGHT's input manager sends
every accepted event to the peers through `FUN_00465748`, whose queue post waits 2,000 ms and then stops the
firmware in an unbounded loop when the queue is full — a burst at ~4 events a second, doubled by the CFW's release
forwarding, with the consumer held up (the display gate, the UART), fills it; a watchdog then restarts the arm.
Alternatives: the stock touch processor's error reset ("SLIDER_EVENT_ERROR: reset touch"); the BLE send queue
`FUN_0047564E` past its limit; a stock double-tap path under the CFW's lease. **The one cheap discriminator:**
`probe:logger=on` (the glasses' own log stream into the journal as `glasslog` notes) and one more burst — RIGHT's
last lines before it stops would name the queue ("send msg to g_syncScheduleMgr_queue failed" is a string in the
framework) or the assert; a LEFT-temple burst would say whether it is RIGHT's role or the local touch path. Costs
one more restart of the daily class. Design input for `FORK.md` Phase 4 either way: a local input path must not
ride that queue unbounded. Whether the ~50-minute alternating drops are the same restart-with-a-beep class is U
(Adam has never heard a beep from them; at work the floor is loud, and in the case nobody listens).

**The LEFT temple, same test (03:34, grade M):** a burst on the LEFT temple (one DOUBLE_TAP with source 3 =
GLASSES_L and thirteen releases in 2.6 s) → a SYSTEM_EXIT two milliseconds after the last release (RIGHT ending the
page as LEFT went) → sid-0x01 status pushes numbered 1001 and 1002 again (the same two the 03:09 rebuild showed, so
that counter restarts) → **LEFT's supervision timeout at 03:34:58, thirteen seconds after the exit** → the rebuild
driving at 03:35:06. Adam saw "slightly similar behaviour, on the left." So it is the arm whose temple is touched
that stops — the local touch path, not RIGHT's role — and RIGHT reports the page exit when LEFT goes, which is the
daily LEFT-drop signature (exit, then LEFT's timeout), only slower here. **Adam's ruling (03:40): note it and move
on.** His reading is a recovery or override feature of the glasses; the ring is the use case and nothing in it
touches the temples at that rate; the behaviour is studied in detail at the public-release polish, when people
without the ring are in view. No probe, no test, no fork item for it now beyond the Phase 4 design note above.

**The drop history, re-read tonight (grade M, the journal since 09-11):** every LEFT supervision-timeout drop but
one (12 of 13) is preceded by a SYSTEM_EXIT event **1.3–1.5 s earlier**, and no RIGHT drop is (0 of 14 before
tonight). Only RIGHT can send, so a page exit reported 1.3 s before LEFT's timeout means RIGHT's page manager
ended the page when LEFT went quiet (LEFT's timeout counts 5 s from LEFT's last packet: LEFT stopped ~3.7 s before
the exit); a RIGHT drop cannot announce itself. So the ~50-minute alternating drops read as **each arm stopping or
resetting in turn**, the page exit being RIGHT's report of LEFT's departure — the reset-vs-stall question F1.2's
uptime settles after the flash. Tonight's two RIGHT drops are the other order (exit first, then RIGHT gone) and
a different mechanism. Adam's ruling that the drops are not the work stands; this is the record.

### 54.6 State and next

**Queue item 6 (a DWT stamp around the CACHE_INFO CRC) was left alone on purpose:** it changes the fork's
candidate — the sources Adam is about to read, the pin in three places, `verify.py`'s site list — for a
~2–3 ms figure the first `probe:cache=info` after the flash can be timed from the phone's side (the request
to the reply, minus the link's floor). Not worth a third pin before his review.

Damage **committed and pushed on Adam's word when he got home: `940272e` on `origin/main`** (the tree had been
left uncommitted for his review); the fork untouched (`c5e4f8b7…`, `2935a66` on `github/damage`); APK 0.49
staged; nothing flashed; the service on 0.44's core. **Adam's part is unchanged
(§51.9 part B):** the source and site review, M0.1, install **0.49**, the flash ritual with his go; plus
the ruling of §53.1 (a FLAGS_SET with no lease held). **Next for a session without him:** the touch
processor and the ring service (the ids behind 2/7/8 and the ring's raw codes), the RTC getter's stock
name, a fuel-gauge store at instruction level, the TinyFrame role byte; a capture with the ring asleep for
the 60 ms question.

## 55. Phase 1's first flash — DONE 2026-09-15, 04:26 (LEFT) and 04:35 (RIGHT)

Context for the reader: a personal device, the published patch method, display-rendering work. Adam's go, given
in the moment for each lens after its dry-run staircase; the rollback image kept.

### 55.1 The ritual as run (`FORK.md` §7)

1–5. Offline gates the same night: `research/verify_cfw.py` all pass (the then-installed image reproducible),
the fork's `tools/verify.py` all pass (pin `c5e4f8b7cc5e5d8a…`, 27 entries, the one new site `0x00473CE4` in
`FUN_00473C44`, a 46,480-byte block, 20 Thumb branches, 377 KB below the OTA flag), `host/run_vectors.py` 7/7,
`host/run_self_test.py`, `host/test_damage_ext.py` 44/44; the image on disk hashed to the pin; the fork tree clean
at `2935a66`; the flasher byte-identical to the pinned reference that flashed on 08-30, run from Damage's venv
(bleak 3.0.2 — the fork clone has no venv of its own).
6. The `damage` standby stopped (it claims advertising arms), the phone's Bluetooth off (Adam).
7. The staircase per lens, nothing written: `--stop-before heartbeat` (discovery ok), `file_check` (authentication
ok), `flash` (FILE_CHECK acked, begin ack 0 SUCCESS, stopped before the data blocks).
8. The writes, Adam's go each time: **LEFT 04:25:57–04:29:16, 168 s; RIGHT 04:34:58–04:38:15, 169 s** — six
components each (codec, ble_em9305, touch, box, bootloader, ota), 4,347,707 B, **zero block resends, every END
verify status 8 (UPDATING), exit 0** — the same shape as 08-30. Archived with the logs, the patch manifest and
the hash in `fws/2.2.6.10-cfw-c5e4f8b7/`; the previous image `fws/2.2.6.10-cfw-d4054ab1/` is the rollback.
9. Phone Bluetooth on 04:45; the first session on the new build at 04:45:55: **`glass DamageCaps contract 1
features 0x1f`**; the atlas reset with "L gap 1398.5 s, R gap 1398.5 s" (a reboot: right) and re-uploaded 48,874 B
in ten seconds. **The on-glass self-test: all five drawing vectors match the simulator's CRCs on RIGHT — 21 steps,
the refusals refused where expected (`v1-refusals` steps 1, 2 and 5)**; LEFT runs the same steps blind.
**Telemetry (`probe:telemetry=read`, RIGHT):** uptime 686 s at 04:49 (the reboot at ~04:38), flags 0, status 0,
**panel `0x70b024` = JBD4010** (F1.7's per-row partial refresh exists on this pair), free 322 / 75 / 145 KiB in
arenas 13 / 20 / 27 with the atlas up (172 KiB in 13 while the self-test's 150 KiB scratch was allocated — the
scratch accounted for exactly), copy 526–549 µs, **the panel transfer 1.2–6.6 ms per present** (the F1.3 stamp:
1,739 / 3,684 / 4,677 µs in the records, then the `present` journal records 2,034 / 2,015 / 1,341 / 6,575 / 1,204
µs for seq 194–198), cacheGen 19 (the 19 mode-12 messages of the upload), cacheSize 65,536, cacheCrc `d949b904`.
10. The flags one at a time: `probe:flags=0x8000` → the reply `flags=0x8000`; `probe:flags=0x8001` → `flags=0x8001`
and the `present` records began at once. `0x0002` (CACHE_KEEP) stays unarmed. The standby restarted 04:49.
11–12. The soak is Adam's day; `journal_report.py`'s transfer section is the tick ceiling's first distribution.

### 55.2 What is settled by it (rows in `CLAIMS.md`)

The fork's toolchain and flasher reproduce the 08-30 result; the one new site runs from boot with no visible
effect on the stock refresh (the display worked on both lenses through the session that followed — Adam's eyes
for LEFT); the self-test path equals the normal path on the glasses, not only on the host and in the simulator;
a present's panel transfer is a few milliseconds, so the tick ceiling of `FORK.md` Phase 3 is the link, not the
panel (grade M, n=8 so far); the pair's panel is the JBD4010, so F1.7 is buildable; the heap budget: ~320 KiB free
in arena 13 with the atlas up, 150 KiB of which the self-test borrows. Still open from this session: the
`research/verify_cfw.py` pins name the PREVIOUS image (now the rollback) — the installed image's provenance is
the fork's `tools/verify.py` from here on (the gate line in `REMINDER.md` says so); the arm / hold-back keeper
protocol has its first real uptimes to work with; the daily drops now come with a boot count of sorts (uptime).

## 56. The noon soak read; F1.7 folded into Phase 2; the §53.1 ruling (2026-09-15, noon)

Read-only: the journal, `/log`, one telemetry read at 12:03. The fork's gates green (`tools/verify.py`, vectors 7/7,
the self-test form, ext 44/44). Docs only; nothing flashed.

- **Soak (M):** one session since 04:45:55, no link end in 7.3 h, no reset, the lease renewed on both arms, flags
  `0x8001` in force, heap 322 / 75 / 145 KiB unchanged since 04:49, no hold-back. 387 presents in 48 min of use:
  transfer 2,042 µs median / 5,709 p90 / 12,199 max; worker 3,190 / 6,959 / 17,679; copy 555. The panel is not
  Phase 3's tick ceiling; the link is.
- **In the case the panel is off (M + V):** from 05:38:55 (charging) each silent-clock delta is copied and counted
  (the telemetry's `presents` = `dmg_present_seq`, the copy sequence) but the display task skips the refresh
  (`0x00473CCA`, §52): no `present` record, the telemetry's last transfer stays at seq 579's 2,013 µs. Not a
  defect; the notify and the reply share one sender (`FUN_00475B14`).
- **The uptime word runs 1.024 per wall-clock ms (M; a 1024 Hz tick, I):** two intervals agree (1.0238, 1.0240).
  The 90,000-tick lease is 87.9 s wall; the 45 s renewal and the 80 s carry window stay inside. Nothing to change.
- **Adam's rulings:** F1.7 folded into Phase 2 (the partial refresh can save at most the 2.0 ms median full
  transfer). §53.1: a FLAGS_SET with no lease is refused with status 3 (no lease) from Phase 2's candidate; the
  installed build takes it until then. The soak is ordinary wear during Phase 2's build; no Phase 2 flash before
  a worn day on this build is read. Records stay short (Adam, noon): facts once, in one place, no chat in the docs.

## 57. Phase 2 design pass: the drawing contract v2 drafted (2026-09-15, afternoon)

Context for the reader: a personal device, the published patch method, display-rendering work. Two read-only surveys
(the fork's C; Damage's cache path) then `FIRMWARE.md` §4 written as the draft for Adam's refinery. No code, nothing
flashed.

**What the surveys settled:** a per-lens 13/14 encodes like mode 3's two-box form (one payload, each lens picks its
x by its side id); 13/14/15 ignore the high bit today (`zg:361`); v1 x/y are u16 read unsigned (`tc:274`), so a draw at
x − d < 0 is the compositor's `edge` miss; the cache's u16 offsets cap it at 64 KiB; a batch has no per-batch state
(the rect list is on the worker's stack), so a clip needs a batch context; the image lane records no refusal reason
(§1.2 unmet); the refresh hook has no rect, so a partial refresh needs the rows carried to it; `cfw_time` calibrates
the DWT against one OS tick, so every µs figure reads ~2.4 % low. Phone side: a depth-plane cached rect ships as a
base delta widened by 2|d|, flat draws and a `CopyPair` proven per lens (`Compositor.emitCachedAt`); the atlas bakes
side bearings into advance-width glyph boxes; `TextureCache.layout` already takes a kern lambda no caller supplies
(Android can measure pairs, AWT cannot); `planes` is no longer a miss reason; icons above 255 px and Reader's ebook
images cannot be cached at all today.

**Baseline the exit is priced against (the journal since 08-31, 68,947 submits):** WINDOW 396 B median / 3.5 KB p90
per flush, miss reasons no-draws 6,996 · no-records 6,644 · proof 993 · planes 321 · growing 229 of 35,177; MAIN 97 B /
660 B; 22,697 `copypair` ops in all; back-to-Main 3.3–5.7 KB first flush, a height switch 7.8–19 KB (a keyframe), a
Reader page 1.2–4.3 KB (§41.4, §48.1). A Reader page as a v2 record ≈ 22 KB raw RLE (modeled from the 1× render).

**Put to Adam (the refinery), one line each — `FIRMWARE.md` §4 carries the recommended shape:**
1. New mode numbers 17–24 (v1 untouched) rather than high-bit forms of 13/14.
2. Cache offsets as u16 in 4-byte units (reach 256 KiB) rather than u24/u32 (+1–2 B per draw).
3. Images get u16 dims (v2 record); glyphs stay v1 records.
4. Kerning = phone-computed adjust bytes; no kerning table on the glasses.
5. Budget A: cache 160 KiB + save-under 48 KiB (178 KiB free; the self-test still fits) over B (192 + 48) or C (256 + 32).
6. v2 ops gated by flag bit 2 DRAW2 (inert until armed, the hold-back rule applies).
7. Refusal reasons in telemetry (fields 23–25) for every image-lane refusal, v1 included.
8. F1.7 as a per-batch present hint (mode 24) the phone A/Bs per flush.
9. Save-under restores only to its captured rect (no relocation).
10. Contract version 2 (FLAGS_SET's meaning changes with status 3).
11. `DESIGN.md` §0 X2 (dim behind a popover) re-put: the LUT op makes it ~20 B in the deck's own batch, no extra flush.
Then the plan in real code: the fork's C, the host shim (a JBD4010 ops record), the vectors, the simulator, the encoders,
the compositor, Reader's staging — and one flash.

## 58. Upstream's link reconfiguration, read against our base (2026-09-15, afternoon)

Context for the reader: a personal device, the published patch method, display-rendering work. Read-only: fetches
of upstream FaceClaw and g2flash, the pinned checkouts unmoved. Adam's ask: FaceClaw 0.7.0 (2026-09-12) claims
3–10× transfer speed and 30 fps full-screen animation.

**What it is — g2flash `c63710c` (2026-09-10, the 2.2.9.22 base): three in-place edits, no new code.** (1) The
host's startup "Set Local Feature" vendor command (opcode 0xfff2) gets byte 1 bit 0 set (`0x7c` → `0x7d`) = link-layer
feature bit 8, LE 2M PHY, so the phone can request 2M. (2) The fast connection profile becomes min = max = 6
(7.5 ms), latency 0 (stock 12/24 = 15–30 ms, latency 0). (3) `_connectParamReq_impl` has its mode argument forced to
0xA3, so the 60 s idle timer's 0xA4 never requests the slow set. Babcock's comment: validated with sustained
2,000-byte / window-3 transfers at **~41 KiB/s** and a day of battery (M, his phone); the changelog's "+5 % battery
per day" is modeled from the chip's specs. The 30 fps claim is FaceClaw's Flappy game over that link; nothing moves
on the glasses by itself. FaceClaw's side (`5a97b21`): `requestConnectionPriority(HIGH)` and `setPreferredPhy(2M)`,
which our `BleTransport` already has (§47's priority re-ask, the `phy=2m` probe). Their README: the phone must
request 2M and agree to the short interval.

**Our 2.2.6.10 sites, read at instruction level (V):** (1) `FUN_004B4C8A` builds the same command: `movs r0,#0x7c;
strb r0,[r2,#1]` at `0x004B4C92`, then `movw r0,#0xfff2; bl FUN_0052B84C` (body `ff 7c 01 0f b8 19`). (2) Two
identical fast records at `0x00784EB0` and `0x00784EC0` (+4 min 12, +6 max 24, +8 latency 0, +10 timeout 0x258, +12
retries 5); the 0xA3 branch of `FUN_004782DC` binds one or the other by the state byte `FUN_004B8128` reads. The slow
record at `0x00784EA0` is 72/84 (90–105 ms), latency 4, bound by the 0xA4 branch through the pool word at
`0x004786C8`; the bound pointer is RAM `0x2007435C`, and `FUN_00476CBC` submits its fields, not its mode argument — so
on our base "force fast" is the pool word `0x004786C8` → `0x00784EB0` (four data bytes) or the slow record's fields set
to the fast values. Our link's latency 1 is in no record: the phone supplies it (R0.4's open item closed).

**Corrections:** M0.4 (`CLAIMS.md`): "no LE 2M PHY" was the host's disabled feature bit, not the controller. The
08-31 lost-ACK fix (`784846b`) is a 2.2.9-only regression (2.2.6 acks before the completion path), not ours. Upstream
also forwards the R1 ring battery (`1507192`; Adam's not-pursued ruling stands), moved to numeric versioning
(`97301f8`; D8, no effect) and delivers non-wake gestures from sleep for its glanceboard (`be514de`), a Phase 7 input.

**What it would do for Damage (modeled until measured on the Pixel 10a):** the interval and the PHY are exactly what
the ~140 ms/KB phone path and M0.3's 60 ms LEFT cadence hang on; upstream's 41 KiB/s is 5× our 8.2. A 3.5 KB p90
window flush → ~120 ms; a 22 KB Reader page stage → ~0.6 s instead of ~3 s; every phone-started motion in Phase 3
starts sooner. Phase 2's ops are unchanged by it. To measure: battery (baseline 7.4–7.5 %/h at 15 ms/1) and the
earbud's A2DP margin with the Music window playing (`CLAIMS.md`: the two links already strain it).

**Risk, plainly:** edit (1) sits on the boot path — a constant in the startup feature command, the same class as the
arena size a5d1c31 already changes at boot (`FORK.md` §3.1). A wrong byte there could leave the radio not coming
up, the not-restorable-over-the-radio class; the mitigation is that the edit is byte-for-byte upstream's shape on an
identical instruction pair, plus the ritual's staircase. (2) and (3) are data words the stock code reads every day.

**Put to Adam:** build the three edits into the fork, with the phone requesting 2M at connect and journaling the
grant, as **a link-only fix flash now** (small, independent of Phase 2, measured in a day: `journal_report.py`'s
ms/KB, a capture for `perevent.py`, the battery notes) or bundled into Phase 2's candidate. Recommended: the
link-only flash; a lease-gated variant (F1.6's original shape) only if battery says so.

**Ruled (Adam, the same afternoon):** trusted from upstream's public, tested release; built into Phase 2's candidate,
not a separate flash. `FORK.md` Phase 2, `FIRMWARE.md` §4 and `REMINDER.md` carry it. On his word the entry-point
docs were trimmed of history the records already hold (REMINDER's state and next-session sections, FORK's Phase 1,
FIRMWARE's status and cache-keep paragraphs, the fork memory) and everything committed for a fresh session to build
Phase 2 from.

## 59. The right lens blind after a reboot: the bounded atlas skip and a keeper race, fixed (2026-09-15, afternoon)

Context for the reader: a personal device, display-rendering work. Read-only on the glasses: the phone's journal
and log. Adam, wearing the Phase 1 build with APK 0.49 at work: the silent clock slightly dimmer on the left lens;
a ring double tap out of silent mode brought Main up on the left lens only, the right kept the silent clock.

- **Cause (M, the journal):** 12:54:14 `RIGHT disconnected: supervision timeout`; the rebuild's telemetry at
  12:54:22 read RIGHT's uptime as 13 s (27,315 s before), `cacheGen=0`, no cache size — the right lens had
  rebooted and its texture cache was gone — while the atlas skip (§54.1) judged the lease timing alone (gaps
  58.8 s, inside the 80 s window) and kept the atlas: "0 B to go again". From then on every batch with a cached
  draw (every MAIN flush carries mode-14 draws) was refused on the right lens, silently (the ack precedes the
  decode), and drawn on the left; the SILENT clock, plain deltas, applied on both. Why the arm drops: still U (§42.2).
- **Fix (APK 0.50):** a session start on a Damage build reads RIGHT's uptime before the lease (`CfwTransportBase`
  step 1b, one telemetry round trip); `decideLeaseCarry` refuses the carry when RIGHT reset since the last acquire
  on record ("R reset N s ago"), when LEFT's link ended by a supervision timeout (a reboot there cannot be read: the
  senders' lens rule), or when RIGHT's did on a build without telemetry. The uptime rule (`noteUptime`) runs on
  every telemetry record; the hold-back rule reads the same reset. `AtlasCarryTest` ×2 (the reboot; the LEFT
  timeout), each watched to fail on the old transport — the reboot one reproduces the day's note word for word.
- **Seen in the same log (M):** RIGHT answers every field-112 request twice, ~6 ms apart (one read: uptimes 13049
  and 13055; I: the copy written to LEFT reaches RIGHT over the lenses' own link and runs there too). The second
  copy of one FLAGS_SET's reply completed the next set's waiter with the previous flags — `fault flags: bit 15
  refused: status 0, flags in force 0x1` at 12:54:22 while the next record showed 0x8001 in force. Fixed: the id-0
  waiter takes only a record whose flags are the set being armed, or a refusal (`flagsReplyAnswers`);
  `DamageMsgTest.armingBitByBitSurvivesTheDuplicateReplies` (the simulator's `duplicateControlReplies`, the copy
  answered 1 ms later against a 30 ms modeled write), watched to fail on the old transport.
- **The dimmer left clock:** not explained by the journal; the right lens's shadow diverged from the belief after
  the refused batches, so a difference between the lenses follows from it. Re-read once 0.50 is on.
- **Workaround given at once:** phone Bluetooth off for 90 s — the lease lapses on both lenses, the firmware frees
  both caches, the rebuild's gap is past the window, the atlas is uploaded whole.
- **Shipped:** APK 0.50 (staged 14:23, the fix alone on the Phase 1 tree) and 0.51 (staged 14:47, the fix plus
  the contract-2 code of §60, dormant on the installed build); the battery green under both.

## 60. Phase 2 built on both sides (2026-09-15, afternoon and evening)

Context for the reader (§60–§65): a personal device, the published patch method, display-rendering work. Adam's
word: the eleven §57 decisions as recommended.

**The fork (`~/damage-cfw`, not flashed):** `patches/damage_draw.c` = modes 17–24 as `FIRMWARE.md` §4 states them;
`damage_ext.c` = contract 2, op 5 CACHE_SIZE, FLAGS_SET and CACHE_SIZE refused with status 3 without the lease,
fields 23–26, the notify's field 6, the partial path in `damage_refresh_hook` (the JBD4010 record's `+0x2C` with
the hinted rows in place of y0/y1; the full refresh on any other record); `zlib_glue.c` and `texture_cache.c` record
every refusal (`damage_refuse`, v1 modes included) and carry the batch context (clip, hint) on the worker's stack
(`cfw_rectlist`); the three link edits in `patch_compress.py`. No new site: Phase 1's refresh hook is the door for
the partial path. Pin **`aacdc63a…`** (after the self-review fix below; `8fbef73d…` was the first candidate), 31 entries, a
57,604-byte block (Phase 1: 46,480), 23 Thumb branches, 366 KB below the OTA flag; `tools/verify.py` all pass;
the site list = Phase 1's plus the four link words.
**Read for it (V, rows in `CLAIMS.md`):** the JBD4010 partial entry `FUN_00592CB4` takes the dispatcher's six
arguments (x offset, y offset, x0, y0, x1, y1), the ends inclusive and clamped to 639/479, one transfer per row
then the latch and a 1 ms delay; the async `FUN_00592DEA` ends with the latch and `osDelay(2)` — neither registers
a completion, so the hook may call either. The 0xA4 branch's pool word `0x004786C8` is the slow record's only
reference; the fast records' pool words are `0x0047871C` and `0x00478760`.
**Host:** the shim models the JBD4010 record (`+0x2C` counted, 100 µs per row + 300 µs) and an A6N-G one (`ops
jbd|a6ng|none`); `dmg` carries the refusal record, the cache size, the path, the partial count and the slots'
bytes; `test_damage_ext.py` 57 checks (was 44): op 5's statuses, the DRAW2 gate, the record cleared by mode 7
sub 0, the partial against the full path per record, a slot freed at the lapse; `run_vectors.py` gained the
`flags` and `cachesize` ops and the `ref` expectation (mode, reason, sequence, status); `run_self_test.py` sends a
cache write live and the control ops before the begin, so every drawing vector has a self-test form (v1-cache too).
**Vectors:** 11 v2 vectors, 102 steps (`make_vectors.py`); every step read against the contract before the
expectations were taken from the C (two of my own budget comments were wrong; the C was right). The simulator
(`GlassFirmwareSim` v2, from the contract text) matches the C on all 18 vectors, 137 steps, both lenses,
both forms (`ConformanceVectorTest`); the v1 expectations' CRCs and return codes are unchanged.
**Damage (evening; the shapes are `FIRMWARE.md` §4's phone-side paragraph):** the v2 atlas (`TextureCache`
v2, `GlyphAtlas(v2, capacity)`: Latin-1 tables, icons as v2 records, mode-19 chunks), the recorder's Latin-1 runs
and the platform's pair kerning as adjust bytes (`TextRasterizer.kern`: Android measures, AWT none), the
transport's start taking the cache size and arming DRAW2 before the paint (`LinkState.draw2`, `cacheSize`) and
asking a bit-6 build for LE 2M, the compositor's `emitCachedV2` (a stereo base delta plus per-lens draws), fills
for black boxes, the fill-plus-draws reseed (the height switch, the exclusive exit, a font-scale relayout), the
mode-24 hint under `hintMaxRows` (240; a list notch spans the band and ships full), the `present` path in the
journal and the report, the on-glass runner for the v2 vectors. Pinned: `Contract2Test` ×4 (per-lens draws with
no copy and belief = glass, every flush hinted against the model's partial panel, kerning and Latin-1 on the
wire, the reseed, the run splitting), `TextureCacheTest` +3, `DamageMsgTest` +1. Gated on DamageCaps bit 5 with
DRAW2 in force: the APK runs as before on the installed build. **Not built:** Reader's page staging as v2
records with a clip + draw page turn (a Reader-level change, the largest single latency win); `lint.py` rules for
the v2 budgets (the encoders' `LintError`s hold them); a Global row for the hint's A/B. **A self-review finding,
fixed before the pin:** a self-test step swaps the self-test's save-under slots in for the live ones, and a release
point from another task during the step would have freed the step's slots as the live ones — the live slots' free
is deferred to the step's epilogue like the scratch's (`damage_live_slots_release`; the window §53.2 closed for the
scratch). **Battery:** core 566 · desktop 15 · `--selfcheck` ×3 · the window checks · lint 0; APK 0.51 staged.
**Nothing flashed; no Phase 2 flash before a worn day on the Phase 1 build is read (§56).**

## 61. The review of Phase 2 on both sides (2026-09-15, night)

Adam's instruction: review today's Phase 2 code (Damage `df65623`, the fork `0ace692`), verify every finding, fix
it the best way, verify the fixes. **Method (§62–§64 ran the same):** fresh reviewers in parallel, one surface each
(the fork's draw ops; its control plane and link edits; the simulator against the contract text; the encoders and
atlas; the compositor; the transport), my own read beside them, every finding re-read at the code (instruction level
for firmware facts) before a line changed, every fix pinned by a test watched to fail on the unfixed tree. Nothing
flashed, nothing installed, the `damage` service untouched; both trees committed and pushed on his word the same
night (Damage `1850fb6`, the fork `759f001`).

### 61.1 Fixed in the fork (pin `55746389…`, was `aacdc63a…`)
1. **Op 5 took 1..63 KiB, and modes 12/13/14 bound their records by the 64 KiB window of any cache**: a write and a
   read past the allocation (host, a guard-page build). Now 64..160 (status 5 below); `damage_cache_size` never reads
   below 64 KiB.
2. **One field held both the size asked for and the allocated size**: op 5 on the settings task could land after the
   worker's first allocation and widen every bound past the block; under a latched CACHE_KEEP the request outlived a
   release. Now `dmg_cache_req` (op 5 only, cleared at every release point) and `dmg_cache_bytes` (written before the
   pointer is published, cleared after it is withdrawn).
3. **A per-lens pair was checked only for the lens's own half** (modes 20–23): the lenses could decide one message
   differently, and LEFT cannot report. Both rects and one size are checked on both lenses first.
4. **Mode 19 checked records before the lease and DRAW2**, so a lapse read as "record"; now length → lease → DRAW2 →
   record, an empty list after them.
5. **A hint latched for a frame whose refresh the panel-off path skipped** sent only the latest frame's rows when the
   panel came back; the preserved frame's first refresh did the same with a stale hint. The refresh is full after an
   untransferred frame, while the diagnostic overlay shows and once after it is hidden.
6. **The partial call passed the carrying job's x1**: a stock job queues 576×288 and the entry sizes each row from x1
   (`FUN_00592CB4`, read at instruction level), so a stock refresh that took a pending Damage frame sent 288 of 320
   bytes per row. Now `(0, 0, 0, y0, 640, y1)` always.
7. **The self-test swapped slot sets under a check another task could preempt** (a free of a swapped-out buffer).
   Mode 23 now picks the set by the step's own mark; nothing is swapped.
8. Mode 16's refusals recorded (`[16]` alone 1, a failed scratch 11, a begin a release ended 7); fields 23–25 read
   under a write count, so a reply never mixes two refusals.
9. Tooling: `run_self_test.py` printed PASS for vectors it skipped; the shim's stock refresh used 640×480 (hid 6); the
   host checks go 57 → 69 (panel-off hints, the partial's arguments under a held job (the shim's new `hold`), the overlay shown and hidden, op 5's floor, the
   latched request, mode 19's order, the pair on both lenses, `[16]`).
10. Records: the slow link record has a second pool word (`0x0047775C`) and `FUN_00477ADC` loads `0x004786C8` too,
    all for log lines only — `CLAIMS.md` corrected; the edit stands.

### 61.2 Fixed on the Damage side
1. **The v2 atlas upload landed 1–3 bytes early after an icon**: records pad before, not after, so the watermark sat
   off a 4-byte boundary and the next mode-19 offset rounded down (the previous icon's tail and every new record
   corrupt on glass, belief unaware). Records pad on both sides; a chunk off the boundary throws.
2. **A v2 font counted as held once 192 of its 448 table bytes were acked** (Latin-1 draws refused, 5).
3. **Kerning broke the v1 cached path on the installed build**: the recorder kerned, `emitCachedAt` neither laid out
   nor proved with it, so every kerned string missed its proof (APK 0.51 on the Phase 1 build). Mode 14 carries the
   same adjust bytes; the v1 path uses them.
4. **A size taken before an arming that did not happen** (a hold-back, a refusal) built a v1 atlas at 160 KiB and threw:
   cached text off for the session. `LinkState.atlasCapacity`.
5. **The hold-back held DRAW2 for one session only** (the start added it back); a hold-back also cleared the reset the
   carry decision reads. DRAW2 is a session extra with its own latch (lifted by a hand-set flag set with bit 2); the
   hold-back has its own marker.
6. **A lease lost mid-session left DRAW2 and the size in the link state**; nothing re-armed them, so every v2 op after
   the renewal was refused. The state drops both with the lease; on a Damage build the shell rebuilds; an atlas of the
   other contract is never drawn from; a reseed owed on a v1 session is a keyframe.
7. **The carry decision spent its evidence before the shell acted**: a start that ended after its ACQUIRE let the next
   one carry an atlas a rebooted lens no longer held (§59 again). The reboot marks stand until a start completes, an
   unfinished decision means not carried, RIGHT's reset-check record without field 18 means not carried, and a link
   loss, an unnamed reason or BlueZ's reasonless end count as reboot-like.
8. **A dropped bit's duplicate refusal completed the next bit's waiter** (status 2 carries unchanged flags): a read
   with its own id drains it.
9. **`glassdrive.py selftest:` wrote vectors into the live cache under the shell's atlas** (wrong glyphs, belief
   unaware), counted those writes as steps (false FAILs) and replaced the flags wish. A live write marks the cache
   foreign and the shell drops its atlas for the session; steps counted, flags restored.
10. **The seam counted DrawText2/CacheWrite2 bytes but never copied them** (latent: it carried no contract-2 state
    either, so no shell across it drew v2). Bytes, state and the present path carried.
11. Smaller: C1 controls and the soft hyphen stay the host's on a v2 atlas; runs cap at 128 codes (a kerned 255-code
    run needed 509 B); a kern past −10..+20 is logged; a `phy=1m` probe survives rebuilds; the reset check needs the
    telemetry feature; the lease-back re-upload read the v1 guard; a reseed no longer replays declared copies; the
    repack note's free bytes; op 5's probe floor.
12. **Found by the battery, not today's code:** `Iterable.toList()` on a `ConcurrentHashMap` view reads `size()` and then
    the iterator, so an entry removed between them throws; it did in `sweepSession` (`ShellKeeperTest`, a
    `NoSuchElementException` out of `onLinkDown`, which would leave a link end unreported). Snapshots through `toArray`
    in the transport, the seam, `TmuxNet` and `WinNet`.
13. The simulator from the amended §4: op 5's floor, the request gone under a latch, pairs whole, mode 19's order,
    `[16]` alone, modes 16–24 gated on the build's contract, field 6 on contract 2. `ConformanceVectorTest` requires
    `ref` on contract-2 vectors and fails a drawing vector that ran no self-test step.

### 61.3 Contract and vectors
`FIRMWARE.md` §4 states each op's order, the v1 modes' order as built, the pair rule, the ignored high bit, the batch
that is not all-or-nothing, mode 16's reasons, op 5's 64..160 and the request/allocation split, and the partial call;
§3/§9 the live cache writes of the self-test form. Vectors regenerated from the C — every existing expectation byte for
byte unchanged — plus `v2-edges` (18 steps, a self-test form) and `v2-lifecycle` (11). Contract version unchanged.

### 61.4 Looked at, not changed
- A kern more negative than the next glyph's width puts ink outside a draw's rect: no locked face kerns that far.
- A `CACHE_SIZE` lost on the wire: a lost write ends the link, and the next start asks again.
- The automatic 2M request waits in the arm's queue for `onPhyUpdate` (Nordic 2.7.5 adds a 1 s fallback on Android 13
  only): unmeasured — watch for the `link` note "PHY after the link request" on the first Phase 2 session.
- A renewal written after the lease expired with no maintenance tick in between is a fresh acquire the transport
  cannot see; the mirror's faults say so. Rare (a frozen process).
- After a budget-limited reseed the follow-up flushes find no records (the frame's records end with each assemble):
  measured on `Contract2Test`'s rows window the reseed fits one flush (736 B, 17 draws; the v1 keyframe
  there 741 B), so the follow-up path was not reached; it is the keyframe's own follow-up behaviour, unchanged.
- The per-pair kern lookup on the phone allocates per call; unmeasured (`textMs` in the journal).

**Battery:** core 579 (four full runs: the last green; the misses along the way were `FeedWindowTest.deepLinks…`
(§49.6), `Review20260905Test.cashingOut…` once — green alone ×3 and in the next three runs, cause not found — and
the two races fixed above) · desktop 15 · `--selfcheck` ×3 · `--snapshot` (57 renders, looked at) · epub · music ·
games · feed checks · lint 0 · `:phone:assembleDebug` (0.52, not staged). The fork: `tools/verify.py` all pass (pin
`55746389…`, the same sites), `run_vectors.py` 20 vectors, `run_self_test.py` 16, `test_damage_ext.py` 69. The new pins
were each run against the unfixed tree first and failed there (the seam's byte pin behind its state pin, checked by
removing the byte fix alone).

## 62. A second review of Phase 2, both sides (2026-09-15, night)

Adam's instruction: review today's code again — verify every issue, fix each the best way, check the
fixes. §61's method, seven reviewers (a seventh took the tools and the runners). Nothing flashed, nothing
installed. Two reviewers reached the same two defects independently, which is how they were ranked first.

### 62.1 The panel behind a partial refresh (the largest finding; fork + simulator + contract)
A mode-24 hint transfers its rows and nothing else, so it is only correct while the panel already shows
the whole previous frame. Three ways that stopped being true were not covered, each leaving rows of an
old frame on the lens until some later full refresh:
1. **a message that changed the shadow and presented nothing** — a batch refused part-way has already
   applied the sub-messages before the refusal, and a present the display queue would not take leaves
   the same gap (a lens that lost its cache refusing a cached draw mid-batch is the realistic trigger);
2. **stock content in the framebuffer** — after the BMP fallback, a failed copy, or a lease release
   point, the stock compositor's repaint is what the panel holds;
3. the diagnostic overlay, whose switch was read three times inside one copy and could change between
   the reads.
Now one rule in the C, the simulator and `FIRMWARE.md` §4: the panel is marked stale at each of those
points and a stale panel takes the full refresh. The overlay switch is read once per copy. Measured on
the host: without the fix a hinted batch after a refused one sent 10 rows and left the earlier 10
stale; with it the frame goes whole and the panel equals the framebuffer again.
**The vectors now compare what the LENS SHOWS** (`FIRMWARE.md` §9: `"panel": true` adds `"P"` to every
expectation; the host harness models the panel, the simulator has `panelCrc32`): `v2-panel`, 11 steps,
the C and the simulator equal on every one — including a deliberately short hint, where the panel and
the shadow differ and both implementations differ the same way.

### 62.2 Fixed in the fork
1. The panel-stale rule above (`zlib_glue.c`, `damage_ext.c`), and the overlay switch read once.
2. **The live save-under slots were freed from three tasks with no guard** — a release point on the
   settings task or the input thread could free a buffer mode 23 was reading on the image worker, or
   free the same buffer twice. The worker now marks the live set busy around every access and a release
   that lands meanwhile is deferred to its epilogue, the pattern the self-test's scratch already uses.
3. **An image message dropped because the display gate came free with a frame still pending recorded
   nothing** — reason 14 added (`FIRMWARE.md` §4): the message is dropped whole and the phone can see it.
4. Mode 19 re-reads each entry's offset and length inside the write loop, so the bytes it indexes with
   are the bytes it writes with (the message sits in the receiver's buffer).
5. Mode 18's second pass records its refusal (the cache freed between its two passes).
6. Telemetry takes fields 15 and 26 together, so one frame's microseconds cannot be paired with the
   next frame's path.
7. Stale comments corrected (op 5's floor, the CRC's extent, FLAGS_SET's order).
8. The host harness models the panel and can run a job's copy apart from its refresh (`split`), which
   is what proves a hint belongs to its own frame; `crc` reports the panel; a stock copy puts stock
   content in the framebuffer. Host checks 69 → 75.

### 62.3 Fixed on the Damage side
1. **The phone's and the PC's own firmware model was never told the build's contract**, so on a Phase 2
   build every v2 op was "a mode with no handler" there: a `mirror/decode` fault per flush, the mirror
   out of step with belief, an urgent DIVERGE notice and a keyframe per episode — on a pair whose
   lenses were drawing correctly. One line at the capability read; pinned by a test that fails without it.
2. **A cache-size reply could answer a flag arming.** Op 5 answers on request id 0 like FLAGS_SET, and
   any nonzero status counted as a refusal, so a carried cache's "already allocated" (status 4) could
   drop DRAW2 for the session and cost a 60 KB re-upload. Only the statuses FLAGS_SET itself records (2
   and 3) answer one now.
3. **An atlas repack left the old layout's chunks queued**, and their acks moved the new layout's acked
   watermark: fonts went live over bytes the glasses never got. Chunks carry their layout generation,
   the queue is dropped at a repack, and an ack from a replaced layout moves nothing.
4. **Nothing checked that an atlas upload landed.** The ack precedes the decode, so a refused cache
   write is silent — the §59 failure. When an upload's last chunk is acked the shell reads the cache
   back (one control round trip) and keeps cached text off for the session, loudly, unless the size, the
   flags and the refusal record all say the bytes are there.
5. A control write that did not reach an arm was only a note: RIGHT's answer then made a session look
   armed while the left lens — which cannot report — had taken neither the cache size nor DRAW2. Both
   are now a failure: the start fails (the keeper rebuilds) or the set is not taken as armed.
6. The second arm's link end is recorded even after the first arm's end stopped the session, so the
   carry decision sees a reboot-like end on the arm that had one.
7. A link that ends between the warmup's ack and the end of the start no longer leaves the state saying
   "driving" on a link that is gone.
8. The 2M PHY request is made once the session is up rather than inside the start: it waits on the
   radio's own queue, and a request that never completes would otherwise park the start part way.
9. `CachedText` reads its atlas once per call (a swap between two reads could index a 96-entry table
   with a Latin-1 code); `chunkLen` refuses a message too small to carry a chunk instead of returning 0.

### 62.4 The tools and the vectors
- `glassdrive.py selftest:` would have printed false FAILs on a correct Phase 2 build: a step whose mode
  the phone's encoder refused was never sent (every later step's count was one short), an earlier
  vector's sticky refusal record was read as this vector's, and a step with no count of its own passed
  on the previous record. The probe now sends any step raw, the run starts from a cleared record
  (`probe:diag=clear`), every read is matched to its own request id, the step count must match exactly,
  and a live cache write is checked by the generation it moved. The flags are restored to the session's
  wish, so a vector run cannot lift a hold-back the keeper decided on.
- Vector steps that did not test what they claimed: a "past the 64 KiB window" write that was inside it
  (§61.1's first fix had no pin — now it does, with a v1 draw of a record that crosses the line), a
  CACHE_KEEP arming whose status was another op's, two steps that depended on cache bytes no vector
  wrote, and one whose only effect was on the lens that cannot report.
- Three vectors added: `v2-panel` (above), `v2-reach` (a font table and glyphs above the 64 KiB line in
  a 160 KiB cache — what the phone's own atlas does — records at the cache's exact end, a clip with
  negative per-lens x, a tall record scrolled under a clip) and `v2-order` (check orders one message at
  a time, odd left edges through save-under and the LUT, the v1 draws ignoring a clip) and `v2-badrec`
  (records whose RLE does not decode to their size, including a zero-length run — which must also
  TERMINATE). 24 vectors, 207 steps; the simulator equals the C on every step, both lenses, both forms.
- `journal_report.py`: the §57 baseline printed beside the first-flush column was a different statistic
  (it read as a 660 → 485 B win that was two numbers disagreeing); the refusal list dropped a refusal
  that came back after a different one; the sections that need no flush now print without one.

### 62.5 One more, found by the new gate itself
The contract-2 walk failed on its first full-suite run — and the failure was the HARNESS, not the
shell: `OracleWalkTest`'s settle looped until the shell was quiescent and then asked again in the
assert, so anything that arrived in that gap failed a settle that had already succeeded. Nothing had
arrived in that gap before; the atlas check of §62.3 item 4 answers asynchronously, and does. The
settle now decides on ONE evaluation (`HANDOFF.md` §27.6, the rule this file already carries), and
both walks pass the full 240 steps at all four heights, 19.7 s each. Ten other test files still have
the two-evaluation shape; none is reachable by an async completion today (their models are contract-less,
so the check returns without a round trip), and they are left for a quiet pass.

### 62.6 The battery
Damage: core **588** (a clean run, alone, `:core:cleanTest :core:test --no-build-cache`; two earlier runs
of the same tree hit the known Feed rate misses of §49.6, green alone) · desktop 15 ·
`--selfcheck` ×3 all pass · `--snapshot` (57 renders, looked at) · epub · music · games · feed checks ·
lint 0 · `:phone:assembleDebug` in its own invocation (**APK 0.53**, not staged). The fork: `build_cfw.sh
--skip-venv --update-patches` then the new hash into `build_cfw.sh` by hand — **pin `f9ddf49f…`**, 31
entries, a 53,724-byte block, 20 Thumb branches, 370 KB below the OTA flag, the same sites as before;
`tools/verify.py` all pass · `run_vectors.py` **24 vectors** · `run_self_test.py` 20 · `test_damage_ext.py`
**75**. Every new pin was watched to fail without its fix: the four host checks of the panel rule on the
unfixed patches, the mirror test with its one line removed, and the rest by trace where a signature
changed. Nothing flashed, nothing staged; **both trees committed and pushed on Adam's word the same
night: Damage `2329ec8`, the fork `26404f7`.**

### 62.7 Looked at, not changed
- **The panel's frame retention across an off/on cycle with no Damage copy in between** is unknown, and
  a hinted frame after it would leave the rows outside the hint as they were. The stale rule cannot see
  it (nothing runs to observe the panel going off). A check on glass settles it: put the glasses in the
  case with the shell up, take them out, and look at whether the first flush after the wake is whole —
  `REMINDER.md` carries it into the flash day.
- The refusal record's read retries cannot succeed on one core if the settings task preempts the image
  worker mid-write; the record is then left out of that one reply and the next carries it. No firmware
  delay call has a checked precedent from that context, so it stands as it is.
- A kern more negative than the next glyph's width, and the per-pair kern lookup's allocation, stand
  as §61.4 left them.

## 63. A third review of Phase 2, both sides (2026-09-15, night)

Adam's instruction: review today's code again. §61's method, seven reviewers, the three link edits re-verified
at instruction level. **Three reviewers and I reached the fork's mode-12 defect independently, and two the
dead atlas gate** — ranked first for it. Nothing flashed, nothing staged.

### 63.1 The atlas read-back gate was dead from the second atlas onward (the largest Damage finding)
§62.3 item 4 added a cache read-back before an atlas's fonts go live — the guard against the §59 failure,
where the ack precedes the decode and a refused cache write is silent. It was keyed on `atlasCheckGen ==
a.uploadGen`, a Shell field against a **per-atlas** counter that starts at 0 on every new `GlyphAtlas`. So
the first atlas of a process was checked, `atlasCheckGen` became 0, and every atlas built afterwards —
including the one a rebuild after a lens reset builds, which is exactly the session §59 lost — matched at 0
and skipped the check with no journal line. `AtlasCarryTest` passed because it only ever exercises the
first atlas of a process.
The gate is now owed by BYTES and keyed on the atlas's identity: a fresh atlas, or bytes acked past the
watermark the last answer covered, ask for their own round trip, so a font appended mid-session is proven
too; one check is in flight at a time and a batch landing under it waits for its own, since an answer taken
before its bytes were acked says nothing about them. `atlasReset` and `atlasLapsed` clear it. `atlasLapsed`
also left a chunk in flight whose ack fired the check against a cache the lapse had already freed — a false
"atlas refused" over a lapse the shell had handled correctly.

### 63.2 Fixed in the fork (pin `b0e42923…`, was `f9ddf49f…`; 32 patches, one new site)
1. **Mode 12's write pass re-read the entry header it indexes with and re-checked neither bound** — the v1
   twin of the fix §62.2 item 4 gave mode 19 on the fork's own reasoning ("the message sits in the
   receiver's buffer, which a later message can reach"). An entry validated at `off=0xFFF0,len=4` whose
   header changed under the loop wrote up to 64 KiB past a 64 KiB heap-13 block. Both bounds re-checked
   now, and mode 19's write loop gained the SOURCE bound it was missing (its write stayed inside the cache
   but its read could run past the end of the message).
2. **The deferred save-under free ran with the busy mark already down**, so the free §62.2 item 2 added was
   itself outside the mechanism that protects it: a release point landing during it took the same pointer
   and handed the same block back twice. The free now runs under the mark and re-checks; every slot and the
   self-test scratch claim their pointer with an atomic exchange, so two release points on different tasks
   cannot both take it (one LDREX/STREX pair — checked in the emitted Thumb).
3. **Modes 14 and 15's second pass returned without recording a refusal** — the asymmetry with §62.2 item
   5's mode-18 fix, on the same window (a release point on another task freeing the cache between the two
   passes). Mode 14's second pass, and mode 18's, also indexed through a table pointer captured before the
   first pass; both now re-derive it from the published pointer and refuse if it is gone.
4. **THE ONE NEW SITE: the display task's other refresh call (`0x00473D80`, its type-6 branch) is hooked**
   like `0x00473CE4`. Both of that function's copy calls have always been hooked and `display_copy_hook`
   does not know the event type, so a type-6 event that runs while a Damage job is pending takes that frame
   and latches its hint — and its refresh, unhooked, transferred with no stamp: fields 15 and 26 kept the
   PREVIOUS frame's microseconds and path while field 16 advanced, and no presented notify went out. Never
   a display defect (every clear of the direct-present mark clears the hint with it), but Phase 2's test
   stop is an A/B of full against rows per flush, and the record it prices with was mixing two frames. The
   host shim had modelled a hooked refresh for both all along, which is why no gate saw it.
   `FUN_00473C44` is the display task's event loop, not a boot-time path, and it is already patched at
   three points (`FORK.md` §3.1).
5. Field 12 (lease left) could report ~4.29e9 if the deadline passed between the lease check and the tick
   read; the telemetry body is 176 B against a 161 B worst case; the overlay switch is now read once in
   truth (`cfw_draw_flags` read it a second time); stale comments corrected.

### 63.3 Fixed on the Damage side
1. The atlas gate above, and `cacheCheck()` returning null — three different facts (this build cannot
   answer, this transport has no radio to ask with, the read failed) arriving as one silent null on the one
   path whose job is to make a silent refusal loud. Each says which now.
2. **`emitCachedV2` bounded x but not y**, where the v1 path bounds both: a recorded draw near the last row
   grows the rect past the bottom and the next statement reads `composed` by `(r.y + y)` — an exception
   inside the assemble where the v1 path ships pixels.
3. **`requestCacheSize` read op 5's success out of a STICKY register and never re-asked it.** TELEMETRY
   records no status, so the 0 it read was as likely a previous op's, and an op 5 the settings task ate
   (the §12 class every other start message re-asks for) read as success: the session then laid a 160 KiB
   atlas over a 64 KiB cache and every record above the line was refused in silence. It now awaits op 5's
   OWN reply (id 0, like FLAGS_SET — `cacheSizePending` says which of the two an id-0 record answers),
   re-asks on the pacing tick, validates the size off the wire, and asks for 64 KiB when DRAW2 is held back.
4. **The two new start gates had no escape from a write that keeps failing** — the prelude and the
   capability query both select on it; `telemetryRead` had no failure deferred at all and `flagsSet`
   inspected its only after the waiter returned, so a characteristic that throws on a link still up
   re-asked for ever and the start never completed (the watchdog cannot see a start that has not
   finished). And `flagsSet`'s deferred LATCHED across re-asks, so one transient failure condemned a set a
   later attempt armed: the glasses had DRAW2 on while the session drew v1 shapes, with a fault that was
   not true. `CtlWork.BothArms` now carries a `written` deferred that latches on SUCCESS — "some attempt
   reached both arms" is the condition, not "no attempt failed" — and `failCtlWork` completes `failed`.
5. **Telemetry field 2 is an OS TICK, 1.024 per wall-clock ms** (`FIRMWARE.md` §3, measured earlier the
   same day), and every reader took it for milliseconds; the simulator sent wall-clock ms, so the two
   implementations of one contract disagreed on the unit of a field no vector compares. Read as ms it runs
   2.4 % fast, which ate the reset rule's prediction backstop once two reads were more than ~7 minutes
   apart. `uptimeTicks` is the wire, `uptimeMs` converts, the model sends ticks, and `LEASE_EXPIRY_MS` is
   87,891 ms (90,000 ticks) — the carry window's margin is the 10 s its constant claims again.
6. **`planOps` charged a contract-2 seam fill against the mode-3 delta aim**, though a mode-21 fill spends
   no fid: measured, five small spots plus a plane move went 60 B in five rects with no seam and 494 B in
   four with one, the three bottom spots banded into a 620-wide strip, one fid unspent. The emit loop's fid
   guard stopped the free fills too (masked by the first, and it would have bitten the moment that was
   fixed alone). Both, together.
7. **A recorded text rect was the pen's advance, not the ink's span.** A kern moves the pen before the next
   glyph, so the pen is not monotonic and its last value is not the furthest edge; ink outside a declared
   rect is never sent and no check can see it. §61.4 reasoned the case unreachable with the locked faces —
   it is, and the rect no longer depends on that.
8. Smaller: the compositor read the volatile atlas again after deciding `v2` on it (the §62.3 item 9 class,
   one layer up); `goLive()` put cached text back after the setting went off; a stale `setLeaseWanted(false)`
   from a silent episode could release the NEXT session's lease — one spurious rebuild and a whole atlas
   again; the 2M note said "both arms" when one had no link up; `DamageMsg.control` truncated an
   out-of-range arg and `GlyphAtlas.acked` swallowed an ack with no outstanding chunk; `REASONS` had no
   entry 14, the reason §62.2 item 3 had just added.

### 63.4 The harness was hiding three of these
- **`--selfcheck` never ran contract 2, and ran with cached text off**: the truth oracle on every settle,
  which `CLAUDE.md` calls a standing gate, executed no `emitCachedV2`, no mode-21 fill, no reseed and no
  mode-24 hint. The whole v2 belief-vs-glass surface rested on two test classes. It now runs **twice** —
  contract 1 as before, then a Phase 2 build with cached text on — and its contract-2 pass failed on its
  first run: **the harness, not the shell**, the §62.5 two-evaluation settle, this time in `SelfCheck`
  (§62.5 predicted it: "ten other test files still have the two-evaluation shape"). `settle` returns the
  one evaluation that decided it. 462 checks, three runs.
- **`v2-hint` took the partial path on none of its steps.** The `arm` prelude put the keyframe BEFORE the
  lease acquire, and a fresh acquire is a release point, so the panel was stale and the first hinted frame
  went whole; the two refusals after it made the panel stale again, so "a later hint wins" was proven
  against a full refresh too. The vector also carried no `"panel": true`, so narrowing its hint from 40
  rows to 1 left every expectation byte for byte identical. `arm` now acquires and arms before the
  keyframe, as a session does; `v2-hint` compares the panel and reaches its last claim from a clean frame.
  Measured on the host: the partial entry is now called with rows 100..139 at step 1 and 30..40 at the
  last step, and `v2-panel`'s eleven steps exercise the first row, the last row, a short hint, a whole
  panel and a phone-shaped flush.
- **`v2-reach`'s "a tall record scrolled under a clip"** drew nothing: a 40×30 icon at y = −20 under a clip
  starting at row 40 have no rows in common, and the step's expectation equalled the one before it on both
  lenses. It now scrolls a real 300×900 record.
- The simulator repainted the panel with stock content at three of the four release points, where the C
  repaints at none (the stock compositor's repaint is a later event each harness issues for itself). The
  model marks the panel stale and leaves its pixels; `FIRMWARE.md` §9 says so, and `stockRepaint` is the
  event. The simulator also still swapped the save-under slot sets for a self-test step — the shape the
  fork deleted in §61.1 item 7 — and now picks the set by the step's own mark.
- `ConformanceVectorTest` accepted a panel expectation missing a lens; `OracleWalkTest`'s contract-2 arm
  asserted nothing that only contract 2 produces (a session that loses DRAW2 falls back to v1 shapes
  silently), and now requires at least one partial transfer; `run_vectors.py` let one mismatch silence
  every later PASS line.
- **`journal_report.py` — the report every latency decision is priced from.** An `ATLAS` or `SILENT` flush
  was excluded from a burst but still EXTENDED it, so the next real gesture was glued onto the burst before
  it and its own first flush — the number `WINDOWS.md` §6 judges a window by — vanished: reproduced, a
  999 B / 999 ms first flush disappearing behind an atlas stream 1 s earlier. `done` was in ACK-COMPLETION
  order with three flushes in flight, so a bigger flush acked first became the gesture's "first flush",
  both numbers wrong in the flattering direction. The §34 split was computed over a different, silently
  truncated set from the line above it (`flushIds` restarts at 1 on every session, so keying submits by id
  collides), and printed a guide inviting you to add it up and compare. An `IndexError` when `handleMs` is
  present and `assembleMs` is not.
- `glassdrive.py selftest:` — the one gate that runs against the actual glasses — **exited 0 however the
  run went**; a malformed status frame was swallowed by a bare `except: pass` and a later `status` step
  printed stale state as current; the refusal record was compared only on contract-2 vectors, skipping
  exactly the v1 vectors that run first (a Phase 2 build records their refusals too).

### 63.5 Looked at, not changed
- **A top-level mode-23 capture or free marks the panel stale**, so the next hinted flush goes whole, though
  nothing on the panel changed (measured on the host: 2 partials become 1). It is contract-conforming —
  §4's rule is "a message that held the display gate ended without presenting" — and tightening it means a
  "did anything change the shadow" bit in the C, the model, §4 and a vector. `POPOVER.md`'s deck capture is
  the case that will want it; it belongs with the popover build (Phase 6a), not with a review.
- v1 modes 3 and 9 still check only this lens's half of a per-lens pair — the class §61.1 item 3 closed for
  modes 20–23. `FIRMWARE.md` §4 keeps v1 untouched on purpose (D8: the pipeline still diffs against
  upstream); recorded so the choice is explicit rather than inherited.
- Reasons 4, 11 and 14 cannot be produced by the simulator (its shadow is never null, its cache allocation
  never fails, it has no display gate), so "the simulator matches the C on every step" does not cover them.
- A `cacheCheck` over the seam would need a correlated request/response the seam's control channel does not
  have; the PC-direct path is a dev override, so it journals loudly instead.

### 63.6 The battery
Damage: core **588** · desktop 15 · `--selfcheck` ×3, **462 checks each, both contracts** · `--snapshot`
(57 renders, looked at) · epub · music · games · feed checks · lint 0 · `:phone:assembleDebug` in its own
invocation (**APK 0.54**, not staged). The fork: `build_cfw.sh --skip-venv --update-patches` then the new
hash into `build_cfw.sh` by hand — **pin `b0e42923…`**, **32 entries** (31 + the one new site), a
54,068-byte block, 20 Thumb branches, 370 KB below the OTA flag; `tools/verify.py` all pass ·
`run_vectors.py` 24 vectors · `run_self_test.py` 20 · `test_damage_ext.py` 75. Nothing flashed, nothing
staged. **Both trees committed and pushed on Adam's word the same night: Damage `a4db479`, the fork `e331c3f`.**

## 64. A fourth review of Phase 2, both sides (2026-09-16)

Adam's instruction: review today's Phase 2 code again. §61's method, seven reviewers, and **two measuring
tools neither of the first three rounds had** — a differential FUZZ of the fork's C against the Kotlin simulator
(random message sequences through both, compared on the shadow, the panel, the return codes and the refusal
record) and a MUTATION sweep of the fork's 106 refusal sites against all three host gates. Nothing flashed,
nothing staged.

### 64.1 The two tools, and what they said
- **The fuzz** (46 vectors × ~25 steps × 2 lenses, plus 60 with corrupted messages): the two implementations
  agree everywhere on well-formed traffic — and disagree on exactly one class, below (64.2 item 1). That is a
  strong result for the pair; it is also the first time anything compared them outside the hand-written set.
- **The sweep**: of 106 refusal sites, 39 are caught by a gate and 55 reachable ones are caught by nothing.
  The largest: **the lease check (3) and the DRAW2 check (9) were dead for six of the eight v2 modes** — only
  19 and 21 were pinned, so a build that dropped either for mode 17, the image draw, would have shipped with
  every gate green. §4's first sentence is "needs the lease, needs flag bit 2 DRAW2 armed". `v2-gates` now
  asks both of every op, in order, and a mutation of mode 17's lease check fails it.

### 64.2 Fixed on the Damage side
1. **The simulator rolled back a mode-3/6 stream refusal where the glasses cannot** (the fuzz's one finding).
   v1 inflates and RLE-decodes STRAIGHT INTO the shadow — the whole panel for mode 6, the box for mode 3 — so
   a stream that runs out, decodes short of its rect or runs past it leaves every complete run it had already
   written. The model kept the previous frame, so after any such refusal belief and glass differ for good, in
   the direction no check can see. `Zl.inflateRleInto` is the firmware's path; `v1-stream` pins all three
   shapes; §4 says so. (§1.2's validate-then-write binds the v2 ops; v1 predates it and streams to avoid a
   153,600-byte scratch, and D8 keeps v1 untouched.)
2. **The atlas read-back gate was skipped for every layout a repack produces** — §63.1's defect one call site
   along, reached independently by two reviewers. A repack keeps the same `GlyphAtlas`, puts every record at a
   new offset and rewinds `ackedBytes` to the guard, so a gate keyed on identity plus an acked watermark
   matched a mark on a byte axis that no longer exists. Up to 160 KiB at brand-new offsets went live unproven,
   and a repack is when a refused write costs most. The gate is owed by an **epoch** now, bumped by a repack, a
   lapse, a reset and a session carried across a rebuild; an answer whose epoch is stale is dropped rather than
   applied, which also releases the in-flight flag those events used to leave standing (a lapse under a check
   reported itself as "atlas refused", and `atlasKeep` carried the flag into the next session for the life of
   the process).
3. **The atlas's recovery from a lapse hung off a status-bar string.** `atlasLeaseBack()` had one caller,
   behind `statusText == "LEASE LOST"` — and any fault between the lapse and the re-acquire overwrote it, which
   is near certain there, since the chunk in flight at the lapse is refused. Cached text then stayed dark for
   the session. The lapse itself is the guard now.
4. **The warmup's ack was the one start gate with no escape.** Every other gate re-asks or shares a deferred;
   this one was written once and awaited. Its ack rides the image lane, an image ack can be eaten at a session
   start (§12) or lost (§34), and nothing else is on the link yet — every maintenance loop gates on `started`,
   which this gate precedes. So no later ack could release it, no write could throw, and the start parked for
   good with the keeper blocked inside it and the watchdog unable to see a start that has not finished. It
   re-sends on the pacing tick with the same deferred, as the CREATE one gate above it does.
5. **The prelude's and the capability query's write-failure escape covered only the first attempt** — the
   §63.3 item 4 class in the two gates that fix was copied FROM. A first write that succeeds and is eaten,
   then a characteristic that throws on a link still nominally up, re-asked for ever into a throwaway deferred
   nobody awaited. Every attempt carries the deferred the gate waits on.
6. **`pump()` read the link state three times in three lines** (the §62.3 item 9 / §63.3 item 8 class, in the
   hottest path): a lapse between two of them left `comp.v2` true while `draw2` was already false, and the
   frame was assembled with fills, per-lens draws and a hint for lenses that no longer had DRAW2.
7. **`glassesSilent` was the one session field with no clear at a session boundary**, and the READ path can
   only ever SET it (`parseSilentRestored` returns null when the field is absent, and `noteSilent` is then
   never called). A `true` from a session that ended made `Shell.startLocked` enter Silent Mode on an awake
   pair — a blank lens with no recovery but a process restart or a real push. A session starts awake; if the
   glasses really are silent, §36's refusal streak takes the shell back there.
8. **Both cached emitters priced the base against the batch budget but never against the mode-8 sub-message
   cap**, where `emitDelta` checks it before it will split — and the cached path pre-empts that split. A base
   that compresses badly (a thumbnail wall, album art, an epub page image with a caption over it) would have
   been handed to `CfwModes.batch` to throw inside the assemble: a failed flush, a session penalty and a
   rollback. A miss is the ordinary fallback now.
9. **`emitCachedV2` bounded the near lens where the wire checks both** (`x - |d|`, not `x + |d|`), and §63.3
   item 2's y-bound **could not fire** — `Rect.alignOut` clamps to the panel rather than growing past it. The
   hazard it named is real and lives one statement away: nothing clips modes 17/18 on the wire but the panel,
   and belief, the proof and the hint's rows are all taken over the grown rect, so a draw whose visible box
   reaches outside it would put ink on the glass that no rect declared. That invariant is now checked.
10. **The emit loop's fid guard still dropped the free fills behind a fid-exhausted delta**: `planOps` orders
    the deltas first, so `break` took every mode-21 fill in the same list with it — the seam transient §63.3
    item 6 set out to remove.
11. Smaller: a telemetry record arriving on LEFT was taken as RIGHT's and fed `noteUptime` (only RIGHT can
    send — the uptime would have alternated between two clocks, silently); a `glassdrive.py` probe's id-0
    reply could answer a start's op-5 or FLAGS_SET waiter, which is §63.3 item 3's failure by another route;
    `recentlyReleased` was never cleared per session, so a stale id named a new session's ack with an elapsed
    time from the one before; the simulator read eleven budgets and two helpers straight out of the encoder,
    so for those facts "two implementations agree" reduced to "the number is the number" (it spells them out
    from §3/§4 now, and the vectors prove they match); telemetry field 15 was sent as 0 where §3 says omit an
    unknown; the null a read-back returns says which failure it was; `saveCapture` prices one rect against the
    whole 48 KiB pool where the firmware prices against what is left of it (documented — the encoder is
    stateless, `POPOVER.md`'s deck capture is the first customer and the place for the ledger).

### 64.3 Fixed in the fork (pin `48172b62…`, was `b0e42923…`; 32 sites, no new one)
1. **Modes 12 and 19's write loops indexed `ctx->texture_cache` without testing it** — the guard §63.2 item 3
   gave the read paths. A release point on the settings task or the input thread frees the cache and stores 0
   while a 60 KB atlas chunk is being written, and the emitted Thumb reloads the pointer for every store, so
   the next one goes to the offset itself, low in the address space. Both take a tested local now.
2. **The deferred-free handshake dropped a release that landed in a two-instruction window** — between the
   epilogue's last test of the pending flag and its clearing of the active mark. The release saw the mark up,
   set a flag nobody would honour, and returned having freed nothing: up to 48 KiB of live save-under slots,
   or the 150 KiB self-test scratch, survived a release point `FIRMWARE.md` §4 says frees them, the next
   session's cache allocation could then fail with reason 11, and the stale flag made the following begin free
   the scratch it had just allocated. The two flags are ONE state word now, moved with a compare-exchange, so
   "defer it" and "I am done" cannot interleave. (Two reviewers reached this independently.)
3. **A batch's sub-message mode byte, and a self-test step's, were validated and then RE-READ by the
   dispatcher** — the TOCTOU class §62.2 item 4 and §63.2 item 1 have now closed three times. A byte that
   changed under the receive buffer could run mode 16 nested inside a step (whose epilogue would clear the
   outer step's mark, leaving the scratch freed under a live `direct_shadow`), mode 11 mid-batch, or a cache
   write from a step. Both allow-lists are applied again to the byte that dispatches; in the quiet case the
   caller has already refused, so no record moves.
4. **`display_copy_hook`'s failed-copy branch did not clear the F1.3 mark**, though it hands the panel to
   stock exactly as the no-job path above it does: the refresh that followed stamped a stock transfer as a
   Damage frame's and sent a presented notify for a frame that never went — the record Phase 2's test stop
   prices with. A new host check (`fb 0`) counts the notifies and fails without the fix.
5. **Mode 14's second pass re-read the string byte and only tested `<= 31`**, so a byte that became 0xFF
   indexed `table + 446` — up to 254 bytes past a 64 KiB cache; and both 14 and 18 treated a 0 byte as an
   adjust of −11 where the first pass refuses it with reason 6.
6. **The DWT microsecond figures read 2.4 % HIGH, and §4 said "low".** The calibration counts cycles across
   one OS tick and calls it a millisecond, but the tick is 1.024 per wall-clock ms (`CLAIMS.md`, measured
   2026-09-15), so the count is 2.34 % short and everything divided by it is high. A reader correcting in the
   direction §4 stated would have doubled the error. The firmware scales by 1024/1000 now; §4 says so.
7. **Telemetry fields 15/26 and 20/21/22 were published with no write count** — §62.2 item 6 and §61.1 item 8
   gave the READERS one and left the writers as they were. A refresh landing between the two reads paired one
   frame's microseconds with the previous frame's path; the self-test's CRC is a multi-millisecond pass over
   153,600 bytes with the count already advanced, so a telemetry read inside it answered step N's count with
   step N−1's CRC — the pair `glassdrive.py selftest:` matches a vector by. Both records go up under their own
   count now, read the way the refusal record already was.
8. Smaller: CACHE_INFO's CRC took the pointer and the size in two reads, so a release between them could CRC
   160 KiB of low memory and answer the atlas gate with a number that means nothing; `damage_lease_ended`'s
   settled early-return was the one release path that skipped the slots, the size asked for and the panel mark
   (benign as traced, but only by three coincidences, so the rule stands on itself now).
9. **The image is 5,008 B SMALLER than §63's, not 5,716 B bigger.** Adding two words to the context struct
   grew it 5,716 B, because `getCustomCfwContext` is inlined at two dozen sites and clang expanded the
   struct's zeroing into every one of them — measured, not guessed. The one-time creation is out of line now,
   so this review's whole fork change costs +708 B and a future field costs nothing.

### 64.4 The harness — every gate this review leaned on, checked first
- **`research/verify_cfw.py` printed PASS when the Thumb-bit audit never ran.** The audit exits non-zero with
  nothing on stdout, which left `bad` empty and `total` zero, and the code printed "0 constant interworking
  branches, all Thumb". This is check 4 of the 5 the file says must hold before any flashing conversation, and
  it guards the one defect class this firmware has already shipped. The fork's `tools/verify.py` twin requires
  the return code, the list and `total > 0`; this copy never got the guard. Verified by breaking the audit.
- **`glassdrive.py selftest:` — the one gate that runs against the glasses — still exited 0 when nothing ran.**
  Three hard stops returned None, an unreadable status frame was counted and never reached the exit status,
  and a link that ended mid-run read as a pass. All four are failures now.
- **`journal_report.py`, the report every latency decision is priced from.** Its headline column started the
  clock at the LANE DEQUEUE, not at the gesture: `submit()` only queues, and `ackMs` is timed from
  `laneFlush`, so every millisecond a flush spent queued was invisible — exactly when the link is backed up.
  Measured on the reference journal: WINDOW's first flush prints 75 ms median / 523 p90 as an ack and
  **230 / 1,004 as the wait**, and one burst printed 66 ms for a 22.3 s wait. The table now prints both and
  says which is which; `REMINDER.md`'s numbers are the ack column and are marked as such. Also: failed
  flushes were dropped silently (the reference journal holds 4); a flush with no submit record — the normal
  case under `?tail=N`, which cuts at a byte offset — fell back to its ack time and joined a later gesture's
  burst, making a whole gesture vanish; the refusal key omitted the arm, so two arms broke each other's run;
  the §57 baseline printed beside a `--since` window it does not describe; an entirely unreadable journal
  exited 0 (a bad token read as a quiet day); the band headers truncated; a battery stretch was broken only by
  a charging reading, never by three days of silence; 38 of 68 faults were counted and shown nowhere (the
  lost-ack class of §34 among them); `--help` died with a traceback and an unknown flag was taken as the path.
- **`--selfcheck`, the standing gate**: the restarted session's transport events were collected NOWHERE, so
  "no failed flushes anywhere" and "no transport faults" measured only the first shell — a `mirror/decode`
  fault per flush in the restored session, which is §62.3 item 1 verbatim, was invisible; `oracleRuns`
  accumulated across both passes, so the contract-2 pass's own "the oracle ran on every settled surface" was
  already satisfied by the contract-1 pass and would have passed with the c2 oracle never running; the sticky
  flags were read from one of two simulators and one of two arms; and nothing asserted that a single v2 op was
  EMITTED — a session that fell back to v1 shapes passed all 462 checks. 463 now, both sims, both arms, per
  pass, with the partial-transfer count `OracleWalkTest` already requires.
- **`lint.py --selftest` said "all rules fire"** over the cases it happened to have: five rules had no case at
  all, and a rule that stopped firing would not have failed it. It names the seven uncovered rules now and
  reports 17 of 23.
- **`stockRepaint` had no caller anywhere in the repo** — §63.4 made the stock repaint "an event of its own"
  and the vector schema had no op for it, so §4's "stock content reached the framebuffer" was the one stale
  condition the two implementations were never compared on. `{"stock": true}` is that op (§9), with a stated
  0x5A convention for content no offline model can predict, and the rule both sides follow: while the lease is
  held and a Damage frame is up the copy hook PRESERVES the direct frame and nothing goes stale. `v2-panel`
  reaches 16 steps and compares it.
- **The self-test FORM was not the sequence it claimed**, found by pointing the fuzz at it. Both runners HOISTED a
  vector's control ops to before the begin, which is the same sequence only while they all precede the first
  message — a mid-vector `FLAGS_SET` was armed for steps the normal path ran without it. Every vector in the set
  that has one also releases the lease, so the difference had never shown. Both runners send them AT THEIR OWN
  POSITION now, which reproduces all 20 vectors byte for byte and is faithful for any sequence. And before the
  first step there is no CRC to compare (§3: fields 21/22 come "both after a step"), so both runners read the
  scratch as the zeroed shadow the begin allocated, which is what the normal path's all-zero shadow hashes to.
- Vectors: **26, 237 steps** (was 24, 207) — `v1-stream`, `v2-gates`, and `v2-panel` extended. Host checks 75 → 76.

### 64.5 Looked at, not changed
- **A carried atlas is never re-uploaded, so nothing asks for its read-back.** I built the check, could not
  make it fail, and took it back out: the carry decision already reads RIGHT's cache presence and generation
  at the acquire, and the read-back reads the same lens, so it adds only the size and the flags — facts the
  start established two steps earlier. A gate that cannot be made to fail is what this round is about. What
  stands is that the carry no longer inherits the previous session's proof mark.
- **Modes 17/18 carry no session-cache bound in the encoder** where 12/13/14/19 do. It is defence in depth on
  a path with two guards already (§63.3 item 3 fixed the source, and the read-back compares the size), and
  threading the session size into `DisplayOp` for it is more plumbing than the third guard is worth today.
- **`tools/geometry.py` and the 12 lint rules that reach it evaluate zero constructs in the repo run** — the
  wire and geometry code is Kotlin now and `GeometryTest`'s claim that the two gates are pinned to one fixture
  set is not true (it never invokes Python). The Python side has drifted (no fid-wrap branch). Either wire it
  back up or retire it; it is a structural question for a quiet pass, not a defect in today's code.
- The mutation sweep's other 54 uncovered guards (the batch container's own structural checks, mode 9's
  size rule, mode 3's stereo box equality, the v1 mode 13/14 gates, mode 16's sub validation, "validated
  before a pixel" wherever the failure is a RECORD): each was hand-driven through the harness and each records
  what §4 says, so this is coverage, not correctness — but it is the list the next vector pass should work
  from. `v2-badrec` step 4 is a dead step whose comment claims the opposite of what it measures.
- §4's first stale condition — a frame the panel-off path never transferred — has no representation in the
  model at all and the vector schema has no op to drive it. The C implements it; the two differ in STATE, not
  just coverage. Adding it means a panel-power op in both harnesses.
- The kern more negative than the next glyph's width, and the per-pair kern lookup's allocation, stand as
  §61.4 and §62.7 left them.

### 64.6 The two tools are in the repos, not in a scratchpad
Both are measuring tools, not gates, and §64.1 is the argument for reaching for them again:
- **`firmware/fuzz_vectors.py`** writes N random vectors; the fork's `run_vectors.py --dir … --write` fills their
  expectations from the C; `DAMAGE_VECTOR_DIR=… ./gradlew :core:cleanTest :core:test --tests
  '*ConformanceVectorTest*' --no-build-cache` runs the simulator against them. The env override prints a loud line
  saying the repo's own vectors are NOT being checked, and **the build cache must be off** — the variable is not a
  task input, so a repeated run answers FROM-CACHE and says nothing (`REMINDER.md` already carries that trap for
  the suite at large; it bit this tool first). Its ticks stay inside the lease window on purpose, and `--corrupt`
  has one KNOWN false positive, stated in the file: a stream whose data inflates whole and fails only its trailing
  adler check, where the C writes the box and `java.util.zip` cannot hand back the bytes and the error together.
- **`~/damage-cfw/tools/mutate.py`** neutralises one refusal guard at a time in a COPY under a temporary directory
  — the working tree is only read — rebuilds the host harness and runs the three gates, reporting which guards
  anything reacts to. It matches the ~96 single-line guards; the 106 of §64.1 included multi-line ones read by
  hand. A few minutes per mutant, so `--file` and `--limit` while iterating, and `--list` to enumerate only.
  It also SUPERVISES each mutant: the first run left `cfw_host` spinning behind a removed guard and the sweep
  sat there for half an hour, so a gate that does not return inside `--budget` is reported as HUNG — a result
  about that guard, not a reason to wait. (`CLAUDE.md`'s no-timeouts rule names the BLE, render, input and
  flashing paths; this is an offline analysis tool running a build broken on purpose, and being the external
  supervisor is exactly what that rule asks of it. The note is in the function.)
  Re-run on the fixed tree, the sweep confirms `v2-gates` independently: mode 20's lease and DRAW2 guards,
  two of the six modes it found uncovered, now come back **caught**.

### 64.7 The battery
Damage: core **591** · desktop 15 · `--selfcheck` ×3, **463 checks each, both contracts** · `--snapshot`
(57 renders, looked at) · epub · music · games · feed checks · lint 0 · `:phone:assembleDebug` in its own
invocation (**APK 0.55**, not staged) · `research/verify_cfw.py` all pass. The fork: `build_cfw.sh
--skip-venv --update-patches` then the new hash into `build_cfw.sh` by hand — **pin `48172b62…`**, 32
entries, a **54,776-byte** block, 21 Thumb branches, 369 KB below the OTA flag; `tools/verify.py` all pass ·
`run_vectors.py` **26 vectors, 237 steps** · `run_self_test.py` 20 · `test_damage_ext.py` **76**. Every new
pin was watched to fail without its fix: the two new vectors against the unfixed simulator, `v2-gates`
against a mutation of mode 17's lease check, the two new host checks against the reverted C, the repack pin
and the Silent-Mode pin against the reverted Kotlin, and `verify_cfw.py` against a broken audit. Nothing
flashed, nothing staged. **Committed and pushed on Adam's word: Damage `7997a4d`, the fork `f20bac9`.**

## 65. What four reviews of one phase measured, and the protocol that came out of it (2026-09-16)

Adam's question: four reviews in a row each found dozens of defects in a phase built under an instruction to
be extra careful — is the method wrong, or are the reviews finding each other's fixes? Read against the diffs
and `git blame` at each review's parent (Damage `df65623` → `7997a4d`, the fork `0ace692` → `f20bac9`); no
suite run for the read itself.

**Measured.** The build: 1,462 lines of production Kotlin and ~850 of patch C in one day, plus 4,360 of
generated vectors and 554 of tests; §61 found 23 defects in ~2,300 lines — an ordinary density for new code (the four sections' numbered fix
items sum to 73, plus 18 harness items).
Where the lines each later review changed came from (Damage / fork): code older than Phase 2 **48–71 % /
40–65 %**; the Phase 2 build 24–27 % / 15–40 %; an earlier review's own fix 6–24 % / 20–35 %. So one finding
in four or five was a review fixing a review, and about half were older than Phase 2 — every reviewer was scoped
to the diff and found the neighbourhood. The churn is two mechanisms, both invented by §62 and wrong twice
each: the atlas read-back gate (§62.3 item 4 → §63.1 → §64.2 item 2) and the fork's save-under busy handshake
(§62.2 item 2 → §63.2 item 2 → §64.3 item 2); the only two literal reverts in either repo sit on the second.
Line survival at HEAD 91–98 % (Damage), 78–94 % (the fork); no whole change reverted. **§63 was the weak pass:**
152 lines of tests and vectors against 419 of behaviour change, and 11 of §64's 12 earlier-review fixes were
§63's. `Shell.kt`: the build added 17 lines, the four reviews 255; `CfwTransportBase.kt`: 143 against 409 — the
build shipped the drawing path and the contract, and the reviews built the failure envelope (a lapse, a write
that keeps failing, a repack, a second task, a session boundary), which `FORK.md` Phase 2 never asked for; the
build named its three unbuilt plan items itself (§60).

**Verdict.** Convergent, with a named churn spine. What kept the yield up was (a) work the plan had not scoped
and (b) gates green over code they never ran (§63.4, §64.4) — not the builder's care. A fifth general pass has
the worst expected value on the table; what is left is the instruments (§64.6), one focused read of the two
churned mechanisms, and class sweeps over the neighbourhood (`REMINDER.md`, the next session).

**Adopted** (`CLAUDE.md` "Scope, build, review"; `FORK.md` §3.8 and the §5 template; Phase 2's envelope filled
in as the worked example): a phase's design pass fills the failure envelope; a build ends with a Not-built list
and the two instruments' numbers; a fix sweeps its class; two general review passes, then class sweeps and
instruments; a review's scope is the neighbourhood; a gate is measured on the thing it names and a pin watched
to fail; records short.

**Trimmed.** `CLAUDE.md`, `REMINDER.md`, `FORK.md` §11 and the memory files no longer restate §61–§64 (the same
facts stood in five places); §60–§64's repeated framing paragraphs cut, every item kept. `tools/geometry.py`'s
stereo, budget, frame-wall and fid rules retired (§64.5: no caller in the repo run, drifted from `Geometry.kt`,
the runtime's copy is the gate) — `lint.py --selftest` reports 6 of 11 rules covered and names the rest;
`README.md`'s claim of a 1:1 pairing corrected. `v2-badrec` step 4 now draws through a table its own cache
writes, so it measures what its comment claims (it drew through `table4`, unwritten there, and was refused with
reason 5, CRC unchanged). Gates run: lint 0 · the fork's `run_vectors.py`, `run_self_test.py`,
`test_damage_ext.py` green · `ConformanceVectorTest` and `GeometryTest` green with the cache off · every other
vector byte-identical after the refill. The rest of the battery not re-run (no Kotlin behaviour changed).
Nothing flashed, nothing staged; both trees uncommitted for Adam's word.

**The fuzz re-run (the same evening, Adam's ask; the mutation sweep deferred to `REMINDER.md` item 4 — ~2 h).**
Fresh seeds, both sets larger than §64's: **clean, 60 vectors × 30 steps (seed 20260916): the C and the simulator
agree on every step, both lenses, both forms.** Corrupted, 60 × 25 (seed 20260917, one message in eight): one
vector disagrees, `fuzz-20260922` from step 8 — isolated to its mode-3 message alone (the mode-14 beside it changes
nothing). Decoded: the box 320,288 292×36, fid 3, a `78 9c` header intact at byte 7, the deflate stream ending
cleanly, the RLE decoding to exactly the box's 10,512 nibbles, and only the adler trailer wrong (`c7b73737` against
`db1d3744`) — the one KNOWN false positive `fuzz_vectors.py` states: the C writes the whole box and refuses with
reason 13; the simulator's `java.util.zip.Inflater` cannot return the last chunk together with the error, so its
box is short by that chunk. Same return code and refusal record on both sides. **No new finding.** A first read of
the step mistook bytes 5–6 (the fid) for the zlib header and called it a header failure; the layout
`[3][box 4][fid 2][zlib]` is `zlib_glue.c`'s own comment. Proposed, not done: a raw `Inflater(nowrap)` past the
2-byte header with the simulator checking the adler itself would make the model write that last chunk as the
firmware does and retire the false positive — a simulator change, so the 26 vectors, both fuzz sets and
`--selfcheck` gate it.

**The worn-day read on the Phase 1 build (§56's precondition for the flash), 2026-09-16 13:05, from the phone's
journal (`journal_report.py --since 2026-09-15`, 5,063 acked flushes).** APK **0.49** still runs (every `build` note);
0.55 staged this evening (`~/.damage/damage-wm.apk`), not installed. **Worn 09-15 13:16–23:29, 10.2 h, 99 → 19 %,
7.8 %/h** (7.4 baseline); the link on 15/1 all day bar one slow-set episode at 18:00 recovered in 51 s; transfer
2.0 ms median / 5.3 p90 (2,996 presents); heap flat — arena 27 145 → 144 KiB, arena 20 75 → 71, arena 13 172 KiB with
the atlas and scratch resident at first light, 386 KiB with no atlas at the last read; no hold-back fault; flags
`0x8001` in force; the atlas kept across 12 of 17 session starts. Two flushes not ok in 37 h: a `DeadObjectException`
at 04:06 on the flash night (APK side) and the 08:00 RIGHT supervision timeout below. **First measurement of what
the arm drops are (§42.2, §50.6; open since 2.2.2): REBOOTS.** F1.2's uptime read 12–14 s at the reconnect after
each — 09-15 12:54 (§59, worn) and on 09-16 00:45, 06:20, 08:00, 09:43, 11:26, each after a supervision timeout on an
arm, none of the five while worn: the three daytime ones came 5–7 min after the glasses went back into the case
(wear windows 07:42–07:55, 09:27–09:36, 11:10–11:19 from the battery stretches), and the uptime at the reboot was
≈100–105 min in each (the previous reading plus the phone time since). LEFT-only timeouts at 00:44, 05:28 and
07:08 have no reset note because only RIGHT's uptime is read, so LEFT's reboots are not counted. Grade M for
"reboot"; the cause stays U — candidates, unranked: the case's charger power-cycling after a charge handshake;
a stock in-case restart; a stock watchdog; a lease held while the panel is off (the fork's path, but §42.2's drops
predate the fork on a5d1c31); the radio controller resetting; a wear-sensor edge the phone answers with a
disconnect the glasses reboot on. Not Phase 2's work (Adam, §50.9), but the post-flash soak reads the same
pattern against this baseline, since the candidate changes the link profile and the panel-off path.
**Flash prep, offline gates re-run tonight (`FORK.md` §7 steps 1–5):** `research/verify_cfw.py` all pass (the
Thumb-bit audit running again since §64); the fork's `tools/verify.py` all pass — pin `48172b62…`, the image on disk
hashed to it, the local clang reproducing the patch set, 21 interworking branches all Thumb, 369 KB below the OTA
flag, 32 sites listed (§63.2 item 4's `0x00473D80` beside `0x00473CE4`, both in `FUN_00473C44` with the two
`display_copy_hook` calls — the display task's event loop, not a boot path); host vectors 26/26, the self-test form
20, `test_damage_ext.py` 76; `ConformanceVectorTest` green. Rollback images on disk: `fws/2.2.6.10-cfw-c5e4f8b7/`
(the running Phase 1 build, with its logs and manifest), `fws/2.2.6.10-cfw-d4054ab1/` (a5d1c31, first light) and stock
`fws/2.2.6.10/`. Lenses (public addresses, from the Phase 1 logs): LEFT `D8:AE:E7:C1:FA:4D`, RIGHT
`E4:87:77:65:CD:50`. Left for the flash day: APK 0.55 installed (Adam), the standby stopped and the phone's
Bluetooth off, the dry-run staircase per lens, his go per write.

**Phase 2 FLASHED — 2026-09-16 13:19 (LEFT) and 13:24 (RIGHT).** Adam installed APK 0.55 and, leaving for work,
gave his word for both lenses in advance; the phone's Bluetooth was off from 13:07 (the journal's keeper retrying
"bluetooth is off"), the `damage` standby stopped for the writes. The staircase per lens first, nothing written
(discovery ok · authentication ok · FILE_CHECK acked, begin ack 0 SUCCESS, stopped before the data blocks), then
the writes: **LEFT 13:19:22–13:22:34, 164 s; RIGHT 13:24:13–13:27:28, 166 s** — six components each, 4,356,003 B,
zero block resends, every END verify status 8 (UPDATING), exit 0; the same shape as Phase 1 and 08-30. Archived
with the staircase and flash logs, the patch manifest, the hashes and a README in **`fws/2.2.6.10-cfw-48172b62/`**;
**the rollback is Phase 1's `fws/2.2.6.10-cfw-c5e4f8b7/`**, a5d1c31's `…-d4054ab1/` and stock behind it. The
standby restarted 13:28; it declined to claim (the APK's service answers its probes; the arms were not advertising to
the adapter). **First light waits on the phone's Bluetooth** — the first session shows as `build: apk 0.55` and the
DamageCaps line, to be read through the phone's journal over the tailnet; then the v2 vectors through
`glassdrive.py … selftest:`, `probe:telemetry=read` (fields 23–26, the cache size), the 2M link note, the partial
refresh priced, the in-case reboots against the §65 baseline, the §62.7 panel-retention check.

**First light on Phase 2 — 2026-09-16 13:32:09, the phone driving (APK 0.55), the glasses on Adam's face.**
`build: apk 0.55` → `glass DamageCaps contract 2 features 0x7f`; op 5: `cache size: asked 160 KiB, status 0, 160 KiB
this session` (arena 13 548 → 386 KiB, the allocation exactly; 226 KiB once the shadow is up — the model's numbers);
`armed bit 2 — flags in force 0x4 (RIGHT answered; LEFT took the same write)`; **the link on LE 2M on both arms**
(`the build offers LE 2M (DamageCaps bit 6): 2M requested` → `LEFT PHY after the link request: 2M/2M`, RIGHT the
same — the §58 feature-bit edit measured on this pair, which advertised no 2M before), the interval still 15 ms /
latency 1 (the 7.5 ms fast profile not in force at the start; the hour's `link` notes to say whether the glasses'
own 60 s request brings it). The v2 atlas: 8 fonts and 10 icons, 104,625 B in 34 chunks of 3,069 B, **uploaded in
13 s** (≈8 KB/s — the phone's one-packet-per-event cadence still bounds it, not the PHY), read back and live
(`cacheGen` 37, `cacheSize` 163,840). **Measured on the first 830 flushes (M, small n):** ack < 500 B 59 ms median
(n=772; 65–72 on 1M), **3–6 KB 279 ms (n=37; 508–667 on 1M)**; no failed flush; phone CPU per flush 11 ms median
(23 on Phase 1). The refusal record every telemetry read now carries — `refMode=120 (0x78) refReason=8 refSeq=0`
— is the sacrificial warmup (`Shell.startLocked` sends `splashFrame()` as the first image message; the CFW records
a message with no handler before handing it to the stock loader): expected on every session, harmless to the atlas
gate (not a mode-19 refusal). **The ritual's step 10 from beardos over the tailnet:** `probe:flags=0x8000` then
`0x8001` — `wantedFlags` is per process and the 0.55 install started one, so nothing had asked — answered
`flags=0x8005` (PROBE + DRAW2 + PRESENTED; the transport keeps DRAW2 in the wire arg). `glassdrive.py` printed "the
link to the phone ended before the steps were done" for each although the phone's log shows every probe received
and answered — the replica closes after the answer and the harness now reads that as a failure (§64.4's rule);
a harness item, noted. **The telemetry's `path=1` at 13:35:40: the JBD4010 partial refresh has run on glass** (F1.7);
`present` records began with PRESENTED; the path split and its µs follow from thirty of them.
**A harness defect from §64.4, fixed at first light:** `glassdrive.py`'s reader sets `stop` in its `finally`, which
runs on the reader's own cancellation too, and the "link ended" check came after `rt.cancel()` — so every run that
completed its steps printed "the link to the phone ended before the steps were done" and exited 1 (the probes of
13:35 had all been received and answered, per the phone's log). `ended_early` is read before the cancel now; a
probe run exits 0 over the tailnet (the phone on cellular, 60 ms). The self-test on glass (ritual step 9) waits for
a quiet window from Adam: a vector's live cache writes drop the shell's atlas for the session (§61) and nothing
presents while a step runs.
**T2's first read — the first 190 presents, 13:35–13:41, Adam using the glasses (M).** Path 1 (the JBD4010 partial)
n=162: transfer 2,787 µs median / 8,917 p90 / 21,480 max; path 0 (full) n=28: 4,414 / 8,434 / 8,540. 85 % of presents
took the partial path. Joining hinted row counts (`submit`'s `hint` y0..y1) to the transfers by order — a rough join,
n=58 — **transfer ≈ 1.6 ms + 66 µs per row**, so the partial beats the full path below ≈40 rows and costs it 2–5× on a
200-row band (the 21 ms max was a 209-row WINDOW hint; the §60 host model said 100 µs/row + 300 µs). `hintMaxRows`
(240) is therefore too high by ~6×; the measured break-even is the number to set it to — Adam's call (a Damage
constant, no firmware change). Worker medians: 6.6 ms on hinted (WINDOW-sized) frames, 3.1 on full (small MAIN
deltas); copy 0.55–0.63 ms. **The ack curve on LE 2M (n=270 flushes, no failure):** < 500 B 71 ms · 0.5–1.5 KB 98 ·
1.5–3 KB 193 · 3–6 KB 276 (1M, §33/§35: 72–77 · 203–275 · 329–358 · 543–667) — the KB term about halved, the floor
unchanged. **The connection interval stays 15 ms / latency 1**: no `connection parameters` change after 13:32, so
the fork's 7.5 ms fast-profile edit is not in force on this phone — the phone's own request wins (Android's high
priority is 11.25–15 ms); upstream's ~41 KiB/s was measured on its own host. The link estimator flips fast/slow
(33 → 101 → 81 ms/KB) between readings — noisy at this n. The refusal record unchanged (the splash). Still owed for
T2: the self-test on glass, the cacheMiss breakdown at a day's n (`proof`/`planes` at zero is the exit), the
page turn priced (Reader staging not built), the in-case reboots against the §65 baseline, the §62.7 retention check.
**Adam's on-glass verdict, 2026-09-16 ~14:10, after ~40 minutes of use at work:** "It all looks good to me. Large images
and such seem significantly faster. I've noticed no problems." — the first verdict on Phase 2; the checklist he was
given (lens disagreement, stale rows, glyphs, ghosting, a freeze, a blank lens, `LINK SLOW` / `atlas full`) turned
up nothing. `hintMaxRows` 240 → 40 on his word (the measured break-even); APK 0.56 building.
**`hintMaxRows` 240 → 40 (Adam's word, 14:0x; `Compositor.kt`) and APK 0.56.** The full battery after the change,
detached from the session: core 591 · desktop 15 · `--selfcheck` ×3, 463 checks, the contract-2 pass emitting
17 / 18 / 19 partial transfers at the new cap (the walk's hinted bands are under 40 rows, so the gate's "at least one
partial" still holds) · `--snapshot` 57 renders (a hint cap changes the refresh path, not a pixel) · epub 380/404
images · music · games · feed · lint 0 · `:phone:assembleDebug` and `stageApk` in their own invocations — **0.56
staged 14:12**, Adam's to install (the service restarts, ~30 s blank, a 13 s atlas re-upload).
**The on-glass self-test of Phase 2 (ritual step 9), 15:09–15:45, through the phone over the tailnet, Adam using the
glasses.** First run: 13 of 20 vectors matched every step; 7 exited 1. Read to the byte, three shapes, none of them the
firmware's drawing: (1) **`v2-badrec` steps 2–4 — the vector's fault.** Its short record was DRAWN on the glass where the
host and the simulator refuse it: a v2 record has no length field, the decoder reads tokens until the pixel count is
met, and the bytes after the record are zero on the host (`"start": "zero"`) but the shell's atlas on the glass's live
cache. The records are written padded to their 4-byte boundary with explicit zeros now (the C's expectations unchanged
byte for byte, so the host was already reading zeros) — **on the glass, all steps match.** (2) **Two vectors "never
began" — the harness.** `end` leaves the step count standing and `begin` zeroes it; the harness read once, 0.6 s after
the begin, and under a working shell (59 flushes on the same lane in the window, 2–4 in the quiet re-runs that passed)
saw the previous vector's count. It polls for the zero now, bounded like its step loop (widened to 12 reads). (3) **Four
vectors "refused one" cache write — the harness.** It expected every live write it SENT to move the generation; three of
the four carry a deliberately refused write (rc −1 in the C's expectation), which moves nothing. Each write's bump is
now attributed to that write, polled, against the C's expectation. Re-run: `edges`, `reach`, `refusals` match every
step. **`v2-order`'s one remaining disagreement, named exactly: its step 8 sends a one-byte mode-19 message (no
entries), which the C and the simulator accept and count as a generation bump (`damage_op_cache_write` bumps after an
empty loop); on the glass the generation never moves and no refusal is recorded** — the phone queued it raw on the image
lane (`ImgWork.Raw`, no size check; the log shows it sent), the worker and the dispatcher take one byte, so it was
dropped between the lane's framing and the firmware's handler (the stock reassembly's minimum is the candidate; cause
U; grade M for the drop, seen twice). No real traffic sends an empty write. **Verdict: 20 vectors run on the glass,
19 match the simulator step for step, the twentieth differs on one empty-message corner that is recorded, not
hidden.** Every deliberately-refused self-test step also raised a `mirror/decode` fault on the phone (28 in the run) — the
mirror refusing what the vector meant it to; loud in the journal, harmless.

## 66. Reader's page staging — the design pass, T2's day read, the build (2026-09-16, evening)

Context for the reader: a personal device, the published patch method, display-rendering work. Adam's word on the
design pass's seven decisions: all as recommended. No firmware change; `FIRMWARE.md` §4 is unchanged.

**T2's day read (13:32–15:59, APK 0.55; M).** Reader notches (n=100, 14:01–14:04): first flush 691 B median /
7.2 KB p90, wait 231 / 775 ms — the strip still goes as pixels when Reader's faces are out of the atlas. The atlas
since 13:32: 262 chunks, 767 KB, 71 s of acks, 5 repacks, 14 deferred, 16 "stays pixels" (READER 17 among them) —
the 160 KiB cache does not hold the day's faces on the v2 224-glyph tables (a face ≈ 2.3× its v1 size). cacheMiss:
no-draws 639 · no-records 245 · growing 21 · proof 17 · planes 0. Presents: hinted 2.8 ms median / 13.0 p90 (n=957)
against full 3.4 / 9.9 (n=573) — the 240-row cap in 0.55 (0.56 not installed by 15:59). Battery 100 → 80 % in 2.5 h
worn, 8.1 %/h (n=1). No reboot since 13:32 (the five today all before the flash, in the case). The link estimator
flipped SLOW at 14:02 (75 ms/KB, floor 101 — the wheel on 2 frames) while the link sat at 15/1 on 2M all day: a
quiet-pass item. Arena 13 76 KiB free at 15:44, mid-self-test (its 150 KiB scratch). The 0.49 sessions that "kept" the
atlas across the morning's reboots are §59's defect, fixed in 0.50.

**The design (Adam's decisions).** (1) Strips, not pages: one notch's lines as one v2 image record, a notch = the
band's copy + a clip pair + one mode-17 pair + a clip reset (a two-page record would decode 460k pixels per notch on
the glass and re-stage 12–16 KB per page). (2) A 32 KiB reserve at the top of the cache (`CfwModes.STAGE_RESERVE`),
taken from the atlas's share (128 KiB now); the repack churn to be read against today's 767 KB / 2.5 h. (3) Behind
Global `Cached text`, with its own Global row `Page staging` (default on). (4) Records dropped at every session start,
not carried. (5) The proof by a cache-write ledger on telemetry field 17; the atlas check reads the same ledger. (6)
`DocView.contentKey` (Reader's `Loaded`). (7) 0.56 to install; the evening read after the self-test's scratch is
freed. Modeled from the 1× renders: a five-line strip 4.5–7.5 KB, a 13-line page 7.2–16 KB; a staged notch's first
flush ≈ 100–200 B (the under-500 B band, 61–71 ms median today) from 691 B / 231 ms; the record traffic 12–20 KB per
page read, in 3 KB writes off the gesture path.

**The envelope (`FORK.md` §3.8), answered before the code — the protocol's first use.** (a) Every record goes at a
session start, a lapse, a reset, cached text off, a live-set change, Silent Mode, the row off, a relayout or another
document; the reserve lies outside the atlas's capacity, so a repack never reaches it; a height switch keeps them
(strips are keyed by line). (b) A write's wait is its FlushDone — ok, not ok, or the session's sweep; a failed write
goes again and a reading that does not answer is asked again on the next idle pump, both bounded by
`Shell.STAGE_FAILURES_MAX` = 3, then staging is off for the session with a note; an unproven record is never drawn.
(c) A record is keyed on the layout object and its lines, on the glasses by the ledger's count and a per-clear epoch;
placements are rebuilt before every assemble, never carried across frames. (d) All on the loop; both write lanes hold
while a reading is on its way (the reading re-asks on the pacing tick; a session end fails it); LEFT cannot report —
the atlas's accepted blindness. (e) One read of the link state per pump. (f) The v1 path stages nothing; the atlas
check and the stage check read one ledger (a shortfall with atlas chunks in it switches cached text off — the §59
failure caught by count); both lenses through the pair forms; every DocView gets it through the kit, Reader alone
supplies a key. The ledger asks a reading one short again before calling it a shortfall (`CacheLedger.SHORT_READS_MAX`
= 3): the ack precedes the decode, so the last write's bump can lag the settings task's answer.

**Built (Damage only):** `shell/Staging.kt` (the key, the record, the ring, the registry, the ledger); `Shell`'s
page-staging section — the idle-pump step after the atlas's, the strip painted through the recorder's relay with
nothing recorded, the writes in 3,064 B messages, the proof reads, the verdicts, the clears, the placements,
`paintDocSlice` blitting a proven record's lines; `Compositor.emitStaged` and `placements` (tried before the cached
path, no fid); `Transport.telemetry()` (op 1); `LinkState.atlasCapacity` less the reserve, and the read-back expecting
the glasses' cache to be the atlas plus the reserve; `ShellSettings.pageStaging` and the Global row; the journal's
`staged` field and the `stage` note kind; `journal_report.py`'s page-staging line; `DocView.contentKey`; the oracle
walk's document keyed, so the contract-2 walk notches through staged draws; the self-check's contract-2 pass gated on a
Reader notch that shipped a staged draw; APK 0.57.

**Gates (`StagingTest`, 9 — each watched against the row off, where the draws are not there):** a notch with a staged
strip ships the copy, a clip pair, one mode-17 pair and the reset, no pixel delta and no text draw over the band, its
first flush under 200 B, belief = glass, the strip behind too; the row off ships as before; every clear (cached text
off, another layout, the row off, a session boundary) empties the registry and staging resumes; a write the glasses
refused (its offset rewritten past the cache — acked, never decoded) is found by the count, never drawn, and three
shortfalls switch staging off with the atlas untouched; a write the lane refuses goes again twice, then off; the
atlas's writes stay below the reserve and the records land in it, 4-byte aligned; the ring, the ledger and the key
as pure tests. **One self-review pass of the diff before the battery fixed three things:** the write-failure
counter resets on a success and shortfalls count per session (two counters, both capped at 3); a strip taller than a
record (2,048 rows) is never staged; and a planned rect a placement covers only in part now ships its covered part
and the rest as pixels in the same pass (`Compositor.emitDelta`) — returned as done, the remainder was left for the
planner to hand back inside the same bounding rect. The depth-0 pin (`StagingTest`, 10 now) is the observable at
depth 0, not a reproduction of the self-check stall below. **Battery on the final code:** core 601 (three full runs: two clean, then the known Feed rate miss `deepLinksResolveEveryForm` in the chained run and in the rerun alone — measured 8 of 10 when run by itself on the tree BEFORE and AFTER this build, a window-level test that never reaches the shell: pre-existing, worse alone than in the suite's ~18 %) · desktop 15 · `--selfcheck` **16 of 16** on the final binary (a rate: one run on the pre-fix binary failed at `cache-book-depth-0` — the 15 s settle bound and one refused flush — while the core suite loaded the machine; that log was not kept, the cause is unread; the §54.5 settle-under-load class is the nearest) · `--snapshot` 57 · epub 380/404 · music · games · feed · lint 0 · APK **0.57 staged 17:55**.

**Not built:** carrying records across a rebuild; multi-strip exposures under acceleration (what is staged draws,
the rest is pixels); Feed's and Torrents' documents (no key until their verdict sessions); list staging (Phase 4); a
pin for the lapse's clear (one call beside the atlas's; `AtlasCarryTest`'s clocked rig is the place); the atlas's
glyph-subset packing (the churn above). **Instruments:** no patch source changed — the fuzz (60 × 30 clean, §65) and
the mutation sweep (39 of 106, §64.1) stand; the vectors are untouched. **Nothing flashed. The on-glass number is T2's
next read:** the WAIT column of Reader's notches on 0.57 against today's 231 / 775 ms, and the `stage` notes.

### 66.1 The first read on glass, and the two fixes it asked for (2026-09-16, 19:10–19:13, APK 0.57; then 0.58)

**Measured (window notches with a copy since the book opened, n=192):** a staged notch — the copy, a clip pair, one
mode-17 record, the reset — **12 B first flush, ack 79 / 83 ms, wait 98 / 131 ms (median / p90, n=4)**; a notch whose
strip went as pixels 2.7 KB median / 12 KB max, ack 307 / 1,240, wait 308 / 1,459 (n=16); a notch whose strip went as
text draws 54 B, ack 84 / 137, wait 100 / 159 (n=172). So staging wins 10× over pixels and about nothing over text
draws: its case is exactly the notch the atlas cannot serve — and this session had them, because Reader's 17 px face
was not live for the first minute (the 128 KiB atlas held 8 faces and 13 icons at start, appended Reader's face at
19:11:02 and repacked for its bold at 19:12:25; 195 KB of atlas traffic in three minutes). No failed flush, no
refusal on the glasses, belief = glass; the transfer timings are absent (PRESENTED was not armed in that process;
armed 21:06 as `0x8005`, to be armed again after the next install).

**Two defects, both mine, read from the write/ack/reading timeline:** (1) **the ledger was too impatient** — a
write's generation bump landed up to about a second after its ack (the ack precedes the decode; the worker's queue
is behind the frames), my three re-readings came 40 ms apart, called a shortfall after 90 ms, dropped a record
that had landed, re-staged it (28 writes, 71 KB, for four staged notches) and after three of those switched staging
off at 19:10:55; every "missing" bump showed in a later reading. One reading also showed an extra bump (+1 at
19:10:45) that no write of ours accounts for — the transport re-sends no image message; cause unread (U).
(2) **The strips are two to four times the model:** 12–17 KB for five lines of text, 34 KB for an image strip, against
the 4.5–7.5 KB modeled from the 1× renders; the 32 KiB reserve held one strip and the image strip stayed pixels.

**Fixed (Adam's word, "do your recommendations"):** a short reading sent inside `CacheLedger.SETTLE_MS` (2 s) of the
last cache-write ack is `Pending` and counts for nothing; a shortfall needs two settled short readings, paced
`REREAD_PACE_MS` (500 ms) apart — a pace, not a bound: nothing is dropped inside it; an extra bump re-bases the count
and keeps the acked records (the transport's writer tag catches another writer). `STAGE_RESERVE` 32 → **64 KiB**
(the atlas 96 KiB). PRESENTED armed on the 0.57 process. Pins updated (`StagingTest` 10: the ledger's pending window,
the 96 KiB layout). **Battery on the fixes:** core 601 clean · desktop 15 · `--selfcheck` 3 of 3 · 57 renders · epub 380/404 ·
music · games · feed · lint 0 · **APK 0.58 staged 21:20**; the tree uncommitted for Adam's word. Not built: the glyph-subset packing that the atlas churn now asks for twice
over (Reader's faces evicted within three minutes; the reserve took 32 KiB more from it).

**21:54, the same evening — the 0.57 ledger took cached text down.** Adam's status bar read `atlas refused`: at 19:51:02 the
atlas check's reading after a repack's re-upload came back one short (the lag), the 0.57 counter already held two lagged
readings from 19:12 and 19:18 (forty minutes apart, each a normal lag), and the third made a "shortfall" with atlas chunks
in its interval — `atlasDisable`, cached text off for the session, every notch pixels from 19:51 on. Nothing was
refused on the glasses. **Changed (APK 0.59): a shortfall costs staging only, never the atlas** — a refused atlas chunk
is what the read-back's own refusal record names (fields 23–25, refMode 19), and until the decode lag is understood the
count must not be able to take the fonts down. Remedy on a running 0.57: Global → `Cached text` off then on. Battery on 0.59: core 601 clean · desktop 15 · `--selfcheck` 3 of 3 · 57 renders · epub
380/404 · music · games · feed · lint 0 · **APK 0.59 staged 22:06**; the tree uncommitted for Adam's word.

### 66.2 Adam's ruling on the status cell (2026-09-16, night): errors are notices, never a status-bar line — the next step

**The finding (read from the code after Adam saw `atlas refused` sitting in the cell all evening):** the 132 px status
cell paints one string — the status word, a dot, the input echo — and fits it with a prefix and a triangle mark
(`Chrome.drawCellFit`), so a long error eats the cell and the echo after it is never drawn again: a truncation, and
a line with no dismiss. Nineteen `Shell.setStatus` sites: six are states with an exit that resets to `ok` (lease lost,
link slow, diverge, atlas full, halted, silent); the rest are events with no exit — `ERROR <exception>`, `SUBMIT …`,
`ASSEMBLE …`, `flush failed`, `PANIC …`, `atlas refused`, `atlas off`, a transport fault as `<what>!` — and stay for the
session. Seven sites already raise an internal notice beside the word; the atlas, flush, window-paint, submit,
assemble and transport-fault sites do not.

**Adam's ruling:** "Errors should come up as a notification, not a truncated status bar line that hides inputs and
can't be cleared/dismissed." **The plan (his go pending; the next coding step):** (1) the status cell carries only a
fixed vocabulary of STATES that fit beside the echo and clear when the condition ends — `ok`, `silent`, `rebuilding`,
`link slow`, `no lease`, `halted` — nothing dynamic, so the fit path never runs and the echo never disappears; (2) every
EVENT becomes an internal notice (`notifyInternal`) on a thread named for its class (`atlas`, `flush`, `window`,
`transport`), the serious ones urgent (the phone hears them, `DESIGN.md` §9.3), a streak updating one box; (3) the
DIVERGE flood guard stays as the coalescing thread, not a sticky count; (4) one pin per class (a fault of each kind →
a notice with the full text, the cell keeps the echo, a tap clears it); `Review47Test` (LINK SLOW), `DivergenceTest`
(DIVERGE x4), `desktop/Main.kt`'s status line, `DESIGN.md` §4.4 and `DAILY.md`'s two status words move with it. A
class sweep across all nineteen sites, then the battery and APK 0.60.

## 67. Upstream's 256 KiB texture cache, read against our base (2026-09-19)

Context for the reader: a personal device, the published patch method, display-rendering work. Read-only: upstream
g2flash and FaceClaw fetched (`306e42e`; 0.7.1, `8ceecb6`), the pinned checkouts unmoved. Adam's ask: is the larger
cache useful to us. No code, nothing flashed.

**What it is — g2flash `f017fab` (2026-09-17, the 2.2.9.22 base, caps `Faceclaw/13`):** the cache 64 → 256 KiB, moved
from heap 13 to the stock malloc's arena (our arena 20, 460,800 B; upstream's overlay labels 13 "LVGL", 20 "EvenHub");
offsets and font-table entries u32; modes 12/13/14 retired for 18 write / 19 image / 20 string, with 16 = the light
sensor and 17 = the ring battery — **the numbers collide with our modes 16–24** (D8 makes it moot; upstream's
`zlib_glue.c` header is the mode contract for the pinned a5d1c31 only). Still 96-entry tables, u8 dims, flat draws.

**Against ours:** nothing to port on the wire — `off4` already reaches 256 KiB and op 5's 64..160 is the heap budget
(§57 item 5). The arena move does not fit: arena 20 has 75 → 71 KiB free with a session up (M; how upstream finds
256 KiB there on 2.2.9 is U). Arena 13 has 226 KiB free in daily use at 160 + the shadow (M, §65) → at 256 ≈ 130 free,
≈ 82 with the save-under pool full (modeled); the self-test's 150 KiB scratch then needs a session that asks op 5 for
≤ 160 (it drops the atlas anyway). The demand is measured (§66, §66.1): a 104.6 KB start atlas against a 96 KiB share,
767 KB re-uploaded in 2.5 h at 160, strips of 12–34 KB; Phase 4's staging is where the size becomes the budget.

**A claim withdrawn:** §54.8's "the carrier's two 165,888 B buffers live in arena 13" (I) does not survive §65's first
light — arena 13 read 548 KiB free after the carrier CREATE (op 5 needs the lease, which follows CREATE): 272 KiB in
use, under the pair's 324. Location U (both in arena 20 · one in each · never allocated on the CFW path · smaller than
assumed · outside the three arenas · freed at the lease); fields 7–9 read before CREATE, after it and after the first
frame separate them. `CLAIMS.md` regraded.

**Into the plan (Adam's word):** (1) the glyph-subset packing first — phone-only, already queued, the same churn, no
flash; (2) op 5's cap → 256 KiB plus a largest-allocatable-block figure per arena in telemetry (upstream `64bc243`'s
TLSF measure: fields 7–9 report total free, and the cache must be contiguous), folded into Phase 3's candidate with
arena 13 re-budgeted there — a flash of its own only if 0.59's read shows staging starved; (3) the three-point heap
read before that budget is committed. Unread upstream since §58: a dedicated message SID in place of the image lane, a
compression context kept across messages, range ACKs.

## 68. Upstream's private message transport, priced on our own captures (2026-09-19)

Context for the reader: a personal device, the published patch method, display-rendering work. Read-only: upstream's
source (g2flash `0815f49` → `dc453a2`) and our three 2026-09-14 captures through `research/flushdecomp.py` (1,536
single-fragment image messages; a5d1c31-era v1 shapes; the phone's journal was unreachable, so nothing here is
Phase 2 traffic). Adam's word on the recommendations at the end. No code beyond the script, nothing flashed.

**What it is:** SID `0xF0`, hooked at the ATT write callback ahead of the stock packet reassembly (one site, plus three
on the inter-lens delivery); a byte stream of `[flags][len16][crc16][body]` records up to 65,535 B, free of packet
boundaries; the receiving lens forwards each packet to the other over the bridge, both run the handler inline, and
each sends an ACK or NACK **after** the decode and draw (the other lens's returns over the bridge; an ACK repeats the
three before it); one zlib context kept across messages (`Z_SYNC_FLUSH` per record, a NACK or a reconnect resets it).
FaceClaw keeps a blank text container for input and **allocates no EvenHub image container** — where its 256 KiB of
"EvenHub heap" comes from, and the best lead on §67's open question (our carrier's two buffers in arena 20: I).

**The floor — no gain (M, the bound):** a one-packet flush goes queue → ack in 40–42 ms median / 58–68 p90 at HCI
level (n=715); the journal's 71–77 ms for the same band puts ~30 ms in the phone's stack; the waits for LEFT's and
RIGHT's connection events at 15 ms / latency 1 are ~22 ms (modeled); ≲ 20 ms is left for everything on the glasses.
Upstream's ack includes the decode and the other lens's return, so it arrives later than ours. Time to the panel
(inline against our deferred path) is U: `present` records against the acks in the journal price it.

**A kept compression context — a real gain, and it does not need the SID (M on 09-14 bytes):** mode-8 flushes to 57 %
of sent (a 4 KiB window 72 %, 1 KiB 88 %; per-message deflate with a fresh context only 89 %): median 108 → 38 B, p75
533 → 182, p90 1,194 → 680; one-packet flushes 700 → 928 of 1,228. On Phase 2's curve (modeled): nothing at the
median, 20–30 ms at p75–p90, ~80 ms on a 3.5 KB flush. Cost: ~40 KiB of arena 13 per lens for the 32 KiB window, and
state that crosses messages — a §3.8 envelope of its own.

**Cache writes go uncompressed — the larger finding (M):** mode 12 was 61 % of all image-lane bytes (820 KB of
1.35 MB); plain per-message deflate takes it to 57 %, a kept context adds nothing. On contract 2 that is mode 19: the
atlas churn and the 12–34 KB staging strips (§66.1's strips at 2–4× the model are raw RLE against a model that
assumed deflate: I). One deflated form of the cache write in the fork plus the encoder; no transport change.

**Ruled (Adam, as recommended):** (1) a deflated cache write joins Phase 3's candidate beside §67's cap; (2) the kept
context is re-measured on Phase 2 traffic (the script, a fresh capture) before any design pass; (3) the SID transport
is parked until Phase 4 — its hooks sit on every received packet, the flasher's included, its sites are 2.2.9.22's,
and it means a rebuilt `CfwTransportBase`, simulator and vectors; what it would buy is acks after processing from
BOTH lenses (LEFT no longer blind, no settle window) and ~324 KiB of heap (I), which is Phase 4's inter-lens report.

## 69. The status cell as states, every event a notice — built (2026-09-20 → 21)

Context for the reader: a personal device, the published patch method, display-rendering work. §66.2's ruling built
under `FORK.md` §3.8: the envelope and seven decisions put to Adam first (all as recommended), one more after the real
rasterizer's numbers (the words). Damage only; no firmware change, nothing flashed.

**The design.** The cell's word is DERIVED on every pump from the pump's one link-state snapshot (`shell/Status.kt`,
`ShellState.of`), the first that holds: `no link · silent · rebuild · no lease · halted · fault · link slow · ok`.
There is no status string: the nineteen `setStatus` sites and the seven `if (statusText == "X") setStatus("ok")` exits
are gone (that class had already cost §64 its `atlasLeaseBack` fix). Every event goes through one loop-only door,
`Shell.raiseFault(class, text, urgent)`, over `FaultEpisodes`: one notice per class per episode, a repeat updating the
one box's count at ×2, ×4, ×8 …, the phone rung once per episode, a dismissal muting the episode, an episode closing
after a quiet minute (`faultQuietMs`, a pacing knob), all of it cleared at every session start. The notice is POSTED,
never painted from a catch block; a fault notice ignores `Notify · Damage`; `fault` in the cell covers a notice that
cannot be shown. Urgent: loop, pump and window-paint exceptions, assemble, submit, the transport's `holdback`,
`capability` and `stall`, and what already was (lease, the diag flags, halt, resync, mirror).

**The envelope's answers that changed code:** (a) nothing to clear for the word; episodes cleared at the start block
beside `silentNoticeShown`; (c) episodes keyed on the class, never the text; (d) the table is loop-only and
`raiseFault` cannot throw out of the loop's catch blocks; (e) the word reads the pump's `st`, not a second snapshot;
(f) the divergence guard stays its own episode rule on the `mirror` thread (ruling 3), `DivergenceTest`'s sticky
`DIVERGE x4` is now the cell's `fault` while the two disagree.

**Three things the battery found, all in the design's blind spot — what a notice's own paint does:**
1. **A refused image never raises a box.** The first full core run put seven failed flushes where §36 allows three:
   each refusal's notice painted, and the paint was refused. A refusal (`ImgResCmd`, the `imgres` fault) is journal
   only; the streak's sleep is said once. So is a fault of a session that is ending (link down, not started, a
   rebuild asked for): the word says it, and the box would only wait in the queue as a stale one after every
   in-case reboot. A refused session rebuild, re-asked on a pacing equal to the episodes' quiet minute, is said once
   per session (the self-review's find: a dismissed box came back every minute).
2. **A pre-existing defect, found because a notice's hole is a mode-21 fill:** when the atlas check finds DRAW2 not
   armed on the glasses, only cached text went off — the compositor kept emitting v2 fills, per-lens draws and hints,
   every one refused after its ack (24 px of belief ≠ glass in `AtlasCarryTest.anAtlasTheGlassesRefused…`, reachable
   before today by any notice or menu in that state). Now `v2RefusedThisSession`: v1 shapes until the next session
   start, a journal note and one keyframe. Not built: rebuilding the session to re-arm instead — that changes what
   the reviewed atlas check promises ("off for the session") and is Adam's call.
3. **A full atlas is a journal note, not a box — a deviation from ruling 7, for Adam to confirm or reverse:** on
   today's cache it is an everyday condition (§66), the self-check reaches it in its cache pass, and a box for a
   latency condition would interrupt several times a day.

**The cell's width is MEASURED (`Chrome.statusCellWidth` → `Layout.statusW`, the clock cell's rule), and the words are
short because of it (M, the AWT rasterizer):** `rebuilding · double · release` made the cell 164 px in Clear Sans 16
(op cell 128 → 96, cutting `searching` and `reading pdf`) and left JetBrains Mono at 120 % no room on the bar. Adam's
choice: `rebuild · dbl · rel` → 140 px (op 120; every op word that fits today still fits), 184 px at the worst (Mono
20 px, op 76). The state draws at the left pad, the echo right-aligned, so the echo never moves; `DESIGN.md` §2.3's
table and §4.4, `GeometryTest`'s design-table pin and `design/render_shots.py` moved with it. Noted, not touched: the
op cell already cuts `pick a chapter`, `loading more` and longer at 128.

**Pins (each watched to fail under its own mutation of the new code):** `StatusCellTest` ×8 — the word's ranking and
independent exits; 1,000 repeats = 1 post, 9 updates, 1 ring; an urgent repeat of a quietly opened episode rings once;
a loop error = a notice with its whole text, the echo still painted, the fit path never run; 300 loop errors = one
box ending `(×256)`, nothing queued, one ring; a dismissed fault stays gone and returns after the quiet period; a
fault shows with `Notify · Damage` off and a courtesy notice does not; a same-instance restart clears the episodes.
Desktop `StatusCellFitTest`: the four locked faces × every chrome size the bar admits × every state × every echo —
ink inside the cell, the words clear of each other, the op cell above its floor.

**Battery on the final code (2026-09-21):** core 609 clean (two full uncached runs; the first, before items 1–2,
is where they were found) · desktop 16 · `--selfcheck` 3 of 3 on the final binary (3 of 3 on the one before it; 3 of 3
FAILED on the first, at the full-atlas box — item 3) · 57 renders, looked at · epub 380/404 · music · games · feed ·
lint 0 · the design renders regenerated · **APK 0.60 staged 06:05** (0.59 was never installed; 0.60 carries its fixes).

**Ruled (Adam, 2026-09-21, as recommended):** a full atlas stays a journal note (item 3); a lost DRAW2 drops the
session to v1 shapes as built (item 2) — no session rebuild.

**What 0.60 would have boxed, read from the phone's journal (M; 08-31 → 09-21, 2,622 `fault` notes, episodes counted
at the 60 s quiet rule):** `imgres` 2,310 faults — journal-only now, the right call; `control` 126 in 122 episodes, 121
of them `write characteristic gone` at an arm's link end and all but 4 before 09-09 (the link-down rule covers what
is left); `ack` 53 in 11 episodes on 5 days, none since Phase 2; `mirror/decode`, `flags`, `mirror/fid` only on days
of vector and probe work; `stall` 2. No class is chatty in daily use on the current build: none goes journal-only.

**Not built:** a notice history; per-class mute rows; state icons; the popover presentation (Phase 6a). **Instruments:** no patch source and no
wire encoder changed — the fuzz (60 × 30, §65) and the mutation sweep (39 of 106, §64.1) stand.

## 70. The glasses ran flat in the case; a low-battery notification planned (2026-09-21)

Context for the reader: a personal device, display-rendering work. Read-only: the phone's journal and log. Nothing
built, nothing flashed; the phone was on APK 0.57 throughout (0.60 staged, not installed).

**What happened (M, the journal).** In the case since 09-16, topped up every ~100 min (98–99 % → `charging` → 100 %)
until the last `charging` note at 09-20 20:24; three more in-case reboots (20:25, 22:08, 00:22); then from 09-21
01:00 the battery only fell — 99 → 1 % by 13:31, 7.8 %/h, the worn-day rate — with every minute tick transferred to a
lit panel (60 of 60 presents an hour) and the session up 13 h without a drop, against a reboot every ~100 min before.
Off at 13:38 (LEFT first; RIGHT still advertising 10 s later). Adam had put them on ~13:00, at about 7 %.

**Why the charging stopped (Adam, that evening): the case's own battery ran out** — he does not keep the case plugged
in, and a session that never sleeps had it feeding a lit panel for four and a half days. So the in-case reboots
every ~100 min (§65's baseline, cause U then) were the case's top-up cycle, and they stopped when it had nothing
left to give. Back on the charger at 23:32 the glasses climbed 1 % per ~34 s with the session up.

**Two gaps in Damage it showed:** nothing told him on the way from 15 % to 1 % (and `Notify · Damage` is off on his
phone, so even the link-down notice was filtered); and the shell keeps painting a lit panel with nobody wearing the
glasses, which made a stopped charge a full-rate drain — and, before that, emptied the case. **Adam's ruling: a phone notification when the glasses fall
below 20 % — designed in `DESIGN.md` §9.3, not built, one of the next steps with the next APK** (`REMINDER.md` item
10). The second gap is ruled too (Adam, the same evening): **a rest mode in the case** — the shell stops painting
and releases the lease on the CFW's not-worn event, the Silent-Mode mechanism under a new trigger, and wakes on
worn; designed in `DESIGN.md` §9.3 beside the notification, not built, the same APK (`REMINDER.md` item 10).

## 71. The phone's `/journal` ended the APK's process; the route streams now (2026-11-04)

Context for the reader: a personal device; Damage's own replica HTTP server on the phone and the PC. Damage only; no
firmware change, nothing flashed.

**What happened (M).** Two `GET /journal` fetches with no `tail`, the read `REMINDER.md`'s resume list gave, each
ended the phone's APK process (0.57). Its log restarted at 10:25:07 and 10:25:29, each a new session and an atlas
upload. curl got an empty reply both times; `/log` and a `tail=1000000` read answered normally. `ReplicaServer` read the
whole file with `Files.readAllBytes`. The journal is opened APPEND and never rotated (it has grown since August; a quiet
morning wrote ~1 MB in 3.4 h). `serve` caught `Exception` only, and on Android an Error that escapes any thread ends the
process. The empty reply puts the failure before the header, in the read; the full read worked on 09-21 (§69). Which
path ended the process (the heap limit, heap already taken, the system's low-memory kill) is U. Streaming removes the
allocation every one of them needs.

**The fix (APK 0.61 = 0.60 + this; `ReplicaServer.streamJournal`).** The route streams the bytes from the request's
start to the size it read at that moment, in 64 KiB chunks. Lines appended meanwhile wait for the next fetch. A file
that shrinks under the read ends the response short, and the reason is logged. `tail` = the whole lines that START
inside the last N bytes; before, a cut that fell exactly on a line start dropped that line. A tail past
`Int.MAX_VALUE` works (the old read's `toInt()` went negative). **The class, swept (`CLAUDE.md` protocol 3):**
- **(a) a whole-file read of a file that grows without bound.** Every `readAllBytes` / `readString` / `readBytes` /
  `readLines` site in `core`, `desktop` and `phone` was read. The journal is the only one. The rest are capped (the
  Files viewer's cap; the seam and window channels validate their 1–4 MiB frame lengths before allocating) or bounded
  by their content (a book, an icon, a catalog, the staged APK).
- **(b) a phone server's connection work that lets a throwable escape.** On Android one that escapes a thread or a
  scope with no handler ends the process. Each site below now logs it and ends only that connection, through the
  teardown the Exception path already used:
  - The replica: its request thread and its per-page sender (`Throwable`).
  - The seam: its reader thread (`Throwable`) and its sender coroutine (`Throwable`; both of that coroutine's
    `sock.close()` calls are guarded, because an IOException there escaped too).
  - **Found by the second review:** the seam's thread wrapper now catches what `serve`'s own `try` cannot reach (the
    set-up before it opens streams and allocates; the teardown after it), at `serve`'s levels: an Exception is a
    warning, an Error an error.
  - **Also from that review:** a per-session `CoroutineExceptionHandler` on the forwarding job (its event and state
    collectors and the liveness ticker) and on the start, cleardiag and restart jobs. It logs and closes that session.
  - **The teardown releases the driver slot in a `finally`, still last.** A throwing step (`onRemoteDriver(false)`)
    used to leave every later driver answered "busy" for the life of the process.
- **Checked, unchanged:**
  - both servers' accept loops (an accept and a thread start)
  - the replica's status thread (field reads)
  - the seam CLIENT's coroutines (it runs on the PC as the dev driver)
  - the desktop's servers (on a JVM an escaped Error ends only its thread, and stderr carries it to `damage.log`)
  - every `Log.e` running the phone's sinks on the caller's thread (the error notice path; `notifyInternal` is
    guarded); a sink that throws is a property of every `Log.e`, not of this change

**Pins, each watched to fail on the unfixed tree (11 of 11, each for the reason it names):**
- `JournalStreamTest` ×3: a sparse file past `Int.MAX_VALUE` and twice the heap streams whole and by tail (unfixed:
  no response); the cut on a small file (unfixed: the line at `tail=10` dropped).
- `ServerErrorGuardTest` ×8: an Error at the replica's request and sender, and at the seam's reader, sender, set-up,
  event collector and start, is logged and never reaches the uncaught-exception handler (unfixed: no log line, or the
  page or session never closes); a throwing teardown still frees the driver slot (unfixed: the next driver is refused).

Plus one coverage test that crosses the 64 KiB chunks byte for byte, a cut chunks before its first newline included.
**Two general reviews:** mine found the unguarded closes; an independent one confirmed the stream and the cut and found
the set-up, coroutine and teardown gaps above, all closed. The unfixed run first exposed a defect in one of these tests
(a session left up by the old code pings every few seconds, so a per-read bound never fired). The session wait is now
bounded as a whole.

**Battery (2026-11-04, final code):**
- core 621 of 621, uncached, alone
- desktop 16
- `--selfcheck` 3 of 3
- 57 renders, twice, looked at; the two runs differ only in the clock and the simulated rate cell
- epub: 73 books OK, 2,580 of 2,604 images (the shelf has grown; 24 failing, as before)
- music, games and feed checks: all pass
- lint 0
- **APK 0.61 staged 11:40**, its dex carrying the new code; the setup page serves it (HEAD, loopback)

**Not built:**
- rotating or archiving the journal (it is the measurement record; Adam's call)
- a crash record the next process reads (the phone's log lives in memory, so a process that ends leaves nothing
  behind; today's two endings were seen only from outside)
- a guard on the phone's other threads and coroutines (the window channels, sync, music) The PC service still runs the 09-12 jar, so its own `/journal` (79 MB, on a desktop heap) keeps the old read
until a PC deploy. **Instruments:** no patch source and no wire encoder changed, so the fuzz (60 × 30, §65) and the
mutation sweep (39 of 106, §64.1) stand.

## 72. The PC ran out of memory while Adam read in Sim mode; what a shell holds while down (2026-11-06 → 09)

Context for the reader: a personal device; Damage's PC service and the phone's shell. Damage only, no firmware
change, nothing flashed. Adam's rulings D1–D6 (2026-11-07, all as recommended), built 11-08 → 09.

**What happened (M, the PC's log and journal and the phone's log; the cause chain I, strong).** At 11-06 18:35
Adam set the APK's Target to Sim to read on the phone without the glasses. The standby took "the APK says
Target≠glasses" as its cue and claimed. beardos's hci0 is rfkill-blocked, and the scan's first failure had
switched the arms-advertising check off for the life of the process (`StandbyScan.broken`), so the claim
went by the debounce alone. The keeper then retried a start that could not succeed, every 2–4 s.
- **The OOM:** each attempt ran every window's restore. The PC's own Reader laid out *DCC #08* and handed it to
  the shell's queue, which only a running loop drains. The heap was gone at attempt ~845 (19:03; the OOM stack is
  in `ReaderWindow.layoutBook`).
- **The JVM sat dead for six hours:** it never exits on an OOM, so nothing restarted it. At 00:33 the phone's
  six channels reconnected into it and its listener died.
- **The "freeze" at 01:02:26:** the phone fell off the tailnet. The browser mirror lost it; Reader never stopped.
- **The blank shelf:** the Target → Glasses switch at 01:03:20 blanked the shelf for 130 s, Android's own connect
  give-up, before the cached book reopened.
- **The restart on 11-07:** the 10-20 JVM ran out of memory inside its own SIGTERM handler. The init script's
  default stop (SIGTERM/5) left it orphaned on all four ports, and the next instance ran "started" while serving
  nothing. A `kill -9` and a clean restart recovered it (§72 is that night's record too).
- **The leak, measured** (a throwaway test, deleted): 5.4 MB and 2 queued messages per failed start, never
  released (40 → 226 MB, `queued=80`).

**Built (the design pass answered the §3.8 envelope per item; the reviews below closed what it missed):**
1. **The standby claims only on sight** (`StandbyPolicy`, new file). A claim needs the phone UNREACHABLE for the
   debounce AND both arms seen advertising. Ruling D1: a reachable phone on Target≠glasses never causes a claim.
   `StandbyScan` reads the adapter's `Powered` property each probe, answers null when it cannot scan (null never
   claims), says each cause once, and makes a fresh link after a BlueZ error. Nothing about it is sticky.
2. **A claim that cannot drive goes back.** After 6 failed starts in a row (`ShellKeeper.failedStarts`, new;
   cleared by a start that succeeds) the standby hands the claim back. The next claim's debounce doubles per
   give-back in a row, up to 60 probes (`claimDebounce`), and the count resets when the phone is back or a claim
   drives. A manual `--transport ble` keeps the keeper's endless retry.
3. **What a shell holds while down** (core, so both hosts):
   - A new keyed `ShellServices.runOnShell(key, …)` holds only the LATEST action per key while no session is live.
     `releaseHeldPushes()` posts the held actions under the lock, just before the loop launches. `holdPushes()`
     runs at all five places a session ends.
   - Superseding pushes are keyed: Torrents snapshot and state, Tmux status, frame and state, Music catalog, yt job,
     state, viz, player state and the 1 Hz playback tick (on the phone those ticks piled up while the glasses were
     away), Feed peek per source and state, the Reader's restore and library scan, and Files' quiet registration
     listing. Discrete events stay plain.
   - A transport event with no session running is decided by kind (`keepWhileDown`): FlushDone and Text stay
     queued; Battery is held, the latest only; Note, Presented, Link and Fault are journaled at once; Input,
     Lease, SilentMode, DiagFlags and LinkState are dropped and counted. Delivered late, a stale
     `Lease(held=false)` raised "lease lost" and requested a rebuild in the next session; that is gone too.
   - A start that fails before its loop launches runs its queued transport events through the same decision.
   - The Reader's book restore is one job in flight: a newer restore cancels it between steps, and a stale
     result is dropped by generation. "Scan in flight" is the scan's own job.
4. **The JVM cannot sit dead** (the init script, a system file): `-XX:+ExitOnOutOfMemoryError -Xmx2g`
   (supervise-daemon already respawns without limit after 5 s), and `retry="SIGTERM/30/SIGKILL/5"`.
5. **No headless second instance.** `bindOrRetry` retries a busy port every 5 s, said once, for the content host,
   the setup page, the replica and the media endpoint, in both the standby and the host-only modes. The seam's
   socket is phone-only and outside this class.
6. **The shelf answers from its cache first** (`RemoteContent.library`). A background refresh, one at a time,
   replaces the cache and calls `onLibraryChanged`; the phone wires that to `ReaderWindow.libraryChanged`. An
   explicit open that misses the cache asks the host (`library(fresh = true)`). A side effect, not yet measured:
   the restore no longer waits on the PC's listing before reopening the book at a session start.
7. **The sync handshake names the keys it moves**, with both stamps, whenever it moves any (both ends). The
   11-07 "72 newer there, 5 wanted" stays U until the next one is read.

**Built differently from the scope (flagged to Adam).** D2 said "restore after the start". Moving the restore
behind the BLE connect would have added the whole book layout to every phone reconnect, which today overlaps the
connect. The restore stays where it was and supersedes itself (item 3); the bound is the same.

**Two general reviews.**
- Mine found a session end without `holdPushes()`, and a release made before the start could still fail.
- An independent one found:
  - Dropping every transport event while down also dropped `FlushDone`, so in-flight, atlas and staging
    bookkeeping would never empty. This was the serious one.
  - A held push could be overtaken by a newer one.
  - A completion lost at a session's end would wedge the Reader's scan flag.
  - Cache-first broke Files → Open in Reader for a newly added book, and left the shelf one refresh behind.
  - Smaller: no backoff on repeated give-backs; Files' registration listing posted per attempt; a false "none"
    in the sync line; a stale standby note.

  All of it is fixed and pinned.

**Pins (each watched to fail):**
- `QueueWhileDownTest` ×4, run on the unfixed core:
  - 40 queued after 20 failed starts
  - base + 200 ring events kept
  - a shelf that waited on a silent PC
  - the in-flight pin under its mutation: `inflight=1` forever
- `QueueWhileDownApiTest` ×5, each under a mutation of the fixed code:
  - the keyed hold (1,003 queued)
  - the keeper count (never cleared)
  - the library-changed push
  - the scan as a job (one scan, not two)
  - the sync line's format
- `StandbyPolicyTest` ×6, under mutations:
  - the old claim rule (claims on null)
  - no give-back
  - a sticky scan
  - no bind retry
  - no backoff

**Battery (11-09, final code):**
- core 630 of 630, twice, uncached and alone (the first run caught a pin counting a FlushDone that a busy stop
  leaves behind; its count is now against a baseline)
- desktop 22
- `--selfcheck` 3 of 3 (477 checks)
- 57 renders, twice: identical outside the clock, rate, age, free-space and Music Mode cells
- epub 73 books OK, 2,580 / 2,604 images
- music, games and feed checks pass
- lint 0
- **Instruments:** no patch source or wire encoder changed; the fuzz and the mutation sweep stand.

**Not built:**
- a crash record the next process reads (§71)
- journal rotation (Adam's call)
- a guard on the phone's other threads
- the seam client's coroutines (PC dev driver)
- `FlushDone` accumulating on the phone shell while the PC drives through the dev seam for hours (bounded per
  flush, pre-existing)
- the 72/5 cause

**Deployed and verified (2026-11-09 00:43, M):**
- APK 0.62 staged, byte-equal to the build, its dex carrying the new code.
- The PC jar built from `0dd6ba6` (its stamp says so) and the service restarted. One JVM runs with
  `-XX:+ExitOnOutOfMemoryError -Xmx2g` under a supervise-daemon started with `--retry SIGTERM/30/SIGKILL/5`, and it
  owns all four ports.
- The standby is up and the phone's six channels attached; no claim. The phone is still on 0.57.
- A check of mine printed "old JVM still alive": its `pgrep -f 'java.*damage.jar'` matched its own shell's command
  line. A harness error; `ps` showed one JVM.

**The 72/5 cause (M on the PC's first key-level handshake, 00:43).** The handshake called 77 keys "newer on the
peer". 72 have identical stamps to the second on both sides, and 5 differ by exactly one second, a sub-second
difference across a second boundary. None genuinely differs. The comparison normalizes each side's stamps by a
skew estimated per handshake (`clock − now`, the one-way delay included) and has no tolerance, so equal stamps
come out "newer" on whichever side the estimate's error favours: 11-04 read 0/77, 11-07 read 72/5.

The cost: every handshake re-sends those records. They carry the same values, so nothing has rolled back (I,
strong). But two real edits within the error of each other would be decided by noise.

**Proposed, not built (Adam's call):** treat stamps within the handshake's measured round trip as equal, or keep
each record's origin stamp verbatim and compare those.


## 73. The atlas packs what a face draws and grows in place; the link estimator reads isolated flushes (2026-11-09)

Context for the reader: a personal device; Damage's phone and PC code (Kotlin), its tools and records. Damage
only: no firmware change, nothing flashed, the fork untouched (its host build wrote two new vectors' expectations
into this repo). Built in one unattended session at Adam's word ("complete the latency optimization"); **every
design call below is the lead's, not Adam's — the list for his review is the "For Adam" block, before the
addendum.** Nothing here has run on the glasses.

**Scope.** The two phone-only items §66 left (`REMINDER.md` items 2 and 9): the atlas's glyph-subset packing and
the link estimator's regime flips. Item 10 (the low-battery notice, the rest mode) is not in this work.

**Read first: the phone's journal (M; APK 0.57, a 2 MB tail, 2026-11-09 08:47–15:14; LE 2M on both arms from
12:06:36; the tail holds no `connection parameters` note, so 15 ms / latency 1 is the last value on record, taken
as unchanged — I).**
- A face on the v2 tables is 13–17.6 KB (SYSTEM 15 bold 13,319 B; SYSTEM 18 bold 15,900 B). Nine fonts and two
  icons were 123,836 B of 0.57's 128 KiB share.
- Two repacks. 12:06:36, 0.57 s after "kept across the rebuild … 0 B to go again": every face off for 4.9 s,
  77.6 KB re-sent. 14:17:09: 13.5 s, 102.8 KB. 0.57's ledger then switched cached text off at 14:17:50 (the fix
  for that is 0.59's, in 0.62+).
- The atlas's traffic: 224,272 B in 76 messages, 19.4 s of acks; about 68 % of it rewrote bytes the glasses
  already held. 24 flushes waited behind a cache write (median 258 ms).
- The estimator's notes: fast 34 ms/KB at 12:06:37, SLOW 66 ms/KB (floor 112) at 14:18:00, fast 32 at 14:20:26.
  **Both flips followed a real change in delivery**, 13:33–14:20: the floor ×2.1 and the per-KB term ×2.2 with
  no parameter change journaled (the window is Adam's drive to work; the mechanism is U — the addendum
  below; the 12:06:37 note is itself a flip out of a SLOW that 0.57 had held all morning). The estimator's own defects are separate, below.
- 2,949 of the 2,952 acked WINDOW flushes between 08:47 and 14:16:49 were chrome only (under 400 B, nearly all
  the 5 s status tick), so the report's WINDOW row
  (3,234 bursts) read 58 B / 64 ms and said nothing about a gesture.

**Sizes (M on desktop AWT, a scripted 35-face walk; the phone's faces are ≈0.88× these).** A face packed whole
(Latin-1) 16.3 KB; ASCII only 7.8; closed over character classes 6.5; exactly what it drew 3.0. The 96 KiB share
holds 7 / 13 / 17 / 31 such faces (14 with the one Latin-1 code added to ASCII). Boot plus Main's eight faces: 116 KB whole, 29.5 KB as drawn. The one
Latin-1 code the walk drew was U+00B7.

**Built.**
1. **A face is packed with what it has drawn** (`CachedText.codesFor`): its characters, all ten digits once it
   has drawn one, the space, and every capital once it has drawn 13 distinct lower-case letters and 8 distinct
   capitals (running text: before this rule a book's first 25 notches gained thirteen capitals in ten cache
   writes — sim). Every
   other table entry names one shared tofu record. The per-face sets (`chars`) live for the process, bounded to
   the 256 faces last drawn.
2. **A code the entry does not pack is the host's pixels on that flush.** The recorder splits a string on
   `Entry.packs` (the entry in force, not the contract's range); the run after a host-drawn character keeps its
   first 4 columns un-blacked (`TextDraw.keep`: the host glyph's overhang); both emit paths refuse a run the
   entry does not pack (`glyph-not-packed`). `Entry`'s constructor checks flags, images and glyph map against
   each other.
3. **A resident face gains glyphs in place** (`GlyphAtlas.extend`, `TextureCache.Builder.extendFont`): the new
   records go at the end of the packed bytes and the face's table entries are rewritten where they are —
   normally ONE cache-write message (v2: whole 4-byte units; v1: single 2-byte entries). One extension per face
   at a time; the codes that turn up meanwhile go in the next. Priced before anything is written; a face whose
   new glyph is byte-identical to the record its entry already names is live with nothing sent. Promotion
   (`promote`) is on the loop, after the ack and — on a build that can answer, which the glasses' is — a
   read-back; on the upstream contract after the ack alone, as a font's first upload is there. Nothing is
   repainted for it.
   A fresh table per extension was priced and dropped: 448 B stranded each time, ~89 KB over the walk's ~200
   events.
4. **The read-back gate counts messages as well as bytes** (`GlyphAtlas.ackedMsgs`, per atlas, never reset): a
   patch-only extension moves no byte mark. `atlasGrow`'s held path goes through the gate too (it could put acked
   fonts live with a read-back still on its way).
5. **The lifecycle.** A lapse folds every pending extension into its face in place; a repack folds BEFORE it
   rebuilds; a rewind (a link end, an undelivered message, the row off) resets them to "not sent" and starts a
   new upload generation, so a late ack of a message cut before it completes nothing; `atlasDisable` rewinds
   (it left stale chunk ends). While the lease is gone `pumpAtlas` neither grows nor sends.
6. **A full cache.** A face in use whose new glyphs do not fit evicts the faces nobody has drawn for 12 frames,
   exactly as a new face does (same pace, same "only if it frees enough"). A face still refused is tried again
   a window of frames on while it is drawn, and when it is drawn again after being away. A face nobody is
   drawing is not packed inside the 45 s after a repack, nor into the last 4 KiB (`ATLAS_GROW_HEADROOM`) — it
   took straight back the room its own eviction made (sim). "Not now" notes are said once per face and reason.
7. **A kept atlas keeps its use stamps** (`clearSeen(keepUse = true)`): a session start zeroed them while the
   frame clock kept counting, so every kept face read as stale until it was drawn again. The 12:06:36 repack
   came 0.57 s after such a start (n=1); whether the cleared stamps caused it is not established — its four
   evicted faces had gone hours of chrome-only frames undrawn and would have read as stale either way.
8. **The layout metric follows the row, not the live state** (`CachedText.cacheMetric`). With Cached text on,
   every measure is the cache's — each character's own advance plus the pair kerns — live or not. Before, a
   string measured wider the moment its face went live (each advance rounds up on its own: +15..25 px on a
   65-character Reader line, M on AWT), no wrap was re-derived, and `Draw.fit` cut the line with the
   continuation mark: content lost. Seen on the simulator on the old build and the new; not checked on glass
   (the phone's paint is sub-pixel too). **And what is drawn follows the same walk** (`CachedText.layout`, the
   one function `measure` and `draw` share): a face that is not live is drawn unit by unit at the cache's pen
   positions, a host-drawn character inside a live face keeps the pair kerns either side of it, and a unit the
   host must have whole (a surrogate pair, a letter with its combining mark) goes to it whole. So a string is as
   wide as it measures in every state and nothing moves when a face goes live. The metric's contract (which
   pairs kern) is the shell's to set (`metricV2`, with the atlas's contract). The row's change, a change of that
   contract, and a start whose layout settings differ from the last session's each re-derive every layout.
9. **The link estimator** (`transport/LinkEstimator.kt`): medians over the last nine ISOLATED flushes per term —
   the floor from display flushes under 400 B, the transfer term from flushes of 1 KB and more priced against
   the measured floor (those timed before the floor has three readings are held and priced then). Isolated =
   every window slot free AND no ack clock open when the lane took the flush. A cache write is never a floor
   reading. Both terms start over with each session and read their defaults (60 ms, 20 ms/KB) until three
   readings; the counts ride `LinkState` and the seam. The shell's line (50 ms/KB), hysteresis and dwell are
   unchanged. The four defects in the EMAs this replaces — three read from the journal: a 33 B flush queued
   behind a 3 KB chunk moved the floor 117 → 179 ms; one 116 ms/KB reading flipped the regime; an ack under the
   floor was fed as zero — and one inferred (the tail's first regime note is "fast" at 12:06:37 with no SLOW
   note before it): a SLOW state that had stood since before 08:47 on a reading older than the tail.
10. **Staging's re-read has a pump of its own** (`pumpAfter`): a pending reading is asked again 500 ms on, a
    settled short one a settle window (2 s) on — not at the 5 s idle tick. A write the glasses really did not
    keep is now called after ~4 s. **And a strip waits for its glyphs** (below, "Found by that walk").
11. **The packer's key** is the record's bytes, not a hex string of them (the two repacks cost the phone's loop
    505 and 762 ms, M).
12. **The journal and the report.** A submit line carries `unpacked` (characters the host drew for want of a
    glyph) and `in` (a ring event started the flush). Atlas notes name the faces packed, gained, evicted, with
    the loop's ms. The link note says how many readings each term stands on. `journal_report.py`: the atlas's
    account, and a burst no input started listed apart.
13. **Gates.** Two vectors, `v2-tablepatch` and `v1-tablepatch` (28 in all; the other 26 came back
    byte-identical from the C). The self-check's contract-1 pass gains glyphs in place at boot under the oracle
    (it gained none before); the contract-2 pass gates on ten promotions. `Config.simContract` (dev): the
    firmware model a `--transport sim` session runs against.

**What it rests on in the firmware (host C + simulator + the two vectors; not the glass).** A string draw reads
only the table entries of its own codes; many entries may name one record; a cache write is a plain copy and
may overwrite bytes written earlier; a list is validated whole, written in order and refused whole (both
contracts). `v2-edges` overwrote cache bytes on glass on 09-16; a table patch as such has not run there.

**The exposure this accepts (U on glass).** The ack precedes the decode, and the read-back proves the cache's
presence, size and flags — not that one message was applied. A patch the glasses took the ack for and did not
apply would draw the tofu box where the new character is, with no refusal recorded. A font's first upload has
had the same exposure since §63. The mechanism that would close it is the staged records' count rule applied
to an extension; not built (below).

**A finding beside the work: §65's "one-byte" difference was the self-test driver's.** Both cache-write
handlers return before the generation bump when a list carries no data (`damage_draw.c`, `texture_cache.c`,
read 11-09; the simulator the same). `glassdrive.py selftest:` expected a bump for every accepted write.
`v2-order` step 8 is the only such write in the vectors: the glass did what the C does. The driver is corrected;
`CLAIMS.md` and `REMINDER.md` item 4 with it. A re-run of that vector on glass would show 20 of 20.

**The envelope (`FORK.md` §3 item 8), as built.**
- *Cleared when.* `atlasReset` drops the atlas with its pending extensions. A kept atlas, an undelivered
  message and the row off all go through `rewindToAcked`: every pending extension back to "not sent", a new
  upload generation. A lapse and a repack fold. `ackedMsgs` is per atlas object and never reset; the gate's
  marks (`atlasCheckedBytes`, `atlasCheckedMsgs`) reset with the epoch. `chars` outlives sessions on purpose (a
  face's characters are content); `extRefused` clears at `unrefuseAll` and a repack, `extBroken` at a repack; the
  two said-sets clear at a repack and a reset. The estimator's rings and the shell's regime state reset at a
  session start. `cacheMetric` is set from the row at a session start and at the row's change.
- *Released when the write never succeeds.* An extension rides the atlas queue: a failed flush rewinds and goes
  again, bounded by `ATLAS_UNDELIVERED_LIMIT`, then cached text is off for the session — the rule the first
  upload already had. A refused extension is retried a window of frames on while its face is drawn. A paced
  re-read (`pumpAfter`) gives nothing up when its delay ends and posts only to a running shell.
- *Identity.* A draw record holds text and spec; the entry is read at the assemble; an entry only ever grows
  within one layout; across a repack the face leaves the live set first; an ack is matched to its upload
  generation; an estimator reading to its session epoch.
- *Other tasks.* `measure` runs off the loop: `atlas` is volatile, `entries` a concurrent map of immutable
  entries, the advance and kern caches idempotent. `chars` is written and read under the `seen` lock. The
  estimator is synchronized; the open-clock count is atomic. LEFT cannot report: a patch LEFT did not apply is
  as unprovable as an atlas chunk has always been.
- *One read.* `draw` and `measure` read `atlas` and the entry once per call; `noteLinkRegime` reads the link
  state once.
- *Siblings checked.* v1 and v2 (table size, unit, mode; a vector each); `emitCachedAt` and `emitCachedV2`;
  `measure` and `draw`; the three paths that derive the live set (`goLive`, the held path, `atlasKeep`); every
  `atlasQueue.clear()`; a new face and an extension at a full cache; the pending and the short verdict.

**Measured on the simulator (desktop AWT, a modeled link of 176 ms + 11 KB/s; NOT the glass).** One scripted walk
— Settings, Cached text on, Main, the Reader, 25 notches — on the deployed jar (`0dd6ba6`) and on the finished
tree (fresh instances, their Tmux provider pointed at an empty socket directory):

| | old build, contract 1 | this tree, contract 1 | this tree, contract 2 |
|---|---:|---:|---:|
| atlas messages / bytes | 39 / 108,732 B | 25 / 31,595 B | 25 / 35,185 B |
| repacks (every face off) | 2 | 0 | 0 |
| fonts live at the end | 0 (a repack under way; 7 before it) | 11 | 11 |
| flush bytes of content after the cache came on | 291,644 B | 226,134 B | 114,321 B |
| face extensions / promotions | — | 19 / 15 | 18 / 14 |
| characters the host drew for want of a glyph | — | 122 | 88 |
| staged notches whose proof refused the record | — | — | 0 (7 before a strip waited for its glyphs) |
| regime notes on the unchanged link | 6 flips, 29–111 ms/KB, a floor notice | one: 88 ms/KB, floor 198 ms | one: 88 ms/KB, floor 201 ms |

The model's own figures are 91 ms/KB and ~199 ms for a small flush: the estimator reads the link it is given.
A gesture's first flush on this tree (the report's split rows): 487 B / 228 ms median on contract 1, 442 B /
226 ms on contract 2 (82 gestures each; the old build's journal has no flag to split by).
- *One visit to Files, old build and this tree (contract 1):* atlas 61,307 B with a repack against 3,416 B;
  content flushes 39,986 B against 25,598 B. **The cost that is new:** a rect holding first-seen characters
  often goes out as pixels once — 16 `proof` misses against 6 on that visit — until the face has gained them.
  Why such a rect still fails its proof on AWT was not run down (the kept columns make the kerned test rig's
  rects pass).
- *Nothing moves when a face goes live:* Font size 100 % → 115 % on the contract-2 instance, the screen 1.8 s
  after (the new faces' upload in flight, none live yet, the host drawing by the cache's layout) against 10 s
  later (cached draws): every row's ink extents within 1 px, no pixel in the rows more than one 4-bit level (17
  of 255) apart.
- *Cached text off and on mid-session, the book reopened each time* (contract 2, the mid-build tree): the book
  re-wrapped both ways with no cut line, and the row coming back on re-sent nothing (43,947 B before and after).
- *Head of line:* on the contract-2 walk 85 flushes were submitted behind a cache write (median 996 ms on the
  modeled link) — page staging's ~14 KB strips. On the phone's day it was 24. See Not built.
- *A trap in the rig itself:* a `--transport sim` instance reads the machine's REAL tmux sessions. One of them
  raised a "wants input" notice on the simulator mid-walk and the walk's taps went to the notice; nothing was
  sent to a session (the journal shows Settings and the Reader only), and the runs above start the instance
  with `TMUX` unset and `TMUX_TMPDIR` at an empty directory. **The recipe for a simulator beside the live service**
  (the service stays up; `CLAUDE.md`'s other way is to stop it): a COPY of `desktop/build/install/desktop`, run
  with `-Duser.home=SCRATCH`, where `SCRATCH/.damage/config.json` moves the four ports the desktop binds
  (`setupPort`, `contentPort`, `replicaPort`, `mediaPort` — the defaults are the service's own and a busy port is
  retried without end; `transportPort` is the phone's seam port, which a sim stack never dials) and `dataDir`,
  `musicCache`, `feedDataDir` into the scratch home, sets `booksDir` to the real shelf (its default follows the
  scratch home: an empty shelf), a `token` for `glassdrive.py 127.0.0.1 TOKEN --port <replicaPort>`, points
  `qbtUrl` and `musicQdrant` at `http://127.0.0.1:1`, `musicDb` at a name that does not exist, `musicSocketDir`
  and `musicLibraryDirs` at empty directories, sets `feedSources` to `[]`, and for the glasses' build
  `"simContract": 2`. The config the walks used, with its paths and tokens replaced, is
  `captures/2026-11-09-session/sim-walks/config.example.json`, beside the walks' scripts and journals. A stray double-tap also put one instance through
  its silent screen and back with the cache on: it came back drawing from the cache.

**Found by that walk and fixed: a staged strip written before its face gained what it shows.** A strip's render
is where a book's new characters are first seen. It was written at once with the host's pixels for them; the
face then gained the glyphs, and the record no longer matched the page: the notch fell back to text draws, the
stale record stayed resident, and its ~14 KB of cache writes were spent for nothing — three strips per promotion
of the book's face, seven refused notches in 25. `pumpStage` now holds a strip whose render moved the atlas's
cues until the atlas has had its turn, and renders it again (one extra render when the atlas cannot give the
glyph; never a wait): 0 refused on the same walk. Not built beside it: a record already written with host-drawn
characters is not dropped when a later retry gains them (the proof still refuses it at the notch).

**Battery (2026-11-09 21:00–21:15, the finished tree, uncommitted; run again 2026-11-10 11:59–12:15 after the
last mutation run had restored the sources — the same counts, and `:phone:assembleDebug` left the APK untouched:
the saved 0.63 is this tree).**
- core 699 of 699, twice, uncached and alone (630 before this work); desktop 22
- `--selfcheck` 3 of 3, 484 checks each (477 before: the contract-1 pass now gains glyphs in place at boot)
- 57 renders, twice: identical to each other outside the rate cell and what Music's playback position moves
  (the menu's meter, Music Mode's bars, its scope and time line), and to the deployed build's renders outside
  those, the clock and two theme icons in Files' locations that resolve asynchronously (the snapshot runs with
  Cached text off: this work must not move a pixel there)
- epub 73 books OK, 2,580 / 2,604 images; music, games and feed checks pass; lint 0
- the fork's host gates: 28 vectors match, the self-test form agrees on 22, `test_damage_ext.py` passes
- `:phone:assembleDebug` in its own invocation: versionCode 63 / `0.63` (read back from the APK)

**Two general reviews, each finding adversarially verified by a second reader; then no more reading.**
- *The first* (mid-build; 39 findings, 37 confirmed). The ones that changed behaviour: a refused extension of a
  face in use was never tried again; a stale face packed straight back into the room its own eviction made; the
  "not now" notes written every thirteen frames (117 "deferred" and 33 "stays pixels" lines in one self-check
  pass, beside 215 "cannot gain" lines already paced); the upload cut throwing part-way with chunk ends
  recorded; the staged-strip relay counted as host-drawn pixels; a gesture's flush journaled as "no input" when
  it waited for a slot; the Short verdict's new pace and pump having no pin (the pace itself — a settle window,
  not 500 ms — came from the design review before the build); and seven places where a pin did not read what it
  named. From one of the two findings NOT confirmed (unreachable with today's rasterizers, guarded anyway): the
  eviction "for 0 bytes" when a face's glyphs cannot be rendered.
- *The final one* (the whole tree; 28 findings, 27 confirmed, most of them low). Fixed:
  - **the one regression of this work:** with the row on, a face that was not live was measured by the cache's
    metric and still drawn whole by the host — a caret, a terminal's styled run, an underline placed at
    `measure` sat a few pixels off until the face went live, and for good on a face refused by a full cache
    (item 8's second half is the fix);
  - older code this work leaned on: a live face handed the host one UTF-16 unit at a time (a surrogate pair as
    two halves, a mark with no letter under it);
  - the metric's contract followed the atlas object (contract-1 sessions on the phone only: an accent's kern
    counted before the atlas existed and not after);
  - an adopted start (a pause and resume) reset the regime to "fast" over a link its transport had measured
    slow; the regime's session reset, the floor watch's guard and the "measured" line had no gate at all;
  - `in` was left set across a session start (and, by reading, after a gesture that painted nothing); the
    report glued a gesture onto a burst an earlier gesture's idle tick had extended, and in a journal that
    holds rows from before and after 0.63 it listed the old rows' idle ticks under the plain label beside the
    split ones (a journal wholly from before 0.63 cannot be split and still reads 58 B / 64 ms);
  - the once-per-reason notes had missed the icon line and the "full" episode line; a repack's evicted icons
    were packed straight back by the same grow (the fonts' rule, now the icons' too);
  - a typography or Cached text change applied to the store while no session ran reached no window at the next
    start; a Reader open in flight when the metric changed landed wrapped by the old one; Music's plain-lyrics
    wrap outlived a layout change;
  - `glyph-not-packed` was pinned on the contract-1 emit path only, and no gate compared `measure` with a
    kerned draw (AWT's kerns are 0, so no render can show a kern defect; `Contract2Test.KernText` already kerned
    the wire's adjust bytes, `KernedText` now carries the layout walk's pins).
  **What no second reader has seen:** everything changed after that review — the shared layout walk above
  all, and the staging hold. It rests on its pins, their mutations, the battery and the simulator walks, and
  then on the glass.
  One finding refuted, with a residual recorded: frames that repaint only chrome advance the frame clock, so a
  page left on screen for a minute reads as "nobody is drawing" its faces. An eviction's own repaint stamps them
  again and the grow re-packs them with the rest; the cost is a second small upload on the new-face path.

**Pins, each watched to fail.** 89 mutations of the new and changed code, one at a time, each run through the
whole test class of the pin it aims at (the runner and the list: `research/mutate_core.py`,
`research/mutations-73.json`; `--check` says whether each edit still applies, with no build): 87
caught, and the two that are not are the first two guards named below. A pin whose comment names a mutation
failed under that mutation; `LinkEstimatorTest.anInstantLinkStaysFast` is a sanity pin with no mutation of its
own. Several pins first passed under their own mutation and were rebuilt, or their claim cut back, until they
did not (what the harness taught, below). `GlyphSubsetTest` ×30 (the atlas and the recorder from the bytes: what is
packed, the in-place gain replayed into a blank cache on both contracts, one extension per face, the folds, the
rewind, the emit guards on both paths, the closure rules, the layout walk on a kerning rasterizer and on
fractional advances, whole units to the host, the metric's contract). `GlyphSubsetShellTest` ×17 on a transport
whose clock, acks, read-backs and link state the test owns (a first-seen character is the host's pixels and then
a cached draw, the content equal pixel for pixel to a shell that never used the cache; the read-back gate; an
undelivered message; a link end; a lapse; the row off and on; the journal's two fields; the metric at a row
change, at a start, on a contract-1 session; the regime across a session, an adopted start and a default).
`AtlasRepackTest` +5 (a face in use evicts; a face refused while away; a face and an icon a repack evicted come
back when drawn again; a face that cannot be rendered evicts nothing). `LinkEstimatorTest` ×9 (three of them beside the
EMA arithmetic it replaced), `LinkEstimatorWiringTest` ×4. `StagingTest` +4 (the two paces on a PACED link, a
stopped shell, a strip after its glyphs). `Review47Test` reads the note that names the parameters.
**Guards with no pin, said plainly:** the term that books no retry for a face whose glyphs cannot be rendered
(without it: a grow every 13 frames, cost only); the input flag's clear when a pump has room and nothing to send (every ring event leaves a
flush of its own — the echo — whose submit consumes the flag first: no rig reached the state); the icon and
"full" note pacing and the once-per-frame look (journal volume and CPU only); the Reader's layout epoch and
Music's lyric wrap key (their rigs are a window's own); the report and the self-test driver (checked by hand
on synthetic and saved journals).

**What the harness taught (the rules are in `REMINDER.md`).** An instant link pumps the shell every 50 ms and
hid a missing pump; the pin moved to a paced link. A pin that WAITS lets an unrelated cue do the mutated code's
job: the chrome clock's new digit cued the grow one run in three — decide by frames. A rasterizer whose host
glyphs equal its cached ones cannot show a stale staged record; its journal order can. The desktop has no
kerning at all.

**Not built.**
- **Proof that one patch was applied.** The staged records' rule applied to an extension: its face goes live
  only when the generation count shows its message landed, with a settle window and a shortfall that re-sends
  the patch. It needs the ledger to count per message, an answer for LEFT (which cannot report), and a bound on
  re-sends. The exposure it closes is stated above.
- **The learned character sets do not survive the process.** After an APK restart every face is packed with its
  first screen and gains the rest again (one small write per new character or group).
- **A repack that keeps fonts live; a pipelined upload; the wait behind a cache write** (85 flushes behind one
  on the contract-2 simulator walk, 24 on the phone's day): page staging's strips are the large writes.
- **A staged record that already holds host-drawn characters is not dropped when its face gains them later**
  (after a refusal and a retry); the notch's proof refuses it and the strip goes out as text draws.
- **The base reading of the ledger taken inside a settle window** (it later reads as one "foreign" bump);
  `stageClear` leaving an in-flight stage write uncounted. Both older, both recorded by the design review
  before the build.
- **The frame clock**: it stops while nothing is live and advances on chrome-only frames (above).
- **A pause taken with a flush in flight** left the resumed shell holding one flush it never completed — seen
  once in a test rig while writing a pin (older code, the dev handover path); not investigated.
- **Estimator**: the edges (65 / 35 ms/KB) and whether the floor enters the decision are unchanged; RSSI is not
  journaled; the slow stretches of 2026-11-09 (the drive, and three more that evening) have no mechanism yet
  (the addendum).
- `Shell.atlasPendingSpecs` is written and never read (older). `DESIGN.md` §6.3 (the estimator as an EMA), its
  Cached text row ("integer advances, no pair kerning") and one `CLAUDE.md` line ("upload the atlas once per
  lease": a face now gains glyphs through the lease; `overview.md` §4 has the same sentence) describe the code
  before this section. §6.3 and "once per lease" are also what the installed 0.57 and the staged 0.62 do
  (repacks apart); the Cached text row has been behind since Phase 2 (kerning, 160 KiB, per-lens draws). They
  change with Adam's ruling on these calls — 0.63 is installed since 2026-11-10 17:16 and no longer matches them.
- Anything that needs a flash; `REMINDER.md` item 10.

**The instruments.** The fork's patch sources and the simulator did not change, so the differential fuzz (§65's
60 × 30) and the fork's mutation sweep (§64's 39 of 106), which compare those two, stand. `wire/TextureCache.kt`
— the phone's atlas builder — did change; what it now emits is covered by the two new vectors (28 in all, 259
steps; the C wrote their expectations, the self-test form runs 22) and by `ConformanceVectorTest`.

**For Adam — the calls made without him, each reversible.**
1. *Staging 0.63.* Built 2026-11-09 and kept beside the staged build; **staged 2026-11-10 15:06 on Adam's word**
   (the afternoon block near the end of this section), the 0.62 it replaced kept as
   `~/.damage/backup/damage-wm-0.62.apk`. Never `:phone:stageApk` unless a new build is meant to be staged: it
   stages whatever the tree builds. Committed as `6bba881` the same afternoon; the PC service was redeployed from `de67f99` at 17:18 on his word.
2. *Exactly what is packed.* What a face drew, plus the ten digits, the space, and the capitals for running
   text (13 lower-case and 8 capitals drawn). The alternatives priced: ASCII whole 7.8 KB a face, classes 6.5,
   as drawn 3.0. There is no row to pack whole faces; one would be a `Cached text` third value.
3. *In-place table patches, promoted on the ack and (on the glasses' build) a read-back.* Proving each patch by
   the generation count is the stricter rule and is not built (above). Until it is, a patch the glasses dropped
   would show as a hollow box in place of one character; the journal's only trace would be the stage ledger's
   shortfall note at its next settled reading ("atlas chunks were among the writes"), which re-sends nothing —
   and that reading happens only with a document staged in the Reader (elsewhere: an unresolved `pending` note).
4. *A full cache evicts for a face in use that needs glyphs*, as it does for a new face, and the faces nobody
   is drawing wait out the 45 s pace and the last 4 KiB.
5. *The cache's metric for layout whenever Cached text is on* — and the host drawing by it while a face is not
   live. Visible: text wraps a little earlier than with the row off, and looks the same before and after its
   face is uploaded. Per-character host draws cost the phone's CPU on a face that is not live; `textMs` in the
   journal says how much.
6. *The estimator:* nine readings per term, three before a term counts, cache writes never a floor reading.
   The line and its edges are as they were.
7. *A short reading is asked again after a whole settle window*, so a write that truly did not land is called
   at ~4 s instead of ~2.5 s.
8. *`Config.simContract`*, a dev key: `"simContract": 2` in a scratch `config.json` makes `--transport sim`
   model the build on the glasses.

**Addendum, 2026-11-09 evening → 11-10 — the slow period, the two silent modes, and what each costs.**
(Two earlier versions of this addendum were wrong and are withdrawn: the first said the shell "never knew" the
glasses were in Silent Mode and that §36's path had not engaged on the Phase 2 build; the second treated the slow
link as one episode belonging to the drive. Both read one tail; the later tails corrected them. The three tails
and two logs are kept in `captures/2026-11-09-journal/` (git-ignored, local).)

Adam's word after reading the report: "From 13:30 today to 14:20 today, I put the G2 in silent mode, because I
was driving to work." Later that evening: "Right now I'm at home, on wifi, wearing the G2s, and they are on silent
mode currently". Two more tails and the phone's log were read (11-10 00:02 and 11:54; read-only, `&tail=`).

**Two things are called silent mode.** The firmware's (the both-temple long-press: the glasses push the state,
the shell sleeps and releases the lease) and the shell's own (`DESIGN.md`'s SILENT: the double-tap at Main, a
clock-only screen with the lease held, journal label `SILENT`). For the drive he meant the firmware's (his
word, 11-10 — the last block of this addendum).

**1. The firmware's Silent Mode on the Phase 2 build with APK 0.57 does what §36/§38 describe at its entry (M,
n=1).** The phone's log: the glasses' push parsed at 22:32:30.27, 2.2 s after the last touch event (two scrolls
and a touch-end at 22:32:28.07 — event 10, `LONG_PRESS_RELEASE`, fires on every touch-end; no event-9 long-press
is in the log, and none would be: the both-temple press is detected on RIGHT before the UI layer, §54.8, so
that it was the press is inferred from the push); the shell asleep and the lease released on both arms by
22:32:30.30; `SYSTEM_EXIT` at 22:32:31.15. The journal: the `silent` note at 22:32:30, a pacing
note every 60 checks through check 780 (11-10 11:32:29), and **no flush after 22:32:00 — none in thirteen
hours**; none of the tail's 3,997 flushes was refused. **Not read:** the wake (§38's session rebuild) on this
build — the glasses were still silent at the last read — and whether this build refuses an image while silent
(the shell stopped sending, so none was offered; §36's status 5 is a5d1c31's).

**2. What each state costs the battery (M, the journal's 1 % steps).** The firmware's Silent Mode: 39 → 35 % in
90 minutes, 2.7 %/h (four steps; worn, by his word). The lease held: 99 % at 14:27:18 → 39 % at 22:31:54,
7.4 %/h — and for about four fifths of those eight hours (≈390 of 485 min, 30 entries) the shell sat in its OWN
silent mode, one clock flush a minute. Inside the eight `SILENT` runs of twenty minutes or more the level fell
6.2–8.9 %/h, 7.2 pooled over 175 min. **The shell's own silent mode drains like the panel in use; the
firmware's costs about a third.** On charge from 00:16:30: 36 → 100 % in 41 minutes.

**3. The afternoon (M, the same journal).**
- From the tail's start (08:47:40) to 14:16:49 nothing was done on the glasses: of the 2,952 acked WINDOW
  flushes 2,949 are under 400 B, chrome only (2,913 of them the ≤119 B status tick, one per 5.0 s); the rest of
  that span's traffic is the 12:06 reconnect after RIGHT's supervision timeout (one flush lost, 26 atlas and 2
  stage writes). No battery note: the level read 100 % until 99 % at 14:27:18 (a note is written when the
  percent changes; the charging flag alone writes none).
- 13:30–14:20: 698 flushes, none refused, no `silent` note; the shell in a window (label WINDOW) until Main at
  14:18:39, then its own silent mode 14:18:41–14:20:13.
- The first flush shaped like a gesture (a mode-9 copy, then the Reader's staging) is 14:16:49.5.
- The 14:17:09 repack — every face off for 13.5 s against 4.9 s at 12:06 — and 0.57's ledger switching cached
  text off at 14:17:50 both ran while the link was slow.

**What that supports, and what it does not.** The glasses were idle at 100 % from before 08:47 until about
14:16; a level that fell 7.4 %/h once it moved does not hold 100 % for five hours off charge, so they were on
charge through the morning (I). Whether they were still on charge through the drive is weaker (I: the gauge's
behaviour at the top is not known, and §70's in-case dips to 98–99 % did not appear that morning). The journal
marks nothing at 13:30: no firmware Silent Mode, and the shell's own only in the window's last 92 seconds — its
exit at 14:20:13 is the minute he gives as the end. **This is not reconciled with Adam's word** (his answers,
and what they leave open, are the last block of this addendum). Readings that
fit, none ruled out: the glasses rode in the case and "silent" was his word for that; he means the shell's own
silent mode, which he uses most of the day, and the start time is approximate; a both-temple press at 13:30
that the firmware did not take (the phone's log for that hour was not fetched and has rolled off); a Silent Mode
entered in a state where this build sends no push and accepts frames (item 1 leaves the second half unread);
the phone's own silent or driving mode.

**4. The slow link (M): not one episode, and not only the drive.** Over isolated flushes under 400 B the rolling
median (nine, centred) is above 95 ms from 13:33:32 (one sample apart, at 11:24:58) and last at 14:19:00, with
three returns to the fast floor inside (13:40:52–13:43:00, 13:52:22–13:53:12, 14:06:03–14:06:53); over all
flushes under 400 B the medians are 55 ms 13:06–13:30 (n=184), 127 ms 13:36–14:16 (n=480), 57 ms 14:21–15:00
(n=397). **The same signature recurs three times that evening**, five to seven minutes each: 15:57:00–16:03:35,
18:33:00–18:38:00, 18:52:00–18:57:00 (small flushes 132–147 ms; 5.9–7 KB flushes 556–640 ms against a 250 ms
median for that size). Where Adam and the phone were then is not in the files. The floor is ×2.1 inside the afternoon window against the rest of the first tail (125
against 59 ms; ×2.2–2.3 against the adjacent stretches); the per-KB term is ×2.2 where it can be read at all —
the 71 flushes of 1 KB or more, all between 14:16:49 and 14:18:39 (nothing over 119 B was sent before that).
0.57's regime notes in the tails are five: fast 12:06:37, SLOW 14:18:00, fast 14:20:26, SLOW 18:54:53, fast
19:45:44. Its transfer term moves only on flushes of 1 KB or more, so its regime outlasts the link's (I, from
the code and the notes): the last flip came 48 minutes after the link had recovered, with eight such flushes
sent in between (the shell was in its own silent mode); and the 12:06:37 note is itself a flip — a note is
written only on a change and the process was the same one (the keeper's attempt 10) — so 0.57 had held SLOW from
before 08:47 through 3 h 19 min of a fast, idle link (61 ms floor) until the reconnect's first large flush.

**The mechanism: U.** What the journal bounds: (a) nothing it reads from the glasses changed at 13:33 — every
tick acked and presented as before, the level still 100 % (no telemetry was read between 12:06:41 and
14:16:50); (b) where both terms can be read they moved by about one factor, which is what a halved cadence —
every other connection event — looks like, and not what a fixed added delay looks like; (c) no `connection
parameters` note in any tail, so the platform reported no changed parameter value (the shell journals one
when it does, in 0.57 too); (d) it switches on and off within a minute and recurs in the evening with the glasses in
use, so it is not the drive alone. Explanations that fit, none ruled out: the phone's radio sharing airtime
with a classic audio link (the car's on the drive; a headset, a speaker or a call later — `captures/README.md`
records one such device sharing the radio on 09-14); its Wi-Fi scanning away from a known network; a
projection link to the car; the cellular radio's activity (band coexistence with 2.4 GHz); the phone in active
use (the scans the system runs with the screen on); the RF path (RSSI is not journaled); the controller
skipping alternate events for a reason the parameter callback does not report; the ring reconnecting on the
same radio (§54.4's 30 against 60 ms cadence is this factor of two); Android's power state for the app (the ack
clock is the app's — (b) argues against it); something on the glasses' side that the journal does not read.

**What separates them, cheapest first:** Adam's answers — where the glasses were on the drive and what he did
at 13:30; what the phone was doing on the drive and at 15:57, 18:33 and 18:52 (audio over Bluetooth, a call, the
screen in use); then a BTSnoop capture spanning one slow stretch (`REMINDER.md`'s unmeasured item 5: the radio's
own view of who had the airtime); then the wake from the Silent Mode that began 22:32, which is also §38's
rebuild read on this build. No probe was sent: a probe is a write to the glasses and was not asked for; a
`telemetry=read` pair (the request note and the `glass` reply, both on the phone's clock) would time the control
lane on RIGHT, not the image lane that slowed.

**What stands for the build:** the estimator reported a link that really was half as fast, and 0.57's held SLOW
long after the link recovered (48 minutes that evening, over three hours that morning) — 0.63's regime starts
over at a session start (`linkRegimeSessionStart`: fast unless the start is adopted with a measured slow term),
but what it does through a quiet stretch inside a session is a read owed (its transfer term also moves only on
flushes of 1 KB or more); `REMINDER.md` item 10's rest mode rests on a path measured
working at its entry here (the wake owed); the morning's 2,949 ticks into idle glasses are the traffic that
rest mode exists to stop; and the shell's own silent mode costing what the lit panel costs is a fact for Adam's
design, not a defect of this work.

**Adam's answers (2026-11-10, 13:15) and two more reads against them** — the phone's whole in-memory log
(4,000 lines, 11-09 10:44 → 11-10 13:15) and a 6 MB tail of its journal (11-08 21:51 → 11-10 12:32), both kept
with the others. His word: the both-temple long-press is what he used, for the firmware's Silent Mode; and in
all four slow stretches he was out of Wi-Fi — the drive, his break (about 15:55, ten to fifteen minutes) and his
lunch (18:30), both times outside where the Wi-Fi is weak or absent.
- **The link.** Across the 39 hours of the long tail there are exactly those four stretches; every other hour
  reads 56–64 ms, the sixteen hours at home overnight included (M). They coincide four for four with the phone
  out of Wi-Fi (his word for where, the journal for when) and with nothing else on record, so **the leading
  candidate is now the phone's own radio when Wi-Fi is on and not associated, or weak — its scans share the
  2.4 GHz radio with the link (I)**; the car's audio link falls back (two of the four were on foot). Not
  separated from it: the cellular radio carrying the phone's data once Wi-Fi is gone, and the RF path outdoors.
  The three returns to the fast floor inside the drive are unexplained. **The test, inside his routine:** on one
  outing switch the phone's Wi-Fi off before stepping out and on again after, leave the next as it is, and read
  both from the tail (the shell's own silent mode gives a reading a minute — how the break and lunch were read).
- **The press at 13:30 left no trace on the phone (M).** The log holds one Silent Mode push in 26 hours, the
  22:32:30 one. It holds no input event of any kind from 10:44 until 14:16:44.7 (the both-temple press itself
  is never forwarded, so that alone excludes nothing); the day's only temple events are a tap at 14:16:45.1, a
  tap at 14:18:12.5 and a double-tap at 20:50:31.6. The shell painted the 5 s tick without a pause from 11-08
  21:51 to 11-09 14:16:44 — 8,281 flushes in 16.4 h, 741 KB, one lost at the 12:06 reconnect, none refused —
  and wrote no battery note in all that time: the level did not move for sixteen and a half hours, then read
  99 % ten and a half minutes after the first touch. So the glasses were on charge, and painted into, from the
  night before until he left home (the reading "until about 14:16" that stood here was wrong: see his second
  answer below), and one of two things is true of 13:30. Either the press did not put the firmware into Silent Mode (made on glasses in or
  just out of the case, or not registered); or it did, and this build neither pushed the state nor refused a
  frame for 46 minutes, with the 60 s READs saying nothing either. The second would be a defect of consequence
  — a shell that paints into dark glasses with nothing to stop it — and it is not excluded: whether the Phase 2
  build refuses an image while silent has never been read (item 1). **What decides it:** his answer to one
  question — on that drive, were the glasses on his face and dark, or in the case — and, either way, the time of
  his next both-temple press made with the shell awake, read from the tail: a push within about two seconds and
  no flush after it, as at 22:32, or frames going on.
- **A by-product (M).** The night he cased them without the press, the shell sent 8,281 flushes into the case;
  the night he pressed first (22:32), none in fourteen hours. Until `REMINDER.md` item 10's rest mode exists,
  the press before the case is its manual form.
- **The wake, read 2026-11-10 14:19 (M; `journal-tail-1110-1457-wake.jsonl`).** The OFF push at 14:19:38.52
  after 947 checks; the shell ended the link for the keeper's rebuild, both arms back by 14:19:46.9, driving at
  14:19:48.2 — 9.7 s from the push to the first frame, no CREATE re-sent, 2M granted on both arms, 15 ms /
  latency 1, nothing refused. §38's rebuild holds on the Phase 2 build. **What the wake cost on 0.57:** the
  release had freed the cache, so the atlas went again — 127,424 B by 14:20:04.7 with three MONO faces left
  as pixels ("the cache is full"), then a repack at 14:20:16: 190,045 B in 65 messages over 31 s. With his
  habit (Silent Mode for each drive) that is paid at every arrival; it is the traffic 0.63's packing is for.

**2026-11-10 — the records checked for a takeover (Adam: "make sure all documentation is up to date and
accurate and everything is ready for a new session to take over").** No Kotlin source changed; the tree was
still uncommitted (it was committed that afternoon: the block after this one). Eight read-only checkers took one scope each (this file's §73, its numbers, this addendum,
`REMINDER.md`, `CLAIMS.md` / `FIRMWARE.md` / `FORK.md`, `IMPLEMENTATION.md` / `DAILY.md` / `WINDOWS.md`, the
documents the session had not touched, the memory files) against the tree, the fork's C, the scratch evidence
and the three tails: 94 findings, each checked by the lead before an edit. What they changed:
- **This addendum, twice wrong before** (above): the evening's slow stretches, the shell's own silent mode and
  its drain, the per-KB term readable for two minutes only, the probe sentence.
- **§73's own numbers:** 85 flushes behind a cache write on the contract-2 walk (107 was a mid-build run); the
  size change read 1.8 s after, one 4-bit level; the renders' differences named; the unpinned guard's wording.
- **Statements that would send a session the wrong way:** every printed `/journal` command now carries `&tail=`
  (`REMINDER.md`, `DAILY.md`, `journal_report.py`'s own help and its printed advice — text only); the probe
  example is `telemetry=read`, with §54.8's ruling on `diag` beside it; `research/verify_cfw.py` checks the
  a5d1c31 image, not the installed one; `:phone:stageApk` is named as never a battery step; the recipe for a
  simulator beside the live service is written down (above).
- **Facts stale since Phase 2 in files this section had not touched** — LE 2M and the halved per-KB term
  (`CLAUDE.md`, `overview.md`, `archive/CAPABILITIES.md`, `WINDOWS.md`, `DAILY.md`), `FIRMWARE.md`'s "not flashed", the
  test and check counts (`README.md`, `IMPLEMENTATION.md`), `link slow` and "the next APK" in `DESIGN.md`. The
  edits to `CLAUDE.md` and `DESIGN.md` are measured facts only; no rule or design changed. Left as they are,
  for Adam's word on 0.63: the four statements `REMINDER.md` item 12 names.
- **Kept out of the session's scratchpad** (a directory under `/tmp/claude-1000/`, lost with /tmp):
  `research/mutate_core.py` + `research/mutations-73.json` (in the tree, committed with `6bba881`; all 89
  edits still apply to it); the phone's tails in `captures/2026-11-09-journal/`; and in
  `captures/2026-11-09-session/` the two battery summaries, the mutation runs' logs, the simulator walks'
  journals with their scripts and config, `glyph-subset-sizes.txt`, and the review and checker outputs
  (`captures/` is git-ignored: local only); a copy of the staged 0.62 at `~/.damage/backup/damage-wm-0.62.apk`.
The battery was run again on the tree (11:59–12:15): the counts of the Battery block above, and the phone build
left the 21:15 APK untouched (inputs unchanged), so the saved 0.63 is this tree's build. After it only help
text, comments and one printed sentence changed in `tools/journal_report.py` and `tools/glassdrive.py` (both
compile, the report on the saved tail is otherwise identical, lint 0); no Kotlin source was touched — which is
why one comment in `CachedText.kt` still says "a face packed this way is 3 KB". A second pass of three
checkers then read the corrections themselves (33 findings: the Silent Mode entry's "long-press" was a
touch-end, 0.57's regime notes were five, a gate's wording in `CLAUDE.md` restored, the recipe's ports and
shelf, older `REMINDER.md` lines); what was corrected after THAT pass is unread by anyone but the lead.

**2026-11-10, afternoon — Adam's second answer, the commit, the table patch read on glass, 0.63 staged, installed
and first read, the push, the PC deploy.**
- **His word:** "I wear my glasses during the drive, the case never leaves home"; he will "press both temples
  before I drive away, around 10:30pm tonight". So on 11-09 the glasses came off the charger when he left home
  (about 13:30) and were on his face, silent by his account, until he woke them at work. **That makes the
  second reading above the leading one (I, from his word and the journal): this build was in the firmware's
  Silent Mode for 46 minutes without telling the phone — no push, nothing from the 60 s READs — and acked and
  counted 527 frames in it.** A Silent Mode can go unreported here, and frames are not refused in it. The level
  reading 100 % until 14:27 is then the gauge's top band (§74 A3: 100 from raw 97 up), not the charger; the
  third reading of that afternoon to be withdrawn ("on charge until about 14:16"). What differs from the two
  presses the phone did hear of (11-09 22:32 leaving work; 11-10 14:19 arriving) is not known; the one that
  went unheard was the first press after the glasses came out of the case. `REMINDER.md` item 13 carries the
  reads: tonight's press, the next first-press-after-the-case, the stock branches of §74 A2, and a second cue
  for the shell so a missed push cannot leave it painting.
- **Committed on `main` (his word; pushed at 17:18, below):** `6bba881`, the §73 build and the only commit with
  code; the records and the survey in `de67f99` and the documents' commits after it.
- **The in-place table patch on the glass (M, RIGHT; LEFT runs the same steps and cannot report):**
  `glassdrive.py … selftest:firmware/vectors/v2-tablepatch.json` at 15:05:26–15:05:55 on APK 0.57, started after
  twenty seconds without input: all 11 steps match (scratch CRC, the refusal flag, the refusal record 19/5 on the
  last, refused-whole step), five live cache writes, the generation 3597 → 3601 — four accepted with data, the
  refused one moving nothing. `CLAIMS.md`'s row is regraded; the output is
  `captures/2026-11-10-selftest/v2-tablepatch-on-glass.txt`. The run dropped that session's atlas, as it says.
- **APK 0.63 staged at 15:06 (his word):** `~/.damage/damage-wm.apk` is 0.63 (versionCode 63, 27,218,512 B, the
  same bytes as `damage-wm-0.63.apk`); the setup page answers with it; 0.62 is
  `~/.damage/backup/damage-wm-0.62.apk`.
- **0.63 installed (Adam; the process up at 17:16:22, the session's `build` note 17:16:41.7) — its first 22
  minutes on glass (M, n=1 session, Main and Music only; `captures/2026-11-10-apk063/`).**
  - *The start.* A fresh process with no lease on record (the glasses' own lease and cache allocation carried
    over, status 4), so the whole atlas went up: eight fonts and one icon, 10,748 B resident, live at
    17:16:43.1 — 1.4 s after the build note; 16,127 B sent by +3.4 s with nine fonts and two icons live. The
    start before the note had re-sent the carrier CREATE five times, 10 s (§74 A5's class; the five `control`
    lines at 17:20:59 are those ids coming round, not a fault of the build). The closest pair with 0.57 is the
    line both journals carry, "8 font(s) and 1 icon(s) packed": 102,612 B at +7.0 s on 0.57's 14:19 wake,
    10,748 B at +0.33 s here — different windows on screen (0.57's three faces left as pixels were MONO, which
    this session never asked for).
  - *Twenty-two minutes (to 17:38:33).* 1,070 flushes, none refused; 23 cache writes, 25,771 B, 2.6 s of acks;
    24 glyph gains in 16 promotions, each "gaining" note followed by its "gained" (153–642 ms in the first
    five), no face's codes sent twice; 24,944 B resident of the 96 KiB share; no repack, no "stays pixels", no
    shortfall, no fault; the glasses' count agrees with every write (cacheGen 3601 → 3624); the refusal record
    stays 120/8 from the session's first second, as on 0.57's starts. The host drew 361 characters for want of
    a glyph, on 25 of 1,047 display flushes (the count is draws per paint, not distinct characters).
  - *The estimator.* "unmeasured" at the start, "measured — transfer 38 ms/KB (n=8), floor 43 ms (n=3): fast"
    4.9 s in, and one flip: SLOW at 17:25:11 on 72 ms/KB (n=9), floor 55. 0.57 had flipped seven times in the
    two hours before the install on about 60 ms/KB with the same floor: the link per KB at work that afternoon
    read about twice what it read at home and the day before. Why is unread.
  - *Left to watch (`REMINDER.md` item 0 has the reads).* (i) Music's forward-plane box (248×246) went out
    whole as 2.5–2.8 KB of pixels on each of the three paints that held host-drawn characters, twice as a
    gesture's first flush; 12 proof misses in all; cause not established (ten candidates in
    `final-check-findings.md`). (ii) Entries went live on a read-back one or two short of the generation count
    13 times (4 of the first 7 read-backs); all were counted later. This is the accepted exposure of "For Adam"
    item 3, measured for the first time; and outside the Reader the note's "asked again in 500 ms" does not
    run, so there the ledger cannot name a write that never landed. (iii) `handlerMs` on the Music time tick:
    25 / 31 ms against 0.57's 14 / 19 the same afternoon, not like for like (0.57's atlas had been dropped by
    the self-test; a freshly installed APK is one of ten candidates). `textMs` times the host's draws only —
    "For Adam" item 5's "`textMs` says how much" covers half of that cost; the layout walk is not journaled.
  One evening of use and a wake after a drive come before any conclusion.
- **Pushed and deployed (his word, 17:18):** `origin/main` at `de67f99` at 17:18:28 (the documents' commits
  after it change no code); `./gradlew :desktop:stageJar` then
  `sudo rc-service damage restart` — the jar's stamp `de67f99 2026-11-10T17:18:39`, the JVM up at 17:18:52 with
  §72's flags, ports 7300 / 7401 / 7403 / 7404 its own, the phone's files, feed, torrents, music and tmux
  channels attached within seconds, standby up and not claiming, nothing in the log but start-up lines.

## 74. Upstream and official firmware since 2026-09-19, read against our open items (2026-11-10)

Context for the reader: a personal device, the published patch method, display-rendering work. Read-only: Adam's
ask was to look at upstream of the custom firmware and at the official firmware "and see if any of the updates since
the last time we checked might be useful to us", without touching ours. Upstream history was fetched into the pinned
reference clones (nothing checked out or moved; the fork untouched; no build, no flash, no device contact). Eight
readers took one area each; the lead re-read on our own 2.2.6.10 image every site marked *verified* below. The
readers' full output (108 items, each with its source and how it is known) is
`captures/2026-11-10-upstream-survey/survey-108-items.md` (git-ignored). Nothing here is built or decided.

**What moved.** g2flash `306e42e` → `845f665` (20 commits, to 10-31): rebased from stock 2.2.9.22 onto 2.3.0.24;
the texture cache became a resource cache with ids, eviction and on-glasses compaction; display lists, depth, an
on-glasses animation timer; brightness control; ring reports forwarded before the stock filter; an idempotent page
enter; "fixes from glassly fork". faceclaw `8ceecb6` → `8b70585` (351 commits, 0.7.2 → 0.9.0). SybilSight-webflasher
(15 commits) archived official 2.2.10.10, 2.3.0.24, 2.3.2.14 and carries its own firmware line. openCFW (71 commits):
a second, seeded export of the SAME 2.2.6.10 image (8,853 functions, 3,329 named) and reconstructions of the case,
the gauge and Silent Mode. Official: 2.2.7.14 … 2.3.2.14 in the archives; 2.4.0.24 (late October) exists and is in
none of them.

**A. Facts that answer open questions — no flash.**
1. *The stock gates (verified: the call at `0x00473C96` → `0x0046B238`, and the drop branch after it).* The display
   task asks `SVC_Settings_UledCtrlCheck` before every panel refresh and drops the refresh when it says no: an update
   running, "glasses in box", or wear detection on and not worn (the three conditions are openCFW's reconstruction;
   "in box" = 5 V from the case, removal seen 3 s late). The check sits AFTER our copy hook (`0x00473C8E`, where field
   16 `presents` counts) and BEFORE our refresh hook (`0x00473CE4`, where field 15 `transferUs` is stamped). **So a
   frame counter that advances under a frozen transfer stamp is the glasses saying "nobody can see this" — and our
   own journal has the pattern (M; that the gate is its cause: I):** 2026-11-09 12:06:36–41, in the case, presents 313,205 → 313,211 with `transferUs` 2,770
   throughout; 14:16:50 onward the stamp moves with every frame. A rest-mode cue that needs no new firmware.
   The twin gate `SVC_Settings_InputEventCheck` refuses input in the box, not worn, or silent.
2. *Silent Mode, read end to end on our base (openCFW's reconstruction; the handler's branches verified by its
   reader at instruction level).* Both bars within 2,000 ms, both still held 1,000 ms later; a press while the
   reminder page shows is ignored; the push goes out at the request and again when the page exits; the status byte
   (settings +0x15, what the READ reports) is written only at the exit. A press yields no push when the page is
   showing, the two bars are not both held, the lens-to-lens send fails, or terminal mode / onboarding is on. The
   image path has no silent test of its own: refusal follows from the page being gone. That is a list of candidates
   for §73's press that left no trace, not an answer. Even's schema also has a phone-side setter
   (`deviceReceiveSilentMode`, strings "Handle silent mode from APP" on our base): rest mode could put the glasses
   into the firmware's own Silent Mode (the 2.7 %/h state) from the phone — untried, and a first write is Adam's call.
3. *The case and the gauge.* The case's firmware (1.2.57, the same bytes in every official bundle from 2.2.4.34 to
   2.3.2.14, ours included) carries "Disable charging since bat(%d) >= 98", "Standby, reason: gls bat full", "No
   reply from GLS_L for %ds, reset GLS_L" (strings read from the image we hold; the policy around them is openCFW's
   reconstruction: 5 V cut when both are full, re-checks on timers, a lens that stops answering the case's status
   query is reset at multiples of 180 s). The glasses' gauge is the nPM1300 with Nordic's library and reports 100
   for raw 97 and up (their reading). Together: why the level sat at 100 % for 16.5 h under a painted panel, why
   98–99 % is followed by `charging`, and two named mechanisms for the in-case restarts. The ~100 min period itself
   is still unexplained. The case also reports itself THROUGH the glasses (sid 0x81 pushes while docked: in-case,
   lid, the case's own level per 1 %, case on USB — faceclaw's measurement on 2.3.0.24; the strings are on our base;
   unverified here): a second rest trigger and the warning §70 lacked.
4. *The ring (verified: `0x004726CA` `subs r2,r2,r0; cmp r2,#0x64; bhs`).* The glasses' receiver drops every ring
   report, releases excepted, that follows the last accepted one by fewer than 100 ring ticks. The event-rate
   ceiling and the fast-spin loss are there, ahead of the radio (the tick's unit is unread). Stock 2.3.0 exempts a
   new touch-down report (type 10) that our base does not know: **do not move the R1 past 2.2.x while the glasses
   are on 2.2.6.10** (inferred from the receiver: the click after a touch-down would be dropped).
5. *The unanswered CREATEs (verified: `0x004DAC7E`–`0x004DAD0C`).* On our base a carrier CREATE returns with no
   reply and no start request while app 0xE0 is still registered — the cause of "carrier CREATE unacked — sending
   again" at every reconnect (four in six seconds on 11-09 12:06), and not the sid-0x01 prelude. What clears the
   registration a few seconds later is unread.
6. *For the out-of-Wi-Fi slow link: nothing upstream or official explains it.* The only contention upstream names is
   another audio stream. Two instruments it suggests, phone-only: read the PHY back after asking (one request can
   silently not land; upstream re-asks until both directions read 2M), and journal the last write completion beside
   the ack (it separates a phone that was slow to take the packets from an answer that came late).

**B. Candidates for the fork's next flash (Phase 3's), each small.**
7. *The fast interval is never asked for (verified: `0x00476F4E` `ldrh r0,[r4,#0x18]; cmp r0,#0x19`, reached from
   the 0xA3 branch at `0x004774AE`).* Stock counts any link under 31.25 ms as already fast, so Phase 2's 7.5 ms
   record is never requested and the link stays where the phone put it (15 ms / latency 1). Upstream replaced the
   test on 10-31 (`845f665`, `ble_link.c`: fast enough only at ≤ 11.25 ms and latency 0). On ours: one call
   retargeted, about twenty bytes of C. What it buys is modeled (upstream's claim that Android grants 11.25 ms);
   battery and the earbud's margin are unmeasured. **With it, a correction our build needs anyway** (the survey's instruction-level read,
   not re-read by the lead): our edit (3) submits the fast values under the slow mode byte, and the stock update
   handler asks again whenever the granted class differs from that byte — nothing shows it running today (no parameter change in any journal), and it would
   start on any phone that grants the request.
8. *Compaction on the glasses (`608ed1a`).* Stable ids, an evict of two bytes per id, a memmove on the glasses,
   nothing re-sent — against our measured repacks (77–103 KB, every face off 5–13 s). A smaller form keeps our
   layout: face-relative table entries and one "move" op. How much is left to save is known only after 0.63's
   glyph-subset packing has been read on glass.
9. *Three corrections found in other forks:* the context survives a restart and a re-flash (SybilSight measured it
   on 2.2.10; upstream says the same) and ours accepts it on the magic alone — a free check first: a context-held
   value across a `keeper: the glasses reset` note; the display gate's ownership is inferred from `direct_pending`,
   wrong in both directions (check the journal for refusal reason 14 first); one inflate stream kept for the
   session instead of a 34–40 KB allocation per decode. And one instrument: the restart reason, latched at boot,
   as a telemetry field.

**C. Design input for Phases 3–5, to read before their design pass.** Upstream now has what those phases plan: a
motion as a retained list with time-driven coordinates replayed by a 45 ms timer on the glasses, started by one
message; a screen buffer and a composition buffer, so an overlay never changes the pixels under it; strips drawn on
the glasses into cache surfaces. Where it does not fit ours: its expressions are f32 (our contract is integer-only
and vector-exact), the second buffer is 150 KiB per lens from an arena we have budgeted, and retained lists hold
cache references that our repacks move. No frame-rate figure is published.

**D. For the flashing conversation.** (i) Every flash of ours re-sends the bootloader, radio, touch, codec and case
images, all identical to what is installed; SybilSight sends the main application only, on its reading that the
bootloader component is copied straight into place with no staged check (its claim, its base; unread on ours — an
instruction-level read of our update service comes before any change to the flasher). (ii) The reversibility
picture sharpens: a lens whose application runs but whose radio does not was restored through the case's contacts
(their measurement, a full 2.2.6.10 image); an application that does not start still has no route but SWD.
Neither relaxes a rule in `CLAUDE.md`.

**E. Official firmware, and D1.** No official release touches an open item: the radio controller, codec and case
images are the same bytes from 2.2.6.10 through 2.3.2.14; no stock version enables LE 2M; the Silent Mode strings
are unchanged in all of them. The one official fix we lack is a frozen-link detector (2.2.10.10: "phone link
frozen … force close"), which matches the "scanning forever while Connected" note; a phone-side form needs no
flash. **D1 stands, on firmer ground:** the room below the update flag is 433 KB on 2.2.6.10 and 34 KB on 2.3.2.14
— an appended block the size of ours does not fit there — and every address-level aid added since August is for
2.2.6.10. Upstream itself keeps 2.3.0.24 as its base.

**Not done.** Nothing was ported, written to the fork, or tried on a device. The readers' claims that the lead did
not re-read are marked as theirs above; `CLAIMS.md` carries only the five sites re-read here. Two rows of ours that
openCFW's reading disputes (the gauge named as the BQ27427's object; `FORK.md` R0.5's pointer to that overlay) are
left for our own instruction-level read.

## 75. Rulings on §71–§73's calls; the menu's first paint; item 10's design pass; the fork's mutation sweep (2026-11-10 evening)

Context for the reader: a personal device, the published patch method, display-rendering work. Reads and
documents only. Adam's word that evening: yes to the lead's recommendations on `REMINDER.md` items 11 and 12;
chase the box that goes out as pixels; do item 10's design pass and make its calls; run the fork's mutation sweep;
all of it unattended, then a review. No code changed: nothing built, staged, deployed or flashed, no probe sent.
One throwaway test was written, run twice and removed (a copy is kept, 75.3). The phone's journal and log were read
over HTTP (`&tail=`), read-only.

### 75.1 Rulings (Adam, 2026-11-10: "Yes to your recommendations")

§73's calls (`REMINDER.md` item 12), as recommended:
- **A table patch is not held back until the generation count proves it.** To be built instead, with the next APK:
  the
  settled re-read runs everywhere (today only with a document staged), and a write the glasses took the ack for
  and did not count is a notice plus ONE re-send of that write. The gate itself waits for a real shortfall in the
  journal. Why: most read-backs read short at first (30 of 35 in 0.63's first 80 minutes, over 42 writes, none a
  shortfall), LEFT cannot report, and the mechanism is of the kind the reviews got wrong twice.
- What a face is packed with, the eviction for a face in use, the cache-metric layout, the estimator's ring (nine
  readings, three before a term counts), the settle-window re-ask and `simContract` stand as built. No row that
  packs whole faces. His eye on a Reader page (the earlier wrap) is still owed.
- The estimator's edges (65 / 35 ms/KB) are held for a few days of regime notes; the learned character sets are
  not persisted.
- The four statements that described the code before §73 are rewritten to what runs (this pass: `DESIGN.md` §6.3
  and its Cached text row, `CLAUDE.md`'s texture-cache bullet, `overview.md` §4).

§71–§72's calls (item 11), as recommended, all for the next APK:
- **Sync:** stamps within 2 s of each other are equal, on both sides (the figure is the lead's). Read since: the
  receiver stores each stamp shifted by its skew estimate (`SyncNet.kt`, `applier(k, v, t - skew)`), so the two
  copies of one record drift apart and each handshake calls some of them newer; `window.games.char.c24`'s stamp
  moved 17:00:57 → 17:01:00 between 17:16 and 18:24 in the phone's log (M;
  `captures/2026-11-10-wifi-lunch/log-1852.txt`). Left open by a tolerance: two edits of
  one key on both devices inside 2 s stay as they are until that key's next edit.
- **The journal:** rotated at process start once it passes 64 MB (the lead's figure) into a dated file; nothing
  deleted; archives served by name; beardos pulls copies.
- **A record of an uncaught error:** its trace written to a file at the fault, journaled by the next start.

**The slow link outside is closed as minor (Adam, the same evening: "no more tests, this is minor";
`REMINDER.md` item 13 (d)).** What the day read (M; isolated flushes under 400 B, and flushes of 1 KB and more
priced over that floor; `captures/2026-11-10-wifi-lunch/`):

| where (his word) | small-flush ack | per KB, over that row's own floor |
|---|---|---|
| his station, the phone in his pocket (18:10–18:30) | 60 ms median, middle half 48–72 (n=721) | 56 ms median (n=21) |
| the lunch table, the phone on the table (18:41–18:50) | 39 ms median (n=21) | 46 ms median, 24–61 (n=10) |
| outside with Wi-Fi on, and the minutes after he came in at 18:36 (18:33–18:40) | 134 ms median (n=12); the once-a-minute clock flushes 124–221 (n=7) | 88 ms (n=3) |
| outside, the phone's Wi-Fi off (18:51–18:59) | 87 ms median, middle half 58–126 (n=64); the clock flushes 94–230 (n=6) | 118 ms median (n=4) |
| back at the station, Wi-Fi on again (19:00–19:05) | 46–79 ms (n=6) | — |

Wi-Fi off did not make it fast outside (one outing), which weakens §73's leading candidate. The cause is not
established and is not being looked for. His word: the phone's Bluetooth also carries his earbuds and a watch, and
music plays only through the earbuds, from the Music window. **Item 0 (iv)'s "link per KB at work" is his
station's:** 56 ms/KB there over twenty minutes (the estimator's 72 at 17:25 was nine readings). At the lunch
table, the phone in front of him, the floor read 39 ms against the station's 60 — a clear difference — and the
per-KB term 46 against 56, which is inside the spread (n=10 and 21). Place, pocket and music are not separated
(I). (The first draft of this table priced every row over the station's 58 ms floor and read the table's term as
30 ms/KB; the review caught it.)

### 75.2 APK 0.63's first 80 minutes (M: the phone's journal, 17:16–18:37, one session)

- 3,369 flushes, none refused (the standard report's 3,386 from 17:16 takes in 17 of APK 0.57's last session). The
  atlas: 42 writes, 35,094 B, no repack, no "full" episode, 42 face extensions
  in 32 promotions, 10 fonts and 9 icons live. 41 of the 42 writes were counted at the last reading (3601 → 3642);
  the 42nd's read-back was taken in the second of its write and outside the Reader nothing asks again: it was
  counted eleven minutes later, at the next write's read-back (3643 at 18:44:34). Item 0 (ii)'s gap, seen once —
  for those eleven minutes a write that had not landed would have read the same.
- Input-started WINDOW bursts (n=125): first wait 105 ms median / 283 p90, first bytes 325 / 2,718.
- `handlerMs` 13 / 25 over every flush (not item 0 (iii)'s Music-tick comparison, which is still owed).
- The regime went SLOW at 17:25:11 (72 ms/KB, n=9) and did not flip again by 18:52.
- Battery 79 → 67 % in 1.3 h, 9.0 %/h against 7.4 lit (n=1, the install's traffic in it): watched, not a finding.
- `cacheMiss`: no-draws 239, **proof 90**, no-records 8. 59 of the 90 are in the 52 flushes that paint one rect
  whole (75.3).

### 75.3 The context menu's first paint goes out as pixels: two causes, both older than §73

**Measured on glass.** The 248×246 box at (196,54) of item 0 (i) is the shell's context menu (`MenuSurface`),
not Music's own. In the 80 minutes it was painted whole 52 times, 2,465–2,650 B each (median 2,589), every time
`proof`, never as draws — 37 of them with `unpacked` 0, so the host-drawn characters of §73 are not it. Repaints
inside the open menu (the cursor moving, a value changing) went out as draws 50 times.

**Reproduced on the simulator** (a contract-2 session, cached text on, the kerning test rasterizer; the test, its
two outputs and the journal tail are in `captures/2026-11-10-menu-proof/`):

| how the menu opens | the box |
|---|---|
| a tap (the window's handler opens it; rows of text lie under the box) | pixels, `proof` |
| a bare run on the loop (the menu's paint alone) | pixels, `proof` |
| the same with an empty title | one 54 B base and 9 draws |
| a tap, an empty title, no text under the box | one base and the 9 draws TWICE |
| a tap, an empty title, rows of text under the box | pixels, `proof` |

- **Cause A — the title's box covers its own rule.** A record's rect is the run's ink span by the face's whole
  line height (`CachedText.record`); the cached path's base blacks each draw's whole box (`Compositor.blackBox`);
  `MenuSurface.paint` draws its 2 px rule directly under the title's baseline, inside that box. The base loses the
  rule, the draw puts back only glyphs, and base + draws is not the truth.
- **Cause B — records left under the box.** `Shell.tapFocused` runs the window's handler, which opens and paints
  the menu, and then `composeContent()`, which repaints the content and the menu again. The frame's records then
  hold the content's strings under the box; only a slide drops records (`CachedText.dropRecords`). The cached path
  draws them into the result it expects. A rect beside the box whose string reaches under it fails the same way
  (the second `proof` of those flushes), and the menu's own strings are recorded twice.

Each alone is enough. Both are older than §73: the lines date from 2026-08-24 to 09-05, and the record's rect and
the base's blacking are as they were before `6bba881`. That is read from the code (I); no journal of 0.57 holds a
menu opened with cached text on.

**Proposed, not built** (a code change waits for Adam's word):
1. The base blacks the pixels a draw WRITES (its glyphs' non-zero levels), not its box. The class: `emitCachedAt`
   and `emitCachedV2`, the staged path, and `keep` / `keepEnd`, which it may make unnecessary. The proof stays the
   only judge.
2. An overlay drops the records its box covers before it paints: the menu, the keyboard, the notification box, the
   switcher and the wheel (the class: every painter that fills over content painted in the same frame). This also
   ends the doubled records.

The pin is the throwaway test made a gate: a menu opened by a tap ships as one base and its draws once, with no
`proof` miss. It fails on today's tree. Modeled from the simulator's shape (one base, one draw per string): about
0.3–0.6 KB where the glass sends 2.6, some 120 ms less per open at the station's link; unmeasured until built.

**The rest of the 90, not traced.** The journal counts reasons per flush, so which rect of a flush failed is
read from its shape (I). 59 of the `proof` counts are in the 52 flushes that paint the box whole (the box, and
seven times a rect beside it). The other 31, over 27 flushes: 19 flushes of small rects (10–116 B) in the band
beside the open menu at y=168 — (76,168 120×10), (444,168 120×10) and two 8×10 cells — which reads as Cause B's
second form; 5 flushes (9 counts) of rects of 14–73 B inside the open menu at y=206–218, each right after a
cache write; one repaint of the box's inside at 2.6 KB (17:16:45, after its face gained glyphs); and
(16,146 604×64) twice at 2.2 KB. T2's exit (`proof` at zero, `REMINDER.md` item 3) is not met on 0.63.

### 75.4 Item 10's design pass: the low-battery notice and rest mode

**Read for it (graded in `CLAIMS.md`).**
- The wear event the fork sends (V: the fork's own C, `~/damage-cfw/patches/settings_ext.c`): a notify on sid 0x10
  of ten bytes — field 1 = 3 (EVENT), field 2 = 0, field 5 { field 1 = 1 (`GLS_WEAR_STATUS`), field 2 = 1 worn /
  0 not worn } — sent from the stock wear handler's two transitions (the calls at `0x0049EC3C` and `0x0049EC9A`).
  Op 7 on field 101 sends the same event when the cached state is 1 or 2, and nothing otherwise.
- **Stock sends it only while byte +0x14 of its settings record is 1 (V, instruction level, 2.2.6.10) — the
  wear-detection switch (I: its use here, openCFW's reading of the panel gate, the schema's field):** both calls sit
  behind `bl 0x0049EAD8; cmp r0,#1; bne`, and `FUN_0049EAD8` returns byte +0x14 of the live settings record
  (`0x20072DA8`, from `FUN_0046B44C`). The cached state is the word at `0x20074EDC`. Whether that state is kept up
  with the switch off: U.
- The settings READ the transport already makes every 60 s carries that switch: device-info field 10,
  `wearDetectionSwitchRestored` (Even's schema; U on our wire — never parsed; a zero is left out, so a switch that
  is off and a field the firmware never sends read the same). It carries no wear STATE.
- The transport drops every frame on a service it has no handler for, sid 0x10 and 0x81 among them, without a log
  line: no log of ours says whether either arrives.
- The phone's urgent path sits behind Global `Phone notifications`, off by default (`ShellService.kt`'s
  `onUrgent`; `MUSIC.md` verdict 21). Global `Battery alert` (the ≤ 20 % pulse of `DESIGN.md` §4.1) has a row and
  no reader in the code.
- `DESIGN.md` §0 lists wear / unwear differentiation as not wanted, `wearnotify` "banked, unused" (§7.3 the
  same). Adam's ruling of 2026-09-21 (§70, §9.3) uses the not-worn event for rest mode; this pass reads that as an
  exception for resting only, and both lines now say so. Nothing else here tells worn from not worn.
- §74 for the rest: the stock panel gate, the case's sid 0x81 pushes (upstream's measurement on 2.3.0.24),
  upstream's three traps.
- **Unread on his pair, and what a trigger would rest on:** whether the switch is on; what the sensor reads in the
  closed case (§70's case with no charge kept transferring, so the switch was off or the state read worn: I); and
  what a rest saves — 7.4 %/h lit, 7.2 in the shell's own silent mode, 2.7 in the firmware's (§73); a released
  lease has never been timed by itself.

**The calls (the lead's; "For Adam" at the end).**

*The low-battery notice.*
1. Said when a glasses reading is below 20 % and not `charging`, with the latch open. The latch closes there and
   opens on a `charging` reading or one of 25 % or more. It lives in memory, is never cleared at a session
   boundary and is not persisted (an APK restarted below 20 % says it once more).
2. A phone notification on a channel of its own, and a notice on the glasses when the shell can paint (not
   asleep, the link steady). Asleep, the phone alone is told and the journal says so.
3. Gated by neither `Notify · Damage` (his ruling), nor `Phone notifications` (off by default: honoured, the
   ruling could not be met), nor `Battery alert` (which stays the pulse's row). Its off switch is Android's own,
   per channel.

*Rest mode.*
4. **Two builds: the first reads, the second rests by itself.** The trigger and the saving both rest on unread
   facts, and `FORK.md` §3 item 5 puts the measurement first.
5. **Build 1 (the next APK, with the notice).** The transport parses and journals the wear event (`wear` notes, a
   session's first report marked), device-info field 10, and every sid 0x81 frame (`case` notes; what does not
   parse, in hex), and names once per session any service it has no handler for. One op 7 query after each start's
   lease; no reply is a legal answer, so it is never waited on. One telemetry read on the 60 s poll while painting,
   so `presents` against `transferUs` is on record (§74 A1; it also answers item 13 (c)'s unread question at his
   next press, with nothing asked of him). A dev probe `rest=on|off` that does exactly what a rest will (item 6),
   for one timed hour. `journal_report.py` prints %/h by state: lit, the shell's SILENT, rest, the firmware's
   Silent Mode. Nothing in build 1 rests by itself.
6. **What a rest is:** the Silent-Mode path under a second reason. Frames stop, the lease is released, the page
   traffic sleeps, the 60 s READ and the paced check go on. The wake is a session rebuild, as the Silent-Mode
   wake is: a release takes the build's flags and cache with it and only a start arms them again (the lapse path
   in `Shell.kt` rebuilds for the same reason); a wake that re-arms without ending the link is not built, and
   whether the page outlasts a rest with no keepalive is unread. **The transport has to sleep with it:** its
   watchdog (`CfwTransportBase.watchdogTick`) stands down only while the transport's own `glassesSilent` is set,
   which a rest never sets — with the keepalive stopped it would probe the page after about 12 s of quiet and
   rebuild the session about 10 s later. The watchdog takes "the page traffic sleeps" (`pageTrafficWanted()`) as
   its condition, and so does any other reader of that flag in the transport. The shell's `glassesSilent` becomes a sleep reason
   (`SILENT`, the firmware's; `REST`, the shell's): every site that reads it keeps "asleep", and three differ by
   reason — the paced check, who wakes, the notice's words.
7. **Build 2's trigger, by what build 1 reads:**

   | build 1 reads | the trigger |
   |---|---|
   | the switch on (field 10 reads 1, or wear events arrive); "not worn" both in the case and on a table | not worn for 120 s with no worn report → rest; a worn report, an input event or the paced query's "worn" → wake |
   | the switch off — or field 10 never sent and no wear event after a deliberate take-off | turning it on is a settings write that hands the panel and the input to the stock sensor: Adam's call, after an evening with it on. Until then: the case's push and the gate pattern (a powered case only) |
   | "worn" in the closed case | wear cannot cover the case. The case's push if our base sends it, the gate pattern in a powered case; a case with no charge left is covered by the notice and his both-temple press alone |

8. The 120 s is a grace for a pair taken off for a moment or moved at the lid: a rest costs a rebuild and the
   atlas again on the way back (9.7 s for the Silent Mode wake, M, n=1). A Global `Rest` row (`off · on`) ships
   with build 2.
9. If the probe's hour reads near the lit rate, the levers in order: `Link` to balanced while resting
   (phone-side), then the phone-side Silent Mode write (`deviceReceiveSilentMode`; a first write is a probe, his
   word).
10. Item 13 (c): the shell acts on nothing new in build 1. If the telemetry read shows frames counted under a held
    transfer stamp in the firmware's Silent Mode, build 2 treats some minutes of that as asleep.

**The envelope (`FORK.md` §3 item 8).**
- *Cleared when.* The battery latch: by `charging` or 25 % only. The sleep reason: at a session start, as
  `glassesSilent` is today. The transport's wear state and switch: at `start()`, beside `glassesSilent` (upstream's
  trap: wear state does not cross a session). The grace's timer: by a worn report, a session end, the row off. A
  rest cannot lapse a lease (it released it); a rebuild is its wake.
- *Released when the write never succeeds.* The release write and the rebuild: as the Silent-Mode path has them
  (the rebuild is asked again on each paced check). The op 7 query: never waited on, and asked again on each
  paced check while resting, so a lost "worn" event costs at most one pacing (60 s). The notice's phone half needs
  no link.
- *Identity.* A rest episode is `silentGen`'s, as a silent one is. A wear event belongs to its session: delivered
  after it, it is dropped (`keepWhileDown`'s class, with SilentMode — a late "not worn" must not rest the next
  session). A session's first report is state, not a transition: it can start the grace, it cannot wake. The
  battery latch belongs to a discharge, not to a session. The level is RIGHT's reading; LEFT's is unread (§70:
  LEFT went first).
- *Other tasks.* Wear, case and battery events are emitted on the transport's notify thread and handled on the
  loop; the grace is a paced post with a generation, as `RestTick` is. LEFT cannot report; the wear notify is
  RIGHT's.
- *One read.* Each handler reads its event once; the grace's end re-reads the shell's wear state once, on the loop.
- *Siblings.* SILENT and REST (every `glassesSilent` site in `Shell.kt`); the transport's readers of its own
  `glassesSilent` (`watchdogTick`; `pageTrafficWanted`, the keepalive and the carrier refresh behind it);
  `handleTransport`, `keepWhileDown` and
  the seam's relay (`RemoteTransport`: a `wear` kind beside `silent` and `batt`); both transports' `start()`; the
  simulator (the wear notify, op 7, the switch byte, a sid 0x81 push), a pin for each before the shell keys on it;
  the phone's shell and the PC standby's (which claims only on sight and has no phone path: a PC-driven session
  says the notice on the glasses only).

**Not decided here.** The notice's and the row's drawn words (`DESIGN.md`'s, with the build). Whether a session
that starts on a pair already not worn should skip its atlas upload (it rests 120 s later either way). What the
status cell says while resting (`silent` today; a word of its own is a `Status.kt` change).

### 75.5 The fork's mutation sweep (`REMINDER.md` item 7; `~/damage-cfw` at `f20bac9`, pin `48172b62…`)

`python3 tools/mutate.py`, every site, detached: 19:58:56 → 20:10:26, 11.5 minutes, five of them one mutant's
300 s budget (the "couple of hours" was modeled). The log is `captures/2026-11-10-mutate/mutate-sweep.txt`.
- **96 single-line guards: 43 caught (42 by the vectors, 1 by `test_damage_ext.py`), 52 caught by nothing, 1
  leaves the harness not returning** — `damage_draw.c:329`, the image draw's record check: without it
  `run_vectors.py` did not return inside the budget. The tool reports that apart; it is a result, not a pass.
- Against §64.1 (39 caught of 106; 55 reachable ones caught by nothing): the bases differ — 106 counted the
  multi-line guards by hand, the tool matches 96 — and the 09-16 run's per-site list was not kept, so the delta
  is in totals only. By reason: every DRAW2 check is caught (8 of 8) and 10 of 13 lease checks (§64's `v2-gates`).
  The three lease checks with no pin are v1's: the cache write (`texture_cache.c:244`), the string draw (`:317`)
  and mode 15's (`:479`, never sent).
- The 52: 26 length, 10 record, 6 "no shadow" and 3 "no memory" (nine of the kind the host cannot reach), 3
  lease, 2 code, 1 value, 1 mode. **The other 43 are not 43 gaps** (the review's read of the sources; the lead
  re-read the v2 write loop's): at least 13 are a loop's SECOND read of a bound its first pass already checked —
  `damage_draw.c:386, 392, 441, 450, 451, 456`; `texture_cache.c:265, 269, 270, 276, 360, 365`; `zlib_glue.c:401`
  — there for a message that changes between the passes, which a fixed vector cannot do; their first-pass twins
  are caught (`damage_draw.c:427`, `texture_cache.c:238`). Several first-pass checks (`damage_draw.c:412, 415`;
  `texture_cache.c:233, 237, 345`) read as uncaught only because a twin refuses the same input: one mutation at a
  time cannot separate such a pair.
- **For a vector pass:** the clear cases are the v1 lease checks above. The rest wants a read per site — first
  pass or second, twinned or not — before a vector is written for it.

The patch sources did not change, so §65's fuzz stands. No vector was added.

### 75.6 Not built, and the calls made without him

**Not built — the next APK as these rulings and this pass scope it:** the re-read everywhere with a shortfall
notice and one re-send (75.1); the sync tolerance; the journal's rotation; the uncaught-error record; the two menu fixes
(75.3, on his word); the low-battery notice and rest mode's build 1 (75.4). After its reads: rest mode's build 2.
Beside them: a vector pass, after 75.5's per-site read.

**For Adam — each reversible:**
1. The low-battery notice ignores `Phone notifications` and `Battery alert` as well as `Notify · Damage` (his
   ruling named only the last), goes out on a phone channel of its own, and keeps its latch in memory.
2. Rest mode in two builds, the first of which only reads and has a manual probe; the 120 s grace; a Global
   `Rest` row with the second.
3. `DESIGN.md` §0 and §7.3 said wear / unwear is not wanted and `wearnotify` unused; his ruling of 2026-09-21
   uses it for rest. Both lines now carry that as an exception for resting only — his to confirm.
4. The two figures inside the rulings he said yes to (2 s, 64 MB) are the lead's.
5. The wording of the four rewritten statements, `CLAUDE.md`'s line among them.
6. A throwaway test in `core/src/test` for a few minutes (written, run twice, removed; the tree's code is as
   `6bba881` left it).

**The review of this section (one independent reader, 18 findings, each re-checked before it was applied):** the
lunch table's per-KB figure (priced over the wrong floor: 46, not 30); the two cache-write bounds named as
unproven (they are second reads; the first-pass checks are caught); the transport's watchdog missing from rest
mode's siblings; `DESIGN.md` §0's row; the grade of "the switch"; the flush count, the window labels and the split
of the 90. What it could not check: Adam's words (they are in the chat), and the sweep's clock times (the log
carries none).

## 76. APK 0.64 built: §75.6's builds, two review rounds and their fixes (2026-11-11 → 12)

Context for the reader: a personal device, the published patch method, display-rendering work. Adam's own window
manager for his own glasses on firmware he installed; this section records an unattended build on his machines, of
the scope §75.6 set and his rulings of 2026-11-10. **Every number below is measured on the simulator (the desktop
JVM and the model of the firmware) unless it says otherwise. Nothing of 0.64 has been read on the glasses, and its
phone half has not run on the device.** As written, APK 0.64 is built and not installed, and the PC service runs the
jar deployed 2026-11-10 (`de67f99`) — since staged and deployed, 76.13. Nothing was flashed; no probe was sent to the glasses.

The build ran on the local branch `wip/064` from `886d655` (stage commits `7488fe5` T0 … `7bb603d` R2's verify):
four packages, each built and then checked by a verify stage; review pass 1 in two halves (1a over P1–P2, 1b over
T0, P3, P4), four readers each with a second reader per finding; a fix round after each half (R1, R2). The lead's
notes, the stage reports and the decisions are in the session's scratch directory, not in the repo. This section
covers the tree to `7bb603d`. Review pass 2 (two readers) ran beside its writing; its findings and any fix round
after it are recorded after these blocks. Every stage started after 18:16 on 11-11 ran on one model at high effort,
with fewer agents (Adam's instruction); at 13:09–13:11 two workflows stopped on the account's usage limit and were
relaunched (R1a's partial edits kept as a diff and taken up).

### 76.1 What 0.64 is, package by package

**T0 — the desktop program's arguments; the mutation runner's verdicts** (after the 05:14 start, 76.6).
- `desktop` reads its arguments through one pure function (`parseArgs`) before `Config.load()`: `--help` prints the
  usage and exits 0; an argument it does not know is refused with one line and the usage, exit 2, and nothing
  starts. An empty list still starts the shell in `auto` with the preview, the service's `--transport auto
  --no-preview` still starts it headless, every tool flag parses as before (`CliTest`, 10).
- GG-7 (sweeps 2, 76.4): `research/mutate_core.py` removes the previous run's result files and reads gradle's exit
  status, so a mutant is never judged from stale files (`ERROR (gradle exit N, no results)`, not a verdict); verdict
  lines print `Class.name`; `--selftest`.

**P1 — the context menu's first paint (§75.3's two causes).**
- P1a, the compositor: a cached rect's base is the composed pixels with every pixel a draw WRITES black — until 0.63
  every draw's whole box — so a title drawn over its own rule proves (Cause A). Every inked rect is priced against
  its pixels: one that proves and costs more as draws ships as pixels (`dearer`), so text on a lit field ships as
  draws only where that is cheaper. A box no single shifted box can prove at a nonzero Depth is counted
  `two-planes` (a label on a failed proof, not a pre-check); `proof=N` counts boxes, not planned rects. The columns
  after a host-drawn character are read by the price (`Compositor.oldBox`), no longer kept out of the base.
- P1b, the shell: a painter that fills a region of the frame and paints it again drops the frame's records under it
  first (`Shell.retire`: the menu, keyboard, wheel, notice box, content, lens, exclusive and silent paints, every
  restore from an under-snapshot) — Cause B. Main's lens cuts a second line too long for its band 20 px before the
  progress blocks (or the band's edge) and draws its mark there: the mark used to sit in the rail's columns, where
  the next full repaint cleared it. Both arms changed (the lead's ruling): a cut detail is 292 px beside a progress
  (was 324) and 504 px without one (was 524).
- Simulator: the tap-opened menu box 301 B of pixels → a 54 B base and 10 draws; Main's lens 2,362 B of pixels
  (`proof`) → a 52 B base and 3 draws; a string over its rule 241 B → 76 / 83 B (contract 1 / 2); a Tmux-shaped lit
  row stays pixels (1,305 B, `dearer`). On glass the box went out 52 of 52 times at ~2.6 KB on 0.63 (§75.3).

**P2 — the cache count read everywhere; a shortfall is a notice and one re-send (§75.1).**
- The count has one reader (`pumpLedger`, op 1, `launchLedgerRead`) for atlas writes and staged strips alike; the
  read-back (op 4) judges presence, size and flags only. The base is read before the first cache write. A write the
  glasses acked and did not count is a notice and ONE re-send of that write; a shortfall never switches cached text
  off. Still no gate: nothing waits for the count before it draws.
- Count notes of an atlas-only reading are kind `atlas` (heads `count ok · pending · short (settled reading N) ·
  short · short again · over · re-based · unread · off`, `re-send counted · landed late`); a `stage` note means a
  strip was involved. Notices, source `DAMAGE · cache`: `cache/short`, `cache/lost` (R1 added two, below).
- A keyframe (≈20 KB) follows a counted re-send, and a repack or reset that drops unjudged writes. A dev probe
  `cache=miscount` exists and was never sent.

**P3 — sync, the journal, the record of an uncaught error (§75.1).**
- P3a, sync: a different value applies by strict stamp order; an equal value within 2 s (`STAMP_TOLERANCE_MS`) is
  the same record — no stamp moves, nothing is saved; records newer by more than 2 s flow both ways. A handshake
  frame's clock is stamped at its write, the receive time taken at its length prefix; `Shell.postSync` ends at its
  first statement for a record the store already holds. **Cut (the lead's): the value sums** — a different value
  inside the tolerance is left by the handshake and named by nothing until that key's next edit. A held record no
  longer runs the freshen: state that changes with no ring input (two of 15 `window.music.player` stamps in the
  11-10 log were a handshake's freshen, M) reaches the store and the PC at the next input-driven save, the next
  record for that key that is not held, or an orderly stop; a process that ends early restores the older record.
- P3b, the journal: renamed at a process start once past 64 MiB to `journal-YYYYMMDD-HHMMSS.jsonl` beside it; the
  fresh live file starts with a `journal` note naming the archive; nothing is deleted. `GET /journals` lists the
  archives, `/journal?…&name=` serves one, `tools/journal_pull.py` copies them to beardos (`--live` the live file
  too; pull before an uninstall).
- P3b, the record of an uncaught error (`UncaughtRecord`): the trace goes to `uncaught-pending.txt` at the fault; the
  next start journals an `uncaught` note and moves it to `uncaught-<time>.txt` (eight records a process, 256 KiB;
  the same fault again is appended and said short). With `Notify · Damage` off the last run's line is a log line
  and a journal note. Every start writes a `process` note; the phone's first start also journals up to five earlier
  exits from Android's `ApplicationExitInfo` (compiled, never run).
- `tools/check_apk_wiring.py`: a text gate over the start steps of both hosts and the built manifests (the phone
  module has no tests); run after `:phone:assembleDebug`.

**P4 — the low-battery notice and rest mode's build 1 (§75.4).**
- P4a, the reads: every sid-0x10 frame is journaled with its arm, flag and bytes (`wear` notes); one op 7 query
  (13 B) to both arms after each start's lease, never waited on; the READ's field 10 and field 14's presence named
  in a `wear` note (`switch on …` / `device-info field 10 absent … (fields present a,b,c)`); every sid-0x81 frame a
  `case` note (no CASE_INFO read); a service with no handler named once a session (`sid` notes); one telemetry read
  (13 B, both arms) on the 60 s poll while painting, so `presents` against `transferUs` is on record. The 60 s READ
  can put the shell to sleep and wakes it only on an explicit field-14 zero — whether the glasses send one is
  unread, so the push OFF is the wake the code counts on.
- P4a, the notice: below 20 % and not charging, with the latch open → a phone notification on its own channel
  "Glasses battery" (Android's default importance) and a notice on the glasses when the shell can paint. The latch
  opens again on `charging` or ≥ 25 %, and the phone's notification is withdrawn then (the glasses' notice is not);
  a leftover notification is cancelled when the app's stack starts. Asleep or with no session the phone alone is
  told; with neither a phone path nor a paint nothing is said and the latch stays open (`lowbatt` notes). The latch
  is judged at a reading's arrival and never replayed; a held level is dropped behind a live one.
- P4b, the sleep has a reason: `Shell.enterSleep(SleepReason, why)`, `SILENT` (the firmware's Silent Mode) or
  `REST`. A rest is the same path, entered by `probe:rest=on` (never sent) and ended by `rest=off` or any input
  event, which is consumed; it writes `rest` notes, raises no notice, never rings, and the cell reads `silent`. A
  cache write in flight and a read-back on its way are dropped at the entry with no keyframe (nothing is sent
  asleep; the wake's session start keyframes). The transport's watchdog never rebuilds while the page traffic
  sleeps (`pageTrafficWanted`: Silent Mode, a refusal-streak sleep, a rest), so a refusal-streak sleep is no longer
  rebuilt by it at ~23 s — the shell's 60 s check or a ring touch does it. `power` notes; `journal_report.py` prints
  the glasses' battery by state (lit, the shell's silent, rest, the firmware's Silent Mode) and a candidate block,
  "panel transfers against frames counted". P4's verify: an awake shell's refused rebuild is a `keeper` note, never
  `silent` (a `silent` note is the firmware's Silent Mode only).
- Not covered: a PC shell that claims a resting phone through the seam paints into no lease until it leaves; the
  owner's shell rebuilds at the hand-back.

**R1 — review 1a's fixes (P1, P2; 19 items).**
- The compositor and the paint sites: a mode-8 batch's count of sub-messages is one byte — the compositor gives out
  254 and keeps one for the hint (`Compositor.subsLeft`), and a cached rect past it goes to pixels in the same
  flush (`batch-count`); no split fill while a menu, the keyboard, the wheel or a furling notice floats
  (`Shell.surfaceFloats`; with Cached text off or `Slide fill = split`, a canvas that moved by itself under an open
  menu left the menu off the glass — read, not seen); two exclusive delta paints in one frame keep the newer records
  only; an empty list declares its damage; Main measures the string it draws (three sites and the name); the silent
  arm repaints a shown notice.
- The count: a re-send that cannot be judged — dropped at a repack or a reset, under `atlasFailed`, at the count going
  off, or acked with the count off — is noted and keyframed (four sites); an unanswered reading is asked again 2 s
  later on its own pump; three unanswered on a steady link raise `cache/off` once a session (the lead's call: staging
  is off for that session; not on a build without the telemetry bit); the verdict that turns staging off raises
  `cache/staging` in place of a third `cache/short`; no strip is staged while a re-send is unjudged; the read-back's
  epoch test precedes its flag; nothing is asked of the cache asleep; the pace's clock is read after the note's stamp.
- The harness and the tools: `calm` sees a count reading and cache work in flight (`Shell.cacheWorkInFlight`,
  loop-only, read inside `sampleIdle`; RD-N1 reaches a new face that gains no glyph in a live face; RB-7 has a pin);
  the two older held transports hand answers over in order; belief against glass from one loop sample; one wait
  helper that decides on one evaluation (four files moved; the class stands at 66 sites in 46 files, RD-5's at nine
  files); `journal_report.py` reads 0.64's cache lines (`--since` at the upgrade, "refusals by reason", "short on
  staged strips alone") and has a `--selftest`; the Music miss prints its state when it fails.

**R2 — review 1b's fixes (T0, P3, P4; 31 items, and six tool items built first in their own worktree).**
- The inbound path: the field reader refuses a negative length; one net around the router names a frame whose
  handler threw; the device-info note names its frame (a READ's answer said on a change of its shape, any other
  frame once per shape, at most 16) and the switch state follows the READ alone; a battery value outside 0–100 is no
  reading (`… — not a level, not taken`, said once); RIGHT's second copy of a telemetry reply is not journaled (the
  first such copy said: `a second copy of reply id N`); the low-battery note says when the phone did not show it
  (`the glasses only (the phone will not show it …)` / `nowhere (…)`); the phone's text has a big-text style;
  said-once notes carry the frame whole, the per-frame `wear` and `case` notes stay bounded at 96 B except a
  session's first longer frame.
- The stop and the sleep: the loop's drain keeps a flush's answer and a typed line queued behind the Shutdown for the
  next session, and a stop returns only after that drain (it joins the loop); a synced record behind the Shutdown is
  stored; a paced check asks nothing of a transport with no session; a rest is taken only where the transport can
  release the lease (`Transport.leaseOnDemand`; through the seam's client `rest=on` is refused, "rest from the host
  that owns the radio"); the settings are the store's from construction (the phone's error sink read `Phone
  notifications` before they loaded); R1 verify's defect (item 31): a re-send still queued when the count goes off
  stays owed until its last ack, or until what drops it says so and keyframes, once.
- The process start: a shell or `--host-only` start on a data directory another process holds exits 4 before it
  touches the journal (`instance.lock`, claimed first and held for the life of the process; measured: closing a
  second descriptor of a locked file drops the process's POSIX lock, so a second claim in one process is answered from
  the claims map); the banner prints `?token=…` and names `config.json` (lint `SEC001`); the usage admits only what
  the parser runs; "the same fault again" compares the first 32 frames; a start loop on one fault keeps eight
  records and one counter line rewritten in place (said at n ≤ 8 and at powers of two); a record cut at the limit
  still names its root cause; the phone's start steps are caught and said (insurance); the `process` note carries
  the archives' count and total.
- The tools: a signal no longer leaves a mutant in the source (`<file>.mutate-orig` beside it, a hard link, put back
  at any start; exit 143 / 129; one run per tree; checked by the lead under a real gradle: a caught entry with its
  reason, then a SIGTERM mid-entry → 143, the same inode and time, nothing left); a test that never ran prints
  `NOT RUN`, a declared entry `NO PIN (declared)` (29 entries printed `NOT CAUGHT BY` before); `journal_pull.py`
  decides a set-aside by content, keeps no live copy an archive holds and never prints the token; the wiring gate
  judges by content and reads code outside string literals; `journal_report.py` closes a state at a process's own
  start notes and counts `count ended — `.

### 76.2 What is new, where

- **On the wire (phone → glasses):** one op 7 WEAR_QUERY (13 B) to both arms after each session start's lease (and
  on `probe:wear=query`); one telemetry read (13 B, both arms) a minute while painting; a re-send of a cache write the
  glasses did not count (once per write) with its keyframe. No display encoder changed.
- **On the glasses:** the notices `cache/short`, `cache/lost`, `cache/staging`, `cache/off` (the last two never
  ring the phone) and the low-battery notice; Main's lens's cut second line; text drawn on lit pixels where draws are
  cheaper (that a draw leaves what it does not write is the model's and both patch sources' reading, unread on
  glass); a whole-lens repaint after a re-send that could not be judged.
- **On the phone:** the channel "Glasses battery"; the last run's uncaught-error line; `GET /journals` and
  `/journal?…&name=`.
- **On disk:** the journal renamed past 64 MiB at a process start; the uncaught-error record's files; on the PC,
  `instance.lock` in the data directory and exit status 4 for a second process on it (under the supervisor a
  refused start repeats every 5 s, one `damage.log` line each); the start banner without the token value; pulled
  copies under `~/.damage/phone-journal/`. New note kinds: `wear`, `case`, `sid`, `lowbatt`, `rest`, `power`,
  `journal`, `uncaught`, `process`.

### 76.3 The numbers (at R3, the final battery, `7a6583f`, simulator)

| gate | result |
|---|---|
| `:core:test` | 932 of 932 (926 at R2's verify, 699 at 0.63), run as four class groups (117 / 217 / 186 / 412) — one command is ~600 s of gradle, past a ten-minute tool limit |
| `:desktop:test` | 32 (22 at 0.63) |
| `desktop --selfcheck` | 485 PASS, three times (484 at 0.63) |
| `desktop --snapshot` | 57 renders; the notice renders' body lines as at R2 (the clock and the link-rate digits differ) |
| `tools/lint.py` | 0 findings; `--selftest` 7 of 12 rules covered |
| `:phone:assembleDebug`, then `tools/check_apk_wiring.py` | builds; 17 lines, all ok; the merged manifest carries versionCode 64, versionName 0.64 |
| the tools' self-tests | `mutate_core.py` 45 · `journal_report.py` 16 · `journal_pull.py` 26 · `check_apk_wiring.py` 26 |
| mutation lists, `--check` | 89 / 73 / 76 / 56 / 100 / 48 / 59 / 10 apply (`-73`, `-75-p1`, `-75-p3`, `-76-p2`, `-76-p4`, `-76-r1`, `-76-r2`, `-76-r3`) |
| rates, twenty uncached runs a class | 20 of 20 for twelve classes: `OverlayCachedPaintTest`, `GlyphSubsetShellTest`, `StagingTest`, `AtlasRepackTest` (R1's verify); `QueueWhileDownTest`, `SilentGlassesTest`, `WatchdogTest`, `RestModeTest`, `SyncToleranceTest`, `WearCaseWireTest`, `LowBatteryTest`, `UncaughtRecordTest` (R2's); at R3 `StagingTest`, `WearCaseWireTest`, `LowBatteryTest`, `MainLensTest` 20 of 20 and `GlyphSubsetShellTest` 5 of 5 (249 s a run) |

Not run in this build: `--epub-check`, `--music-check`, `--games-check`, `--feed-check`, `--card-render` (nothing of
theirs in the diff); the differential fuzz and the fork's sweep (no patch source and no display encoder changed).

**The mutation sweep (`research/mutate_core.py`), by list:** P1's 74 entries — P1a 34 (32 caught), P1b 28 (19), its
verify 12 (6); R2 removed one entry listed twice (73). P2's 56: 51 caught, 5 named with no pin. P3's 76. P4's 100:
P4a 61 of 61, P4b 29 of 29, its verify 10 more, all caught. R1's 48: 42 caught, 6 named. R2's 59: 55 of 56 caught at
its verify plus R2v-01…03, R2b-11 declared with no pin; 17 re-pointed older entries caught. T0: 26 hand edits of
`Main.kt` (33 results) and 10 of the runner, all caught (scripts in scratch, no list). R2's tool items: 89 guards
undone one at a time, 89 fail the case that names them. The guards no pin names are listed per stage in the reports.

### 76.4 The sweeps and the reviews, in numbers

| pass | read | confirmed | went to |
|---|---|---|---|
| sweeps 1 (11-10 23:35, read-only on `886d655`) | twice-read ~300 · boundary-clear 174 · wait-no-escape 240 | 2 · 5 · 3 (+2 uncertain) | P5 |
| the fork's busy word (same pass) | FBW-1…4 | FBW-1, FBW-2 findings; FBW-3 refuted; FBW-4 uncertain | findings only (a change needs a flash) |
| sweeps 2 (11-11 00:40) | identity-guard 143 · one-sibling 290 · green-gate 105 · loop-cost 179 | 2 · 8 · 8 (inferred, no mutation run) · 6 (1 refuted) | P5, P6, P7; GG-7 built in T0 |
| review 1a (P1, P2; snapshot `716da79`) | 26 findings | 23 (1 refuted, 2 uncertain) | R1, 19 items |
| review 1b (T0, P3, P4; snapshot `b194706`) | 36 findings, 3 new from the second readers | 32 (2 refuted, 1 uncertain) | R2, 31 items + 6 tool items |
| R1's verify | — | 1 defect (a re-send queued when the count goes off), 9 smaller | R2 items 31 and 27; 76.9 |

None of the sweeps' confirmed findings is covered by P1–P4. Sweeps 1's are modeled from the code (P5 writes each pin
first); of sweeps 2's, OS-1 and OS-5 were measured in the saved phone log and the green-gate ones are inferred. Review
1a found no wrong-pixel regression from P1–P2's own code, review 1b no daily wrong-pixel defect. FBW-1: no gate
reaches the deferred half of either handshake (the host harness is one thread — a harness capability, not a patch
change). FBW-2: the cache pointer's release is still load / test / store / free where the slots and the scratch use an
exchange; the reported interleaving does not hold, and what remains needs a switch inside a three-instruction window
on dev-only or two-pool-worker paths. FBW-4 turns on whether the context survives a lens restart on 2.2.6.10 (§74 item
9's check).

**The fork's vector pass, designed 11-10 23:15 (read-only; built with 0.65):** of 53 sites, 26 are reachable, 16
answered first by an earlier check, 6 need a harness capability (3 an allocation failure, 3 no shadow), 5 are not a
guard as the sweep assumed; no wrong guard. Six new vectors, 83 steps (`v1-shape`, `v1-gates`, `v1-mode15`,
`v1-batchmax`, `v2-shape`, `v2-window`): in scratch copies each of the 26 reachable mutants fails `run_vectors.py`
on them; the sweep would read 69 of 96 (assembled per site, not re-run). The simulator records nothing for mode 15,
though `FIRMWARE.md` §4 states its refusal order (a three-line change for `v1-mode15`), and §4 wants three sentences
(mode 10, mode 8's structure, mode 9's "at least") before the vectors land. The not-returning mutant of §75.5 removes
the call that fills `img`; with the call kept and only the refusal dropped, four existing vectors fail. `mutate.py`
wants a call-preserving operator and must end its child at the budget (one left from the 11-10 20:00 sweep ran a core
for 3 h 17 min, ended by the lead at 23:17). Mode 23's capture-rect refusal is caught only through that operator's
effect; `v2-shape` steps 12–14 pin it.

### 76.5 Read while the build ran (M: APK 0.63's journal on the phone, read-only)

- **His 22:23 press** (`REMINDER.md` item 13 (a); `captures/2026-11-10-silent-press/`): the shell in its own silent
  mode from 22:02:22, one clock flush a minute; 22:23:00.164 the last flush acked; 22:23:10.151 the `silent` note
  "glasses asleep — the firmware's Silent Mode is on" (the push arrived); 22:23:11.029 `SYSTEM_EXIT (type 7, source
  0)`; no flush after; the 60 s READ still answered at 22:25:06 (38 %). The leaving-work press was reported on 0.63
  as on 11-09 (n=2 for that case). The case that failed — the first press after the case at home — is still unread.
- **18:23–22:23, the "before" for P1** (`report-063-2225.txt`): 5,257 flushes, none refused; 5,781 rects shipped as
  draws over 5,214 flushes; pixels by reason `no-draws` 412, `no-records` 159, `proof` 143, `growing` 82; the atlas
  42 messages, 29,886 B, no repack, 32 extensions in 28 promotions; 210 host-drawn characters over 45 flushes;
  battery 68 → 38 % in 3.93 h (7.6 %/h, lit and the shell's own silent mode). The regime left SLOW at 22:01:22
  (29 ms/KB, n=9, floor 53), the only `link` note of the four hours; SLOW had stood since 17:25:11. Not chased.
- **Loop cost, 18:23–22:25 (phone, debug variant):** Σ handle 192,158 ms over 5,214 flushes (1.3 % of a core); WINDOW
  no-input 81 %; one cluster 1,671 flushes / 98.8 KB / 63.7 s of handle on a 2,800.37 ms period (the PC's tmux
  `statusLoop`); the mirror scan ≈116 s, unjournaled (a dead zone of 14 / 30 ms after an ack at rest, measured
  indirectly); a save ≈100–150 ms on the loop 2 s after a burst (indirect; store 218,834 B, the player record
  191,178 B, 1,415 queue entries); all-draw gesture flushes `compressMs` 17 / 77 / 202, `compressN` 11 / 19 / 20
  (n=107). P6's input.
- **Device-info frames arrive unasked (RG-1, from the kept tails):** 64 one-percent steps 33–35 s apart while charging
  under Silent Mode (11-10 00:16–00:57, APK 0.57); at the one process start on record (11-10 17:16:42, 0.63) a level
  was journaled before the reset check — so either an unasked frame at connect or the capability READ's answer now
  carries the block, against `CLAIMS.md` row 283 (M on the upstream build, 08-31). 0.64's note names its frame: a
  note naming `09-00 cmd 2, the start's READ` contradicts row 283 on the fork's build; `09-01 …` says the start's
  level was unasked. The simulator's `capabilityReadCarriesDeviceInfo = false` ("as the glasses do") waits on it.

### 76.6 The 05:14 start of a second shell on the PC, and its two corrections

P2's verify stage ran `desktop/build/install/desktop/bin/desktop --help` at 05:14:12 on 11-11. `Main.kt` knew no
`--help`, and any argument list without a tool flag went to `runShell`: a full standby instance (`auto`, a preview
window on Adam's display, the real `~/.damage`), built from the wip tree. Adam saw the window and asked. Measured: it
was ended by the lead with SIGTERM at 05:18:29 (it exited in 1 s); it could not bind :7300, :7401, :7403 or :7404
(the service held them; it retried every 5 s); it read the music library and qBittorrent's loopback API and re-wrote
`~/.damage/feed/sources/{8bt,xkcd,slashdot,smbc,popular}.json` at 05:14:13–14; it wrote nothing to `journal.jsonl`
(modified 11-10 22:30:26) or `state.json` (the service's own saves at 05:09:08 and 05:19:08 stand). hci0 was not
powered, so no Bluetooth to the glasses was possible; no keeper claim was logged. The service (up since 11-10
17:18:52) was not restarted and kept its phone connections. Its console output carried the browser replica's URL
with the token — the line the service writes to `~/.damage/damage.log` (0644) at every start; it reached the build
session's transcript once as tool output, in no file a stage wrote and in no outside request, and is repeated
nowhere. The same stage ran `rc-service damage status` once (read-only).

**Corrections.** (1) The first note said the instance made ~50 reachability probes of the phone's port. It made
none: the standby loop goes on to the next pass before `SeamProbe.probe` while the content port is not bound
("content port busy — another instance? not claiming"), and its own log shows the port busy throughout; "probing
<phone>:7402" is the start banner (read at the code; P2's verify read the same). (2) So the status line corrected
on the strength of (1) stands as first written: the only phone contact of the build's session is the 22:34 journal
fetch.

Fixes: a rule for the build stages (the `desktop` binary takes tool flags only); T0; R2's lock (a second process on
one data directory exits 4 — since P3 such a process would rename the service's journal) and the banner without the
token.

### 76.7 Stage slips and harness lessons

- **Slips** (each told in its report): P3b ran `git stash` / `pop` once (to run the report tool as it was); P3's
  verify ran `git checkout` of the manifest once (its own probe edit); T0 ran `--selfcheck` twice and two real-gradle
  mutant runs; R1a ran `git stash list` once (a read); R1b removed two scratch probe lines by hand; R2's tool verify
  watched its guards on scratch copies; R1c put scratch edits back from its own copy, never through git. P2's verify:
  the 05:14 start and the `rc-service` status call (76.6).
- **A rig that holds the glasses' answers hands them over in order, later arrivals queued behind** (P1's verify): the
  transport's own lost-ack line is the read that says a shared-frame scene was what it claims; "deterministic" had
  been claimed for a pin that missed 22 % warm. R1 swept the class (the two older held transports).
- **A pin that passed alone failed 13 of 13 beside another class in one JVM** (P3b, found before its commit): the
  rig's pipe reader asked the stream for its position, a pipe refuses, and the reader ended at once.
- **P3's verify fixed two:** another fault behind the same one was journaled as one short line
  (`UncaughtRecord.pickup`, `parse`); the wiring gate did not see a call by its full package name.
- **The model's `setSilent` is not atomic** (mode before push): the simulator can deliver a refusal ahead of the
  Silent Mode push — the order of F10's residue (76.9).
- **R1c's `RestModeTest` miss** (`:497`, `expected:<3> but was:<4>`, 1 of 1 full run, 0 of 6 alone) was the count taken
  between the two arms' releases; R2 reproduced it exactly with a 300 ms scratch delay, fixed it and a second site.
  The readers' disagreement on RH-1 is settled by R2b-08 (the paced branch's mutation, caught at "a rebuild
  follows"): the second reader was right. The two refusal-streak tests now paint; 5.6 → 0.8 s and 6.6 → 1.6 s.
- **The Music miss** (`MusicWindowTest.windowGrammarAt480`, 1 of 4 full runs on P4's trees, 6 of 6 alone, cause not
  proven): its failure now prints `shell.quiescenceReport()` and the link state; no miss reported since.
- **R2's verify pinned three guards no pin named** (R2v-01…03): with the clear at a re-send's last ack removed nothing
  failed — the staging pace stayed shut for the session and the next sleep said the re-send again; a counter line
  rewritten over a longer unreadable one left its tail; the path transport's forward of `leaseOnDemand` (no host
  builds a `PathTransport` today, so it has no daily effect).

### 76.8 Corrections to earlier records

- **§75.5's "inseparable twins" does not hold:** the five first-pass checks (`damage_draw.c:412, 415`;
  `texture_cache.c:233, 237, 345`) separate once a sound entry or glyph precedes the malformed one (76.4's design).
- **`FORK.md` Phase 2's envelope, (d): "the save-under slots and the cache pointer move under one state word"**
  is wrong as written: the cache pointer is under none (FBW-2). `REMINDER.md`'s line had it right; `FORK.md` is
  corrected.
- **§34.2's "the mirror scan is zero" does not hold** on 0.63: ≈116 s over four hours (76.5).
- **§66's decision 5 and (f)** ("the atlas check reads the same ledger"; "the atlas check and the stage check read one
  ledger (a shortfall with atlas chunks in it switches cached text off …)"): since 0.64 the count has one reader
  (`pumpLedger`, op 1), the read-back judges presence, size and flags, and a shortfall never switches cached text
  off. §66's "asked again on the next idle pump": since R1, 2 s later on its own pump.
- **§41.4's list of `cacheMiss` reasons:** 0.64 adds `batch-count`, `two-planes` and `dearer`; §57's "`planes` is no
  longer a miss reason" still holds.
- **§73's mutation runner:** `--selftest` exists; verdict lines print `Class.name`; `ERROR`, `NOT RUN` and `NO PIN
  (declared)` are not verdicts.
- **§36.3's `Shell.enterSilentGlasses`** is `Shell.enterSleep(SleepReason, why)` since 0.64.
- **`CLAIMS.md` row 283** is open again (76.5); the row says so.
- P2's verify commit message says "50 caught, 6 named": 51 and 5. `P4-spec.md` (scratch) cited
  `GlassesSessionCore.kt`; in this tree the code is `FaceclawBleCommunicator.java`.

### 76.9 Not built

Into APK 0.65 (`P5`–`P7`, decided in the scratch decisions files):
- **P5, the class-sweep fixes:** sweeps 1's ten confirmed findings; IG-1, IG-2, GG-1…5, OS-7, OS-8; RC-N1 (pumps
  submit into a session the transport is ending; item 8, part b, with R1 verify's d — the `cache/off` notice inside
  a restart the transport began); RH-5 with P4 verify's a (a release coroutine of the session before turns
  `leaseWanted` off under the next start; item 3); RE-4's sibling (`running = false` ahead of the final save).
- **P6, loop cost:** LC-7, LC-1, LC-6 (1)(2), LC-4, LC-2; RB-1 (a menu or keyboard cancel ships its restore as pixel
  rects), item 6, measured first.
- **P7, notices, windows, tools:** OS-1…6, GG-6, GG-8 (`--epub-check` honours its directory; T0 carries it); RD-7's
  other 46 files (item 10); the last-run line as a fault on glass (item 2).
- **The fork's vector pass** (76.4).

Left, with the reason:
- `tapFocused`'s second compose (CPU; nine windows' commit handlers lean on that repaint); `planOps`' order (1 KB over
  19 flushes); a hold of `pumpAtlas` on an open count; a periodic save tick (76.1, P3a); a CASE_INFO read.
- The deliberate uncaught-error probe; a pull by the PC service; the urgent channel for the last-run line; a delete
  route or compression — each his call (76.10).
- The value sums (cut); the applied-record path's synchronous save on the loop.
- RD-3 (refuted: one small control read per batch); RC-1 (iii); RC-6's missed-push form; RE-5's reorder (refuted:
  at most one re-handshake); RF-2 (a) (the lock removes the sequence); RG-3 step 2 (`unsay()`); RG-5's read to RIGHT
  alone (it changes what is written to the glasses on an inference).
- P4 verify's b and e (test-only, or nothing reads it after a stop); c and d go to rest mode's build 2 (76.10).
- R1 verify's b (the unanswered pace is on the wall clock and gates the base), c (no build without the telemetry bit
  is installed), e (`pendingCopies` has no cap — loud, once), i (the furl's snapshot siblings; `Notifications`'
  raw measure): listed for review pass 2.
- Named at R2's verify and handed to review pass 2: `parseSilentRestored` moved by any block-bearing device-info
  frame; op 7's answer to LEFT's forwarded copy writing a second "worn again" note; a keyed window push behind the
  Shutdown dropped by the drain; an `Error` from a `dropped` callback ending the drain early; the loop's `!running`
  arm; `InstanceLock`'s overlapping arm.
- A driver that claims a resting session through the seam (76.1, P4; the seam stays as it is). F10's residue: a
  refusal that reaches the shell before the Silent Mode push is handled awake — its signature is an `atlas` note
  `cached text off — the glasses refused a cache write: …` (or a `fault` note `imgres: …`) inside the second before a
  `silent` note.
- Seen by the builders, not touched: `LinkState.inFlight` lags submit, so a burst can submit past the window; a rect
  that is not inked is never priced (the tap-opened keyboard ≈1.1 KB as draws against 641 B as pixels in the rig's
  face, modeled); the rail's track gap after a sub-2 px notch (seen on the simulator); `StagingTest` missed twice
  on wall-clock windows (1 in 40; P1's verify rewrote one wait).
- F16 (`atlasReset` clears `atlasInFlight` under a chunk in the air; reach: the self-test's live writes only).
- Rest mode's build 2 (by design: after build 1's reads). Anything on glass or on the phone.

### 76.10 For Adam

His calls:
1. **Installing 0.64**, and every `glassdrive.py` line after it — PRESENTED arming, the timed `rest` hour,
   `cache=miscount`, `wear=query`. The wear-detection switch, a phone-side Silent Mode write and any flash stay his.
2. **T2's exit** (`REMINDER.md` item 3): `planes` cannot occur. Proposed: "`proof` at zero, `two-planes` reported
   beside it" — tens a day expected (rects no single shifted box can prove at a nonzero Depth).
3. **Main's lens, his eye:** the 8 renders in `captures/2026-11-10-build064/main-lens/` (a cut detail 292 px beside a
   progress, was 324). The arm without one (504 px, was 524) was not in his ruling; the lead changed it as a defect
   (reversible).
4. **Sync: sums decide?** (offered, outside his ruling): an equal value sum → the tolerance, a different one → strict
   order. As built a different value inside 2 s is left and named by nothing.
5. **The last run's uncaught-error line:** as built it follows the error path (with `Notify · Damage` off, his
   setting, a log line and a journal note). Offered: always the phone's urgent channel, as the low-battery notice.
6. **The archives:** pulled by hand; offered: the PC service pulls on its standby pacing; a delete route or
   compression once they pass about 1 GB (modeled 0.7–3 GB a year).
7. **One deliberate uncaught error on the device** (not built): it ends the APK's process once and reads the whole
   chain — file, note, line. Until then the phone half is unread.
8. **A limit on restarts:** a start loop on one fault is bounded (eight records, one counter line); two different or
   alternating faults are not, and on the PC a fault after the pickup repeats every 5 s without limit.
9. **Journal notes whole or bounded** (the lead's call): said-once notes carry an unknown frame whole; per-frame
   `wear` / `case` notes are bounded at 96 B. Whether the no-truncation rule reaches journal lines is his.
10. **The telemetry read to RIGHT alone** would halve the replies at the source; on an inference, not built.
11. **The config token** reached one build stage's transcript (76.6), no file and no outside request. Rotating it
    (`config.json` and the baked secrets file: an APK build and a service restart together) is his call.
12. **Which keyed window push wins** when one lands behind a stop (R2b's find; today the next session shows the
    window's older data until its next push).
13. **Rest mode's build 2:** a typed line during a rest is delivered (a replica keyboard's line is not an input
    event); any input type, an unknown one included, ends a rest.
14. **A loss of staged strips alone** still re-sends an atlas message and keyframes (P2's leftover (b), narrowed
    in R1): whether it should spare the atlas both.

The lead's calls in the build, each reversible:
15. Text on a lit field ships as draws where that is cheaper; the cacheMiss words `two-planes` and `dearer`.
16. Sync's 2 s decides only "same record"; a different value keeps strict order; the value sums cut.
17. A keyframe (≈20 KB) after a counted re-send, when a repack or reset drops unjudged writes, and after a re-send
    that could not be judged — a whole-lens repaint, once.
18. Two boxes that can now appear on glass, neither rings: `cache/off` (the count not answered three times on a
    steady link; staging off for the session) and `cache/staging`.
19. The low-battery channel at Android's default importance (one sound, no heads-up); a leftover notification
    cancelled when the app's stack starts (a second sound if the pair is still low); when the phone will not show
    it the note says so and nothing says it again.
20. A rest ends on any input and that input is consumed; a rest writes no notice and never rings; the cell reads
    `silent`.
21. Dev probes built and never sent: `cache=miscount`, `rest=on|off`, `wear=query`, `sim=…` (SIM target only).
22. On the wire: one 13 B op 7 to both arms at every session start; one 13 B telemetry read to both arms a minute
    while painting.
23. A refusal-streak sleep is no longer rebuilt by the watchdog at ~23 s; the shell's 60 s check or a ring touch does.
24. The desktop program refuses an argument it does not know (exit 2); a second process on one data directory exits
    4 (a lock that cannot be tried logs one ERROR line and the start goes on — the builder's call); the banner prints
    the URL without the token value.
25. The kept uncaught-error file: eight whole records, then one counter line; a record cut at 256 KiB less 512 B
    keeps its root cause. Insurance catches on the phone's start steps.
26. The wiring gate's checks 6 and 7; input events that ask for a wake already on its way are journaled once per wake;
    an awake shell's refused rebuild is a `keeper` note. Not covered: a PC shell claiming a resting phone.

For APK 0.65 (built with P5–P7, not in 0.64):
27. **The first line of 0.65's summary: `Notify · Damage` off will no longer mute the apps' own notices** (OS-1; on the
    captured day 27 Tmux alert boxes, 13 a minute apart). The rows that turn each off: Tmux `Alerts` and the
    per-session mute, Torrents `notifyDone` / `notifyErrors`, Music `notifyRoute` / `notifyYt`.
28. Answers to his own gesture show whatever the row says (OS-2); Now Playing's time moves at Music's 5 s pace once
    Tmux stops asking every 2.8 s (faster is `CARD_PACE_MS`, his call); one 2-byte ring-clear image at each session
    start (IG-1); Feed's open article survives a session restart; Reader no longer parses the open book at each
    session start.
29. Not built, his word: LC-3, LC-5, LC-6 step 3, a non-debuggable daily APK (the one lever on every phone CPU number).

### 76.11 What is next

1. Review pass 2's adjudication and its fix round, the final battery, the version (0.63 → 0.64, versionCode 64), the
   squash onto `main`, the push, the build and the staging (0.63 kept in `~/.damage/backup/`) — the lead's, recorded
   after this section.
2. **Adam installs 0.64** (his word). Then the first day's journal: after the install `/log` shows "uncaught-error
   record installed (previous handler …)" and the journal a `process` note with the same words — the only read of
   the phone half; the phone's first start renames its journal (grown since August, size unread), so
   `&tail=2000000` returns only the new process's lines, starting with the `journal` note; pull the archive with
   `python3 tools/journal_pull.py --live` in a quiet minute (it shares the radio). Then read: the wear event's arm and
   flag; op 7's answer with the switch off; field 10 and a field-14 zero in a READ; sid-0x81 pushes; the frame that
   names the start's level (row 283); the menu box's first flush against 0.63's 2.6 KB; `proof`, `two-planes`,
   `dearer`; the first `count` notes and any `cache/*` notice; the price's own CPU — `compressMs` and `compressN` on
   flushes whose `cacheMiss` holds `dearer`, against the same windows on 0.63 (`assembleMs − truthMs − compressMs`
   cannot see it).
3. **The PC deploy — DONE 2026-11-12 02:48 (76.13: the journal set aside, the lock taken, the log read).** The pair
   "77 newer there" / "77 wanted" five minutes apart (a late handshake costs two full sync rounds, each record saved on
   the phone's loop — modeled): **READ 2026-11-12 09:56 (M, the PC's `damage.log`): 0 such lines in the seven hours
   since the deploy, against 545 in the last 3 MB the old jar wrote — gone with the PC deploy alone (P3's tolerance;
   §77.6).** Still to read: the flush gap at each `:x4:09` / `:x9:09` handshake against the minute before, after the
   PC deploy alone and again after 0.64 — it is in the phone's journal.
4. **The timed rest hour** (his word; `DAILY.md`'s recipe).
5. **APK 0.65 = P5–P7 and the fork's vector pass**, started after 0.64 is staged; a day of 0.64 on glass is P6's
   "before".

### 76.12 Review pass 2 and fix round R3 (2026-11-12, simulator)

Review pass 2 was two readers on `7bb603d`, with no second reader behind them: A read the compositor, the shell's
paint sites and the cache count (P1, P2, R1); B the process starts, the inbound path and the first launch (T0, P3,
P4, R2). Neither found a defect of daily use. R3 built three findings, one sibling and one comment (`7a6583f`;
numbers in §76.3; mutations `-76-r3` 10 of 10 caught, P4a-11 re-pointed after 2B-1 and caught).
- **2A-1, built.** A notice's body was wrapped raw and drawn substituted: a character the face lacks that measures
  nothing (a joiner, a control code) came back as an 8 px `?`, and a full line lost its tail to `Draw.fit`, on no
  other line. `Notifications.bodyLines` substitutes each paragraph before the wrap; no other shell surface wraps
  external text (Reader, Files, Feed, Torrents and Music wrap their own; listed, not changed).
- **2A-2, built.** A cache-count reading the glasses never answer was asked every 2 s for the session and held both
  cache-write lanes, said by one journal line. Now it ends at its third unanswered ask (a bound by asks, no clock;
  the count's two labels only — the start's reset check reads a null as the session's end, and the read-back's
  bound was ruled not built), the three-in-a-row bound switches the count off, and `cache/off` says the cause (not
  asked, with the reason; not answered, with the asks) and names Page staging only with its row on. A late answer
  is dropped by its id.
- **2B-1, built.** A session that starts while the glasses say Silent Mode is on writes no op-7 wear query; one note
  says so, and the wake's session asks. Where the start's READ carries no device-info block — the glasses' form of
  that READ, as the model records it (2026-08-31) — the transport cannot see Silent Mode there and the query still
  goes (shown on the model; unread on glass). Holding the query to the session's first device-info READ is not built.
- **Item 31's sibling, built; its pin reads a note.** The re-base cleared the re-send owed while the re-send was still
  queued; it now keeps it, as the count-off does. In the one rig found (a re-send lost, a re-base, then a refusal)
  the keyframe came either way, from two messages the rewind re-cut and nothing judged; the field shows only in the
  note's "and a re-send owed". The consequence A named (a strip read in the re-send's interval) was not reached.
- `LinkState.worn`'s KDoc said "cleared at every session end"; the CFW transport clears it at a start only — the
  comment says so now. The version is 0.64 (versionCode 64).

Judged and left (A):
- b, the unanswered pace on the wall clock: needs a backward clock step inside 2 s of an unanswered reading; if ever
  built, all three paces together on a monotonic clock.
- e, `pendingCopies` without a cap: asleep, one small object per canvas move for the sleep, freed at the wake; awake,
  254 or more moves with no room in the window cost one refused flush and one fault box.
- i (first half), a slide under a furling notice: not reachable from input — every furl starts in
  `handleNotificationGesture`, which runs only while the box is focused.
- Smaller: the count-off with one re-send message acked and one not can keyframe twice (bounded; a reading launches
  only with the atlas queue empty); a canvas split's Run after a move into exclusive mode restores a notice snapshot
  never invalidated (the box repaint covers the same rect). The Base arm and the `cache/off` wording were built above.

Judged and left (B, the six named items and the smaller notes):
- `parseSilentRestored` acts on any block-bearing frame: older than 0.64; field 14 means the same in any frame.
- The forwarded copy of op 7 writes a second "worn again" note: one line per session start; nothing acts on it.
- A keyed `runOnShell` push behind the Shutdown is dropped by the drain: older than 0.64; needs the key on `Msg.Run`
  (P5, if Adam wants it).
- An `Error` from a `dropped` callback ends the drain early: only a VM error can, and it reaches the process handler.
- The loop's `!running` arm drops a transport event without `keepWhileDown`: not reachable.
- `InstanceLock`'s overlapping-lock arm closes its new channel: needs a second spelling of the directory (a symlink).
- The phone's `startStack` throwing after `shell = sh`: the last run's line reaches logcat and the journal only; no
  such throw is known.
- The low-battery hook's six binder calls on the loop, once per discharge: no disk, no network.
- `ShellService.onCreate`'s file I/O on the main thread: bounded; the archives' stat count grows with their number.
- A second `ShellService.onCreate` in one process logs a WARN: only after an outside stop.
- The PC's last-run uncaught-error line reaches `damage.log` and the journal only: as P3 built it.
- Every uncaught PC exception, dbus-java's routine ones too, spends the eight-record budget; the next start journals
  up to 256 KiB as one note line.

Not read by the readers:
- A: 0.63 code 0.64 did not change (`GlyphAtlas` packing, extension, repack and promote; `CachedText.layout`; the
  `Staging` registry and ring); the staged-draw path past `emitStaged`; `LinkEstimator.kt`; R1c's test helpers; the
  mutation entries; the wake path's order after a Silent Mode sleep (inferred).
- B: `check_apk_wiring.py`, `mutate_core.py`, `journal_pull.py`, lint's SEC001 and the fixtures (`journal_report.py`
  only in `power_report` and `chain`); `GlassFirmwareSim` past wear, case and device info; `SyncNet` past the skew and
  diff; `Persistence.load`; item 31's field lifetime past its four hunks.

Not built: the same bound at the atlas read-back (`cacheCheck`, op 4 — ruled; on glass since 0.63, read there 11 of
11); the wear query held to the session's first device-info READ (above).

### 76.13 Pushed, staged, the PC service deployed (2026-11-12 02:44–02:49)

After R3's battery the lead ran the four content checks from the installed build (`--epub-check ~/books`: every book
OK, 2580 of 2604 images decode; `--music-check`, `--games-check`, `--feed-check`: all pass), squashed `wip/064` onto
`main` as one commit, **`26ed20a`**, and pushed it (the tree is `299d0f1`'s, byte for byte). This block's own commit
is documents only.

- **APK 0.64 is STAGED, not installed** (`~/.damage/damage-wm.apk`, 27,379,964 B, versionCode 64 / 0.64 read from the
  APK; the setup page serves it). APK 0.63 is kept as `~/.damage/backup/damage-wm-0.63.apk`. Installing is Adam's
  word. Until then the phone runs 0.63 against the new PC jar — the pairing §76 walked in code; this start is its
  first run (M, below).
- **The PC service runs `26ed20a`** (deployed 02:48:05 under the standing mandate: the lead had held it on an
  assumption Adam corrected on 11-12, and had told him it would follow the push; the old jar kept as
  `~/.damage/backup/damage-0.63-de67f99.jar`). Its first start, read from `damage.log` and the journal (M):
  `journal.jsonl` 79,742,959 B set aside as `journal-20261112-024805.jsonl`, the new journal opening with the
  `journal` note and the `process` note ("uncaught-error record installed (previous handler none)"); `instance.lock`
  taken; the banner's replica line carries `?token=…` and the token's value is nowhere in what this start wrote; all
  four ports up; the 0.63 phone attached to the files, torrents, feed, music, tmux and sync channels within the first
  seconds; no `[W]` or `[E]` line. `damage.log` itself still holds earlier starts' banners with the value (§76.10).
  Going back: copy the kept jar over `~/.damage/damage.jar` and restart; the older jar ignores the lock file and
  appends to whichever `journal.jsonl` is there.
- Not yet read: the handshake pair and the flush gap §76.11 item 3 names (a day's journal), and anything of 0.64 on
  the glasses. (The pair since read on the PC: none in seven hours — §76.11 item 3, §77.6.)

## 77. APK 0.65 built: P5–P7, the fork's vector pass, review pass 3 and fix round R4 (2026-11-12)

Context for the reader: a personal device, the published patch method, display-rendering work. Adam's own window
manager for his own glasses on firmware he installed; this section records an unattended build on his machines, of
the scope §76.9 sent to APK 0.65. **Every number below is measured on the simulator (the desktop JVM and the model of
the firmware) or on the PC unless it says otherwise. Nothing of 0.65 or of 0.64 has been read on the glasses, and the
phone half of neither has run on the device.** As written, APK 0.65 is built on the local branch `wip/065` — not
pushed, not staged, not installed; APK 0.64 (`26ed20a`, pushed) is staged and not installed; the PC service runs
`26ed20a` since 11-12 02:48 (§76.13); the fork has one local commit, `f9ba7c6`, not pushed. Nothing was flashed; no
probe was sent to the glasses. **Since pushed (`b833713`), staged and the PC service deployed — 77.12.**

The build ran on `wip/065` from `a2392d6` (tag `wip065-base`): seventeen commits, `a75bcf2` … `2ebff0d`. P5 in three
build stages and a verify stage; then P6, P7 and the fork's vector pass; then review pass 3 (two readers, read-only, no
second reader) and one fix round, R4, which set the version (versionCode 65, versionName 0.65). One stage ran at a
time, each on one model at high effort (Adam's instruction of 11-11). The lead's notes, the stage reports and the
decisions are in the session's scratch directory, not in the repo. Ruled at 0.65's start: review 2's 2B-1 on the
glasses' READ form and the op 4 read-back's bound by asks are not built (77.9). This section covers the tree to
`2ebff0d`; the push, the staging and the PC deploy are the lead's, recorded after it.

### 77.1 What 0.65 is, package by package

**P5a — the shell's session boundaries** (`a75bcf2` items 1–4; `3927f98` items 5, 6, 11, 12 and RE-4's sibling).
- A flush answered after its session ended is journaled, not judged: a start clears the in-flight map and names the
  last session's unanswered ids in its `queue` note; the loop's drain re-posts only when the loop left through the
  Shutdown, and journals what it drops by kind.
- The three failure streaks are per session and read the link once (`steady`); a link end's sweep counts toward no
  streak — the transport publishes the ended state before its sweep fails the work.
- The session stamps move at a start's first lines; a lease change asked during a start is refused (`control` note);
  a rebuild runs only in the session it was asked in (`keeper` note) — RH-5.
- An input (the ring, the lens view, a replica) that arrives while a start is in progress is dropped, counted and said
  in the start's `queue` note, not replayed into the session.
- The input reserve yields: two idle ticks in a row with the reserved slot held and no completion between them give
  that tick's pump the whole window (one `link` note an episode).
- The host's urgent hook runs under the fault path's try (a throwing hook ended a Silent-Mode start); GG-3's three
  pins; item 12 (GG-1) is not built — both its mutations were already caught by existing pins; the final save runs
  before `running` goes false (a synced record that arrived during it was overwritten).

**P5b — the transport's start gates and the wide drain** (`137749b` items 7, 8 and RC-N1; `73b21b3` item 9;
`d38be50` item 10; `c2c5189` items 13, 14).
- DRAW2 is decided once, from the cache size the session got: under 128 KiB (64 allocated, a refused op 5, a bad
  size) a session draws v1 shapes and does not arm it (`keeper` note). Daily sessions get 160 KiB, unchanged.
- A session that is ending takes no flush (dropped with a `link` note and a rollback); the control lane drops Hub,
  Settings, BothArms and Launch work while not running — a RELEASE still passes, an ACQUIRE is dropped. The publish of
  `started = false` before the disconnect is not built (ruled). RC-N1 is closed by P5a's streak fix and this together
  (its pin fails only with both removed); its pump half is not built.
- The three start gates on a Damage build (telemetry, the cache size, FLAGS_SET) end when RIGHT's write fails on any
  attempt, not only the first's; `armFeatures`' early returns write `keeper` notes; the reset check names its cause.
- **A recorded decision changes for one case (item 10):** a wide flush's drain parked behind a lost image ack is nudged
  by the stall tick after 10 s with no image ack and written at the depth the held slots leave (2 behind one lost
  ack), its budget stated at that depth; its ack releases the earlier message (§34). The `stall` fault is unchanged; a
  `stall` note says "wide flush written at depth 2 after N s without an image ack". With nothing in flight the path is
  the old one, line for line. Before: frames waited for the msgId counter to come round (~14 min on the phone,
  modeled). A wide DELTA of 9–16 rects in that place is refused at depth 2 and recovers through a `flush` notice, a
  `resync` ring and a keyframe, ~40 s (simulator) — not built further (77.9).
- GG-2: `EmitRulesTest` pins the emit's own refusals (the budget refused before a fid, its two edges, FID004, GEO001
  and GEO002). GG-4: four `PreludeTest` pins on a new `StartRig`, each losing the first write of one kind; the prelude
  re-send's race was not entered in 20 runs.
- R1 verify's §5.2 b, read only: after R3 the 2 s pace between unanswered count readings is still on the wall clock;
  a backward step inside it holds every cache write for the step's length, at most twice a session. Not built.

**P5c — a host counter against firmware state kept per boot** (`3f11876` item 15; `866e04e` 16; `9c469aa` 17;
`79eb7de` 18, 19).
- **IG-1: every session start clears the glasses' fid ring** with mode 7 sub 0 (`07 00`, an image message on LEFT,
  CompressMode 0) after the warmup's ack, awaited in the warmup's shape (re-sent on its 10 s threshold, one shared
  deferred); the host's fid allocator is not restarted; any end but the session's own is one `control` note and the
  start goes on; not sent when the start's READ says Silent Mode. Why: a new phone process or PC claim starts its fids
  at 1 against the 16 the glasses kept, and the 0.63 session's whole first paint is one delta with fid 1 (n=1, M);
  within ~5 s of an earlier instance's first frame that paint is skipped with no refusal (by reading, and the pin on
  the simulator). The fact it rests on, read at instruction level on stock 2.2.6.10 (V): an image message whose body
  is `[7][0]` is answered like any other — the status-4 result goes out before any body byte is read, and the fork's
  patch sites in that function come after it (`CLAIMS.md` row 128). That the clear is applied before the next image's
  decode is I.
- IG-2: a packet of an ended session's message is still written but is not applied to the mirror its end reset; the
  count is one `control` note at the stop. The wire is unchanged.
- GG-5: the sleep pins read the carrier refresh and the lease's acquires over the quiet stretch (two counters on the
  model). OS-7: the simulator transport promotes the model's `image` events to faults, as the mirror tee does. OS-8:
  the seam carries `linkIntervalMs` and `linkLatency`.

**P5's verify** (`43dc00f`, tests and the list only): every item applied as decided, item 8 as the challenge's
corrected fix. It pinned item 10's drained branch — the path every keyframe behind a pipelined delta takes on the
phone, which no rig reached because the model acks inside its own write (removing its return wrote a false `stall`
note on each such keyframe). Its focused reads named four items for review 3: the wide delta at depth 2 (above); the
clear's re-ask queuing one copy every 10 s while the window is full (R4 item 5); item 5's yield firing once during one
long multi-message flush; a rebuild asked just before a stop running during the final save.

**P6 — loop cost on the phone** (`d3357eb` items 1–3; `9e13412` item 5).
- LC-7: one `loop` journal note a minute when anything ran — handler time per message class (`n / total / max` ms),
  the pumps and the mirror scans apart, the rows scanned. `journal_report.py` prints a "loop time" table, drops the
  submit lines' `mirrorMs`, and prints P5's `queue` / `control` / `stall` notes (their text had been dropped).
- LC-1: a render request from a parked window composes nothing (Main, Settings and the window shown still recompose;
  EXCLUSIVE only its own window); Tmux asks only when its list, its config or a printed age changed.
- LC-6 steps 1 and 2: a save reuses the queue array built from an equal list; the async save copies the records under
  the lock and encodes on its writer thread, an encode that throws being a save that did not land. On the simulator
  (the desktop JVM, not the phone) 17 save ticks took 86.9 ms → 22.7 ms.
- LC-2: the mirror check compares the rows the model's panel was written in since it last answered
  (`takeChangedRows`) with the rows the completed flushes touched, read in place under the model's monitor, and
  compares whole at a session's first check, after a failed or rolled-back flush, while a disagreement stands and once
  a minute: ten one-band flushes scan 320 rows, were 9,600.
- LC-4 (the merge price) and RB-1 (a menu's restore as pixels) are not built (77.9).

**P7 — notices, windows, three tools** (`2938686` items 1–6; `897c936` items 8–11; item 7 was T0's).
- OS-1: with Global `Notify · Damage` off the shell no longer drops an app's own notices; the row is the WM's own
  events (`DESIGN.md` §4.5) and each app keeps its own rows.
- OS-2: the menu and keyboard catch blocks, a failed save and the phone's last-run line are faults, shown whatever the
  row says (the failed save urgent, as before; the save-failure latch per session); ten answers to Adam's own gestures
  carry a new `answer` flag past the row, and a tap still only dismisses them.
- OS-4: Music Mode's visualizer ticker posts keyed (it queued 8 messages a second while the shell was down). OS-6:
  Feed raises its announce floor at a start and never lowers it. OS-3 steps 1–3: an open Feed article is kept across a
  session restart of the same instance, every explicit navigation ends an armed re-open, and a re-open armed over a
  loaded list reloads it. OS-5: the Reader does not open the open book again at a session start.
- GG-6: lint's SYM002 walk reads a literal nested in a template (both quote forms, a body over lines) and decodes
  `\uXXXX`; the three data lines it then reported carry `lint:allow-symbols` with their reasons (Epub's U+FFFD, drawn
  only through `Draw.dynamic`, as '?'; Tmux's wait patterns, never drawn). GG-8: `--epub-check` reads DIR (else the
  configured shelf) and exits 1 on zero books or a DIR that is not a directory. RD-7: 61 two-evaluation test waits in
  43 files moved onto one evaluation, two left. `--snapshot`'s Files icons were a harness defect: its icon wait now
  decides on one evaluation, and `11-files-locations` came out identical over eleven runs.

**The fork's vector pass** (Damage `8225835`; the fork `f9ba7c6` on `damage`, local). Six vectors, 83 steps
(`v1-shape`, `v1-gates`, `v1-mode15`, `v1-batchmax`, `v2-shape`, `v2-window`), pin the 26 refusal guards of the
fork's C that no gate proved; their expectations come from the fork's `run_vectors.py --write`. The simulator models
mode 15's three refusals — the header's length, the lease, the string's length, in `FIRMWARE.md` §4's order — at the
top level and as a batch's sub-message (`v1-mode15` failed all three steps on both lenses before it). `FIRMWARE.md`
§4 states mode 10, mode 8's own checks and mode 9's "at least". In the fork, host tooling only (77.4).

**Review pass 3** (two readers on `8225835`) and **fix round R4** (`2ebff0d`, which carries the version): 77.5.

### 77.2 What is new, where

- **On the wire (phone → glasses):** one image message at every session start, `07 00` (mode 7 sub 0) on LEFT after
  the warmup's ack — 39–60 ms a start (M on the phone path, read by P5's challenge), re-sent after 10 s if its first
  ack is lost, not sent when the start's READ says Silent Mode. Behind one lost image ack, a wide flush goes at depth
  2 after 10 s without an image ack, and its ack releases the lost one. A re-sent start image (the warmup, the clear)
  whose wait has ended is not written once it holds a window slot; the one copy already waiting for the slot an ack
  frees still goes. With two image acks lost and nothing acked after, a non-input frame takes the input's reserved
  slot after two idle ticks (5–10 s). Fewer flushes from parked windows: Tmux's push every 2.8 s from the PC no longer
  recomposes the screen, ends a running slide or repaints an open menu or keyboard. An ending session writes no flush
  and no Hub, Settings, BothArms or Launch work. A session whose cache is under 128 KiB does not arm DRAW2. A push from
  the window the wheel previews is composed mid-spin: +22 B inside a flush that goes anyway, no added flush
  (simulator).
- **On the glasses:** with `Notify · Damage` off, the apps' own notices (27 Tmux boxes on the captured day, 13 a minute
  apart — the P7 stage's count from APK 0.63's journals, M), the faults (a menu row's or the keyboard's failure, the
  failed save, the phone's last-run line) and ten answers to his own gestures. Now Playing's elapsed time and bar at
  Music's 5 s pace (`CARD_PACE_MS`) while Tmux is parked — on 0.63 about every 1.8 s, driven by Tmux's push. The Tmux
  "wants input" notice with the pane's whole line (it was cut at 80 characters and could split a surrogate pair). An
  open Feed article kept across a link drop, a Silent wake or a rebuild. The wheel's preview repainted for a push from
  the previewed window.
- **On the phone:** a touch during a start in progress is dropped and journaled; the Reader no longer parses the open
  book again at each start; Music Mode's visualizer no longer queues while the shell is down; with `Notify · Damage` on
  and `Phone notifications` off, the sink's courtesy box beside a fault (the existing shape, now also beside the
  last-run line; 77.10).
- **In the journal:** the `loop` note, a minute. New texts under `queue` (the last session's unanswered ids, inputs
  dropped during a start, what the drain dropped), `link` ("the input reserve yields", a flush an ending session
  dropped), `control` (a lease change during a start, the fid-ring clear's three texts, packets not applied to the
  mirror), `keeper` (a rebuild not run, flags not armed, DRAW2 not armed) and `stall` ("wide flush written at depth N
  after N s without an image ack"). A start image's re-ask says "queued again" while the window is full.
- **In the tools:** `journal_report.py`'s loop table and the three note kinds printed (`--selftest` 19, was 16);
  lint's SYM002 walk (three more `--selftest` cases); `--epub-check DIR`; `--snapshot`'s icon wait;
  `check_apk_wiring.py`'s step list names the new last-run call. **In the fork:** the host shim's hex reader is linear
  and refuses a malformed line (it accepted `0g`, ` a`, `-1` and the like); `tools/mutate.py` gains a call-kept
  operator (the guard's condition still evaluated, its result ignored; both verdicts printed) and ends each gate's
  process group at the budget, at Ctrl-C, SIGTERM and SIGHUP.

### 77.3 The numbers (at R4, the final battery, `2ebff0d`, simulator)

| gate | result |
|---|---|
| `:core:test` | 1023 of 1023 (1013 at the vector pass, 1012 at P7, 996 at P6, 979 at P5's verify, 932 at 0.64), run as four class groups (151 / 202 / 233 / 437; 123 classes) — one command is past a ten-minute tool limit |
| `:desktop:test` | 35 (32 at 0.64) |
| `desktop --selfcheck` | 485 PASS, three times |
| `desktop --snapshot` | 57 renders; against P7's set every difference sits in a known run-to-run region (the clock, the bottom line, Music Mode's visualizer, Feed's ages, the disk-free figure) |
| `tools/lint.py` | 0 findings; `--selftest` 7 of 12 rules covered, three more SYM002 cases |
| `:phone:assembleDebug`, then `tools/check_apk_wiring.py` | builds; 17 lines, all ok; the built APK carries versionCode 65, versionName 0.65 |
| the tools' self-tests | `mutate_core.py` 45 · `journal_report.py` 19 · `journal_pull.py` 26 · `check_apk_wiring.py` 26 |
| mutation lists, `--check` | thirteen apply: 89 / 73 / 76 / 56 / 100 / 48 / 59 / 10, then `-77-p5` 73 · `-77-p6` 27 · `-77-p7` 20 · `-77-vp` 4 · `-77-r4` 10 |
| rates, twenty uncached runs a class | at R4: 20 of 20 for `SessionBoundaryTest` (13 tests), the Tmux classes, `PreludeTest`, `FidRingStartTest`, `PendingAckReleaseTest`, `QueueWhileDownTest`, `SilentGlassesTest` and R4's count-wait test; `MirrorSpanTest` and `GlyphSubsetShellTest` 5 of 5; **`ParkedRenderTest` 18 of 20** at R4, 40 of 40 after the lead's fix to its slide test (below). At P5's verify: fourteen classes × 20 and `GlyphSubsetShellTest` × 5, no miss |
| the fork's host gates (at the vector pass) | `run_vectors.py` 34 PASS · `run_self_test.py` 26 agree (8 skipped) · `test_damage_ext.py` pass · `verify.py` output identical before and after, pin `48172b62…` |

**The mutation sweep (`research/mutate_core.py`), by list:** P5's 73 — 60 caught, 13 declared with no pin; six older
entries re-pointed and caught. P6's 27 — 21 caught (P6-20 since R4's pin); the six without a pin are redundant on an
exact model, defence in depth, without a production caller, or needed only past the divergence episode cap (review 3
B). P7's 20, all caught. The vector pass's 4, all caught. R4's 10 — 8 caught, R4-06 and R4-10 declared uncaught;
P5a-28, P5b-25 and P5c-05 re-pointed and caught again. R4 item 7's guard is in the desktop module, outside the
runner's reach: its pin alone watches it.

**`ParkedRenderTest`'s miss — the test's own timing, fixed by the lead (`7c13bf2`, test only).** Both misses are
P6's `aParkedWindowsRenderRequestLeavesARunningSlideToFinish` ("the slide is still running after the five
requests"): 2 of 20 in its class, 1 of 20 in the class without R4's new test, 0 of 20 alone. Cause, read and then
measured: the simulated link frees a window slot the moment its model answers (`ackMs` delays only the
completion), so a slide there is never held by the window; its seven steps ran out within the pumps the five
requests themselves bring, and the test passed only when its off-loop poll caught the first steps (a cold JVM is
slow enough; a warm one is not always). With 100 ms added before the requests it failed 3 of 3. The test now reads
every window slot as taken from before the scroll (its own transport wrapper), so no pump can step the slide and
only a compose can end it; both readings are taken on the loop. 40 of 40 runs of the class; P6-05 (the gate
removed) is still caught by it. Not a defect of the shell: on a real link the slot is held until the ack.

Not run in the build stages: `--epub-check ~/books`, `--music-check`, `--games-check`, `--feed-check` — the lead's,
before the push (77.11); `--epub-check` ran on disposable directories only (P7: a one-book shelf exits 0, an empty
or absent one 1).

### 77.4 The vectors, the fork's sweep and the fuzz

- **28 → 34 files, 259 → 342 steps; the self-test form agrees on 26 (8 skipped).** The 28 existing files came back
  byte-identical (sha256 before `make_vectors.py`, after `--write`); the six new files' expectations equal the design's
  scratch run step for step. New: `v1-shape` 26 steps, `v1-gates` 19, `v1-mode15` 3, `v1-batchmax` 3 (a batch of
  exactly 153,718 B accepted, one byte more refused), `v2-shape` 29, `v2-window` 3. `ConformanceVectorTest` is green
  in both forms over 34. A mode-15 sub-message in a batch is pinned by a unit test, not a vector step; mode 15 through
  the self-test route by nothing.
- **Three leniencies of the C as built are now pinned** (the C and the simulator agree): a batch ignores bytes after
  its last counted sub-message and an empty batch presents; mode 9 accepts a message longer than its rects; mode 12
  accepts an all-empty entry list with no lease (77.10).
- **The fork's whole sweep, run by the lead** (13:31–13:37, a temporary copy; `tools/mutate.py --budget 120` at
  `f9ba7c6` over the 34 vectors; M on the PC): of 96 single-line guards **69 caught** (43 on 11-10, §75.5), **26 not
  caught**, **1 not returning** (the mode-17 record site; its process group ended by the tool; caught with the call
  kept) — the design predicted 69 / 26 / 1 (§76.4). The call-kept operator, 32 sites: 30 caught, 2 not — mode 14's
  draw-pass glyph re-read in `texture_cache.c` (the check pass answers first) and `zlib_glue.c`'s sub-mode test
  (neither operator catches it). No `cfw_host` left running; the temporary directory empty; the fork's tree clean.
- **The differential fuzz** (40 vectors × 25, 1,120 steps a seed; the C's side by `--dir … --write`): seed 1000 green
  in both forms; seed 2000 `--corrupt` — 6 of 40 disagree on CRCs only, each first at a mode-3/6 stream zlib refuses
  with "incorrect data check", the header's one known false positive; no finding. Neither seed holds a mode-15
  message.
- **The fork's local commit `f9ba7c6`** (on `f20bac9`): `tools/mutate.py`, `host/cfw_host_shim.c`, `host/README.md`.
  No patch source changed; `verify.py`'s output identical before and after; pin `48172b62` unchanged. Times (M,
  beardos): `run_vectors.py` over the 28 2.2–2.4 s → 1.2–1.3 s, over the 34 16.6 s with the old reader → 1.3–1.5 s;
  `run_self_test.py` over the 34 1.4 s. The old `mutate.py` on the mode-17 site left a `cfw_host` at 99.6 % CPU
  (ended by the stage by hand) — the process-group change watched on the unfixed tool.

### 77.5 Review pass 3 and fix round R4

Two readers on `8225835`, 13:33–13:54, read-only, no second reader: A read the shell, the windows, the notices and
the phone host; B the transport, the model, the mirror check, the tools and the vectors. **Neither found a defect of
daily use.**

| reader | findings | the open findings P5's verify and the lead handed over |
|---|---|---|
| A | 3: 3A-1 the Tmux notice cut at 80; 3A-2 the wheel's preview stale after a scroll out and back; 3A-3 a throw in the Shutdown arm leaves `stop()` not returning | 4 judged: fix 1 ((c), a throw before the start's `try`), leave 3 ((a) item 5's yield in one long flush, (b) a rebuild during the final save, (d) the phone's courtesy box) |
| B | 2: 3B-1 P6-20 needs a pin; 3B-2 the icon count moves ahead of its repaint | 6 judged: fix 3 ((a) a ring clear for a wide delta at depth 2, (b) the queued start-image copies, (e) the count wait), leave 3 ((c) the wall-clock paces, (d) DRAW2 across a renewal, (f) the model's missing `f_snap_of`) |

The lead built the five findings, A's (c) and B's (b) and (e), and ruled B's (a) not built (77.9).

**R4** (`2ebff0d`; each pin watched to fail on the tree before its fix):
1. 3A-1: the Tmux "wants input" notice carries the pane's whole line — two pins: a 120-character line ended at
   character 80; an emoji at 79/80 left a lone high surrogate.
2. 3A-3: the Shutdown arm clears `running` and completes `done` on every exit (an `Error` in the final save left the
   loop serving and `stop()` not returning); `Persistence.save()` encodes under its try (a throw is a save that did not
   land).
3. A's (c): the failed start's rollback covers the prelude and the stretch after `transport.start()` (a throw there
   left "shell already started" for good; the started transport is stopped as the rollback stops it) — about 25
   lines, no new state, three pins.
4. 3A-2: the wheel's content window is the one the area shows (`previewPainted`), not the cursor's; a push from it
   mid-spin is no longer dropped (the pin: 960 px of the area stale). Flushes after the push unchanged; +22 B in each
   sequence (simulator).
5. B's (b): a re-sent start image whose wait has ended is not written once it has a slot — 3 → 1 copies after the
   first ack in the pin, 6 of 6 runs. The one left is the copy already waiting for the slot the ack frees (the ack path
   frees the slot before it completes the message). The re-ask says "queued again" while the window is full.
6. 3B-1: P6-20 pinned. The reader's sequence did not hold (a self-test begin does not stop the model's presents), so
   the pin sets the model's own self-test flag (`MirrorSpanTest`); the six P6 entries' notes are corrected.
7. 3B-2: `ThemeIcons` counts a resolve after its repaint is asked (desktop `ThemeIconsTest`; `11-files-locations`
   identical over ten runs).
8. B's (e): `GlyphSubsetShellTest`'s count wait decides on one evaluation (20 of 20).
9. `journal_report.py`'s "a whole pair is 960" text, `Persistence`'s ordering comment, two KDocs; the scan-count
   statement is not built (77.9).
10. versionCode 65 / versionName 0.65, read back from the built APK.

**The lead's focused read of what R4 invented** (items 2–5, from the committed tree): sound. Item 3: an `Error` in the
prelude is not caught (the keeper catches `Exception` only) — left; R4-06 has no pin because `post` decides a
transport event before it reads `starting`. Item 4 also closes a sibling the reader did not list: a compose with no
window id (an icon resolve) between a notch and its settle painted the cursor's window. Item 5 writes less only; one
copy can still go (above).

Read and found sound (A):
- P6 item 2's gate: every way a parked window comes to be shown composes it whole; `chromeDirty` alone repaints the
  chrome at the next flush or the 5 s idle tick.
- Tmux's ask-on-change compares everything a row or its lens shows.
- P6 item 1's `loop` note and its reader; P6 item 3's save path (one writer, in order; immutable copies; one `state`
  fault per streak per session).
- P7 items 1–2: `noticeAllowed`'s arms, the ten answer sites, `appId` on every app site.
- Notices raised while asleep are painted locally and nothing is sent; no notice wakes a rest.
- P7 item 4 (`maxOf`), item 5 on the same instance, item 6 (the Reader's guard loses no needed parse); the keyed
  visualizer ticker.

Read and found sound (B):
- The model's panel writers (`present`, `stockRepaint`), all under the model's monitor; mode 9, mode 11, a lease end,
  the fid-ring clear, a self-test step and a refused v1 stream write no panel.
- The compositor's belief changes only at assembly with a `Touched` record; all five rollback sites and the session
  start ask for a whole compare; the rows `takeChangedRows` hands out are lost only by an exception inside the bounded
  scan.
- P6's seven unpinned guards, one by one (P6-20 needed → 3B-1); `PathTransport`'s proxy; `RemoteMirror` never scanned.
- VP's mode-15 branch in the C's order, and as a batch's sub-message; `FIRMWARE.md` §4's three sentences against the C
  and the steps; `make_vectors.py`'s additions built from the file's own encoders, no line of the fork's C.
- The shim's reader refuses an odd count, a non-hex character and an over-cap line; `mutate.py`'s group end and its
  call-kept substitution.
- The lint walk; `--epub-check DIR`'s exits (an unreadable directory ends with a stack trace and a non-zero exit);
  about 25 of the 61 moved waits; `journal_report.py`'s loop entry (`mirrorMs` has no other reader); the wiring gate's
  new step; P6 item 4's stop reason and item 6's measurement.

Smaller, judged and left (the lead's ruling unless built above):
- A: Feed's `keepHeld` also runs on the live path (an empty comments level until back) — OS-3 step 4's.
- A: `raiseHostFault`'s message waits for a session and is lost at a stack rebuild before the first one (the
  `uncaught` note and the log line still hold the record).
- A: the six Music notices with no row (77.10 item 2).
- A: `Persistence`'s "can never land out of order" holds per submitting thread (comment corrected in R4).
- B: lint's SYM002 still skips Kotlin char literals.
- B: no `v1-mode15` step lacks both the lease and the right length; `v1-gates`' mode-10 steps hold the lease — those
  two orders rest on the C alone.
- B: "a whole pair is 960" held only at 480 (corrected in R4); the scan count (77.9).
- B: `mutate.py` reads a budget that runs out inside a build as not returning; the shim reads a line over 1 MiB as two
  commands (both older than the commit).
- B: `MirrorSpanTest.aWholeCompareRunsAMinuteAfterTheLast` adds 61 s to `:core:test`.

Not read:
- A: P6b item 5, the vector pass and P7b items 8–11 (B's and the harness's); the Files and Torrents answer sites past
  their flag lines.
- B: P6 items 1–3 past the `loop` note's text and reader; P5b/P5c's transport code except where (a) and (b) meet it;
  `MirrorTeeTest` and the mode-15 batch unit test; most of the 61 moved waits.

### 77.6 The PC service, seven hours after the deploy (2026-11-12 09:56; M, its log and journal read on the PC)

Up since 02:48 (25,679 s), 245 MB resident. `damage.log` since the deploy: 29 lines — the 27 of the start and two
"standby: the phone is back after 1 missed probe(s) (~5 s)"; no `[W]`, no `[E]`. **Sync lines "newer there" / "wanted":
0 since the deploy, against 545 in the last 3 MB the old jar wrote** — §76.11 item 3's late-handshake pair is gone with
the PC deploy alone (P3's tolerance). The replica line carries the placeholder only (counted, not shown).
`journal.jsonl`: 4 lines (the rotation note, the process note, two keeper notes). Not read: the flush gap at each
handshake — it is in the phone's journal.

### 77.7 Stage slips and harness lessons

- P5a's first run stopped at 03:31 on the login's time limit with items 1–4 edited, gated and uncommitted; the
  relaunch read the diff against the decisions, corrected it and committed it (`a75bcf2`). Its item-2 pin had
  decided on rig timing — with the EvenHub acks filtered, the instant transport's msgId counter comes round about
  every 4.4 s, so its failures happened with the link up — and was rebuilt on a product-paced scripted rig.
- **A path no rig reaches** (P5's verify): the model acks inside its own write, so no rig parked a wide drain that
  then drained — the path every keyframe behind a pipelined delta takes on the phone. Removing its return failed
  nothing; the verify pinned it on paced bounds with a late delivery (`StartRig`). P5a-02 did not compile on the tree
  P5a left (a cleanup made its variable non-null); rewritten, caught.
- **A pin passes on the unfixed tree when its step lands after the state it tests has gone back** (R4 item 4: a push
  after both notches finds the cursor back on the window, so the push sits between them). R4 item 2's test window
  throws only once the test arms it — a save tick could take the throw first.
- **A reviewer's pin can fail on the fixed tree** (R4 item 6: a self-test begin does not stop the model's presents);
  the variant sets the model's own flag.
- **A wait that decides on one cue and asserts on another** (the vector pass's `GlyphSubsetShellTest` miss, 3
  expected, 2 got: the notice was up before the third note was journaled — two coroutines with no order between
  them); R4 item 8. P7 moved 61 waits of that class.
- **The snapshot's Files icons** (P5's verify saw them differ between runs): the settle read zero in flight between a
  miss and the repaint's next request (P7 item 11); then the count rose before its repaint was asked (3B-2, R4 item 7).
- No stage sent anything to the phone or the glasses, ran `rc-service`, or ran the desktop binary without a tool
  flag; only the vector-pass stage worked in the fork, as its decisions allow.

### 77.8 Corrections to earlier records

- **§76.11 item 3's pair is read** (77.6); the item says so.
- **§34.2's "the mirror scan is zero"** (with §76.8's correction): since 0.65 the `loop` note carries the scan's
  count, time and rows; `journal_report.py` no longer prints `mirrorMs`.
- **§72's queue rule, extended:** an input during a start in progress is dropped and said; the start's `queue` note
  also lists the last session's unanswered flush ids; the drain journals what it drops by kind and re-posts only after
  a Shutdown.
- **§76.10 item 27's Music rows** (`notifyRoute` / `notifyYt`): Music has six Notify rows (track change, queue end,
  route loss, PC unreachable, YouTube, playlist saved), and six of its notices have no row (77.10 item 2).
- **§76.4's "the sweep would read 69 of 96 (assembled per site, not re-run)"**: measured since, 69 / 26 / 1 (77.4).
- **`IMPLEMENTATION.md`'s "The window-full-no-ack stall is REPORTED as a fault, never acted on"**: one exception since
  0.65 (P5b item 10); the line says so.
- **`CLAUDE.md`'s "the simulator raises any sticky flag (`f_reorder`, `f_skip`, `f_dup`, `f_snap_of`)"**: the model
  has no `f_snap_of` (P5c; review 3 B (f)). The line is Adam's (77.10 item 6).

### 77.9 Not built

P5:
- Item 8's publish of `started = false` before the disconnect — it would write a lease release into connected arms
  at the keeper's stop and free the cache the carry rule keeps (ruled).
- RC-N1's pump half — its pin does not fail; P5a item 2 and P5b item 8 together close it.
- RH-5 fix 3 (tests only, as ruled); item 2's optional `refused || !steady`.
- Item 12 (GG-1) — both mutations already caught; `AtlasCarryTest.aRepackForgetsWhatTheLastReadBackCovered` keeps a
  name and KDoc that describe the read-back gate it does not pin (the rename was narrowed away).
- IG-1's uncorrected shape (an allocator restart) and IG-2's per-packet throw, as ruled; IG-2's pin with a Shell on
  top — the transport-level comparison stands in.
- Item 5's yield keyed on image-ack progress — an ack counter on `LinkState` through both seams, for one flush of
  input latency once (review 3 A (a)).
- A rebuild asked just before a stop, running during the final save — older than P5; one extra rebuild (A (b)).
- The 2 s count pace and its two siblings on the wall clock — all three onto one monotonic clock if ever built; a pin
  needs a clock seam the shell does not have (R1 verify §5.2 b; B (c)).
- Clearing an earlier session's DRAW2 bit at a renewal that declines DRAW2 — closed: only the v2 ops read it, and the
  next FLAGS_SET carries the whole set (B (d)).
- 2B-1 on the glasses' READ form and the op 4 read-back's bound by asks — ruled at 0.65's start (by then the start has
  written the prelude, the READ, CREATE, the lease, op 5, the arming and the warmup; one more 13-byte read changes
  nothing those did not). The first stays his (77.10 item 10).
- Wait-no-escape finding 5, GG-2's "one copy" refactor, GG-1's lapse-site pin, the fork's findings (a change needs a
  flash) — the decisions' lists.
- Seen: `pumpAtlas` / `pumpStage` / `pumpLedger` wait for an empty window — bounded by the next content flush.

P6:
- Item 4 (LC-4, the merge price) — ruled: built as decided it makes the context menu's first paint two bases (that
  flush then uses all five mode-3 rects) and fails three of P1's menu pins, for four compress calls saved on a
  four-string scene at +63 B; the diff is kept in the scratch directory.
- Item 6 (RB-1) — the first flush after a menu closes is 49 B median, 106 B p90 (n=61, APK 0.63's journals, M), under
  its 1 KB threshold.
- LC-3, LC-5, LC-6 step 3, LC-1's provider half, the debug-variant question — as ruled (§76.10 item 29).
- Pins for P6-17, -18, -22, -23, -26, -27 (77.3).

P7:
- OS-3 step 4 (`restoreStateLive` for Feed), as ruled; Feed's `keepHeld` on the live path belongs to it.
- A phone notification for an answer, as ruled.
- Item 6's siblings — Files' VIEW re-open and Torrents' DETAILS / TORRENT re-fetch at a start: neither is a
  one-statement guard (Files needs a live/boot split).
- Pins for six window answer sites and for each navigation clear alone — the flag is a literal argument; the clears
  are pinned together.
- Two test waits whose loop and assert read different conditions; about six "positive form" waits outside the script.

The vector pass:
- A per-vector bound inside `run_vectors.py` (ruled); a single-site selector for `mutate.py`; a vector step for mode
  15 inside a batch or a self-test step.

Review 3 and R4:
- B's (a), a ring clear in the nudged branch for a wide delta of 9–16 rects behind a lost ack — a new write to the
  glasses on a sequence read, not run, with no instance on record (no lost image ack on the fork's build); the lead's
  ruling (77.10 item 8).
- R4 item 5's last copy — closing it changes the order on every image ack's path (77.10 item 9).
- R4 item 9's scan count (a check whose two spans are empty counts as a scan of 0 rows) — its pin needs a cache write
  acked at rest, which neither named rig makes.
- R4-06 and R4-10 — built, declared without a pin.
- An `Error` (not an `Exception`) in any start stretch still leaves the flags set — every start catch is `Exception`,
  the keeper's too.
- Lint's char literals; `raiseHostFault`'s message at a stack rebuild before the first session; the fork's two tool
  notes; the 61 s test — judged and left.

### 77.10 For Adam

His calls:
1. **Installing.** 0.64 is staged and not installed; the lead stages 0.65 in its place after the push (0.64 kept in
   `~/.damage/backup/`). 0.65 holds everything of 0.64.
2. **`Notify · Damage` off no longer mutes each app's own notices** (P7 item 1; `DESIGN.md` §4.5). On the captured day
   that is 27 Tmux boxes, 13 a minute apart (the P7 stage's count from APK 0.63's journals, not re-read by the lead).
   The rows: Settings → Tmux → `Alerts`, or the session's "Alerts: on — tap to mute"; Torrents `Notify · done` /
   `Notify · errors`; Music's six Notify rows. Six Music notices have no row (a player error, a quiet stream, an output
   gone, the limiter, the sleep timer's end, the automatic switch to Spotify); two could use an existing row of the
   same cause (`Notify · PC unreachable`; `Notify · route loss`). Does he want rows?
3. **The fork's local commit `f9ba7c6`** (host tooling only; pin `48172b62` unchanged) — his push.
4. **The phone's courtesy box beside a fault** when `Notify · Damage` is on and `Phone notifications` is off — the
   existing shape of every phone-side fault (verdict 21); the last-run line now has it too.
5. **Three leniencies of the firmware C as built, now pinned by vectors** — say if one should not be: a batch ignores
   bytes after its last counted sub-message and an empty batch presents; mode 9 takes a message longer than its rects;
   mode 12 accepts an all-empty list with no lease.
6. **`CLAUDE.md`** (his file): "the simulator raises any sticky flag (… `f_snap_of`)" names a flag the model never
   sets.
7. **Now Playing's time and bar** move at Music's 5 s pace (`CARD_PACE_MS`); faster is that constant.
8. **A ring clear for a wide delta behind a lost image ack** (review 3, B's (a)): not built; the ~40 s recovery
   stands.
9. **The last copy of a re-sent start image** (R4 item 5): the copy already waiting for the slot the first ack frees
   still goes (≈2 KB for a warmup, 2 B for the clear). Closing it means the ack path completes the message before it
   frees the slot — every image ack's path; not built.
10. **From 0.64, still his** (§76.10): every `glassdrive.py` line, the wear-detection switch, a phone-side Silent Mode
    write, any flash, the token's rotation, the op 7 query on the glasses' READ form; and §76.10 item 29 (LC-3, LC-5,
    LC-6 step 3, a non-debuggable daily APK).

The lead's calls, each reversible:
11. One more image message at every session start: `07 00` (mode 7 sub 0) on LEFT after the warmup's ack, awaited;
    not sent when the start's READ says Silent Mode (P5 item 15). 39–60 ms a start (M on the phone path, P5's
    challenge).
12. A recorded decision changed for one case: a wide flush behind one lost image ack goes out at depth 2 after the
    10 s stall bound, and its ack releases the lost one (P5 item 10; `IMPLEMENTATION.md`'s "REPORTED as a fault").
    Before: ~14 min (modeled).
13. The input reserve yields after two idle ticks with no completion (P5 item 5); it can also yield once during one
    long flush on a slow link (left).
14. A touch during a start in progress is dropped and journaled, not replayed (P5 item 4).
15. A session whose cache is under 128 KiB draws v1 shapes and does not arm DRAW2 (P5 item 7).
16. A parked window's render request composes nothing; Tmux asks only on change (P6 item 2).
17. The standing mirror check compares the rows written since the last agreeing check, and every row at a session's
    first check, after a failed flush, while a disagreement stands and once a minute (P6 item 5).
18. Mode 15's three refusals are modeled on the simulator; Damage still never sends mode 15 (the vector pass).
19. The Tmux notice body is no longer cut at 80 characters (R4 item 1); a cap would need a drawn mark.
20. Failures raised as faults and ten answers to his own gestures show with `Notify · Damage` off (P7 item 2).
21. An open Feed article survives a link drop, a wake and a rebuild (P7 item 5).
22. A push from the window the wheel previews is composed mid-spin (R4 item 4): +22 B inside a flush that goes
    anyway, no added flush (simulator); R4-07 is the one line that takes it back (the stale preview returns).

To know, no call:
23. `ParkedRenderTest`'s slide test missed 2 in 20 runs of its class at R4 (P6's test): the test's own timing on the
    simulated link, not the shell; fixed by the lead, 40 of 40 (77.3).

### 77.11 What is next

1. **DONE 2026-11-12 16:58 (77.12).** The lead's, after this record: the four content checks (`--epub-check ~/books`, `--music-check`,
   `--games-check`, `--feed-check`), the squash of `wip/065` onto `main` and the push, the backups, `:phone:stageApk`
   (0.65 in 0.64's place, 0.64 kept in `~/.damage/backup/`), the PC deploy of 0.65's jar and its log, the state lines.
2. **Adam installs** (his word). First the reads §76.11 item 2 names for 0.64 — 0.65 holds it: `/log`'s
   "uncaught-error record installed", the journal renamed at the phone's first start, the archive pulled in a quiet
   minute (`python3 tools/journal_pull.py --live`). Then 0.65's own, in the first day's journal: the fid-ring clear's
   `control` notes at each start; from the next telemetry read on, the refusal record an earlier session left (0.63
   showed `refMode=19 refReason=5` standing) gone and `diag=` 0x0 — P5c's reading of the start order, not measured;
   the `loop` note's minutes against 0.63's loop cost (§76.5); any `stall` "depth 2" or "queued again" line.
3. **The flush gap at each `:x4:09` / `:x9:09` sync handshake** — the phone's journal (§76.11 item 3).
4. **The timed rest hour** (his word; `DAILY.md`'s recipe).
5. After that, `CLAUDE.md`'s "Status and the order of work": window conversion resumes after `FORK.md` Phase 8 closes —
   Adam's per-window verdicts first.

### 77.12 The lead's read of R4, the content checks; pushed, staged, the PC service deployed (2026-11-12 15:27–16:58)

**The lead's read of what R4 invented** (no reader follows a last fix stage; read from `2ebff0d`, nothing run): the
Shutdown arm's `try/finally`, the start's two rollbacks, `contentWindow()` and the `Raw` arm's skip are sound as
built. On a throw in the Shutdown arm the fault's notice is posted to a loop that is ending and is counted in the
drain's `queue` note; the `error` note, the log and the urgent ring carry it. `contentWindow()` also closes a case
the reader did not list: a compose that names no window (an icon resolve) between a notch and its settle painted the
cursor's window without moving the key. **Ruled on R4's three questions:** item 5's one remaining copy stands (it
only writes less than before; 77.10 item 9); item 4's 22 B inside a flush that goes anyway stand ("no more writes"
meant no new message to the glasses; 77.10 item 22); the slide test's miss is the test's own (77.3, fixed, test
only, `7c13bf2`).

**The content checks, from the installed build of the final tree:** `--epub-check ~/books` 73 books OK, 2,580 of
2,604 images decode; `--music-check`, `--games-check`, `--feed-check` all pass. The doc lines the records stage left
for the lead are applied (`WINDOWS.md`, `FEED.md`, `MUSIC.md`, `IMPLEMENTATION.md`'s `--epub-check` line,
`tools/lint.py`'s header).

**Pushed:** `wip/065` (20 commits) squashed onto `main` as **`b833713`** (the tree is `0607a93`'s, byte for byte)
and pushed. Counted in the pushed diff and message, not shown: no value of `~/.damage/config.json`, no mail address,
no private network address.

- **APK 0.65 is STAGED, not installed** (`~/.damage/damage-wm.apk`, 27,425,068 B, versionCode 65 / 0.65 read from
  the APK, the same signing certificate as 0.63 and 0.64; the wiring gate exit 0). APK 0.64 is
  kept as `~/.damage/backup/damage-wm-0.64.apk`. Installing is Adam's word (his "keep going" of 11-12 covered the
  push, the staging and the PC deploy).
- **The PC service runs `b833713`** (restarted 16:58:26; the jar before it kept as
  `~/.damage/backup/damage-0.64-26ed20a.jar`). Its start, read from `damage.log` and the journal (M): 26 lines, no
  `[W]` or `[E]`; the journal's `process` note; the replica line with `?token=…` and no token value in what this
  start wrote; the phone attached to the feed, torrents, files, music, tmux and sync channels within 18 s.
  Going back: copy a kept jar over `~/.damage/damage.jar` and restart.
- Not read: anything of 0.65 or 0.64 on the glasses; the phone's journal (the flush gap at a handshake, 77.11 item 3).
- The fork's `f9ba7c6` is still local — Adam's push.

**Correction (Adam, 2026-11-12 ~17:05): APK 0.64 WAS installed and in use.** His words: "0.64 was installed, I'm
literally using it right now", and that he was installing 0.65 then. Every line of §76, §77 and `REMINDER.md` that
says 0.64 was "not installed", or that the phone "runs 0.63" after 11-12 02:47, was the lead's assumption from
hearing nothing: he installs from the setup page without saying so, and the PC's log names no version for the phone
that attaches. The installed build is a fact to read (the phone's journal: the `process` note at a first start),
never one to infer. Consequences: the pairing "0.63 phone against the new PC jar" in §76.13 and above was a 0.64
phone for an unread part of that day; 0.64's first start and its hours on the glasses are in the phone's journal,
unread (§76.11 item 2's reads now apply to that stretch, and it is P6's "before"); the phone's journal was renamed
at 0.64's first start, not 0.65's.


---

## 78. The end goal stated, the order of work re-planned and ruled (2026-11-12 evening; documents only)

One place for this: **`REPLAN.md`** — §1 Adam's end goal (four more interfaces and a bus control system before
any new window), §2–§10 the re-plan as proposed, §13 what a challenging reader overturned in the first draft,
**§14 his rulings of the same evening and his answers to the nine follow-up calls**. In short: every window is described once
and presented per interface; the PC owns every window's state and every interface connects to it (this replaces
§19.1's rule 5 for the design to come; the code keeps the stamped sync until the step that converts it); the
interfaces and the bus system are designed before the app contract is fixed; two batched flashes run beside the
software and the glasses kit is built once after the second; `FORK.md` §5's phase order no longer governs (its
pointer). `MOTION.md` §6's sheet: C3 answered, D fallen away, A and B still his. Cost of the planning's four
readers: 5.2 weighted usage units (the estimate given him was 15–20). Nothing was built, flashed, or sent to the
phone or the glasses; APK 0.65's first day is unread.

**Step A started (2026-11-12 23:40, his "go"; documents only).** Six read-only readers (the web interface and the
TV, XFCE4 with the phone app and device identity, the Claude helper, the bus's systems, the speech stack and his
earlier assistant's lessons, the alert watcher's design), then three explosions and a challenging reader, then one
editor applying its seventeen corrections: `INTERFACES.md`, `BASTION.md`, `REMINDERS.md`, with the sheet in
`REPLAN.md` §15 (nineteen rows, none ruled). Private details of his bus stay in the gitignored `private/`. The
readers found the watcher to be about half of 0.65's build, not a small one — said to him before any build.

**The sheet ruled (2026-11-13 ~09:35).** All nineteen rows as recommended, except the helper's model: Claude Opus
at medium effort, never Haiku (`REPLAN.md` §15.1 holds his words; the lead's "small model" ignored a choice of his
already recorded for Music). The recorder's settings were read on his yes, masked: all four cameras are restreamed
in two sizes; the details are in the private annex. Step A's cost to here: 15.0 weighted units for 11 agents
(the estimate given him was 20–30 for the whole step). Nothing built; no device contacted.

**The contract sitting, first part (2026-11-13 morning; documents only).** `CONTRACT.md`: the app contract — the
state model (the PC orders every change; the phone's working copy answers a gesture first and is brought into line;
one merge rule, a losing edit said on the item), the description vocabulary, actions and levels, the notice
record, the wire, access in its leanest form (his words: "this system is just me"), how the glasses keep today's
picture through S1, eleven windows on paper, the failure envelope. Made by three inventories of the code, one
writer, two challenging readers and one editor; the working files are in the gitignored `private/stepA2/`. Also
that morning: `MOTION.md` §6 ruled as recommended; Music stays on Opus at low effort; one read-only read of the
hub's entity list with the token he already keeps (the power system is not reporting to the hub — he re-adds it).
Cost, measured: 15.1 weighted units for the six agents (the estimate given him was 9–11) and the editor on top;
step A stood at 30.1 before the editor against the 20–30 first given.

**Step A's last pieces (2026-11-13 afternoon; documents only).** `FIRMWARE.md` §5 and §6 in contract form (one
writer, not yet challenged; the note above §5), and **the sized build plan, `REPLAN.md` §16 — a draft put to him**:
W (the alert watcher) → S1 in five builds and three deploys, Reader first → the two flashes beside it → S2 → the
glasses kit → Reminders → S3 → G. Its sizes, from this month's two code builds with a 40 % correction: everything
after step A comes to about 1,190–3,100 weighted usage units and 225–550 unattended hours, 16–20 of his sittings —
18 to 47 builds the size of 0.65; S1 is half of it. Step A itself, measured: 41.8 units for its 21 agents (the first
figure given him was 20–30). Nothing of the plan is started; W waits for his go with both of its size figures.

**The pruning pass (2026-11-13, his request: "prune, trim, optimize … No sense wasting context on irrelevant or
outdated information").** Three editors on disjoint sets and one verifier of every removal. `REMINDER.md` 637 → 187
lines (67 → 18 KB): state, next, the measured tables and pointers; its dated narrative is in the sections it now
points at. `FORK.md` 595 → 434 (finished phases trimmed to what still binds, §3, §7 and the phases to come
untouched); `README.md` to a status section; `MOTION.md` §6 reads as rulings; `IMPLEMENTATION.md` and `DAILY.md`
checked against the code and corrected (counts, the seam, classes no host builds); the shell's and the windows'
records gained "as built; changes at step S1" clauses where a ruling since 11-10 changes the design to come, and a
replaced verdict is kept as one line; `REFINEMENT.md`, `REVIEW.md` and `CAPABILITIES.md` moved to `archive/` with
every citation of them repaired (comment-only edits in ten source files; lint 0, no build run). The verifier found
eight facts lost and restored seven (the eighth restored by the lead), three kinds of wrong correction (manual
PC-direct BLE arrives with the watcher, not S1) and seventeen drifted line citations, all fixed. `HANDOFF.md` was
left whole: about 700 citations point into it. Not applied: a proposal for `CLAUDE.md` (351 → 333 lines; it is
nearly all rules), which is his to approve. One slip of the lead's: commit `6ecccac` (a one-file commit made while
the pass ran) also carried an editor's staged moves into `archive/`, so the pushed tree had dangling citations until
this commit — while agents work in the tree, commit by path. Cost, measured: 22.0 units (the estimate was 10–14);
his weekly meter did not move a whole percent across the pass's second half.

**His go (2026-11-13 ~13:20):** "Go on the next stages, no ceiling (we will manage usage as we go, but try not to
waste it), and go with your recommendations for anything else. I'm headed to work so try to automate the build and
get a lot done please." The plan's calls stand as recommended (`REPLAN.md` §16 head); `CLAUDE.md` takes the pruning
pass's changes and names the Quiet hours row among Global's; the alert watcher's build (W, APK 0.66) starts on the
local branch `wip/066`. His weekly meters were read by the lead at the start (`private/tools/usage_read.sh`).

## 79. APK 0.66 built: the bus alert watcher (W), presence, and the first-day fixes of 0.64 and 0.65 (2026-11-13)

Context for the reader: a personal device, the published patch method, display-rendering work. Adam's own window
manager for his own glasses, phone and PC on his own network; this section records an unattended build on his
machines: a reader on his PC that only READS his own home hub and raises notices on his glasses and phone, with the
riders and the fixes the first days of 0.64 and 0.65 asked for. **Every number below is measured on the simulator (the
desktop JVM and the model of the firmware) or on the PC unless it says otherwise; 79.5 is read from his glasses and
phone (the phone's journal).** As written, APK 0.66 (versionCode 66) is built and verified on the local branch
`wip/066` — **not merged, not pushed, not staged, not installed; the PC service still runs `b833713` (§77.12).**
**(That was the state when 79.1–79.11 were written; 79.12 is what followed the same night: merged, pushed, staged, the
PC deployed.)**
No stage sent anything to the glasses, the phone or the hub; nothing was flashed. His home's details (the hub's
address, its entity ids, the first rules) are in the gitignored `private/` and nowhere in this record.

The build ran on `wip/066` from `c9963e3` (his go, §78's tail): `3ce172a` … `3fa9b93`, then this record and the version
commit. Three unattended runs, one stage at a time, each stage Claude Opus at xhigh effort: (1) packages A–D, a
verification, general review pass 1; (2) fix round 1, packages E, F and G (added during the build by his words and by
the first-day read), verification 2, general review pass 2; (3) fix round 2, a focused read of what that round added,
verification 3 with the watcher's mutation sweep and the whole battery, these records. The lead's rulings are the
session's `W-decisions.md` (A–H2), `W-R1-decisions.md` and `W-R2-decisions.md`; the stage reports and the reviews sit
beside them in the session's scratch directory, not in the repo.

**The lead's calls that Adam may want to reverse** (each is a default or one line of a ruling):
1. **Quiet hours default off**, and in this build the row governs only the watcher's notices and "home unreachable";
   every other notice follows at S1-2's notice record (`CONTRACT.md` §7.3).
2. **Nothing is marked urgent in the first rule set** (a draft in `private/`). An urgent rule repeats every ten minutes
   until acknowledged and passes quiet hours.
3. **Presence by location is off until he grants it**: the app's "location" button, precise location, "Allow all the
   time". Approximate location is refused (it cannot place him inside 300 m).
4. **A start that rests says no notice** (R2.2): a session started with the glasses in Silent Mode stays quiet; a push
   ON during a live session still says it once.
5. **The away-guarded change rules stay out of the installed rule file** until `damage.phone` is seen to read `home`
   with him home (79.9 item 2).
6. The rules live in their own file, read once at start (no hot reload; a missing file = no rules); the hub's token is
   read from a file he already keeps (`haTokenFile`; `config.json` holds no token for it).
7. Defaults: hub poll 10 s; "not answering" after 5 min; "home unreachable" after 10 min; the nightly copy at 03:30,
   14 kept, off until `backupDir` is set; the listeners' reach gate on (`reachOpen` false).
8. The phone's channels: "Bus alerts" (default importance), "Bus alerts · urgent" (high), "Home unreachable"
   (default); none behind Global `Phone notifications`.
9. The bus position is learned only from a fix confirmed by a later answer (150 s, `LEARN_CONFIRM_MS`, the lead's
   number, inferred), kept in a file the platform leaves out of backup, and never sent; home within 300 m, away beyond
   500 m, the band between keeps the last answer.
10. Two first-day faults are measured, not fixed: a gesture behind staging writes (a fix would reorder the image lane)
    and a loop message of a second or more (no fix on this evidence).

### 79.1 His words (2026-11-13)

- The go (~13:20): §78's tail.
- On the hub: he re-added the power system to his hub himself. Alert levels for the battery: "40 and 20 seem ok". A
  waste-water level alert from 70 % ("on a non-flat site … 70 could mean very full").
- Change over time (~14:35): "if grey or fresh tanks change by more than 3% while I'm at work or away from bus,
  meaning a potential leak or issue. Stuff like that" → package E.
- Presence (~14:50): "use location awareness on my phone, via the Damage app, to detect where I am and compare it to
  where the bus is … at some point it should be able to auto detect" → package F: the app learns the bus's position
  while the phone is on the bus network, and positions stay on the phone.
- He used 0.64 and 0.65 on 11-12 and offered the journal → the first-day read (79.5) → package G.
- His corrections: at 14:16 the glasses were still in Silent Mode — he left it about 14:38 (that is 11-13: the
  journal's wake at 14:38:32; on 11-12 the READ of 14:18:21 already found them awake); the glasses have no control to
  restart them ("restart" in a record means the app's session); on 11-12 at about 14:18 he switched the app to the
  simulator and back "because DamageWM didn't take over the glasses after I exited silent mode" (79.2 G, 79.5).

### 79.2 What 0.66 is, package by package

**A — the core model** (`3ce172a`). `core/…/bastion/`: `HaReader` (the hub reader: one `Http.request("GET", …)` site;
paths limited to the health check and the rules' own entities; the token file read with five answers — ok, missing,
empty, unreadable, malformed — and never printed); `AlertRule` / `RulesFile` (the rule model and its file; a bad rule
refuses only itself); `RuleEval` (one pure decision per rule and reading: `above` / `below` with a clear band,
`equals` / `notEquals`, `unavailable`, `stale`); `AlertStore` (`alerts.json`: CLEAR → RAISED → ACKED → CLEAR with
episodes; the epoch and the last event `seq` kept in the file, so a restart keeps both; a ring of 200 events; a
`table {since, epoch}` older than the ring is answered `truncated` with the whole table, a snapshot instead of a
silent gap). `core/…/net/Reach.kt`: one pure function decides a listener's reach. Lint **RO001**: the package holds
exactly one GET site, no write-method literal and no other HTTP client.

**B — the PC host** (`9211ecc`). `BastionWatcher`: polls every `haPollSec`; liveness without timeouts (a round still in
flight is said after 60 s, at most two run); built-in alerts `watcher.*` for the hub not answering, a refused token
(polling stops until a restart with a good file), the token file, the rules file, the store and the nightly copy.
`BastionService`: the `bastion` window channel on the content port (`table`, `ack`, and pushed `event`s from one
sender). `ReachGate` on every PC listener: content host, media endpoint, replica, setup page (the page keeps its own
tailnet-or-loopback check after the gate). `NightlyCopy` (79.3). Nine config keys. Wired in both host builders.

**C — the phone's half, in core** (`91dff66`). `RemoteBastion` (the channel's client: a first-contact reconcile and a
`table` ask every 15 s that keeps the last-heard clock moving), `AlertDelivery` (the glasses notice through
`Shell.notifyFromHost(…, gatedBy = "Bastion")` and the Android notification, from one record), `QuietHours` (the one
shared Global row), `HomeWatch` ("home unreachable"), `BastionRows` (the Settings category before the window).

**D — the phone, the standby, the riders** (`5500e71`). The APK: three channels and the notification's Acknowledge
button (`ack {id, episode}`); the phone's own rows in its preferences; `NetState` ("home unreachable" is said only
while the phone itself is online); the reach gate on the phone's replica and seam. **PC-direct Bluetooth is manual:**
`StandbyPolicy.Action` has no member that starts a stack; the automatic claim, its scan (`StandbyScan`), its debounce
and its give-back are deleted; `--transport ble`, the replica probe `drive=ble` (back with `drive=auto`) and the PC
shell's `Target` row are the only ways in. The first flash's rider: the `heap3` notes. The watcher's mutation list.

**E — change rules and "while away"** (`b942cfd`). A `when` guard on any rule (`{entity, equals | notEquals}`): the
rule is judged only while it holds; its end resets the clocks and clears the alert; no reading arms nothing and clears
nothing. The kind `change` (`at`, `direction`, `forMin`; a baseline taken at arming, re-taken on acknowledge and kept
in `alerts.json`, or with `withinMin` the value that many minutes ago from a ring kept in memory). The built-in value
`damage.phone` (`home` · `away` · `unknown`): once a minute the PC reads its own Tailscale daemon's status (`tailscale
status --json`, a local command) for the configured phone's path — `home` when it is direct to a private address on
one of the PC's non-point-to-point networks (widened the same night by ruling R3.1 to any private address routed from
the PC outside its tunnels' networks, 79.12), `away` after 15 minutes relayed or public, `unknown` otherwise (an idle
peer included). `unknown` never arms a guard.

**F — presence from the phone's position** (`930e6b3`). `PlaceWatch` over `AndroidPlaceSource` (the passive and
network providers, about every 10 minutes and 100 m; no GPS asked for, no Play services, the service's foreground
types unchanged, per the platform documentation the stage read first). The phone learns the bus's position from fixes
taken while the PC's path read says home, judges home and away against it, and sends the PC only the word and the
fix's age on its `table` ask; each answer carries `bus` (the path signal). The PC combines: `home` if either says home;
`away` if the phone says away, or with no current report (none, `unknown`, older than 2 min) the path far for 15
minutes. The app's "location" button asks in the two steps the platform requires; the `Position` and `Presence ·
location` rows.

**G — first-day fixes** (`3347fdc`; 79.5 is why). **A start that rests:** a start whose own READ says Silent Mode
completes asleep with no carrier — no CREATE, lease, cache size, flags, warmup or fid clear; `LinkState.carrierUp`
false; `Shell.startLocked` sleeps on it (an adopted session is rebuilt instead) and the existing wake (the push off)
rebuilds the session. The simulator gains `createAnsweredWhileSilent` (default false: no CREATE answered in Silent
Mode); the nine failed starts were reproduced on the old tree first; an awake start's messages are compared byte for
byte with `930e6b3`'s (`SilentStartTest.anAwakeStartWritesWhatItWroteBefore`, the heap reads off; 9 / 11 / 17
packets). **H2's trace** (the wake he had to force on 11-12): a Silent Mode off cue arriving at each of six points of a
start in progress ends with the shell awake or rebuilding, on the old tree and the new — no point loses it, and the
11-12 exit sent no cue the parser reads (the check at 14:17:08 still read silent; the unasked 09-01 block of
14:17:05.9 carried no field 14). Inferred from the code and the journal; nothing was built on a guess, and the new
`cue` notes catch the next one. **Event times:** transport events carry their own time; a line written a second or
more after it says `late`; the report sorts by event time. **Reads only:** `inWaitMs` (a gesture's wait in the shell
behind a full window) and the report's `input->done ms`; the window id on every flush; a `slow` note (thread CPU
against wall and collector time) for a loop message of a second or more; `cue` notes for a change of field 14 in
unasked 09-01 blocks and every sid-0x0d frame while silent. **The report's battery line** by state. **The tick
counter's wrap:** `noteUptime` reads a value one wrap on from the prediction (±10 s) as the wrap, not a reset; the
glasses' counter reaches 2^32 about 2026-12-06, so 0.66 must be on the phone before then.

**Fix round 1** (`0425a51`), **fix round 2** (`15ea564`) and **verification 3** (`3fa9b93`): 79.6.

### 79.3 What is new, where

- **To the glasses:** an awake start writes what `930e6b3` wrote (the byte comparison, heap reads aside), plus the
  `heap3` reads: at every session start, the telemetry read 0.64 already sends once a minute while painting, at three
  points (after the lease, after the atlas is up and read back, after the first frame's ack), and the reset check's
  record (already read before the CREATE) as a fourth note, `pre-create`. None in Silent Mode; an unanswered read is
  said and nothing waits on it. A start in Silent Mode writes less than before: its READ, then nothing until the wake.
  Fix round 2's bound held: nothing in it writes more than `1bfa025`.
- **Phone:** the Settings category "Bastion" — `Watcher` (display-only: the PC watcher's state line, or "home not
  answering") · `Notify · alerts` · `Notify · cleared` (shared rows) · `Phone · alerts` · `Home unreachable` (off,
  5–30 min, 10 by default) · `Position` (display-only) · `Presence · location` · `Acknowledge` (— / all raised (N): the
  presenter of the `ack` action until notices carry actions; listed for S1-5). Global `Quiet hours` (off · 21–06 ·
  22–07 · 23–07 · 00–08, default off). Three channels beside "Glasses battery"; the Acknowledge button; the "location"
  button on the app's screen; four permissions (network state; coarse, fine and background location).
- **PC:** the `bastion` channel always; the watcher reads the hub only when `haUrl` and a readable token file are set
  (otherwise it is off and says why at start); `damage.phone` once a minute; the nightly copy only when `backupDir` is
  set; the reach gate on every listener; the standby as data host only. Config keys: `haUrl`, `haTokenFile`,
  `haRulesFile`, `haPollSec`, `haSilentMin`, `backupDir`, `backupKeep`, `backupAt`, `reachOpen` (`DAILY.md`).
- **Journal:** notes `reach` and `presence` (PC); `place`, `heap3`, `cue`, `slow` (phone); fields `t`, `late`,
  `inWaitMs`, `win`, `mode`; the report's `input->done ms` column and its battery line.
- **Files:** `alerts.json` and `bastion-rules.json` in the PC's data directory; `bus-place.txt` in the phone's
  no-backup directory; the nightly copies, `damage-YYYYMMDD-HHMMSS/`, in `backupDir`.
- **Records:** `IMPLEMENTATION.md` (what runs and how, and its "Review hardening"), `DAILY.md` (the keys, the rule
  file, the state, the glasses by hand), `CONTRACT.md` §6, §7.3, §10.9 and §11.2, `BASTION.md` F13 and B-39,
  `REPLAN.md` §16, `DESIGN.md` and `WINDOWS.md` (the Quiet hours row), `CLAUDE.md` (RO001, the standby, the category).

### 79.4 The numbers (verification 3, `3fa9b93`'s tree; simulator and PC)

| gate | result |
|---|---|
| `:core:test` | 1160 of 1160 in 155 classes (1023 at 0.65), one background command, 15 min 12 s; no rate miss |
| `:desktop:test` | 44 (35 at 0.65) |
| `desktop --selfcheck` | 485 PASS, three times |
| `desktop --snapshot` | 57 renders; against verification 2's set only live content differs (the clock, the link readout, disk free in 11, the visualizer in 38/39) |
| `tools/lint.py` | 0 findings (36 python + 196 kotlin); `--selftest` exits 0 with 8 of 13 rules covered |
| `:phone:assembleDebug`, then `tools/check_apk_wiring.py` | builds; 40 lines, all ok (17 at 0.65) |
| the tools' self-tests | `mutate_core.py` 45 · `journal_report.py` 23 · `journal_pull.py` 26 · `check_apk_wiring.py` 34 |
| the watcher's mutation list | `research/mutations-79-watcher.json` (removed in L1, §84): 106 entries, 106 CAUGHT, each for its stated reason (14 lists in all) |
| content checks | 73 books, 2580 of 2604 images decode; `--music-check`, `--games-check`, `--feed-check` pass |
| the awake start | byte-identical to `930e6b3`'s; expectation files untouched since `3347fdc` |

Every pin of the build was watched failing on its disabled tree (each stage's pins table). Not measured: anything on
the phone's Android side (no phone unit tests exist; the wiring gate holds the pieces' presence).

### 79.5 The first read of 0.64 and 0.65 on his glasses (measured, the phone's journal; read 11-13)

Read offline from the phone's journal pulled 11-13 at 15:00 (16,667 lines); the read, its numbers and the lead's
correction at its head are in the gitignored `private/journal/first-day-064-065.md`. M, phone path, unless marked.
- 0.64 installed 11-12 12:52:05, 0.65 installed 11-12 20:59:33 (the journal's `process` notes). No uncaught error;
  6,250 flushes, none failed.
- **0.64's first 84 minutes were nine failed starts of about 499 s each with the glasses asleep in the case**: the
  start's READ said Silent Mode, the CREATE was re-sent every 2 s and never answered, and each start failed. This is
  the reason for package G's start that rests.
- 0.65's `07 00` start step works (no `control` note at its two starts) and the refusal record an earlier session left
  is gone from the next reading on.
- WINDOW first wait, median / p90: 108 / 293 ms on 0.64 (n=509), 128 / 395 ms on 0.65 (n=219). Seven gestures on 0.65
  had a first wait of 0.8 s or more (none on 0.64): one behind the start's atlas, five in one minute beside large
  staging writes, the rest beside repacks — package G's `inWaitMs` measures this. No flush gap at the sync handshakes.
- Battery 8.0 %/h on 0.64 (T2's band 7.4–7.8). 0.65 has 1.26 awake hours in the file (the glasses were in Silent
  Mode from 22:14 to 14:38 the next day), so T2 cannot close on this data. The glasses were up 25.3 days at the read.
- Whether the 11-12 wake cue was never sent or arrived unread stays open; package G's trace found no point of a start
  that loses it (79.2 G).

### 79.6 The verifications, the reviews and the fix rounds (a line each)

- **Verification 1** (`6e52bed`): every decision read in the code; the one silent catch (`NetState.close`) now says
  the platform's refusal.
- **Review pass 1** (tree `6e52bed`; one MUST, two SHOULD, six NOTE) → **fix round 1** (`0425a51`):
  - R1.1: with the phone ahead of the store it re-asked for the table with no pacing and dropped new alerts. Now a
    truncated answer is reconciled and sets `lastSeq`; every re-ask is paced (5 s, else the 15 s ping); a dropped
    push is journaled once per reason per connection.
  - R1.2: the watcher's state line was shown nowhere, and an entity whose reads kept failing raised nothing. Now
    `watcher.entity.<entity>` raises after `haSilentMin` of failed reads and clears on a good one; the `Watcher` row.
  - R1.3 (with verification 1's urgent-repeat item): the watcher's own trouble ended alerts. Fixed as one class: a
    rules file with a problem retires nothing, a refused rule's alert is held with `watcher.rule.<id>`, and a
    repeat-only tick runs whenever the store holds a raised alert, the watcher on or off.
  - The notes: a file that vanishes during the nightly copy's walk is skipped and said; `Phone · alerts` reconciles
    the shade at once; `Heap3Test` decides on a latch; the snapshot scene `37-music-settings` shows Settings · music
    again (it showed Games · standings, from before this build). Left as they are: an ask never answered on an open
    connection (the last-heard clock says it), a severity edit applying from the next episode, a global IPv6 address
    on the bus network refused as public (the reach gate's third known gap; `reachOpen` is the way back).
- **Verification 2** (`1bfa025`): the position privacy test refuses any number with a distance unit (it had missed
  the home band's line).
- **Review pass 2** (the last general pass; three SHOULD, five NOTE) → **fix round 2** (`15ea564`):
  - R2.1: a learned bus position could be taken up to about 80 s after the phone left the bus network. Now a fix on
    the bus is a candidate, stored once a later `bus: true` answer confirms it; `bus: false` or the channel's end drops it.
  - R2.2: every start that rests said the urgent Silent Mode notice. Now it says nothing.
  - R2.3: the phone's path address and port went into the PC log and journal. Fixed at six sites: the presence lines
    say why, with no address or port.
  - R2.4: a start that rests enabled the atlas and flipped the layout metric. Now only an awake start enables it.
  - R2.5: the rest cleared the lease-carry evidence. Now the rest commits no carry, so the evidence reaches the wake's
    start as before G (the read came out the direction the ruling allowed).
  - R2.6: a link end between the session check and `started = true` could leave the state saying started. Both start
    sites now test the session again after the write; `onLinkDown` clears `running` and moves the epoch before its
    own state write, so the test sees it. Not pinned: no seam reaches the gap.
  - R2.7: `stop()` writes a RELEASE into a session that rested. **Stopped at its read, not built:** a rested session
    reads `leaseRequested` false while the glasses may still hold the previous session's lease (up to 87.9 s), so the
    proposed condition could skip a RELEASE that is owed. `stop()` is as before.
  - R2.8: H2's row 3 renamed for what it runs on this tree (an awake start, a push ON then OFF after the CREATE's ack,
    ends on a rebuilt session).
- **The focused read** of fix round 2's mechanisms: R2.2, R2.4, R2.5 and R2.6 sound; one defect, D1 — an answer to an
  ask sent before the fix, arriving 150 s or more after it, still confirmed it. **Verification 3** (`3fa9b93`) narrowed
  R2.1's own test: the age is read at the ASK the answer replies to (`minOf(askedAt, clock()) - fix.at ≥ 150 s`), no
  new state. So learning is: a candidate, stored once a `bus: true` answer arrives to a table ask SENT 150 s or more
  after the fix. It also fixed a harness race (79.8). C1, a cost of R2.1 as ruled, is in 79.7.
- **The bound** on fix round 2 held: `1bfa025..3fa9b93` adds no send to either queue.

### 79.7 Not built

Not in W by decision (the lead's D, and the packages' own lists): anything that writes to the hub; guarded actions;
hub scripts; the WebSocket subscription; rule hot-reload; an on-glass acknowledge beyond the Settings row; the Bastion
window, live values, graphs; any other interface; an ack queue while home is away (a tap out of reach answers "not
acknowledged"); glasses notices while the PC drives (the PC shell has no Bastion category); the replica page button
for `drive=` and any warning when the phone and the PC both want the radio; database dumps and restore tooling (a
restore is a manual copy back); quiet hours for the other windows' notices (S1-2); the device-approval access model
(S1-1); a mutation runner for `desktop/` (its pins were watched by hand).
- E: learning what is normal; rates per hour as a unit; presence from the hub (its person record has not changed since
  October); modes set by hand (S3); a second built-in value (the `damage.` prefix is reserved).
- F: the bus's own position from a device on it; named places; a map; any position history; an on-glass presence
  notice; an immediate report on a word change (it rides the next 15 s ask); a phone-side test of
  `AndroidPlaceSource` (phone/ has no unit tests; the wiring check reads its text).
- G: a second wake cue; a paced rebuild while resting; the rule that lets a gesture go ahead of unsent staging writes
  (it reorders the image lane); any fix for the slow loop message; the firmware's one-value edge (a deadline of
  exactly 0), a flash and his call; event times across the seam (the PC stamps receipt).
- **F1's narrow R1.1 case:** a stale truncated answer reconciled when the store's seq overtakes the phone's ahead
  cursor during one ask. It needs the store's file replaced by an older one under the same epoch, then a second
  coincidence inside one ask; the cost is one notice said again.
- **G's stale `SilentMode(true)`:** an awake shell put to sleep and rebuilt once, inside one round trip of a start (a
  RELEASE to both arms, the urgent notice, a rebuild). Dropping a Silent Mode event that disagrees with the current
  state would also drop the ON of a real ON-then-OFF, the pair that tells the shell to rebuild a session the glasses
  have ended; a needless rebuild costs less than a missed one.
- **A start whose READ leaves out field 14 while the glasses are in Silent Mode still waits at the CREATE:** every READ
  on record carried the field (n=13).
- R2.7 and an R2.6 pin (79.6). `atlasAtSessionStart` still resets the atlas at a rested start: one atlas upload after
  an in-case wake inside the lease window.
- **C1** (the focused read): a still phone can stop learning after one `bus: false` or one failed connect within the
  150 s window, because the platform sends no update within 100 m; verification 3 adds at most one ping (15 s). It
  stands beside the owed read of how often Android delivers a position (79.9). Also not built: dropping the candidate
  when the updates stop (a fix taken on the bus can still be confirmed after the row goes off; on `1bfa025` it was
  stored at once).
- The PC stamps the phone's report at receipt (2 min fresh): a late ask's word counts as fresh until the next ask,
  about 15 s later. The status read's failure line carries `tailscale status`'s own error text into the PC log;
  whether that text can name a path address is not read (U).
- F1: a normal alert does not repeat while its rules file has a problem or its rule is refused (`watcher.rule.<id>`
  says so; urgent alerts keep repeating); a missing rules file retires every rule alert (no file means no rules); the
  nightly copy's walk-time and `sizeOf` sites are not pinned (no seam).
- Accepted deviations: E — an idle peer reads `unknown`. F — the position in a no-backup file, precise location
  required, a fix coarser than 200 m ignored and one coarser than 100 m not learned, a report older than 2 min treated
  as none, the row named `Position`. G — the shell's start read leaves out adopted sessions; the pump's `carrierUp`
  guard and the start read are one pair in the mutation list. C — a held alert is released at the first answer after a
  start, not at load. Lint's `--selftest` exits 0 with rules uncovered; RO001 is held by its three detection pins.

### 79.8 Stage slips and harness lessons

- **A slip:** the agent that read the first-day journal published its report as a private page on claude.ai by mistake
  while applying edits. The page is private to his account; its removal waits for his word.
- Fix round 2's commit message says "eighteen" mutation entries; the true count is fourteen added and one corrected.
  Commits are not amended. Every stage's commit trailer names the model it ran on, not the line the briefs gave.
- **A wait on a side effect written under a lock does not order a value decided after the lock:** `PlacePrivacyTest`
  waited for the stored file and read the word in the gap, so the sweep's F24 failed for the wrong reason. The test
  now waits for the word too (shown by widening the gap; 20 of 20 after).
- No snapshot scene shows Settings → Global or the Bastion category: two stages rendered them at 1× with a temporary
  test, deleted after. A scene for each would let `--snapshot` watch them.

### 79.9 For Adam: owed on his glasses and phone by the first days of 0.66

1. The first in-case start on 0.66: does it rest with no CREATE, does the wake arrive, how long it takes.
2. Whether a phone at the bus shows a direct private path (`damage.phone unknown -> home (by the connection path …)`
   in the PC log, or the `presence` note) before any away-guarded rule is switched on. Inferred, never read: if his
   home path shows as relayed, `damage.phone` reads only `unknown` or `away` at home, and the phone never learns the bus.
3. How often Android delivers a position in the background (the `place` notes, the `Position` row).
4. The tick counter's wrap about 2026-12-06: 0.66 must be installed before then.
5. First seen on his phone: the three channels, the Acknowledge button and its answer, the network-state callback, the
   `Watcher` row, the `Phone · alerts` shade reconcile; the `heap3` notes at each start (C1's need).
6. The reads G added: `input->done ms` against `first wait ms`; any `slow` or `late` line; `cue` notes.

His calls are `REMINDER.md`'s list.

### 79.10 How the build ran, and its size (measured)

Run 1: 21.0 weighted units for 8,160 inserted lines; run 2: 26.0 units for 5,873; run 3: 11.5 units for 1,537 — 58.5
in all, against the plan's 65–110 for a W without packages E, F and G (a unit = one million tokens weighted
input 1, cache write 1.25, cache read 0.1, output 5). About 9 h of wall clock from the first stage's brief (13:27) to
verification 3's commit (22:29), the lead's rulings between runs included. By `git diff --numstat` over runs 1–2: product
+5,879, tests +6,038, mutation lists +1,543, tools +573 — 3.3 units per 1,000 inserted lines, 3.9 per 1,000 product +
test lines. The plan (`REPLAN.md` §16.2, inferred from 0.64 and 0.65) priced 15–22 units per 1,000 product + test lines
and W at 12–20 h and 65–110 units. One build is one point; S1-1 is re-priced from it at its sitting.

### 79.11 What is next

1. The lead: the merge of `wip/066` onto `main`, the push, `:phone:stageApk` (0.66), the PC deploy first (79.12).
2. Adam installs 0.66 (his word), presses "location" if he wants presence, and the first days' reads follow (79.9).
3. Then step S1-1 (`REPLAN.md` §16), re-priced from W's measured rate.

### 79.12 The merge, the staging and the PC deploy (2026-11-13, 22:50–24:00; the lead)

- **Verification 3's left items:** ruled as 79.7 lists them (the cost C1 accepted, R2.7 left stopped); nothing more
  was built from them.
- **Merge and push.** `wip/066` was squashed onto `main` as `90342fe` and pushed. Counted over the added lines and the
  commit messages before the push: 0 of the config file's values, 0 of the hub's URL, host or token, 0 of his mail
  address, 0 real entity ids of his hub (15 entity-shaped ids, all made up), 0 coordinates; every address-shaped
  string is a fixture's.
- **APK 0.66 staged** at 22:54 (`~/.damage/damage-wm.apk`: versionCode 66, the signing certificate of 0.65); 0.65's
  APK and the `b833713` jar are in `~/.damage/backup/`. **Staged, not installed as far as this record knows:
  installing is his, and the journal's `process` note is the only source for what runs.**
- **Config and rules (the PC, his data directory).** Three keys were added to `config.json` (`haUrl`, `haTokenFile` —
  the file he named on 11-13 — and `backupDir`); the file as it was is `backup/config.json.pre-066`. The first rule
  file holds 17 rules, none urgent; the four guarded on `damage.phone` are held back (head, item 5). Before the deploy
  one read of the hub (a GET) was evaluated against the 17: none would have been raised.
- **PC deploy 1, 22:54:36, `90342fe`** (M, the service's log): 30 lines in the first minute, no `[W]`/`[E]`, no token
  value; "17 kept, 0 refused"; "bus watcher on: every 10 s"; the phone attached on its six channels; `alerts.json`
  created (seq 0, no alert); the nightly copy's catch-up run at 23:04:38 copied 10 files.
- **The first read of presence on his network (M), and ruling R3.1.** Within ten minutes the phone's path read
  "direct to a public address", then `unknown -> home (… on the network of <iface>)`, then `home -> unknown (direct to
  a private address on no network of this PC)`: at the bus the phone's direct path alternates between the PC's own
  network and a second private network that routes to it. Under decision F.3 the `bus` word flips with it and R2.1's
  candidate is dropped at each flip, so the phone would not have learned the bus position. **R3.1 (the lead,
  `e955a98`, PC code only):** `home` = a direct path to an address on one of the PC's non-point-to-point networks, or
  to any other private address (10/8, 172.16/12, 192.168/16, fc00::/7, fe80::/10) outside the networks of the PC's
  point-to-point interfaces. That this opens no false `home` is reasoned, not measured (`PhonePresence`'s KDoc has
  the argument). Its gate: core 1,161 tests, 0 failed on the second full run — the first had one miss,
  `GamesWindowTest.everyActionConfirmsAndTheCursorRestsOnCancel` ("did not converge"; 3 of 3 alone; a class this
  change does not touch; a NEW rate miss, 1 in 2 full runs) — desktop 44, `--selfcheck` ×2, lint 0, the phone module
  compiles; the watcher's list has 114 entries, the 28 presence ones caught, one written as having no test
  (`interfaceNets` reads the PC's real interfaces). **The staged APK 0.66 is `90342fe`'s and was not rebuilt**: the
  phone runs none of the changed code.
- **PC deploy 2, 23:55:32, `e955a98`** (the `90342fe` jar kept in `backup/`): 30 lines, no `[W]`/`[E]`; the store's
  epoch kept across the restart; `damage.phone unknown -> home (by the connection path: direct, to a private address
  routed from this PC)`; the six channels attached.
- **Seen by the R3 stage, not built:** a direct path to a GLOBAL IPv6 address reads public before the PC's networks
  are checked, so a bus network that handed out global IPv6 would read `away` after 15 minutes with him home (the PC
  held no global IPv6 address at the read); 169.254/16 and fec0::/10 off the PC's networks read `unknown`; a
  link-local path may name another interface in its words.
- **Still owed:** 79.9 whole. Of its item on presence, `home` is now read (above); `away` over a day of his is not,
  and the four away-guarded rules stay out until it is.
- **Size, whole:** runs 1–3 58.5 units, the R3 stage 1.9 — 60.4 for build W (79.10's weighting), the lead's own
  turns not counted.

## 80. APK 0.67 built: the shared window core, Reader converted and the web listener (build S1-1, 2026-11-14)

Context for the reader: a personal device, the published patch method, display-rendering work. Adam's own window
manager for his own glasses, phone and PC on his own network; this section records an unattended build on his
machines: the PC becomes the owner of Reader's state, the phone keeps a working copy, and a new listener on the PC
serves a browser interface. **Every number below is measured on the simulator (the desktop JVM and the model of the
firmware) or on the PC unless it says otherwise. Nothing of this build has run on his glasses or his phone, and nobody
has looked at the web pages in a browser** (beardos has no Chromium; the pages' logic is held by `node --test` and
their protocol by `WebProtocolTest`). As written, APK 0.67 (versionCode 67) is built and verified on the local branch
`wip/067` — **not merged, not pushed, not staged, not installed; the PC service still runs `e955a98` (§79.12).** No
stage sent anything to the glasses, the phone, the hub or the running service's ports; nothing was flashed. His home's
details and his shelf's titles are nowhere in this record.

The build ran on `wip/067` from `4ded994` (= `main`): `06948cc` … `e54b40c`, then this record and the version commit.
Four unattended runs, one stage at a time, each stage Claude Opus at xhigh effort: (1) packages P1–P4, then the halfway
check; (2) P5–P7, a verification and general review 1 (two readers: the state path, the web path); (3) fix round 1 in
two stages (F1a the state path, F1b the web path) and general review 2 (two readers); (4) fix round 2 in two stages
(F2a, F2b), a focused read of what the fix rounds added, the last stage (its two SHOULDs, the whole-list mutation sweep, the
end gate) and these records. The lead's rulings are the session's `S1-1-decisions.md` (A–E), `S1-1-R1-decisions.md`
and `S1-1-R2-decisions.md`; the spec, the stage reports and the reviews sit beside them in the session's scratch
directory, not in the repo.

**The lead's calls that Adam may want to reverse** (each is a default or one line of a ruling):
1. **`Go there` instead of a page that follows** (A.2, `CONTRACT.md` §2.6). A place read on another device never moves
   the open page, on the glasses or on the web. `Go there` is the first row of Reader's Actions until he takes it or
   reads on; the first place sent from that view loses and is said once with both places; reading on then applies. A
   session start (a wake, a rebuild, the switcher, a restore) is an entry and takes the shared place. 0.66 moves the
   page.
2. **The web listener is on by default** (B.3) at port 7405 (`webPort`; 0 = off), behind the reach gate, `Host` and
   `Origin` checked; with no approved device it serves only the page bundle and the pairing socket.
3. **Pairing by a short code**, his desk browser approved once from the command line (`--approve CODE full`; A.5, A.6),
   later browsers from the desk's devices page by picking a level. No captcha, no rate limit beyond the code's own, no
   second factor (his word on proportion, 2026-11-13).
4. **A browser's place written after the conversion is never replaced by an older build's record** (R1 §5): a book read
   in the browser between the PC deploy and the APK install keeps the browser's place; the phone's is said once and
   offered with `Go there`.
5. **The PC first, then the APK** (E.7): between the two, Reader's places do not cross between the phone and the PC (the
   new PC ignores the old sync keys); the install's migration then judges them, newer wins, the loser is said once.
6. **A place in words on the web is the percent of the book** (P7, R1 §3); the glasses keep saying the page.
7. **No cross-tab lock** (R1 §4; Web Locks need a secure context, which the plain-HTTP page is not): two tabs of one
   browser are one device, and the tab scrolled last writes the place with no notice (R2 §3).
8. **Fragment links inside a spine part are not links in this build** (A.8): a link to another spine document jumps to
   that document's start; the 367 fragment links on his shelf are dropped and counted by `--epub-check`; http(s) links
   leave the book, marked.
9. **The PC walks the shelf** at each process start (P5; ≈12 s of CPU over 73 books, modeled from `--epub-check`, not
   measured on the service) and lists it again when a page subscribes the shelf or Main's card (F2b's class sweep: one
   listing per page welcome), so a book added after the start appears.
10. **The judge declares a Feed comic's meta line live** (the last stage): scene 64's age is wall-clock time, so that
    line is no longer compared. Reverting it means accepting a named difference of about 230 px at every comparison.
11. **On the web the book's text is not greyed while the PC is out of reach** (only its toolbar); a place read meanwhile
    is sent once when it answers again (P7, F2b).

### 80.1 His words

The go of 2026-11-13 is §78's tail and §79.1 ("Go on the next stages, no ceiling … automate the build"). No new ruling
of his was needed for S1-1: it was built to `REPLAN.md` §14–§16 and `CONTRACT.md`.

### 80.2 What S1-1 is, and what he will meet

- **The PC owns Reader's state.** Each book's place, its bookmark, the book read most recently and Reader's glasses rows
  are items in a record on the PC (`record.json`) behind an operation log (`oplog.jsonl`). Every change is one op,
  judged by `CONTRACT.md` §2.4's one merge rule and written to the log before it is answered.
- **The phone keeps a working copy** with an on-disk queue. A gesture still paints from the phone: no network or disk
  before its first flush. Places become ops at today's save points (2 s after input, on leaving the book, at a stop) and
  go to the PC when it answers; with the PC out of reach the phone reads on and the queue drains on return.
- **A browser interface** on port 7405: Home, the shelf as a cover grid with progress, a book in Damage's own text
  (emphasis, links, pictures, chapters), the place shared with the glasses, bookmark here and reset progress; pairing by
  a short code; a devices page (approve, deny, rename, revoke); a diagnosis page (epoch, seq, connections, versions, the
  PC log's tail).
- **Reader is the first window converted**: a core (`ReaderCore`) on the record and a glasses presenter
  (`ReaderGlasses`) that is today's paint code. Every other window syncs as at 0.66.
- **On the glasses** the one change he will feel is call 1. Everything else is pixel-identical (80.5: the snapshot
  judge, both arrangements). A lost place reads "the phone read on to p.212 (14:02); this place, p.180, was not
  applied"; a browser is named "a browser".

### 80.3 The packages

**P1 — the record** (`06948cc`; wired nowhere). `core/…/app/`: `Op` (expectations Value · Rev · Occurrence ·
PreConversion · Any; answers Sent · Seen · Refused · Lost), `Record`, `Merge` (pure, per target; kinds create,
register, position, order, remove, whole), `Streams` (per-stream high-water and the last 1,000 answers), `ChangeRing`
(1,000, memory only), `OpLog` (each line appended and forced before the answer), `SeqFile` (`record.seq`, outside the
nightly copy), `RecordStore` (`record.json`, its own writer thread, forced before the move), `CoreExecutor` (one thread,
`damage-core`), `AppHost`. A failed append answers `Refused(retry)` and is said (log, a `record` journal note, the
alert `record.log`).

**P2 — the `app` lane** (`b26a373`). `AppWire`, `AppNet` (one sender thread and a bounded outbox per connection; every
step that touches the record runs on the executor), `AppClient`, `Contracts` (`reader: 1`). It rides the content port;
its hello carries `proto: 2` after the port's own `proto: 1` hello (A.4), so 0.66 and the running service answer it as
an unknown request and nothing is half-understood. Both PC builders open the record through `AppHost.atProcessStart`
only, which `check_apk_wiring.py` holds (D.3). Alerts under `record.` survive a watcher start (D.2).

**P3 — the working copy** (`48d6367`). `WindowSource` (the seam: state, description, level, `act` returning at once),
`LocalWindowSource` + `HostBackend` (the PC's own presenter, device `local`), `OpQueue` (`workcopy/queue.jsonl`, one
writer thread, an op sent only once its line landed, coalescing into the last unsent op), `WorkingCopy`
(`workcopy/copy.json`; the PC's state plus this device's unanswered ops). Built once per service in
`ShellService.onCreate`, never per stack. `ans` gained `epoch` and `seq` with no version bump: the lane had not shipped
(E.4).

**P4 — Reader converted** (`ec490fb`, `5b64b16`, `c6d2fe3`). `ReaderCore` (the shelf, items, actions, description),
`ReaderGlasses` (`git mv` of `ReaderWindow.kt`: today's view, paint, open, restore and layout, now over the record),
`ReaderMigration` (once per host, with the ledger `window.reader.conv`), `ReaderAnchor` (`@c<offset>.<extractor>~<a
32-character quote>`), `AnchorCursor`, `MemoryRecord` (behind the compatibility factory `ReaderWindow(…)` that tools and
tests build). Reader's keys left the sync channel (`Persistence.CONVERTED`); the phone applies only syncable inbound
keys. The judge: `--snapshot` gained a Settings → Reader scene and a phone arrangement (`ReaderGlasses` over a
`WorkingCopy` fed from a loopback content host) in `DIR/phone/`; `tools/snapdiff.py` compares each scene pixel for pixel
with a base rendered before any product edit, masked by the base pair's union and declared live cells. `record.json`
joined the nightly copy (D.1).

**P5 — the document and the index** (`55815f9`, `8106c7a`; PC only). `Epub.extract` behind `Epub.load`, today's text
unchanged (a throwaway hash of all 73 books' text, chapters and images matched before and after); `EpubDoc` (blocks and
spans over today's text, typed by a markup walk aligned onto it; 0 realignments on the shelf); `ReaderIndex`
(`reader-index.json`: each book's length, chapters and cover, one book at a time, no image bytes — §72's heap episodes
are why, B.1); `ReaderDocs` (the last two parsed books). `--epub-check` checks every book's document against today's
text.

**P6 — the web listener and access** (`2c21812`). `core/…/web/`: `WebServer` (port 7405, the reach gate before a byte,
the replica's HTTP and WebSocket codec moved to `replica/HttpWs.kt`), `Access` (`Host` and `Origin`), `Devices`
(`devices.json`: SHA-256 hashes, constant-time compares, waiting pages, single-use claims, approve, deny, rename,
revoke, replace), `LocalSecret` (`local.secret`, mode 0600, created once), `Blobs` (Range, nosniff, sandbox), `Bundle`;
`app/Levels` (view, control, full, checked by the PC at apply time), `DevicesCore`, `DeviceCli` (`--devices`, `--approve
CODE LEVEL`, `--deny CODE`, `--revoke ID`: client calls to the running service over loopback with the local secret;
exit 0, 1 or 3). `devices.json` joined the nightly copy (E.5); the remaining credential compares went to
`Secrets.same`.

**P7 — the web client** (`1a27519`). `core/src/main/resources/web/`: plain ES modules to a Chromium 108 floor, no inline
script or style, nothing fetched from outside the machine; the shell, Home, Reader, devices, diagnosis and settings
views; themes system, dark, light and glass in the glasses' four faces (`/font/…`, approved devices only).
`app/PcScopes` (`desc/main`, `desc/reader`, `reader/<level>`, `reader/book:<id>/part:<n>`, `diag` at level full) on one
describer thread. Tests: `WebProtocolTest`, `BundleTest` and `node --test` over the pure modules (A.7).

### 80.4 What is new, where

- **To the glasses:** no message added, removed or reordered (80.5). The behaviour change is call 1.
- **Phone (0.67):** a second connection to the PC's content port (the `app` lane, a ping every 15 s); `workcopy/` in the
  app's data directory; Reader's places, bookmarks and rows sent as ops; `migrate` and `workcopy` journal notes. Against
  an older PC the lane is refused in band, the phone reads on from its copy, and Main's Reader row says "PC and phone on
  different builds for Reader".
- **PC:** the record and its log at every process start; the `app` lane on the content port; the web listener on
  `webPort` (`webHosts` for an extra name such as the tailnet's full name); the device commands; the shelf walked into
  `reader-index.json`. Journal notes `record` (each start: epoch, seq, lines replayed), `migrate`, `web`.
- **Files in the PC's data directory:** `record.json`, `oplog.jsonl` (set aside whole past 64 MiB at a start, never
  deleted), `record.seq`, `reader-index.json` (a cache), `local.secret` (mode 0600); `devices.json` is written at the
  first redeemed approval. The nightly copy takes `record.json` and `devices.json`, never `record.seq`, `oplog.jsonl` or
  `local.secret`.
- **Records:** `CONTRACT.md` corrected as built (§2.2, §2.4–§2.6, §3.2, §4.2, §9.2–§9.4, §9.7, §10, §12, §13 (b));
  `IMPLEMENTATION.md` (its S1-1 section, the module map, "Review hardening"); `DAILY.md` (the page, the commands, the
  keys, the files); `REPLAN.md` §16; `WINDOWS.md` (what converting Reader taught); `CLAUDE.md` (the battery).

### 80.5 The numbers (the end gate on `e54b40c`'s code; simulator and PC)

| gate | result |
|---|---|
| `:core:cleanTest :core:test --no-build-cache` (one background command) | 1,355 tests in 184 classes, 0 failed, 14 min 58 s, no rate miss (1,161 after §79.12's R3.1) |
| `:desktop:test` | 45 in 10 classes (44 at 0.66) |
| `desktop --selfcheck` | 484 PASS lines, three times — the same 484 as 0.66's tree (its record's 485 counted the summary line) |
| `desktop --snapshot` against the base, `snapdiff --mask` | 58 scenes (57 + Settings → Reader) and 11 Reader scenes in `phone/`: **0 px outside the mask** in both arrangements, three renders (idle, idle, under load) |
| `--epub-check ~/books` | 73 of 73 books; every book's document is today's text; 2580/2604 images; 302,912 blocks; 19,556 spans placed, 0 dropped; 288 http(s) links, 2,078 in-book jumps; 0 realignments |
| `--music-check`, `--games-check`, `--feed-check` (fixtures) | pass (20, all, 15) |
| `tools/lint.py` | 0 findings (37 python + 234 kotlin) |
| `:phone:assembleDebug`, then `tools/check_apk_wiring.py` | builds; 51 lines, all ok (40 at 0.66) |
| `node --test 'core/src/test/js/*.test.mjs'` (node v26.3.0) | 31 tests in 3 files, all pass |
| the tools' self-tests | `mutate_core.py` 45 · `journal_report.py` 23 · `journal_pull.py` 26 · `check_apk_wiring.py` 39 · `snapdiff.py` 17 |
| the mutation list `research/mutations-80-s1-1.json` (removed in L1, §84) | 181 entries: 176 CAUGHT, each for its stated reason (every `why` line read); 5 declared NO PIN; 0 not caught (15 lists in all) |
| the JavaScript guards (outside `mutate_core.py`) | 15 watched failing by hand on the final tree, one guard at a time |
| `~/.damage` after the runs | no `record.*`, `oplog*`, `workcopy`, `devices.json`, `local.secret` or `reader-index.json` |

Every pin of the build was watched failing on its disabled tree (each stage's pins table). **The judge is proven
sensitive:** verification 1 put one throwaway pixel in `ReaderGlasses.paintBookLine`; `snapdiff` reported 1 px outside
the mask in four Reader scenes on each arrangement and exited 1; a fresh render after the revert judged 0 px. Its limit:
no scene shows a moved place, so `Go there` and the loss notice on the glasses are judged by `ReaderPositionTest` and
`ReaderArrangementsTest`. Not measured: anything on the phone's Android side, and anything a browser renders.

### 80.6 The verification, the reviews and the fix rounds (numbers and classes)

- **The halfway check** after P4 (E): 27.1 units for 11,052 lines; 0 px outside the mask; `ReaderMigrationTest` proved
  no place lost in both deploy orders and the fourth case (a web place after the PC's conversion), so A.3's stop did not
  apply. P4's narrowing of `--selfcheck`'s restart compare to the `book.*` records stands (E.1).
- **Verification 1** (`1a27519`): the whole end gate green; the judge's sensitivity (80.5); E.1's pin watched failing;
  the Hold'em rate 0 misses in 60 isolated or loaded runs, with the recorded miss's wait (`your turn`) and the rig's
  clock-taken seed named. One gap no gate read: a migration loss said to him on the phone (an inferred race in
  `ShellService`'s start order) → R1 1.5.
- **General review 1** (tree `1a27519`; the state path 1 MUST, 2 SHOULD, 6 NOTE; the web path 1 MUST, 2 SHOULD, 9 NOTE)
  → **fix round 1** (`19a1be7`, `b3e0378`). Both MUSTs lost a place:
  - a place read on 0.67 that joined the unsent migration op kept that op's old stamp, so it could lose to the PC's copy
    of the same old record (R1 1.1). Now the stamp becomes the joining place's time when its value differs; an equal
    value keeps it, because the session start's own unchanged send must not make an older place newer. Class: every
    site that builds or rewrites a `PreConversion` expectation (both hosts' migrations, the bookmark and row migrations,
    the downgrade's re-offer).
  - two tabs of one browser shared a stream but counted separately, so one tab's op was answered as already handled
    while the page said it was done (R1 2.1). Now one counter per stream in local storage, read, incremented and written
    in one step; the PC refuses a repeated `n` whose op differs (`invalid`, said in words) while a true retry keeps the
    held answer. Class: a number used twice in one stream.
  - The SHOULDs: a relayout makes no place op (1.2); a place an older build wrote after a downgrade is judged against
    the value this device last knew (`Value(known)`, 1.3); a web device is named "a browser" (1.4); the web withdraws
    `Go there` once the record holds its own place (2.2).
  - The class "a loss is never told to no one" (1.5): the phone's migration runs after the presenter listens; a loss
    with no presenter is kept with the copy and handed to the next; an op the welcome's high-water settles is read
    against the PC's not-applied mark. Also 1.7 (a log that cannot open: nothing saved, every op `retry`, the alert) and
    the web notes (keepalive on every socket, focus kept on a redraw, nothing cut, a blob that fails answered 413 or 500,
    the revoke race checked again after registration, an outside link marked, an unreadable device table frozen, a kept
    toast never pushed out).
- **General review 2** (tree `b3e0378`; the state path 1 MUST, 5 NOTE; the web path 2 SHOULD, 7 NOTE) → **fix round 2**
  (`72d1e34`, `db5caec`). The MUST lost a place: after a lost place the view wrote the standing value into its ledger's
  `known` as if it had taken it, so a restart or a stack rebuild applied the losing place over the other device's with
  no input and nothing said (R2 1.1). The write is deleted. Class: a write into the view's taken or own value without
  taking it. Also: a kept loss ends at its saying, not at its hand-off (1.2); a place loss is said once per (book,
  standing place, this place) (1.3); a retry or gap on the PC's presenter is not said as a loss (1.4); a missing
  `record.json` beside set-aside logs replays them oldest first and raises `record.replay`, never overwriting a `.bad`
  (1.5); while the log is closed the lane refuses record subscriptions (1.6); a refusal with no presenter is journaled
  (1.7); on the web the shelf is listed again on a page visit (2.1), the stored counter is keyed by stream with a floor
  (2.2), and the notes of 2.3 and 2.4 (one renumbering per gap, `approve` on a frozen table refused, `open` sent only on
  input, a place read out of reach sent on return, the replace sibling of the revoke race, a bad request line said by
  its length).
- **The focused read** (tree `db5caec`; 0 MUST, 2 SHOULD, 7 NOTE) → **the last stage**: `918d24c` withdraws `Go there` on
  the glasses once the record holds this device's own place (R1 2.2's twin, missed there) and stops a reload of an
  address that names a place from writing it (only routed input saves); `f8c589b` tightened R1 2.2's JavaScript pin,
  which passed with its own guard disabled; `e54b40c` is the judge's comic cell (call 10).
- **The Games rate miss of §79.12 is explained.** The rig took its world seed from the clock; a sweep of seeds 1–300
  found two (53 and 123) that deal a hand he wins as the big blind without acting, so it is never his turn and the wait
  `your turn` does not converge. `GamesWindow(worldSeed)` (null = the clock, as in production); the rig pins seed 1,
  and the other Games scenes pin theirs (R2 1.9). Seed 53 reproduces the recorded miss word for word.
- **The bound held** every round: 0 px outside the mask in both arrangements at every stage from P4, and nothing
  changed what is written to the glasses.

### 80.7 The lead's decisions, each once with its reason

- A.1 ≈420 lines moved, `Shell.kt`'s app core not moved: nothing in S1-1 needs it (measured: ≈40 moved into
  `ReaderCore`, the rest of Reader stays in the presenter as the contract's §11.3 says). A.2 call 1: `CONTRACT.md` §2.6.
  A.3 a migrated place expects `PreConversion(old stamp)`, with the ledger: without it a migrated place always applies
  (a newer web place overwritten) or always loses (noise on every book). A.4 `proto: 2` is the lane's own: a port-level
  2 would cut an old PC off every lane. A.5 the bundle and the pairing socket answer without the device secret: the
  waiting page comes before any secret exists. A.6 the four device commands are client calls: the `desktop` binary
  starts nothing for them. A.7 `node --test`, no packages, no browser. A.8 call 8: fragment targets need an id → offset
  map. A.9 "the book read most recently" is `Expect.Any`: as a register it would say "not applied" whenever two devices
  open different books. A.10 a place becomes an op at today's save points: today's op count and timing, nothing new on a
  first flush. A.11 the glasses' row stays local in today's shape until S1-5; it is also the downgrade copy. A.12 and
  D.1 `record.json` and `oplog.jsonl` are separate from `state.json` (written from other threads); the log is set aside
  past 64 MiB, never deleted; the sequence file stays out of the nightly copy so a restored record is seen as a restore.
  A.13 three named expectation changes (two `SyncTest` cases take another window's key; `SubstrateTest`'s continuity
  test retired for `ReaderArrangementsTest`; its legacy-map half became migration input). A.14 the halfway check after
  P4, where the judge and the migration show. A.15 not built by design (80.8).
- B.1 the failure-envelope fills (the retry refusal, the inbound sync filter, the shelf one book at a time). B.2 the
  snapshot base and its shelf listing. B.3 call 2. B.4 no model call in code or tests. B.5 the Hold'em rate measured
  first, nothing changed until R1 1.9. B.6 the version by the records stage. B.7 the cut-first order: the phone's
  whole-shelf prefetch and the moved-book alias were cut (to S1-2); the diagnosis page W-21 was built.
- D.2 the reserved alert prefixes `watcher.` and `record.`; D.3 P1's calls accepted, the record opened only at a
  process start; D.4 a stage never ends its turn while a command it started is running (80.9).
- E.1 the narrowed compare (the ledger's survival is `ReaderMigrationTest`'s); E.2 two named review questions, both
  found real by review 1 and built as R1 1.1 and 1.2; E.3 P2's and P3's Not-built items stand (review 1: none grows
  without bound); E.4 the `ans` addition; E.5 P6 owns the secret's wiring, the levels and `devices.json`; E.6 call 1 on
  the web, in the glasses' words; E.7 call 5; E.8 run 2's shape.
- Accepted as built (R1 §3): P5's shelf scan; the Feed article's age as a live cell; port 7405, `local.secret`, the
  device commands; the book's text not greyed out of reach, the percent in words, progress computed in the page, no
  PC-served scopes when `webPort` is 0.

### 80.8 Not built

- **By ruling (R1 §4):** a cross-tab lock. `Apply mine` on a loss. Fragment targets inside a spine part (367 such links
  on his shelf are not links in this build), image alt text, the table block kind, an index on the phone. The
  whole-shelf prefetch on the phone and the moved-book alias. Renditions, uploads, a whole-EPUB blob, HTTP keep-alive, a
  command to rotate the local secret, dropping a revoked device's stream rows. P2's and P3's six items (review A: none
  grows without bound). No one has looked at the pages in a browser: the first look is Adam's sitting.
- **By ruling (R2 §3):** F1a's item 2 (a bookmark or row set on the new build while its migrate op waits can lose to an
  older one when the PC's copy differs: three coincidences, and it is said). F1a's item 5 (a place applied then
  overwritten said as not applied, on a re-sent identical place). F1b's item 1 (two tabs of one browser are one device:
  the tab he scrolls last writes the place; no notice). F1b's item 5 (the shelf rebuilds its card elements at every
  description; his look decides). F1b's item 6 (the JavaScript pins have no standing mutation entries; watched failing
  by hand).
- **By design (A.15, the spec's §1):** log-under-lease, guarded confirms, `iface`/`instr` reports, the PC notice record,
  viewers and live values, paged collections, uploads and renditions (S1-2); every other window's conversion (S1-2 to
  S1-5); the phone app's own screen, its page cache, the companion, the TV's set (S2).
- **The packages' own lists:** P1 — a whole write naming an id the record lacks is not refused, tombstones are never
  compacted (no S1-1 window writes collections). P2 — per-stream answer records kept when a hello says the old stream
  closed; the PC does not end a client that stopped pinging (TCP keepalive or a full outbox ends it); no `record.json`
  save and no `end{shutting down}` at an orderly stop (the next start's replay covers it). P3 — the away line drawn
  anywhere (S2); per-window streams (a `contract` refusal holds the device's whole stream: S1-4); a process end between a
  new epoch's `welcome` and its snapshot does not answer the losers (the welcome's note names their count); a refused
  subscription on the phone only logged; the large-snapshot rebuild only half off the executor. P5 — the `table` block.
  P6 — a book-original blob, per-device settings, the TV's set. P7 — a "copy a link to here" action; a single-file
  book's part is one large frame (the outbox caps frames, not bytes).
- **Declared NO PIN (5):** `S1-dirty-tail-not-cut` (needs a truncate that fails), `S1-record-not-forced` (differs only
  across a power loss), `S1-secret-plain-equals` (a timing difference), `S1F-loss-told-twice` (no path hands one op's
  loss on twice in one process), `S1F2-presenter-runs-one-loss-twice` (needs two posts of one bookmark or row loss).
- **The focused read's NOTEs and the fix rounds' unruled "Found" items, ruled by the lead after the last run** (the
  session's `S1-1-R3-decisions.md`; no further read was started, protocol 5):
  - **Built (R3.1, the one item):** `WorkingCopy.pumpNow` read its two held flags once, before the send loop, so a
    `retry` or `contract` answer handled while the loop ran made it send that op again at once instead of at the next
    ping (order kept; the PC's stream numbers make a second send harmless).
    `WorkingCopyTest.aRetryAndTheGapsBehindItAreSentAgainInOrderAtTheNextPing` missed 5 runs in 20 alone; the loop now
    reads the flags after each take and puts the op back, and the class passed 30 runs of 30. Not pinned beyond that
    rate (two threads, no seam).
  - **Not built, each needing the PC's log to fail to write or open** (a state that already raises `record.log` and
    refuses changes until a restart): N4 a late `retry` or `gap` can reuse one of the PC presenter's numbers; N5 R2 1.4's
    guard covers `expectFor` but not `forgetSent`; F2a 3 a retried `reset` on the PC's presenter is never sent again;
    F2a 4 the welcome's high-waters come from `record.json` alone; F2a 5 R2 1.4's same-item chain; F2a 6 the set-aside
    logs are opened read-write.
  - **Not built, narrow:** N1 a session stop queued right behind a loss's notice can drop the notice (the place itself
    is right; a second post is a new mechanism after the last read); N6 R2 1.3's key hides a second loss with the same
    two places (the first notice said both); F2b 1 R2 2.2's residual (site data cleared under two open tabs, then a PC
    restart); F2b 6 the replica's malformed-frame line quotes a JSON error's text (past the token check; no token
    travels in a frame).
  - **Carried to S1-2's web work as its first items** (the pages have not been looked at in a browser yet): N2 the
    retry timer sends after `closed()` told the view `ended`; N3 the closed-log refusal tells a browser it "keeps its
    own copy" (`AppHost.LOG_CLOSED`); N7 the devices page keeps a stale reach reason; F2b 3 the retry sibling of 2.3
    (1); F2b 4 a re-approval under the same device id fires no `storage` event; F2b 5 the reconnect order.

### 80.9 Stage slips and harness lessons

- **P1 returned with its core suite still running and nothing committed**; the lead ran the rest of its gate on the
  unchanged tree and committed it (D.4: a stage never ends its turn while a command it started runs).
- P6's own wait loop matched itself with `pgrep -f` and never ended; the stage stopped it (the sweep had already
  finished and restored the tree).
- **The base's `~/books` listing hash was recorded without its command**; P5–P7 compared by modification time
  instead, and verification 1 recorded a command that can be rebuilt (the session's `v1/books-listing.cmd`). A judge's
  base carries the command that made its hash. The base renders sit in the session's scratch directory: a later build
  renders its own base from its parent commit before any product edit (the spec's §5).
- **Two Feed scenes carry wall-clock ages** and moved the judge (626 px in scene 67 at P5, about 230 px in scene 64 at
  the last stage): each is a declared live cell with a selftest case watched failing. The last stage told timing from
  its own change by rendering the same tree idle and under load.
- **A pin written in the same pass as its code passed with its guard disabled, twice** (P4's `S1-entry-takes-own-echo`,
  R1 2.2's JavaScript pin); both were rewritten until they failed for their stated reason.
- The JavaScript is outside `mutate_core.py`: its guards have no standing entries and were watched by hand (R2 §3).
- F2b's commit message says three mutation entries were re-anchored; the true count is two. Commits are not amended.
- `node` here is v26.3.0 (`~/.claude/CLAUDE.md` says v24.14.0; A.7 said Node 24); `node --test DIR` does not take a
  directory on 26, hence the glob form. The global file is his to change.

### 80.10 For Adam: the first sitting, and what is owed

The install notes are `REMINDER.md`'s ("The first sitting of 0.67"). Owed on his devices at that sitting: the `migrate`
notes on both hosts and his current book's place unchanged on the glasses; the desk browser approved; every visual item
of the pages (the shelf grid at a phone's and a desk's width, the cover crop, the cover-less cards' colours, the glass
theme and its faces, the bottom bar, toasts and chapter drawer on a phone, the reading column, whether scroll anchoring
holds the place while images above it load, where the place lands at the top-left in quotes and list items, the
waiting screen, the confirm); the place both ways and `Go there` on the glasses; the phone's browser approved from the
desk; the PC out of reach once. Still owed from 0.66's first days: §79.9.

### 80.11 How the build ran, and its size (measured)

Run 1: 27.1 weighted units for 11,052 inserted lines; run 2: 22.9 for 8,581; run 3: 16.7 for 1,775 — 66.7 for runs 1–3
(a unit = one million tokens weighted input 1, cache write 1.25, cache read 0.1, output 5), about 3.1 units per 1,000
inserted lines (W: 3.3, §79.10). Run 4 (fix round 2, the focused read, the last stage, these records): 21.1 units for
2,318 inserted lines, documents included — **87.8 units in all** for 23,464 inserted lines (`4ded994..2f6e650`), 3.7 per
1,000 inserted lines and 4.6 per 1,000 product + test lines (W: 3.9). The lead's own turns are outside these figures. By `git diff --numstat 4ded994..e54b40c`: product Kotlin +9,138 / −355, the web client +2,465, tests +7,476
(Kotlin and JavaScript), the mutation list +3,131, tools +501 — 22,711 inserted lines. Wall clock from the decisions
(00:30) to the last stage's report (15:36), the lead's rulings between runs included: about 15 h. The plan
(`REPLAN.md` §16.2) priced S1-1 at 205–520 units and 39–92 h. The plan's figure re-fitted
(two builds, two points): 4–5 units and about 0.8 h per 1,000 product + test lines; the line counts of §16.2's row held
(product 11,600 against 7,800–12,100, tests 7,476 against 6,000–9,600), the rate did not (`REPLAN.md` §16's head).

### 80.12 What is next

1. Done (80.13): merged, pushed, the PC deployed, 0.67 staged.
2. Adam's first sitting (`REMINDER.md`'s install notes); 0.66's first-days reads are still owed (§79.9).
3. S1-2 with S1-3 (deploy 2, `REPLAN.md` §16.1), at the re-fitted rate; its web work starts with 80.8's carried items.

### 80.13 The merge, the staging and the PC deploy (2026-11-14, the lead's)

Under his go of 11-13 (80.1) and decision E.7 (the PC first), told to him three times that day with no word back.

- **The gate once more on R3.1's tree** (80.8): the working-copy class 30 runs of 30; core 1,355 in 184 classes, 0
  failed; desktop 45; `--selfcheck` ×2; 0 px outside the mask in both arrangements; lint 0; the APK build, wiring 51 ok;
  181 of 181 mutation entries apply.
- **Merged and pushed:** `wip/067` squashed onto `main` as `7214a23` (137 files, +23,494 / −623). The added lines and
  the message were searched before the push for config values, the hub's address and token, mail, real entity ids,
  coordinates, private addresses, usage percentages and shelf titles: none (two made-up fixture addresses in a test).
- **The PC deployed at 16:25:30.** Kept first in `~/.damage/backup/`: `state.json`, the journal, the running jar and
  APK 0.66. The first start: a new record (seq 0), `local.secret` created (mode 600), **16 places and 3 rows offered
  by the PC's migration, 19 applied, 0 not applied**, the ledger written, the web listener up, the watcher on with its
  17 rules, no `[E]`; the phone attached on its six channels. `reader-index.json` was written within the first
  seconds.
- **Found by that start, fixed, deployed again at 16:27:30 (`1758262`):** `[W] web: this machine's name could not be
  read`. The PC's own name does not resolve on it, so the listener knew no name and answered a page asked for by that
  name with 403 (localhost and the arriving address served). The failed lookup now reads the kernel's name. Checked on
  the service: its name and localhost 200, another name 403. The second start kept the record (seq 19, 19 entries, no
  second migration), 0 `[W]`, 0 `[E]`, the phone attached again. Not pinned (`startWeb` has no seam). The same lookup
  feeds the Tmux host label (`Config.localHostLabel`), which therefore reads `local` on this PC: not changed, because
  it would change what the glasses draw; his call.
- **APK 0.67 staged** at 16:25 (versionCode 67, the same signing certificate as 0.66). Not installed as far as this
  record knows; installing is his.
- **Not done:** no page was opened in a browser (three status-only requests from the PC to its own listener), no
  device was approved, nothing was sent to the glasses or the hub beyond the watcher's reads.
- **Size:** 80.11's 87.8 units are the agents'. The lead's turns and this deploy are outside that figure.

### 80.14 The deployed pages could not act: found by the first look, fixed on the PC (2026-11-15)

Found by build S1-2's web lane (its first stage rendered every page in headless Firefox against a stand-in server
with made-up data; the lead then read the deployed code): `app.mjs` initialised the page's reach to "not answering"
and nothing ever assigned it, so after every welcome the page showed "PC not answering since…", greyed itself and
refused every action — no place saved, no bookmark, no approval from the devices page. S1-1's node tests held the
models and one view through stand-ins and never loaded `app.mjs`; `WebProtocolTest` holds the wire from Kotlin; nobody
had looked at a page (80.9's list said so). Reading on the glasses and the phone was not affected, and no browser of his
had been approved, so no place of his was lost. Fixed with three more defects the pictures showed (the text "null" on
the shelf and a book's first part; `Go there` offered to the place the page had just opened at; a white scroll bar on
the dark page) and Q1's five carried web items (80.8's N2, N7, F2b 3, F2b 4, F2b 5), each with a pin watched failing:
`948d1ca` (the look harness, test code) and `c66bb87`. The gate: node 43 of 43 (31 before; `pagehost.mjs` now loads the
real `app.mjs`), `BundleTest`, `WebProtocolTest`, desktop 45, lint 0. **The PC deployed at 16:42:52**; the previous jar is
in `~/.damage/backup/`; the start kept the record (seq 38), no `[W]`, no `[E]`, the phone attached again; the served
`app.mjs` carries the fix. Seen in headless Firefox against the stand-in only: not yet against the running service,
and not in his browser. Owed: at S1-2's merges the look harness is pointed at a real in-process server.

## 81. C1's design pass, part 2: the challenge ruled, section 5 corrected (2026-11-14)

Context for the reader: a personal device, the published patch method, display-rendering work. Adam's own window manager
for his own glasses; a documents-only pass on the fork's next piece (C1: motion programs, mode 26, its riders,
`FIRMWARE.md` §5). Nothing was built, flashed or sent anywhere; no fork tool ran; firmware facts are offline
instruction-level reads of the stock 2.2.6.10 image or of the fork's sources. The working files (the challenge, the
prep, the lead's rulings, the focused read, the apply report) are in the gitignored `private/c1-design/`. `FIRMWARE.md`
§5 carries the result; this does not restate it.

**The three owed reads (the prep; addresses in §5.2).** a2: the display gate is a binary semaphore with no owner; the
type-6 path (a 2,000-tick stock timer while the panel is on) runs the copy hook after the panel's recovery branch and
gives the gate with no take — **the gate does not exclude the copy hook** (how often on his pair: U). a3: the display
task's stack is 0x800 B, the installed hook's frame 152 B, its stock path a tail call; today's worst ≈ 1.78 KiB (I).
a10: the link item is the call at `0x004774AE`, its test at `0x00476F4E`; latency is only logged.

| # | ruling | mechanism or reason |
|---|---|---|
| 1 | build as corrected | the engine's busy word, not the gate, excludes the copy hook; the ui_task lets it down before any present it queues; the hook never waits or blocks while holding it |
| 2 | build | a present on the hook's stock path draws nothing and ends every drawing instance, no notify: nothing plans a step that cannot be drawn |
| 3 | leave | ruling 1 covers the hazard; the challenge's form adds refusals that differ between the lenses |
| 4 | build, narrowed | "held until the program ends" had no mechanism and leaves §5; the phone CLOSEs an instance, same batch, before a write that meets its area |
| 5 | build (wording) | CLOSE empties the slot whatever the lens was drawing; only the notify depends on timing |
| 6 | build | the display task's stack check is a step of the fork's `tools/verify.py`; no image change |
| 7 | build, the prep's form | no osTimer: the engine thread waits on its own flag until the next step is due; the lead reads that wait as pacing under the no-timeouts rule |
| 8 | build, captures in the cache | PLAY carries `cap` (14 → 16 B); nothing allocated per PLAY; the class of one-lens refusals named (§5.7) |
| 9 | build | a null check on the gate handle, then a try with wait 0 |
| 10 | build | notify 114 from the refresh hook after the gate is given, never from the copy hook (the stock sender can wait) |
| 11 | build as corrected | the survival check's three constraints; the free check first; the uptime shape a fallback, its miss stated |
| 12 | build, narrowed | two read ranges per instance (program, records and tables; captures) for close-on-meet |
| 13 | build | a track total over 255 steps refused (12); a disarm closes nothing |
| 14 | build | the link item's citation corrected; a new site, unflagged |
| 15 | build | §5.2's table corrections (Tmr Svc's depth in words, osTimerNew's malloc, static creation) |
| 16 | build the text fixes | engine vectors follow a `tick` op; `N` masks fields 9 and 11; "a live keyframe"; no self-test form |
| 17 | build | a capture is bounded by the cache space the phone reserves (320 B a row at 640 wide) |
| 18 | build | a fold rhythm near 2 s would point at the panel status check: expected, not shown |
| 19 | build | the panel is not timing-free; the simulator treats a drawing area as unknown until RIGHT's notify or the nominal end |

**The focused read.** No mechanism unsound. Rulings 2, 8, 10, 12: sound with wording, applied (the `fb == 0` in-frame
copy; capture bytes are per lens, never named as a program, record or table, not counted in field 17; one owed notify
body per slot; a RETARGET replaces the first range, refused (5) when it meets the capture range). Rulings 1 and 7:
unsound-correctable, corrected by the reader in paragraph text, applied as given — **ruled by the lead afterwards:
both stand as §5's text** (below). Ruling
1: a claim by plain exchange erases PENDING, and a release point freeing on its own task is safe only under three
unstated conditions; tasks above the display task exist (input and ring 46, audio 47, BLE 48–49) and time slicing is on
at 44 (V `0x0045516E`). Now every claim is a compare-exchange from IDLE, a release point decides inside a short section
masked to BASEPRI 0x30, the holder settles while the word reads PENDING (as the release point decided: CACHE_KEEP) and
frees after; a folding hook clears the outstanding mark. Ruling 7: the cited facts hold (V), but a plan from t0, P and T
alone either repeats a zero wait while a refresh is outstanding or never redraws a folded step T. Now it reads d (the
last step drawn), waits `max(1, signed due − now)`, and one period while a refresh is outstanding.

**The two reads owed before the build, done offline (the focused read).** Ruling 11: no value that differs at every boot
is held in RAM — the file system's boot count (V `0x00476332`–`0x0047636E`) and the KV store's are stack temporaries at
boot, the reset cause is not unique, the OS tick restarts at 0 (not read: the system timer across a software reset,
uninitialised SRAM); the uptime shape stands. Ruling 14: the stock update handler asks again on every class mismatch and
after every rejection (intervals and addresses in §5.9), so, as read, **edit (3) asks again without bound on the
installed build**, and the link item adds one case: a phone that rejects the 7.5-ms request is asked every ≈ 29 s. After
a connect the send path asks for 0xA3 only at an opening interval of 90 ms or more; else untraced event callers ask
first. Glass only: whether his phone rejects; whether an unchanged grant raises an update event (§74 item 7: none
journaled, which fits either).

**For Adam:** (1) the step timing is a timed wait on the thread's own flag, read by the lead as pacing under his "no
timeouts" rule (the osTimer form's command queue can be full and its retry needs the same kind of wait); (2) a write
into a moving area now cuts that motion short; (3) LEFT-only memory refusals go unreported today in modes 3/6/12/19/23 —
C1 adds none per PLAY, one site per mode-25 message; (4) his calls, unchanged: any read or probe on the glasses, a
restart provoked on them (ruling 11's check), the three firmware calls at their flashes, any flash; (5) rulings 1 and 7
stand on the reader's corrections, accepted by the lead; ruling 1's adds a short interrupt-masked section at each release point (without it
the release points' tasks must be named, a read not done offline); (6) edit (3)'s re-ask: carry its correction in C1 (a
candidate: the immediate at `0x0047859C`, other effects unread) or drop the link item — the prep's condition for asking
him is met; (7) C1's size after the corrections (the prep: about +5–10 % on `REPLAN.md` §16.2's C1 row) goes to him with
the build's go.

**The lead's word on the two corrections (after the read).** Both stand. They are a reader's own mechanisms and no
one has read them since (protocol 5: the last pass is unreviewed by construction), so C1's build opens with them: its
first review pass reads the compare-exchange claim, the masked section and the plan from `d` before anything else, its
vectors pin the plan as a pure function, and **the masked section holds a test and a write and no call** — checked at
instruction level in the built image before any flashing conversation (a step for the fork's `tools/verify.py`). Edit
(3) and the link item are Adam's (the lead's recommendation: leave the link item out of C1, since the engine does not
need it, and read edit (3)'s re-ask on the glasses first). Size: three agents, 8.7 units (the prep 3.2, the focused read
3.8, the apply 1.7); the lead's turns are outside that figure.

**Not built / not decided.** Nothing built, no vector written, the fork untouched, `CLAIMS.md` unchanged (no grade
moved). Not decided: edit (3) and the link item (his); whether the masked section also
closes the scratch's and slots' release window. Unread offline: the release points' tasks, heap 13's lock, the stock
sender past the link-request branch. `FIRMWARE.md` §6 (C2) still draws local instances "under the gate" (§6.2, §6.4,
§6.10): for C2's challenge.

## 82. The PC stopped responding for five hours: a build stage's test process (2026-11-16)

Context for the reader: a personal device and his own PC; build work on Damage. This section records a fault of the
build process, not of the product.

**What happened (measured: `/var/log/kern.log`, the stages' transcripts).** Two stages' pin-watch scripts ran page
tests with one guard disabled per run, with no memory limit and no bound. 16:06–16:13: the Feed page stage's variant
"a typed name stays in its field" allocated array buffers without bound; the kernel ended that `node` process at
16:13:31 holding 26.5 GB of RAM and 210 GB of address space (all RAM and all 191 GB of swap); the script counted
"ended by the kernel" as "fails as it should". 17:34:27: the page-fix stage's script started; its eighth variant ("the
store row opens the trash") did the same; the last line any log wrote is 17:35:05, and the machine did not answer
again until Adam restarted it at 22:57. He was at work and could not reach it. The boot wiped `/tmp`: every worktree's
uncommitted work, every brief and report kept only there.

**Reproduced on 2026-11-17 under a 6 GB address-space limit:** each variant grows about 1.7 GB a second and ends in 4 s
with "Array buffer allocation failed" (outside V8's heap limit, which is why node did not stop itself). Ruled out with
evidence: the tmux stage (it started no tmux server), the fork's mutation sweep (finished, no process left), headless
Firefox (none running), a disk or hardware fault (no such kernel line). NOT determined: why the first event recovered
after seven minutes and the second never did (swap through dm-crypt on a file, or more JVMs being swapped at once; not
reproduced on purpose).

**The lead's errors.** It missed the first event: 14 GB in swap at 16:32 was reported as "not strained"; a stage's
report that `/swapfile` changed at 16:13 was ruled "the machine, not the build" (it was the build) without reading the
kernel log, 80 minutes before the second event; the script's empty failure reason passed unread; everything lived in
`/tmp`.

**What exists since (his word 2026-11-17: the cgroup, not earlyoom):** `/sys/fs/cgroup/claude-work` (16 GiB, no swap;
made at boot by `/etc/local.d/claude-work-cgroup.start`), `claude-cg-enter` and `claude-cg-session` in `/usr/local`, a
session-start hook in the project's local settings. Proven: the same runaway in a 1 GiB test group was ended by the
kernel in 2 s, nothing outside touched. The rules are `CLAUDE.md`, "Running builds on this machine".

**What survived.** Every commit on every branch in both repositories. Kept afterwards as commits marked "WIP, not
gated": the Damage half of C1's fix round 3 (`wip/068` `d1032e3`), the page fixes of S1-2's fix round 1 rebuilt from
the stage's transcript (`wip/069-webfix` `02b2ab2`). Lost: about 13 minutes of S1-2's Kotlin fix stage, the tmux
stream client's new files, C2's rulings prep in progress (each can be redone; the transcripts hold what was written).

## 83. The lean correction: what is worth building (Adam, 2026-11-17)

Context for the reader: a single-user system on his own devices and networks.

**His words.** "Relying this heavily on Claude Code to do the work often results in unnecessary levels of bloat and
abstraction. This is a single user system we are building, that should be clean." Then: several surfaces run at once
(the kitchen TV always on, a voice box later, the phone, the glasses, the PC), and "whichever page I'm really on is the
one I'm really on"; the end is "an LLM swarm behind it, running constantly, optimizing the system based on real usage
… to predict trends or issues or needs or wants and act on those predictions"; "bloat that doesn't serve the end goal
is bloat, but work that does actually improve the end result is worthwhile"; "it is important for the system to be
robust and stable. I'm not too worried about security specifically, but stability and redundancy … is also
worthwhile." And: keep "the opus 5.5 agents at xhigh thinking only discipline".

**The lead's answer to "does it suffer from this":** yes, since the re-plan. S1-1 and S1-2 added about 40,000 lines
with the glasses unchanged by design; one of three pages shipped unable to act (§80.14). Bloat by his definition: a
conflict machinery (expectations, loss notices, ledgers) for a person who is in one place at a time, whose own defects
the reviews then chased; pairing, hashed secrets and strict page policies against outsiders who do not exist (they
refused the PC's own name at its first start and blocked the terminal emulator); mixed builds, downgrades, deploy
orders, two tabs; a pin and a planted fault for every guard, and reviews that only add. Right for where he is going:
the PC owning state with live push, one description of state and actions, one door for actions with who and when, the
phone's working copy, one notice store, per-viewer pacing, limits on actors, the snapshot judge, the look at real
pages, the firmware's rigour. Where the defensive style made it LESS stable: states only a manual restart clears.

**What changed in the documents:** `CLAUDE.md` ("What is worth building": the three tests, what robust means, security
in proportion; protocol item 7: where the full protocol applies; "Running builds on this machine"), `REPLAN.md` §17
(what stands, what changes, the order from here beginning with the lean audit L0, the robustness items R-a to R-e).
Nothing of the product was changed by this section.

## 84. The cleanup of what was written: the audit L0 and the cleanup build L1 (2026-11-17)

Context for the reader: a single-user system on his own devices and networks; this section records a cleanup of the
app layer's code on his PC (the record, the pages, access, Files, the alert watcher), unattended on his word ("Full
automation, make decisions in keeping with the spirit and goals stated"). **Every number below is measured on the
simulator (the desktop JVM and the model of the firmware) or on the PC; nothing here has run on his glasses or his
phone.** The briefs, reports and rulings are in the gitignored `private/lean/` (`L0-ruling.md`, `L1-R1-decisions.md`,
`L1-R2-decisions.md` rule, in rising precedence). The contract as it now stands is `CONTRACT.md`; what runs is
`IMPLEMENTATION.md`; his crib is `DAILY.md`.

### 84.1 Why, and what the audit found

Why: his words of 2026-11-17 (`CLAUDE.md`, "What is worth building"; §83). Five read-only readers audited what builds
W, S1-1 and S1-2 had added (about 57,000 lines), each mechanism against the three tests. Most of it is in use and of the
right size (the listener, device approval and levels, blobs and uploads, the window cores, the watcher's rule engine).
The weight was in five places: conflict machinery around the record (expectations, loss answers, ledgers, stream
numbering), migrations that had already run, handling for a phone and PC on different builds, page-side copies of that
machinery, and the app layer's mutation lists. His real data (157 op-log lines since S1-1) showed no loss, no refusal,
no gap and no renumbering, ever. States that only a restart cleared were found in the record's log, the device table
and the Files job slot.

### 84.2 The lead's calls he may reverse

Ruled by the lead on his "full automation" word, not by him (`L0-ruling.md` §3):
1. **Input time orders the record** (an op carries `at`; the latest input wins; `CONTRACT.md` §2.4). It reverses the
   contract's former "no device clock orders anything". The PC bounds `at` by its own clock; a page puts its time on
   the PC's clock.
2. **The Reader page follows** another device's newer place instead of offering `Go there` (the glasses keep `Go
   there`).
3. **An upload never replaces a file:** a taken name is placed as `name (1).ext`.
4. **The pages allow inline styles** (`style-src 'self' 'unsafe-inline'`; scripts stay `'self'`), so that a terminal
   emulator can run on the Tmux page.
5. **The PC's own browser approves itself** (a loopback arrival, a loopback `Host`, the listener's own loopback
   `Origin`; `CONTRACT.md` §10.3). Never put a proxy on the PC in front of the web port.
6. Kept as built: seen versus dismissed in the notice record (usage data), the local secret, the command line's deny
   and revoke, the Host list, location presence.
7. The watcher's unused rule options `withinMin` and `stale` are removed; `direction` was removed and restored
   (84.5).

### 84.3 What went, and what came

**Removed:** expectations (`Value`, `Rev`, `Occurrence`, `PreConversion`, `Any`), loss answers and `LossWords`, the
not-applied mark, `Streams` (high-water, answer record, gap check, `Reused`), the change ring, the sequence file
(`record.seq` left on disk, unread), collections and the create / order / whole kinds, `ReaderMigration` with its
`conv` ledger, the S1-2 migrations' ledgers, phone halves and pre-conversion ops, mixed-build survival, `chg.origin`,
`Op.base`, the away line, the `.partial-<ms>` copy, the notice record's `ack` / `clear` / `ACKED` / `CLEARED` and four
constant fields, `Viewers.need`, `Answer.Seen.again`, Reader's `migrate` action, `allowCrossDeviceDirCopy`, the single
Files job executor, the welcome's device re-check, the 40-character name limit and the frozen device table,
`DevicesCore.Event`, the bundle's `version` and `protoRange`; on the pages the shared stream counter and its floor,
renumbering, the gap resend, the void confirm on program acts, the `Go there` bar, the Replace flow, `uploadCancel`,
the trash-store guards and the second-tab storage listener; in the watcher `stale`, `withinMin`, `PathRefused`,
`TokenRead`, `HaState`; and the three mutation lists `research/mutations-79-watcher.json`, `-80-s1-1.json` and
`-82-s1-2.json` (6,549 lines; cited in §79 and §80, no longer in the tree).

**Added:** `Op.at` with the PC-clock bound and the pages' `pcClock` correction; the phone folding by the windows' own
rules (notices by occurrence); Reader's per-place input time kept beside the place; the record's log opened again on
the tick, with the refused subscriptions served after (R-a); the `devices` and `usage` journal notes (R-e: what a page
opens and leaves; the glasses' windows stay in the phone's journal); the phone's unreadable queue file kept aside; one
PC-only pass for Torrents' and Files' old rows (M1); the Files supervisor (a stats ended after 10 min, an unbegun
upload ticket after 2 min, a writing job never) and its busy line; the trash row written before the move, with
`missing` rows; the trash folder refused to every other writer; numbered upload names; the upload socket's short
keepalive and its bytes as progress; the cross-volume move through a forced temporary name, deleting only what it made;
a folder copy that makes its own destination; `Files.notExists` where a stat cannot tell; thumbnails decoded
subsampled, one at a time; the own-browser approval; the device file set aside with a date; the watcher's token file
read again once a minute, the no-reading state line, the stalled nightly copy's alert; a 60 s bound on the phone's quick
requests to the PC; the pages' three recoveries (a `proto` end reloads, two unanswered pings remake the socket, the
reach line names the day); the Reader page following. §79.6's "left as it is" for the watcher's half-open ask is now
fixed (L1 X3).

### 84.4 The numbers (measured: `git diff --shortstat` from `ff1232e`, where L1 began)

| | after FIX1 (`bd39307`) | the audit's estimate for the ids ruled |
|---|---|---|
| product Kotlin (`core`, `desktop`, `phone` main, without the web) | +1,269 −2,936 (**−1,667**) | ≈ −2,700 |
| the pages (`web/`) | +282 −695 (**−413**) | ≈ −453 |
| Kotlin tests | +1,739 −2,783 (**−1,044**) | ≈ −2,750 |
| JS tests | +311 −628 (**−317**) | ≈ −593 |
| tools | −13 | — |
| the three mutation lists (records stage) | **−6,549** | removed whole |

By stage, product / tests net: lane S (S1, S2) −1,718 / −1,874; F (Files, full protocol) +113 / +378; W (the watcher)
−89 / +46; X (access) −50 / +9; P (the pages) −413 / −317; FIX1 +70 / +397. The cuts came in near the estimates where
they were pure removals (S, X, P); the gap is what the rulings added (the supervisor and the file-safety fixes with a
pin for every guard, the record's input time, A1, R-a's lane half). FIX2: Kotlin +76 / −41, pages +37 / −23; tests Kotlin +176 / −20, JS and the look harness +183 / −12.
**The cleanup's totals against where it began (`ff1232e..c82487b`): product Kotlin −1,632 net (+1,282 / −2,914), the
pages −399 (+308 / −707), Kotlin tests −888, JS tests −146, and the three app-layer mutation lists −6,549.**

### 84.5 The reviews, and how each was ruled

One review pass of five readers (lean: RS the record and windows, RX access and the watcher, RP the pages; full
protocol on the file paths: RF1, RF2), ruled in `L1-R1-decisions.md` and `L1-R2-decisions.md`.
- **On the glasses, two defects:** Files' rows written by this device were not shown after a restart (a regression of
  L1's F6, which copied Torrents' "own row is its echo" rule into a window that keeps no local copy) — fixed with a
  set of the rows this presenter wrote since it started; a bookmark set in a book that is not open could not be reached
  after a restart (older S1-1 code) — fixed in one line. Both pinned on the unfixed tree.
- **The file-safety fixes (full protocol, each pin watched to fail, each class swept):** trash writes its row before
  it moves the file; a move across volumes no longer deletes its source before the copy is on disk (old code); a
  folder copy could delete a folder of his that appeared during its count (old code); a stat that cannot tell is never
  read as "absent" on a path that writes; the upload socket finds a gone sender in about two minutes; an upload's bytes
  count as progress; a stats ended by the supervisor also frees the glasses or phone that asked. FIX2 routes a single
  file's copy through the same temporary name.
- **Smaller:** the phone orders notices by occurrence as the PC does; A1's self-approval is noted; a failed claim is
  paced (2 s); the Reader page stamps a place only with his input's time and sends again a place answered `ended`; the
  quick-request bound counts from when no older request is pending; the device file's set-aside is said on the Devices
  page; a `missing` trash row offers only Delete forever on the page; the pages' `PROTO` pinned equal to the PC's.
- **Withdrawn: the presence ruling (P1).** The lead read 1,683 presence lines as "away reads `unknown` on his
  workdays" and ruled a new away case; stage X's builder found the lines it rested on all predate the fix of 2026-11-13
  23:55 (ruling R3.1), and since then the connection path alone has read `away` on each of his days out.
  Nothing was built; the four held-back away rules are armed by the lead at deploy 2.
- **Restored: `direction` on `change` rules.** Lane W removed it on the lead's ruling, which had read only the live rule
  file; the four held-back away rules in his draft use it (one needs `up`). FIX2 restores it; `withinMin` and `stale`
  stay out.

### 84.6 The gate

The gate's first run on the merged tree (`c4b563b`, before FIX1; `L1-G-built.md`), all green: core 198 classes /
1,413 tests · desktop 48 · `--selfcheck` 484 PASS ×3 · `--epub-check` 73 books · the music, games and feed checks ·
lint 0 · `:phone:assembleDebug` and the wiring check (67 ok) · node 113 · the tools' self-tests. **The snapshot judge:
0 px outside the mask in both arrangements**, against `main` and against `ff1232e` (the one moving cell, Music's
elapsed time, moves between two renders of one binary: a live cell). **The upgrade, on a copy of his data:** the
record opens, 20 of 20 items equal, the 157 op-log lines decode with 0 bad, M1 writes 2 Torrents and 2 Files rows and a
second start writes none with every byte equal, his 17 rules load with none refused. **Every page acted on in a real
browser against the real in-process listener**, the desk browser approving itself, a page left open while the
listener's process was ended and started again coming back by itself, the page policy refusing nothing (its probe
counted 2 of 2). FIX1's own gate on `bd39307`: core 199 / 1,427, desktop 48, lint 0. The last gate (G2), on the tree merged
with C1's Damage half as APK 0.68 (`9e31b6f`): nothing red — core 203 classes / 1,499 tests, run twice, 0 failures
(both tests that had each missed once under load that day passed both times); desktop 12 / 51; `--selfcheck` 484 PASS
×3; 73 books; the music, games, feed and motion checks; the 51 vectors in both forms; the judge 0 px against `main`
(58 + 11 scenes) and against `ff1232e` (67 + 31); the upgrade check as above; 85 pictures of the look with every act
read back, the fix stages' four among them; node 118; wiring 67 ok. **After that gate the lead raised the lane's
protocol to 3** (`e87bf35`): L1 had changed the wire without changing its number, so a phone still on APK 0.67 would
have met a welcome it cannot decode and asked again every 2 s; with the number raised the PC ends its hello `proto` and
0.67 says the builds differ and waits. The lane, web and bundle classes, the node tests and the whole core and
desktop suites were run again on the merged tree (`b4405c8`) before the deploy.

### 84.7 Not built (the whole build)

- READ folded into DISMISSED (WINDOWS N4) — seen versus dismissed is usage data the later agents need.
- The local secret, the command line's deny / revoke, the Host list — kept: they work and the approval path rests on
  them.
- The alerts onto the notice record (WATCHER C1) — S1-5's planned move.
- Location presence removed (WATCHER C2) — kept; the path signal reads `away` alone, so it may go at the next cleanup.
- P1, a new away case for presence — withdrawn (84.5).
- A-N5, A-N7, A-N10, A-N11, A-N14, B-N7, B-N12, the level-order part of B-S5 — dropped as failures real use does not
  produce at a cost above the code.
- An `uploadCancel` op and an ended-connection set — the existing release path and the supervisor cover them.
- A retry of a start whose whole record open threw — only an unexpected exception reaches it, and a retry repeats it.
- The hello-refusal shape of R-a — the lane half serves the PC's own pages meanwhile.
- `WorkingCopy.close` losing the last `done` lines — after input time it costs one resend that changes nothing.
- The queue's deferred `done` — kept: state that survives an unclean stop, built and tested.
- An upload whose sender stays connected and sends nothing — holds the slot; it writes his file, so the supervisor
  leaves it.
- The trash manifest's directory entry is not forced after its rename — a power cut may bring back the previous
  manifest; the file then lies unlisted under `trash/<id>/`, not lost.
- The trash folder check is by path: a symbolic link into it is not resolved, and renaming or trashing an ancestor of
  it is not refused.
- The glasses' Files thumbnails still decode the whole picture (shared with Reader's images) — outside B-S5.
- Listing the trash folder as a folder is served — a read only.
- A temporary name left by a stop beside his folders (a hidden `.damage-move-*.part`, his original whole) — a start-time
  list would be a new mechanism for a rare stop.
- A purge of a folder cut off mid-delete — a new state for a stop inside a delete and then a change of mind; nothing of
  his is lost.
- The destination folder's entry is not forced after a placement — the bytes are; the name rests on the filesystem's
  ordering.
- Not watched: the force of a copy, the stat sites other than the manifest's, the bound on numbered names — no
  observable short of a power cut, or only an unbounded loop.
- Files' long inline operations on the phone's channel get no 60 s bound — it cannot tell a half-open link from a long
  copy; a fix needs a new mechanism.
- A notice *shown* is recorded nowhere; the glasses' window opens stay in the phone's journal — each would need a new
  message.
- Pages P13, P17, P27, P34, P35, T2 and B-S3's twin pin — not ruled.
- The `proto` reload and the two-ping drop are pinned in node only (the listener restart under an open page was seen in
  the gate's browser).
- RS NOTES 2–4, 6, 7, 9–13; RF2 N3–N9; RX NOTES 1, 2, 7, 8; RP's other notes; the `[W] Socket closed` log line on a
  deny; a cut-off upload's row naming the resent PUT's 404 — listed, true, not worth code.

### 84.8 Lessons

- Two of the lead's rulings were wrong and were caught after building began: the presence read (the builder of stage X
  checked the dates of the lines it rested on) and `direction` removed on the evidence of the live rule file alone (his
  held-back draft used it). Read all the data a ruling rests on, with its dates, before ruling.
- A rule copied from a sibling needs the sibling's precondition: Torrents keeps a local copy of its rows, Files does
  not, and the copied echo rule hid his Files choices after a restart.
- Again most file-safety defects were in older code next to the diff (the cross-volume move, the folder copy, the stat
  read as absent): a review's scope is the neighbourhood.
- Decoders made tolerant first, each pinned on a fixture of the old shape, made the format change a non-event on a
  copy of his data.
- Removal paid less than estimated (about 60 % of the Kotlin estimate), because the rulings added the robustness and
  file-safety work; the estimate counted cuts only.
- Harness lines a gate needs (a fixed port, A1 on, a restart under an open page) are kept as the standing look, not in
  a throwaway copy.
- "Not built: a phone and PC on different builds beyond saying so" still needs the saying: a wire that changes takes a
  new protocol number in the same commit. L1 changed the wire and kept the number; no stage, reviewer or gate met a
  0.67 client, and the lead found it only when planning the hours between the PC's deploy and the APK's install.

## 85. Build C1 built: mode 26, its riders and the phone's half — a candidate, not flashed (2026-11-15 → 17)

Context for the reader: a personal device, the published patch method, display-rendering work. Adam's own window manager
for his own glasses; the fork's next piece (`FIRMWARE.md` §5) written twice from one text — in C in the fork, in Kotlin
in the simulator — by stages that never read each other's code, with the phone's half. **Nothing was flashed and nothing
was sent to the glasses.** The reports, the rulings (`C1-decisions.md`, `C1-R1…R6-decisions.md`) and the meeting are in
the gitignored `private/build068/`; `FIRMWARE.md` §5 carries every ruling, tagged in place (Damage `f72f67f`), so this
section does not restate them. The build stopped with the PC on 11-16 (§82) and resumed from its commits.

**The fork (`~/damage-cfw` branch `c1`, last commit `561f8b7`; patch sources last changed at `66e526b`).** F1: op 5 to
256 KiB, fields 27–29, the cache pointer by one exchange, the context-survival check, field 11 bit 5, mode 25 (ZWRITE).
F2a: mode 26 (PLAY, RETARGET, CLOSE), the program validator, the captures, END into the shadow, the engine's busy word
with its masked decision. F2b: the engine thread as its own tick (no osTimer), the copy hook's drawing, the owed notify
records, telemetry 30–34. F3: the host runner's `wake`, `N`, `W`, `G`, `features`, and `tools/verify.py` steps 6–8.
FX1–FX7: the meeting's causes and latent rows, mode 25's lease and flags checked again after its inflate (A-N1, A-N8),
and the checker tightened in four rounds to 31 checks with a `--selftest`; the last round changed tools and comments
only (the regenerated patch set byte-identical).

**Damage (`wip/068`, last code commit `065bc91`).** D1: the v3 inputs and the fuzz's `--c1`. D2: the simulator's engine
(`MotionSim`, its hooks in `GlassFirmwareSim`). D3a: the wire, the Motion DSL, the transport — the ladder set by `probe
c1=N`, notify 114 with the END CRC compare, CLOSE before a write that meets an area, mode 25 with its mode-19 fall-back,
the area-unknown window. D3b: four test programs, `probe motion=NAME`, `desktop --motion-check DIR`, the start's bytes
pinned per ladder stage. DX1–DX7: the model brought to each ruling (R1.4's order last, R6 B6-1), every rung's record,
LEFT's hold-back, a refusal as a divergence, the reason-14 notice, and the snapshot's Music cell on the scene's clock
(the judge's known drift is gone on `wip/068`; a base rendered from `main` still moves until the merge). With today's
firmware (features `0x7f`) the phone sends what `main` sends: the awake-start pins green, their files untouched.

**The candidate:** pin `0dab2154d977af39f56d988976fedd32df513af7a966f4c0e748b9ca8062fb1b` — a 77,460-B block, the
installed build's 25 sites and none new, 347 KB below the OTA flag, features `0x1ff` (bit 9, the link item, left out).
**NOT flashed.** The installed image stays `48172b62…`.

**The instruments (measured on the PC — host C and simulator, not glass).**
- Vectors: 51 (34 v1/v2, 17 v3), 1,560 lens-steps — the fork 51/51, the simulator 0 mismatches; the self-test form 27 /
  522 (the fork: 27 agree, 24 skipped by design); v1/v2 at `0x1ff` 34 / 684.
- Differential fuzz: two sets of 40 (`--c1`, seeds 1 and 1001; 2,344 and 2,348 lens-steps), 0 mismatches. At the first
  meeting seed 1 differed in 25 vectors from four causes, every one a gap in the text (R1 §A).
- The fork's mutation sweep at `a512b77`: 297 mutants, 256 caught, the rest classified; FX5's A-N8 lines 6 of 6; nothing
  after them but comments, so no sweep was owed. **The Kotlin list `research/mutations-81-c1.json` (spec §5) was not
  written in the build; the lead ruled it RUN as stage DM1 (the second instrument on the glasses' wire, before any flash
  conversation), which also settles `FidRingStartTest`'s one miss (product or harness).** It ended after APK 0.68 was deployed: 94 entries, 71 of 93 caught by C1's own
  tests; of the 22 survivors 19 were real guards with no pin, pinned now by 12 tests (20 of 20 guard-off runs failed on
  their own pin); none ran away in 117 variant runs; no survivor showed a product defect. Left unpinned and listed:
  one real guard on the mode-25 judge (its absence costs one extra copy and mode 25 off for a session), one believed
  unreachable, one equivalent. `FidRingStartTest`'s miss is the product's and harmless (acks back to back let one more
  2-byte ring-clear copy out per ack at a session start); the product is not changed before a flash and the test is
  corrected to deliver acks as the radio does.
- `tools/verify.py` 31 PASS, 0 FAIL; `--selftest` 18/18; `test_damage_ext.py` 210 pass.
- Pins, each watched to fail with its one guard disabled (every report's table); the last round: 4 Damage pins in 5
  variants (DX7), 12 planted cases against the checker (FX7), 2 watches on the new vector (FX6). None ran away.
- The battery on `065bc91`: core 188 classes / 1,423 tests (`FidRingStartTest` missed once in 2 suite runs, 20/20 alone;
  C1's code does not reach it); desktop 11/48; `--selfcheck` 3/3; the snapshot judge 0 px outside the mask, both
  arrangements; epub 73 books; music, games, feed and motion checks; lint 0; `assembleDebug` + wiring 51 ok; node 31/31;
  the tools' self-tests.
- Reviews: pass 1 1 MUST-FIX / 4 SHOULD / 16 NOTE, pass 2 0 / 3 / 12; the focused reads: two checker tightenings unsound.

**Not built (the whole build).**
- The link item and DamageCaps bit 9 — the lead's recommendation (§81), which Adam's "continue" followed.
- The masked section for the scratch's and the slots' release windows (A.14) — outside C1's scope.
- Sim mode's engine clock (A.20; `--motion-check` shows the steps); the general player, the scheduler, the Global
  `Motion` row, the wheel spin, Hold'em's deal slide — later pieces.
- A gate take around a cache write (R2 A-S1) — a new wait on the upload path; its END-for-a-period case shows in field 33.
- Peek clearing the slot word (review 1's A-S2) — a new write on a path from boot that would drop a live context.
- A session identity (R6 A6-3) — new state; it would close mode 25's re-arm case and the cache-with-no-lease window's
  acquire case (R3.4), which no known path reaches.
- Review 1's B-N7–B-N10 and B-N12 — notes for the feel session and the player's build; A-N4–A-N6 — text only.
- R6 B6-4: a LEFT report after the keeper's next connect is dropped; a LEFT end with a reboot-like RIGHT end; one image
  sent as the Silent push arrives — bounded, decided on the glasses after the flash.
- B6-3's class (the size rung's and hand probe's stamps, `flagsSetPending`, `telemetryWaiters[0]`) — not pure reorders.
- The checker: note 5b, A6-1's three other address paths (the source rule covers them), register index accesses in
  step 8 — each fails closed, or open only in shapes the compiler does not produce today.
- The four limits of step 8's resolver (FX7 item 5): no jump-table edges; a store at the busy word's offset through a
  base it cannot read; a stack-slot write through a copy of sp; `umull`'s second destination — the protocol stopped
  reading here (the last pass is unreviewed by construction); they are the first item of the next fork build.
- No vector for the extent's lower clamp, a lapsed direct refresh going whole, A-N8 — unreachable or timing; host pins.
- Pins for B6-2 (a race of a few statements), mode 25's "reply made after the write" (D3a), `_merged` (D1); a heavier
  load for `ChromeFlushTest` (DX2) — not asked.

**Lessons.**
- Two models from one text find what reviews do not: all four of the first meeting's causes were gaps in the text.
- A ruling not written into the contract the day it is made returns as a finding: R1.4 (11-15) came back as B6-1 (11-17).
- A review's own mechanism needs its focused read: two checker tightenings passed planted faults until the read.
- A plant must be shown to reach its check: clang predicated one store and duplicated a restore; 5c needed hand assembly.
- A harness reading the wall clock moves the judge (the Music cell); 2³¹ ticks went into two rulings as 24.9 days (24.3).

**What the flash conversation needs (a checklist for Adam's in-the-moment decision; nothing here decides it).**
- [ ] Reversibility: rollback is `48172b62…` (installed), then `c5e4f8b7…` (Phase 1), kept built in `fws/` (`FORK.md`
      §7; confirm both files). No boot-path site added; size guard and headroom per `tools/verify.py`.
- [ ] On the day: `research/verify_cfw.py`; `tools/verify.py` on the candidate (sites against `FORK.md` §3.1); read the
      patch source before flashing it.
- [x] Does a context survive a restart? SETTLED OFFLINE (§87): the stock start-up zeroes the RAM range that holds the
      fork's slot word on every reset, so it cannot. No restart of a lens is asked of him (he has no way to restart
      one), and a held engine word (R5 A-S1's refused-14 case) is cleared by any restart.
- [ ] Name the 2³¹-tick case: glasses left about 24 days with no phone leave an old context allocated until a restart.
- [ ] C1's phone half is deployed and used for a day first (spec §8); the ladder starts at stage 0 (today's bytes).
- [ ] Dry run first, per lens: `FORK.md` §7's staircase as corrected in §87 (its last rung writes on the glasses and
      is run only directly before that lens's full flash); then both lenses one at a time, the same image, his go for
      each lens. The first lens is back and answering (DamageCaps `0x1ff`, the self-test, telemetry) before the second
      is touched. An interrupted flash is finished in the same sitting, before the glasses restart.
- [ ] After: DamageCaps `0x1ff`; the free survival check (a reset note, then field 16); the v1/v2 self-test (v3 has
      none); fields 27–29 at 160 and 256; one ladder stage per soak (ZWRITE, 256 KiB, ENGINE with the feel session:
      field 33 with uploads in flight, LEFT's end reasons before a drop is read as a restart).

## 86. Build Q (APK 0.69): Tmux's tap in scrollback, Music's switch to Spotify, the phone's log kept 10 days (2026-11-17)

Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC. Three things from his
use on the day 0.68 was deployed, built lean in one stage and gated; the spec and the report are in the gitignored
`private/build069q/`.

- **Tmux:** in the frozen scrollback a single tap does nothing; a double-tap or scrolling down past the end returns to
  live (`TMUX.md`). His report: a scroll read as a tap opened the keys, and backing out lost his place.
- **Music:** on 2026-11-16 the PC stopped answering while keeping its connections open. His phone's journal shows him
  in the Music window for 40 minutes while the channel still read "up" (it learned otherwise only when the socket
  failed, about 15 minutes after the PC's last answer); every track he opened streamed from a PC that did not answer
  and ended as a failed stream, which paused with an error. The switch had one trigger — a track open that is not
  cached while the channel already reads down. Built: the triggers in `MUSIC.md` §3.10 (a stream that fails or gets
  no data for 15 s switches), and the window follows a Spotify he starts himself. Every player decision is a `music`
  note in the journal: the incident could not be fully reconstructed because none was.
- **The phone's log:** it held its last 4,000 lines in memory, without dates, about a day deep; that day's afternoon
  had rotated out when it was read. Now also one file a day for 10 days (`DAILY.md`), written off the caller's
  thread, a dropped line counted, `token=` values masked as written.
- **Gate** (on `wip/q69`, simulator): core 1,508 tests and desktop 51 with 0 failures, `--selfcheck` and
  `--music-check` pass, lint 0, the snapshot judge 0 px against `main` in both arrangements, the phone build and its
  wiring check. Every pin was watched failing with its fix off. **Not shown by any test:** the phone's real player
  library and a real Spotify session (the pins run on the simulator's player); his first use shows those.
- **Lesson:** a channel that marks a peer down only when its socket fails reads "up" for as long as a stalled peer
  holds the connection. L1 had already added a 60 s drop for an unanswered quick request on these channels; a
  decision that depends on "is the PC there" needs the answer's age, not the connection's state.

## 87. The flash-readiness review of C1: the installed image against the candidate (2026-11-17)

Context for the reader: Damage is Adam's own window manager for his own G2 glasses, which run his fork of a published
custom display firmware. Before the first flash of build C1 he asked for every difference between the image on his
glasses (pin `48172b62…`) and the candidate (pin `0dab2154…`) to be reviewed. Five read-only readers worked from the
two IMAGES, at instruction level; nothing was flashed or sent. Their reports are in the gitignored `private/build068/`
(`flash-review-A.md` … `-E.md`).

- **Nothing was found that should stop a flash.** Three readers rebuilt both images from archives and got both pins.
- **The whole difference:** six header fields (lengths, checksums), 16 changed branch words at sites the installed
  build already patches (no new site), and the appended block, 22,684 bytes larger. No other stock byte differs. The
  image ends 298,568 bytes below the flasher's ceiling; the length field and every checksum were recomputed
  independently.
- **Start-up** never reads the appended block. Every hook that runs without the phone returns to the stock path when
  no context exists. The update's receive path reaches no patched site and is byte-identical in both images.
- **With nothing armed** the observable differences are the capability bits (`0x1ff`), telemetry fields 27–33, and
  about 5 KiB less free in one arena (the context is 6,152 bytes, 1,140 before). Of the installed build's 342 frozen
  v1/v2 vector steps, 340 give identical results on the candidate's host build; the two that differ are the two
  inputs C1 gave a meaning, which the phone does not send before a feature is armed.
- **A context cannot survive a restart:** the stock start-up zeroes that RAM range on every reset. The checklist's
  lens restart is gone.
- **Receiving:** an incoming image is saved as a file on the separate storage chip, each block read back; only a
  complete file whose checksum matches sets the install flag; the boot program checks again and copies it at the next
  start. An interrupted, duplicated or refused transfer leaves the running image in place. Not restorable over the
  radio, as in every flash: an image that copies and then cannot start, and a power loss during the boot program's
  own rewrite.
- **Corrections to our own rules.** The dry run's last rung is not without effect (`CLAUDE.md`, `FORK.md` §7 as
  corrected): it writes and removes a storage test file and leaves `codec.bin` empty; an empty or partial codec file
  is never programmed (the updater reads the header first), so the glasses work, but the rung belongs directly before
  a full flash. Its file check covers the first component only: it does not show that the larger main image is
  accepted. The radio chip's updater checks neither length nor checksum of its staged file and would use a partial
  one if that chip's reset ever failed at a later start: an interrupted flash is finished in the same sitting.
- **Only the glasses can show:** that the installed image, with Phase 2's link edits, can receive a whole flash at
  the 7.5 ms interval (the first such flash; a failure leaves the installed image); that the storage chip has room
  for a main image 15,176 bytes larger than the vendor's largest (a shortfall is refused and the file removed); that
  the candidate starts and its radio answers; the arena's free figures with the larger context.
- **Lesson:** "writes nothing" had been copied from the tool's description for eleven weeks; nobody had read the
  receiving side. A claim about what a device does is read in the device's code.


## 88. C1 flashed on both lenses (2026-11-18)

Context for the reader: Damage is Adam's own window manager for his own G2 glasses, which run his fork of a published
custom display firmware. This is the record of installing the fork's build C1 (candidate pin `0dab2154…`, fork branch
`c1` at `561f8b7`, reviewed in §85 and §87) on his pair, on his go at each step ("Go link check", "go left", "go
right"), with him at the PC. The per-step logs are in the gitignored `private/build068/flash-20261118/`.

- **Before:** `research/verify_cfw.py` and the fork's `tools/verify.py` on the candidate (31 PASS) that night; the
  reversibility picture said (§87); his phone on APK 0.69 since 11-17 21:57; the phone's Bluetooth switched off by him
  at 01:20:51 to release the glasses (its last session ended "ended by phone").
- **Link check, 01:21–01:23:** `--stop-before heartbeat` and `--stop-before file_check` on each lens: discovery and
  the stock authentication ok on both.
- **LEFT, 01:24:09–01:28:26:** the last dry-run rung acked (file check) and, directly after it, the full flash: 6
  components verified in 136 s, 0 block resends; the main image (3,600,856 bytes, 880 blocks) in 111.9 s. The lens
  answered discovery again 39 s after the tool's end and authenticated at 01:28:26.
- **RIGHT, 01:44:11–01:48:23:** the same way: 133 s, 0 resends, the main image in 109.1 s; discovery 39 s after the
  end, authenticated at 01:48:23.
- **What §87 left to the glasses, as answered (measured):** the candidate starts and its radio answers the flash
  protocol on both lenses; the storage chip took the larger main image; the installed Phase 2 image received a whole
  flash. The connection interval in force was not read by the tool: the main image's 32–33 KB/s fits one 244-byte
  packet per 7.5 ms event (modeled from the throughput).
- **Nothing is armed.** C1's features are turned on by the phone's ladder one at a time, each after its soak
  (`FORK.md` §7 item 10); at stage 0 the phone sends the bytes it sent before the flash.
- **The read from the phone's journal after its reconnect (03:17:55; measured):** `DamageCaps contract 2 features
  0x1ff` (0x7f in the three sessions before the flash); RIGHT's uptime 5,429 s at the reconnect, so it started at
  01:47, the flash's end (2,568,476 s, 713 hours, before); the first telemetry with flags 0x0, last status 0 and the
  C1 fields present, all zero (motion state, motion sequence, engine frames, folds); the cache asked at 160 KiB and
  DRAW2 armed as in every session before; LE 2M on both arms; at the lease point arena 20 holds 70 KiB free where it
  held 75 (the larger context, as §87 predicted), arenas 13 and 27 as before; no refusal, fault, divergence or
  hold-back. LEFT cannot report: its evidence is the flash's verify, its authentication and that it draws.
- **One difference, explained the same day — it was the phone's screen, not the glasses.** In his 84-second test at
  03:18 the log showed 74 scroll events in 28 bursts with gaps of 17–150 ms, where the two days before the flash
  (565 scrolls) had none under 224 ms. His word at 11:20: the ring was on its charger; he scrolled on the phone app's
  mirror. In the code: a drag there gives one notch per 24 dp at each touch sample (`LensView.onScroll`), and it was
  logged with the same line and source as a ring event (`CfwTransportBase.injectInput`). So **nothing about the
  glasses' scroll pacing on C1 was measured, and no ring input on C1 has been timed yet**; the only real events from
  the glasses in that test were three long-press releases (temple touches). The line now says "(from this app's
  screen)" for such a gesture (§90). The lesson: before timing a log line, find every writer of it — none of the ten
  explanations listed that night was "the events did not come from the glasses".
- The phone's keeper asked again every 2 s while its Bluetooth was off (01:20–03:17) and logged about 6 lines per
  try in the day log — listed, not changed.
- **The way back:** the previous image `48172b62…` (kept built), then Phase 1's `c5e4f8b7…`.
- **The fork's own records** (`DAMAGE.md`'s pin, the `damage` branch) still name `48172b62…`; moving them to `c1`
  and the fork's push are his.

## 89. Build S1-3 (APK 0.70): Feed and Tmux on the PC's record, a page each (2026-11-17 → 18)

Context for the reader: Damage is Adam's own window manager for his own glasses, phone and PC (one user, private
networks). This build converts Feed and Tmux the way S1-1 and S1-2 converted Reader, Torrents and Files: a core on the
PC's record, the glasses' presenter over it with the picture unchanged, and a browser page for each. Built lean
(`CLAUDE.md` protocol item 7): a lean spec, three lanes and a merge, one review pass, one fix stage, the gate, a close.
**Every number below is measured on the simulator (the desktop JVM and the model of the firmware), on the PC, or in
headless Firefox against the real in-process listener; nothing here has run on his glasses or his phone.** Briefs,
rulings and reports are in the gitignored `private/build070/` (`S1-3-lean-spec.md`, `S1-3-COMMON.md`,
`S1-3-R1-decisions.md` rule, in rising precedence). The contract as built is `CONTRACT.md`; what runs is
`IMPLEMENTATION.md`; the deploy is `DAILY.md`.

### 89.1 What was built

**Feed.** Its state is one copy on the PC's record (`rec.feed.…`): a read list per source (`read.<src>`, the 600
newest), `flag.<item>`, `seen.<src>`, the open article's `place` (block and offset, Feed's own extractor version), the
archive's `binge.<src>` (episode and fraction, the glasses' strip kept beside it), pins, browse recents, the shared rows
(Fetch, Keep, three Notify) and the glasses rows. `FeedCore` raises Feed's notices once, on the PC, from the engine's
changes (a first sight writes `seen` and raises nothing; a browsed source that is not pinned raises none); `FeedScopes`
serves the description, the pages of a source, an article with emphasis, code, links and its original page's address
(the extracted text unchanged, so saved places keep their meaning), comments, comics and the 8-Bit archive, on two
threads of their own so a slow site never holds the source list; `refresh` and `browse` are program ops; `FeedBlobs`
serves the pictures. A fetch that stops answering is ended after 5 minutes, said on the source's health, and tried
again at its next due time (a state only a restart cleared before). **The phone's own fetching is retired** (his
ruling of 11-12): the phone reads the PC's engine only, Settings → Feed loses `PC loss`, the root menu loses `Back to
PC`, and with the PC out of reach Feed shows its last state under "PC unreachable since H:MM"; the phone's old `feed/`
folder stays on disk, its size said once in the log, deleting it is his. `FeedGlasses` (the old `FeedWindow`) reads
and writes the record; the page draws sources, items, articles, comments, comics as drawn, the archive as one long
page, Flagged, mark all read, refresh and browse, and follows another device's newer place by Reader's gesture rule.

**Tmux.** The record holds only `alerts`, `mute.<host>/<name>`, `glasses.size` and `glasses.context`; sessions,
windows, health and the served keys are the PC's source state; frames, the stream and history are live or one-shot,
never stored. `TmuxCore` raises an alert once, on the PC, from the status poll that runs with no viewer (so one raised
while the phone was away now arrives on its return); `TmuxScopes` serves a session, its history (1,000 lines in
colour) and the frames; every key, snippet, typed line and the desk terminal's bytes are never-queued program ops on
ONE thread, so they reach tmux in arrival order (`raw`: printable runs through `send-keys -l`, the rest `-H`, one exec).
`TmuxStream` runs one `tmux -C attach-session -f ignore-size` client per session while a desk viewer holds it, so the
browser never resizes his session. The page: at a desk a real terminal (`@xterm/xterm` 6.0.0, MIT, read from the PC's
class path and served at `/vendor/xterm/`; no copy in the tree), at a phone's width the glasses' flow view in colour
with the quick keys, snippets and Type… behind Run it; history, new, rename, end, select window, mute. A device below
level full gets nothing of any session. ssh hosts gain keepalive options (a dead link ends in about a minute).

**The wire.** A new message `live{src, init | frame | data | end}` for a live source `live/<window>/<src>`, checked
against its level at attach, with no numbering (a new connection gets a fresh `init`). **The lane protocol rose 3 → 4**
(`AppWire.PROTO`, `proto.mjs`): a 0.69 phone is ended `proto` and says the builds differ. Feed (version 1, minimum
view) and Tmux (version 1, minimum full) join the windows registry.

**His state carried over:** one PC-only migration pass at the first start, from the PC store's synced copies, only
where the record holds none. On a copy of his PC data it wrote **21 Feed rows and 4 Tmux rows** (read lists of 4
sources, 3 flags, 4 seen stamps, 1 archive place, the shared and glasses rows; Alerts, Context, Size and 1 mute); a
second start wrote none. The open article's line index is not carried (the next notch writes the shared place).

### 89.2 The review and the fixes

One review pass, three readers (Feed's Kotlin; Tmux's Kotlin and the live lane; the pages), ruled in
`S1-3-R1-decisions.md`, built by one fix stage, each fix pinned and its pin watched to fail with the fix off.
- **What is typed into his terminals.** A `;` at the end of a `send-keys` argument was read by tmux as a command
  separator and dropped, on every surface (older code included): every argument's final `;` is now escaped once, key
  names follow `--`, and a throwaway-server test types all of printable ASCII, the control bytes and 28 sequences and
  reads the pane back byte for byte (24 of 295 cases were wrong before). The terminal library no longer answers a
  program's terminal queries or sends focus reports into his session; Ctrl+C with a selection copies, Ctrl+V pastes
  through the paste rule; a key whose connection ended or whose device was revoked before its turn is not sent; the
  notice record says only "`<name>` wants input" — the pane's line is added by the glasses, which read it at full.
- **Feed.** A browsed, unpinned source raises nothing; the away line is "PC unreachable since H:MM" for every window
  that uses it and changes once per outage (it counted seconds and repainted the title every 2 s); a body shorter than
  its declared length is an error; entering Feed from Main does not forget a source a page reads; the page's place
  moves only by his scroll; a read carries the time he opened the item.
- **The Tmux page.** A new or renamed session is not marked ended by a list taken before it existed; a viewer the PC's
  sweep lets go is told and asks again; a new viewer of an idle pane always gets its first picture.
- **Removed:** the dead alert-receiving half of the phone's Tmux channel; the stream's second attach try; the page's
  skipped-pictures counter; two unused names; the per-window older-PC tests (different builds are said, not
  survived); the fake terminal library's colour drawing.

### 89.3 The gate (on `05aab7a`, simulator, the PC and headless Firefox)

Core 216 classes / 1,553 tests, run twice, 0 failures · desktop 13 / 52 · `--selfcheck` ×3, 486 PASS each · 73 books ·
the music, games, feed (fixtures) and motion checks · the 51 vectors in both forms · lint 0 · wiring 78 ok · node 200 ·
the tools' self-tests. **The snapshot judge:** 0 px outside the mask in both arrangements except the three named
differences — `37e` and `37g` (Settings → Feed one row fewer: 72 and 2,729 px) and `79b` (148,072 px: a restart now
keeps the open article's place, an older defect found by the judge's base and fixed in the build). **The upgrade, on a
copy of his PC data:** the record opens, 24 of 24 items equal, 161 op-log lines decode with 0 bad, the migration as in
89.1, 21 alert rules load with none refused. **The look:** 69 pictures, every page acted on and every act read back in
the listener; 0 policy refusals; a Feed and a Tmux page left open while the listener's process was ended and started
came back by themselves; a device below full got nothing of Tmux. The real terminal was seen in headless Firefox only,
never in Chromium (his browsers): his first use shows it. The close (this section's last stage) pinned the judge's
Files world (89.6), set the version to 0.70 (70) and ran `:desktop:test`, `--selfcheck`, lint, snapdiff's self-test,
the node tests and `:phone:assembleDebug` with the wiring check again.

### 89.4 Size (reported, not a stop: his word of 2026-11-18)

Product Kotlin **+3,520 −564** against the spec's 2,115–3,190 new (10 % past its upper figure); the pages **+3,831
−44** against 3,330–3,770; Kotlin tests +2,232 −196 (within); JS tests +2,552 −16 against 1,650–1,910 (34 % over).
What the extra lines are for: `FeedGlasses` reading the record into its fields with the entry rules of the two places
(+428 against 250), the archive's and the comics' scopes, a full SGR colour parse for the pages; in the JS tests the
fake terminal library and the terminal's own tests, the real-listener look scenes and the fix stage's pins.

### 89.5 Calls that stay reversible, and the deploy rule

Ruled by the lead on the spec (`S1-3-COMMON.md`), each his to reverse: (1) **every device at level full may type into
tmux** from a browser (his phone, the PC's own browser, any browser he approved at full); (2) **Tmux alerts pop on the
glasses only** — the page and its card show the waiting mark; (3) **Feed is not in the TV's set** for now; (4) **the
phone's own Feed fetching is retired** (with the PC out of reach Feed shows its last state).

**The deploy rule: APK 0.70 and its PC service go out in ONE sitting**, the PC not restarted onto 0.70 until he is
about to install: marks made on an older phone after the new PC's first start are dropped (the migration runs only at
that start), and an older phone's Feed and Tmux may not work against the new PC (the lane is ended `proto`; a 0.69
phone gets no Tmux alerts meanwhile). Back up the 0.69 jar and APK first. The order: `DAILY.md`.

### 89.6 Not built, listed

- From the review (`S1-3-R1-decisions.md` §E): two devices marking one source within one reach gap — the later list
  wins and the other's marks of that gap are lost (a stale row, accepted in the spec); a PC restart may repeat one
  Feed notice per source; the article open on the phone at the install reopens at its top once; Feed's picture ids
  live per process, so after a PC restart an open page's pictures fail until its scopes are asked again; the archive
  scope resolves entries one after another (up to 9 × 5 min on a site that stops answering); an ssh master from
  before the deploy runs without the keepalive options until it ends; `line` and `snippet` are two execs (text, then
  Enter); a paste over about 128 KiB is refused as one argument (said, nothing cut); the readers' other notes.
- From the fix stage: Feed's list retry while away with an unloaded list repaints its Loading row every 5 s; after an
  APK restart the glasses no longer know which browsed sources were theirs, so one stays on the PC (quiet) until the
  PC restarts; a non-ASCII key reaches tmux through the exec's argv in the JVM's encoding — UTF-8 under OpenRC's
  profile, I think; the running service's environment was not read.
- From the gate: the scripted feed's "new" item has a fixed id (harness); the look's shared state took two retakes;
  the policy probe ran at a phone's width only. Not run here: the ssh path of the stream.
- The spec's part C (per-item marks, a prompt guard, live numbering, a capture pace per viewer, mixed-build switches,
  downgrades, migration ledgers) — not built by design.

**Harness lesson.** The picture judge's Files scenes read the live machine through the real provider (the mount table,
the home folder, each volume's free space, the real `/` with today's times), so a volume mounted at 01:16 moved eight
scenes between two stages' renders; the close gave `SceneFiles` a pinned world and removed the declared cell that hid
the free-space bars. A judge's world is pinned whole; anything a scene reaches through a real provider is the machine.
The base for the next build is `private/build070/base-070/` (mask `base-070-mask/`). Still read from the machine,
named and left: the real books (their hash is checked around every render) and the desktop's icon theme.

## 90. Build C1-P: the ladder's stage is kept across a restart of the phone's process (in APK 0.70; 2026-11-18)

Why: every APK install restarts the phone's process, and the C1 ladder's stage lived in the transport's memory — a
stage armed by hand for a soak would have returned to 0 at the next install without a word.

1. **Built.** One file, `c1-stage`, in the app's data directory (the phone's `filesDir`; on the PC `~/.damage`, only
   in mode `ble`): read once at the transport's creation, written by `probe c1=N` and by a hold-back under one lock,
   an unreadable file read as 0 and said. What was restored is said once at the first start. The hold-back's clocks
   are not kept (the first start after a restart cannot blame a reset from before it).
2. **The review** (two readers) found nothing wrong in what was built, and that it removed a recovery: a process that
   ended on an uncaught error used to come back at stage 0. **The step-down, ruled and built:** at the phone's
   process start, when the last run left its uncaught-error record (the FILE is tested, before the pickup, which
   returns nothing on its "the same again" path — a start loop's path) and the stored stage is above 0, the first
   stack starts at stage 0 and the file holds 0, said once as a `keeper` note and a `holdback` fault ("probe c1=n to
   try again"). To 0, not n − 1; no clock. Also: `FORK.md` §7 item 7 opens with `probe c1=0` before any flash; a
   `c1=` probe clears the creation's pending note; one test's wait corrected (it changed the simulator's state after a
   count taken in a write hook — the 29 such hooks in 8 test files read, only that one).
3. **Instruments and gates** (simulator): the mutation list `research/mutations-c1p.json`, 21 entries — the 9 of the
   step-down each caught for its stated reason, none ran away, the other 12 from the build stage's sweep;
   `MotionTransportTest` 20 of 20. On `main` with C1-P merged: core 1,559 tests, 0 failures · desktop 52 · lint 0 ·
   the phone build and its wiring check 79 ok (check 10 is new: the first stack is told what the file said), selftest
   40 of 40 · node 200 · `--selfcheck` 486 PASS, twice · the
   four content checks pass · the snapshot's 94 renders and 66 in `phone/`, 0 px outside the mask against 0.70's base.
4. **Found by reader B in C1's own code, reproduced in the simulator, not on glass — and not fixed in this build:**
   with stage 2 in force (both lenses at 256 KiB), a restart of LEFT alone and a start inside RIGHT's lease: the
   hold-back lowers the stage, the start asks 160 KiB, RIGHT answers "allocated already, 256", LEFT allocates 160,
   and the session takes RIGHT's 256 — LEFT then refuses every cache record above its own size, so the two eyes would
   draw from different cache content. The class: one lens fresh, the other carrying, the ask changed in between, and
   the phone reads RIGHT only. **Ruled as build C1-Q** (no new message: the ask rises only at a start where both
   lenses are known fresh, and the session's size is never above RIGHT's allocated size or the ask), in progress.
   **Stage 2 is not armed before C1-Q is installed.** Stages 0 and 1 ask 160 KiB at every start and are not affected.
5. **In the same merge:** the input log line says "(from this app's screen)" for a gesture made on the phone app's
   mirror or the PC's preview (§88's explained difference).
6. **Size** (the whole of C1-P): product about +124 lines in six files (`CfwTransportBase.kt` 91 of them), tests +170,
   the wiring check +33, the mutation list +366.
7. **Not built, listed:** no clock on the step-down (an unrelated uncaught error late in a run steps the stage down
   too, and says so); a native fault, an ANR or Android ending the app leaves no record, so the stage stays, as after
   an install; the PC's own transport has no step-down; the phone's wiring is pinned by a text check, not by a run
   on Android; the keeper's in-process "start failed, retrying in 2 s" at a stage is not covered.

## 91. APK 0.70 and 0.71 deployed; the C1 ladder at stage 3 on his word; build C1-Q (2026-11-18)

1. **The 0.70 sitting** (his "I'm at my phone", 14:08). 0.69 backed up (`~/.damage/backup/`), the PC restarted onto
   0.70 at 14:09 — the record opened with its epoch kept, `migrate: feed: 21 row(s)`, `migrate: tmux: 4 row(s)`, as
   predicted on a copy of his data — and he installed at 14:29:22; the session was up 16 s later (the journal's
   `build` note "apk 0.70 (70)"; the same two "CREATE unacked" re-sends and SYSTEM_EXIT as at 0.69's install; no
   fault). His look at Feed and Tmux on the glasses and at the two pages is not reported yet.
2. **His first worn session on C1, stage 0, APK 0.69** (13:54–14:04; measured from the phone's log and journal): no
   fault, no refusal; 200 flushes, median ack 55 ms under 500 B and 79 ms at 500 B–1.5 K; first-flush wait MAIN
   79 / 104 ms (median / p90), WINDOW 72 / 127 ms — as before the flash. **The first ring timing on C1:** 38 scrolls,
   24 gaps under 1 s, the least 282 ms (before the flash none under 224 ms in 565). A log of 0.69 can tell a ring
   scroll from a drag on the phone's screen: 34 of the 38 were followed within 1 s by the stock release event (type
   10, no source — §11's "a touch ended"; 483 of 565 before the flash), and the mirror never sends a 10 without a 9
   (his drags of 03:xx: 74 scrolls, 3 releases).
3. **Arming, his ruling (about 15:40): "Yes enable all the stuff, we need to test this new stuff asap not dick around
   for several more days."** One stage per soak is dropped (`FORK.md` §7). `probe c1=3` and a rest on/off to rebuild
   the session: **stage 3 in force since 15:43:53** — "cache size: asked 256 KiB, status 0", bits 2, 3 and 5 armed
   (flags 0x2c: DRAW2, ZWRITE, ENGINE), RIGHT answering each and LEFT taking the same writes. Measured to 16:02: 60
   flushes, none failed, median ack 64 ms / p90 125; the atlas uploaded through ZWRITE (8 faces, 13 icons, every
   message counted by RIGHT); **arena 13 reads 130 KiB free with the 256 KiB cache allocated (the modeled figure was
   ≈ 130), its largest block 114; arena 20 reads 70, arena 27 145**; the engine has played nothing yet
   (`engineFrames` 0). Armed on 0.70, before C1-Q: he was told the defect of item 4 and its cure.
4. **Build C1-Q (in APK 0.71): the session's cache size when the two lenses' caches may differ** (§90.4). Only RIGHT
   reports its size, and a lens keeps its cache until a release point. **The rule as built:** the session's size is
   the smaller of RIGHT's field 18 and the ask; a start asks no more than the last session's size (160 KiB before
   the process's first ask) unless both lenses are known to hold no cache; "known" is the lapse alone — each arm's
   last ACQUIRE **attempted** is older than the firmware's 87.9 s expiry plus 15 s. The shell's atlas read-back fails
   on a cache smaller than the layout, not on one that differs. No new message on the wire; stage 0 writes today's
   bytes.
   - **The focused read** (one reader; the mechanism was the lead's own) reproduced two premise failures of the first
     form in the simulator: a RELEASE the phone's stack took and LEFT never applied (the link ending right after
     it), and an ACQUIRE reported as failed after it reached LEFT — each a start counted as fresh over LEFT's smaller
     cache. Ruled: the release route removed (one premise instead of two), the stamp moved to the attempt; two
     removals; two C1-P pins and the stage-2 start file given their meaning back. Declined, listed: a lease the PC's
     own transport wrote after `drive=ble` by hand; the phone's clock stepped forward; a link end between the two
     arms' mirror tees.
   - **What it costs him:** after a Silent Mode toggle, a failed start or a new phone process, the 256 KiB size waits
     for a start that follows about 103 s with no lease renewal — at the latest the first start after a night in
     the case (a rest of two minutes does it by hand). The session meanwhile is 160 KiB with the stage's flags.
   - **Instruments and gates** (simulator): `research/mutations-c1q.json`, 15 entries, each caught for its stated
     reason; 19 older entries whose pins the stage touched, caught; none ran away. Core 1,572 tests, 0 failures ·
     desktop 52 · `MotionTransportTest` 20 of 20 · lint 0 · the phone build at 0.71 and its wiring check 79 ok · node
     200 · `--selfcheck` 486 PASS twice · the four content checks · the snapshot 94 + 66 renders, 0 px outside the
     mask against 0.70's base. Product +27 −10 lines.
   - **Deployed:** the PC on 0.71 at 16:07 (no migration; the 0.70 phone's lane stayed up, the protocol is
     unchanged); the APK staged for his install. Not built: `private/build068/C1-Q-built.md`'s list.
5. **Found at the sitting, open: Reddit in Feed is stale.** The PC's last good fetch of `popular` was 11-17 11:45;
   since then every subreddit's `.rss` answers HTTP 404 with an Atom body titled "Not Found" from the PC (through its
   VPN; the VPN's process did not reconnect at that time), and the allowance reads one request per window. Slashdot
   and the comics fetch normally. Not caused by 0.70, but since 0.70 the PC's copy is the only one. Whether Reddit
   stopped anonymous feeds for everyone or for this network path is not established (one request from another
   network would say).
6. **0.71 installed 16:18:50** (the session up 16 s later). On the glasses the journal reads as built: "C1 ladder:
   stage 3 restored from the last run" (C1-P), then "cache size: asked 160 KiB, status 4, 160 KiB this session
   (allocated already at 256 KiB on RIGHT, kept until its next release point); 256 KiB waits for a start after a
   lapsed lease" (C1-Q), flags 0x2c, the atlas rebuilt and counted.
7. **The engine's first look (his "Play, I'm watching", 16:20).** The four test programs by `probe motion=…`, each
   at period 34 ms: list T 26, popover T 28, recede T 26, flip T 10 — every step drawn, none folded, the largest
   step's drawing 17.6 / 8.8 / 16.5 / 3.2 ms; four last-step notifies, sequence 1–4, no gap; each PLAY acknowledged and
   its END put into the phone's belief of both lenses. **His verdict: "They all looked perfect! Nice!!"** A test
   program writes into the cache, so the shell drops its atlas for that session; the session was rebuilt after
   (rest on/off). One `slow` note on the phone during recede (a handler of 365 ms) is not looked into.
8. **His answers (about 16:25, "I agree with all your recommendations"):** a tapped row keeps coming forward until
   the window's first frame; `Taps` defaults to `report`; under `report` a tap the phone does not act on shows
   nothing and is counted; and after C2 the motion kit's shell part comes before S2 (`REPLAN.md` §17.3 item 6).
9. **C2's build has started.** The read owed before its fork stage is ruled (`private/c2-design/C2-rulings.md`
   §12–§15): the contract's text gained the table repair for a mode 27 that did not land and tap and scroll liveness
   as the sequence fuzz's sixth and seventh invariants (`FIRMWARE.md` §6, merged); the offline checker's step 8 is
   being corrected on the fork's `c2` (tools only); the build spec is being written (`private/build072/`).

## 92. Build C2: local input — built, reviewed, a candidate image; Main's scroll judged on glass; APK 0.72–0.77 (2026-11-18/19)

Sim or glass, per item: "on the glasses" is the phone's journal of that session; everything else is the simulator and
the host on the PC. **Nothing of C2 is flashed.** The candidate is a file: fork branch `c2` at `5c728bb`, pin
`b3f044539d62a97b37a92686ecf754359ed883b67da87f1d1aac982d61bf611d`. The build's rulings (parts A–AM; later parts win),
briefs, reports and reviews are under the gitignored `private/build072/`; the contract is `FIRMWARE.md` §6.

1. **Main's scroll as engine-played test motions, on the glasses (APK 0.72, 18:54; 0.74, 21:55).** 0.72 staged
   Main's rows as block text and played three widths of the moving area by `probe motion=mainpanN` at period 34:
   18.6 ms a step for the band and one row each side (76,544 px), 24.5 ms for two rows (114,688 px), 30.4–30.8 ms
   with one step of six folded for the whole list (152,832 px). He could not judge single 0.2 s plays between two
   picture swaps ("it's all so quick"), and asked for sequences: six notches up quickly, 2 s, six down one at a
   time, per width. Built for it: the `hold=on|off` shell probe (no frame submitted while held; released by any
   input event or a session start; APK 0.73, never staged) and `MainStaging` + the probe `mainseq=1|2|3|all` (Main's
   real rows with real text, panned by PLAY parameters; APK 0.74). **Measured with real text (0.74, 21:56):** one
   row each side 25.3–28.5 ms a step, none folded; two rows 31.2–34.4 ms, one step of six folded at every notch;
   the whole list 37.2–39.4 ms, one folded at every notch — real text costs 7–8 ms a step more than block rows.
   **His verdict (22:02): "Both the first and second tests looked janky and disjointed, due to not everything on the
   screen moving together. Only the third test looked good, but it did look good."** Ruled: the strip covers every
   row Main shows and the period is chosen so a step fits (by the fit, step ms ≈ 14.4 + 0.156 per 1,000 area px:
   P 36/42/48/54 ticks and T 6/5/4/4 at heights 288/352/416/480); **what moves, moves together** is the rule for
   every later motion. The lead's earlier ruling for two rows each side rested on block text and is withdrawn.
2. **The bus watcher's `change` rule (22:45, his correction):** "more than 3" is > 3; his tank sensors step by 3 and
   flicker between neighbouring steps. The four tank rules went from `at: 3` to `at: 4` in his rules file; `DAILY.md`
   says the comparison (`at` or more).
3. **The fork's side of C2** (`~/damage-cfw`, branch `c2`; not pushed): the input hook at `0x443FB0`, image mode 27
   (lists and bindings), the local instance, the 115 report, COMMIT / DISCARD / SETTLE (mode 26 subs 3–5), mode 28,
   the vertical-scale draw, telemetry 35–39, DamageCaps bit 10. Two review passes and their fix rounds; LEFT's page
   test settled at instruction level (it reads 0xE0 whenever RIGHT's does; `research/rwinit.py` recovers the stock
   image's initialised RAM); the cycle counter is turned on at a matched entry through upstream's own helper.
   **Numbers on the final tree:** `tools/verify.py` 38 PASS 0 FAIL, the self-test 78 of 78, host tests 310, the
   mutation sweep 279 caught of 318 with a reason for each of the rest.
4. **The two models agree.** The simulator's model of C2 (`sim/BindSim.kt`, `MotionSim.kt`) was built apart from the
   C and compared on conformance vectors the fork's runner filled: 66 vectors (3,448 lens-steps) and both `--c2`
   fuzz seeds at 0 mismatches on the final fork, after eleven points the contract left open were ruled into its text
   first.
5. **The phone's half** (merged in stages; `main`): the wire and the ladder's stage 4 (`CfwTransportBase`,
   `LadderRecord`, `CfwModes`, `DamageMsg`), the rules (`local/LocalRules.kt`, `TableRepair.kt`, `BoundList.kt`), the
   compositor's COMMIT path (`assembleWithEnds`: END applied to the model, the cells that meet a bound list's areas
   held back; no merge of two rects into a bound list's area), Main as the bound list (`shell/MainStaging.kt`,
   `MainBinding.kt`), the `Taps` and `Local input` rows, `desktop --local-check`. Its instruments: the sequence fuzz
   (2,000 sequences, eight invariants, seeded cases) and the stages' mutation rows.
6. **His three questions about the cache (2026-11-19, about 00:45–01:00) and what they changed.** "Is the 160kb a
   hard cap or is there room to use a bigger cache size?" — no: the installed firmware takes 256 KiB (in use on
   11-18 with 130 KiB of that arena free); the phone asked 160 only after each app restart, by build C1-Q's rule.
   "Why does the 160-at-start rule exist?" — a new process did not know what size each lens still held. Ruled from
   it: **the last session's size is kept on the phone's storage** (`LadderRecord.sessionKib`): before op 5 the
   stored value becomes min(stored, ask), after the answer the session's size, written only when it changes; a new
   process's first start asks at most it (`FIRMWARE.md` §4, §5.8). And **at 256 KiB Main's region holds a second
   strip**, so a row whose text changes is switched with no unbound moment (§6.7 P9).
7. **Two general review passes of the phone's half, two readers each, and their fix rounds** (the protocol's two;
   no third). Both passes, both areas: **nothing found that changes his use before the flash** — below ladder stage
   4, and on the installed C1 image at any stored stage, the phone sends what 0.74 sends, with one ruled exception
   shown by a reader's test at his stage 3: op 5's argument at a new process's first start (256 after a 256 KiB
   session, where 0.74 asks 160). What the passes found was for stage 4: a hand `flags=` wish that kept BIND through
   a hold-back (three sites, the third found by the second pass in a branch the first fix round's sweep called
   safe); a notice not treated as a cover; a list returning to the front without naming the phone's row (now a
   DISCARD in the batch that binds it again — a wire fact, in the start pins); an adopted report skipping a
   gesture's bookkeeping; a keyframe with a tail judged by one ack; the batch count's room for the tail; **and
   three defects in mechanisms the lead had ruled in the first fix round** — the row key carrying Music's playback
   position (Main never staged while a track played), the held cells' wait dropping a held span's cells outside the
   areas, a strip switch released when its SETs were built. All fixed at their class with pins watched to fail.
8. **The flash-readiness review** (two readers, the built images compared at instruction level; `FORK.md` §7 and
   `FIRMWARE.md` §6.2 carry its points): **nothing that should stop a flash.** Both pins reproduce from `git archive`
   copies; the whole difference from the installed image is 6 header fields, 15 call-site words and the appended
   block (13,056 B more); the one new stock site `0x443FB0` is reached only for input messages and passes through
   when there is no context — not on a start path; nothing new runs at start; the flash-receive ranges and the boot
   program are byte-identical; with BIND not armed a touch runs about twenty more instructions and writes only the
   stack; BIND is clear after any restart of a lens and C2 writes no storage, so a fault on the armed path cannot
   repeat by itself (the phone's stage-4 hold-back) and the receiver needs no gesture. For the sitting: `probe c1=0`
   then a session start; **LEFT first, RIGHT last; no stage 4 before both logs show END status 8 and op 4 status 9**
   (the phone learns the build from RIGHT alone); `0x5ff`; the first touches at stage 0; the self-test; then at
   stage 4 one notch and one tap, their 115s, the uptime unbroken. The installed image is kept as the rollback in
   `fws/2.2.6.10-cfw-0dab2154/`. Listed for after the flash: `tools/verify.py` does not check the preamble's CRC-32
   and sorts patches by their description (the reader's own checks cover this image).
9. **The focused read (one fresh reader, six mechanisms invented during the build, each attacked) found the one
   serious defect of the phone's half, after both general passes had read past it:** the compositor's hold loop
   (`assembleHolding`, the cells held back behind a COMMIT) could repeat without end — a drawing held on the lens
   whose rect met the list's areas only, and planned again every round from the other lens's cells; Main's per-lens
   geometry at his Depth allows it. Shown on Main's real geometry by a component test (four of four cases); reached
   in use by a tap inside the wait after an adopted notch that opens a window, the menu, the keyboard or the
   switcher (read, not run on glass). The shell's loop would have stopped until the app was restarted. Stage 4 only.
   Fixed in the last round: a drawing that meets the areas is held on BOTH lenses (each drawing's two lens rects
   carry one id), the comment's argument for the loop's end is now true of the code, and a backstop of 32 rounds
   throws into the shell's assemble-error path (a keyframe and a notice) instead of stalling; every other loop on the
   shell's thread was listed — this was the only one whose end rested on an argument. APK 0.77.
   The other five (the second strip, the table repair, the row key, a dropped tail with a COMMIT, the text records
   across the loop's rounds) were not broken.
10. **Not built, by ruling** (`private/build072/C2-decisions.md` has each with its reason): a batch lost on RIGHT
    alone; a SET refused on LEFT alone after a strip switch; the held cells' text records across batches (they go as
    pixels after the motion); a staged record split across flushes (each strip is one flush of about 20 KB: two
    windows of about 1.3 s after a session start in which a gesture's first flush waits — modeled; the trial reads
    it; the cure is named); a record write that fails on the phone's storage (said by a note and a fault); the hand
    probes' edges (`cachesize=`, a lease the PC wrote, CACHE_KEEP by hand); C1's fields 9/34 reading 0 µs when stock
    stops the cycle counter; `tools/verify.py`'s two gaps (the preamble's CRC-32; the sort key); the `mainseq` probe
    stays until C2 is armed and leaves in the first build after. **Recommended to Adam, not built:** a liveness
    supervisor for the phone's shell loop.
11. **The instruments and the last gates (simulator, the PC).** The whole battery on the final tree `7ce7ab7`
    (APK 0.77): core 230 classes / 1,762 tests / 0 failures, none from cache · desktop 13 classes / 52 · `--selfcheck`
    486 PASS twice · the snapshot 94 + 66 renders, 0 px outside the mask · `--local-check` 56 cases hold ·
    `--motion-check` · the four content checks · node 200 · lint 0 · wiring 79 ok · 66 conformance vectors in both
    forms. The rules' sequence fuzz: 2,000 of 2,000 on the last round's tree. **The mutation list of the phone's half
    is `research/mutations-c2.json`, 165 rows** (every stage's rows joined); each row was watched to fail in its
    stage, and **the whole list was swept on the final tree (one mutant at a time, 6.2 h of machine time in two
    lanes): 161 caught; 4 with no pin by their own statement** (two simulator mutants the rules' fuzz does not see —
    the simulator's own tests catch them in their own rows; one expected not to fail; one whose only cost is an extra
    telemetry read); none not caught, none not judged. The sweep corrected the list twice: a row whose named shell
    test could not tell its mutant apart (its rules-level test and the start pins do), and a row still marked "no
    pin until the rules are merged" that a shell test now catches. Earlier, on the tree before the last rounds, it
    found one guard no test pinned (the model's per-step height rule for a scaled draw: its test's cases were all
    refused by a later-added rule first) — a case was added. One test failed once in a whole-suite run with other lanes beside it
    (`SeamSessionTest`, the dev seam) and has not failed again (twenty real runs under CPU load clean): listed, not
    explained. A lesson for the record: twenty repeat runs of a test class answered `FROM-CACHE` after the first
    (the script lacked `--no-build-cache`) and were reported as twenty before the next stage caught it.
12. **Deployed.** The PC service runs 0.77 since 2026-11-19 06:10; **APK 0.77 is staged** (0.75 and 0.76 were built
    and never installed; his phone runs 0.74 until he installs). On today's glasses 0.77 sends what 0.74 sends but
    for item 6's op 5 argument: the first session after the install asks 160 KiB (0.74 left no stored size), the
    first start after the next lapse asks 256, and installs after that keep it. Backups of 0.74:
    `~/.damage/backup/damage-0.74-293f750.jar`, `damage-wm-0.74.apk`.
13. **Next: the sitting, on his go per lens** (`FORK.md` §7 as amended; item 8's list), stage 4 armed the same day
    (`probe c1=4`), then the trial: the feel of Main's scroll and tap; fields 16, 33, 34, 37, 38; the `tapdrop` and
    `snapback` counts; the 114 and 115 gaps; LEFT's first step on 240 fps video; the `mainstage` notes and a
    gesture's WAIT right after a session start (item 10's two windows). After C2: the motion kit's shell part
    (`REPLAN.md` §17.3 item 6).

## 93. APK 0.77 on his phone; Music's five answers; work goes on while a build waits (2026-11-19)

1. **0.77 installed 11:17:21** (the phone's log: `PACKAGE_UPDATED`); the session up at 11:17:38 on the C1 image:
   op 5 answered status 4 with the 160 KiB session (arena 13 free 226 KiB — a record without a stored size asks 160,
   §92.6), flags armed 0x4 → 0xc → 0x2c (stage 3 restored), nothing of BIND; five minutes with no fault, then he
   switched the phone's Bluetooth off (11:22) to prepare the flash sitting. Measured on the glasses' telemetry.
2. **Music's five questions (S1-4's spec §10 items 1–5): "All recommendations."** The answers are in `REPLAN.md`
   §17.3 item 7.
3. **"I'll prep for C2 install, but also you should be working on whatever future work is safe to start working on
   regardless of C2. Let's waste no time. ABC, always be coding."** Ruled into `REPLAN.md` §17.3 item 7 and
   `CLAUDE.md`: what goes onto his devices still goes one build at a time; the next planned work that does not
   depend on the waiting build is built and reviewed ahead on its own branch. Started on that word, each on its own
   branch, nothing deployed: **RA-1**, R-a's liveness supervisor for the shell's loop (`wip/078-ra`); **S1-4's spec
   brought to the lean shape** (L1 had not done it; `private/build078/S1-4-lean-spec.md`); **C2's staged records
   split across flushes** (`wip/078-split`, §92.10's cure, waiting for the trial).
4. **Before the sitting, offline, all passing** (logs in `private/build072/flash-20261119/`): `tools/verify.py` on
   the candidate (38 PASS; the image rebuilds to pin `b3f04453…`; 334 KB below the OTA flag), the host vectors, the
   self-test path (28 vectors), the extension tests, `research/verify_cfw.py`. The candidate is kept in
   `fws/2.2.6.10-cfw-b3f04453/`, the rollback in `fws/2.2.6.10-cfw-0dab2154/`. **Nothing was sent to the glasses;
   the flash waits for his go per lens.**

## 94. C2 flashed on both lenses and armed; the first trial (2026-11-19)

Context for the reader: Damage is Adam's own window manager for his own G2 glasses, which run his fork of a published
custom display firmware. This is the record of installing the fork's build C2 (candidate pin `b3f04453…`, fork branch
`c2` at `5c728bb`, reviewed in §92) on his pair, on his go ("Ok ready to flash the firmware. Phone Bluetooth is off",
then "go right" for the second lens), and of the first use of local input. Per-step logs: the gitignored
`private/build072/flash-20261119/`, kept with the image in `fws/2.2.6.10-cfw-b3f04453/`. Every number is from the
flash tool's logs or his phone's journal — measured on the glasses.

- **Before:** §93.4's offline checks; `probe c1=0` (the journal at 11:29:57: "C1 ladder: stage 3 → 0"); the phone's
  Bluetooth off by him since 11:22.
- **Link check, 11:30–11:32:** `--stop-before heartbeat` and `--stop-before file_check` on each lens: discovery and
  the stock authentication ok on both.
- **LEFT, 11:32:13–11:36:33:** the last dry-run rung acked and, directly after it, the full flash: 6 components
  verified in 140 s, 0 block resends, every END status 8; the main image (3,613,912 B) in 115.0 s. The lens answered
  discovery 38 s after the tool's end and authenticated at 11:36:33.
- **RIGHT, 11:53:10–11:57:27** (LEFT first, RIGHT last, `FORK.md` §7): 136 s, 0 resends, the main image in 111.9 s;
  discovery 39 s after the end, authenticated at 11:57:27.
- **The first session on C2, 12:09:30, stage 0** (he switched the phone's Bluetooth on): `DamageCaps contract 2
  features 0x5ff`; RIGHT's uptime 779 s at the read, so it started at 11:56:31, the flash's end; flags 0x0, then DRAW2
  armed (0x4) as at stage 0 on every build; the cache asked at 160 KiB, status 0; telemetry fields 35–39 present and
  zero; arena 20 at 69 KiB free at the lease point (70 on C1: the larger context, as the review predicted). **About
  58 ring inputs through the new input site with BIND not armed: no reset, no link end, 124 flushes, none failed.**
  The notices he saw at the reconnect were the phone's own from 11:22:26 (its Bluetooth going off: "control: Request
  failed with status -3"), painted when the picture came back — confirmed by him; a fault raised while the phone
  itself is ending the link should not pop at the next session (listed).
- **The self-test on glass, 12:19–12:20:** `v1-keyframe`, `v1-delta`, `v2-fill`, `v2-perlens` — all steps match on
  RIGHT (LEFT runs the same steps and cannot report).
- **Stage 4 armed on his word ("Arm the improvements!"), 12:22:36:** `probe c1=4`, a rest of two minutes so that the
  start asks 256 KiB (status 0; arena 13 then 130 KiB free, largest block 114), flags 0x4 → 0xc → 0x2c → 0x3c, each
  answered by RIGHT; Main staged in 5 s (55,488 B in 12 records: the strip 17,308 B and its second slot, 8 band
  forms, the item table and 5 programs) and bound at 12:22:44 (8 rows, the whole list, P 42, T 5).
- **The first trial, his words (about 12:27):** "mixed results. At first it was pretty good, response was quick,
  animations worked and looked decent, a little lagg on them occasionally but around 70-80% good. I opened and exited
  a couple of apps and when I came back to main, animations had stopped working and it seems to have reverted to old
  behavior." **Measured:** 37 fires matched on the glasses, 32 COMMITs, 3 snap-backs (2 at the list's edge, 1 lost
  report right after a re-offer), 3 taps acted, field 38 = 0; no fault, refusal, hold-back or reset; the longest loop
  turn 830 ms. **Three defects, all in the phone's staging of Main** (ruled in `private/build072/C2-decisions.md`
  part AU; the fixes are APK 0.78):
  1. **The staging stopped fitting and there was no fallback.** After his app visits the rows' text was fuller: the
     strip 22,180 B (17,308 at the start), twice, with 8 band forms at their 6,432 B pitch and a spare — 103,088 B for
     the 98,304 B region the lead had ruled for it; refused at 12:25:17, and the list stayed unbound for the rest of
     the session. The focused read's "no one-strip fallback is no loss" was wrong (one strip needs 80,908 B).
  2. **Every first use of a face dropped Main's whole staging** ("the live font set changed": four times in two
     minutes, 55 KB and about 3 s of link each, mostly while another window was in front).
  3. **The period had no margin:** 13 of 32 motions folded one of their five steps; a step drew in 38.8–41.4 ms
     (median 39.5) against P 42 = 41.0 ms.
- **The way back:** the C1 image `0dab2154…` (`fws/2.2.6.10-cfw-0dab2154/`), then Phase 2's `48172b62…`.

## 95. C2's second and third looks: APK 0.79 and 0.80; the notice's focus timer; the animation plan ruled (2026-11-19)

Everything "on the glasses" is his phone's journal of that session (saved under the gitignored
`private/journal/pull-20261119/`); the rest is the simulator and the PC. Rulings: `private/build072/C2-decisions.md`
parts AU–BE.

1. **APK 0.79 (installed 14:40) = 0.77 + the first trial's three fixes (§94) + the `Animations` category + RA-1.**
   Main's region is 128 KiB at 256 KiB (the atlas 96, the stage reserve 32) with a one-strip fallback; a face's first
   use no longer drops Main's staging; the period is fitted on the trial's own step times with 10 % (P 39/46/52/59
   at 288/352/416/480). **`Animations`** (shown on a build with local input): `Scroll length` 225 · 300 · 450 · 600 ·
   800 ms and `Frames` auto · 4…16; the burst's SETTLE wait follows the motion; a window that opens over the list
   closes the adopted motion ahead of its frame. **RA-1** (`REPLAN.md` §17.4 R-a): a turn of the shell's loop open
   for 30 s of running time is recorded through the uncaught-error record and the process ends itself for its
   service's restart (the longest turn seen on his phone with C2 armed: 0.83 s); one review pass, no way found for it
   to end a healthy process.
2. **The second trial, his words:** at about 450 ms "this speed is way, way better, they look pretty awesome now";
   after trying the steps, **"I like 300ms, that seems like the perfect length for the animations to feel quick and
   agile but still slow enough to look good"** (the default since 0.80). On the glasses: the session after the
   install asked 256 KiB and was answered "allocated already" (the stored size, §92.6); about 200 notches drawn by
   the glasses and COMMITted. Found in that session:
   - **"The loop doesn't animate"** — Main is drawn as a ring (the lead had described it wrongly; he corrected it),
     and at the wrap the lens reports an edge instead of firing. Since 0.80 the phone starts the same one-row motion
     itself on the edge report (a PLAY in a free slot beside the DISCARD naming the other end; the strip one row
     longer at each end; it starts about 0.11–0.26 s after the notch, modeled). The glasses' own ring cursor is on
     the list for the next firmware build.
   - **A "belief and mirror disagree" notice** (14:46:57, `Scroll length` 600, a wrap 6 ms after a notch): a false
     alarm of the phone's agreement check, which compared cells it was holding behind the adopted motion with the
     mirror; reproduced in the rig and fixed (the check leaves held cells out until they are released).
   - **A notice he could not dismiss:** it was not stuck — each of his inputs restarted the grace and went to the
     window under it; it took focus 2.6 s after his last input. His ruling in place of a new dismissal gesture:
     **"Let's just make the focus timer more obvious. Like, a progress bar at the top of it, going left to right,
     giving it focus when the bar is all the way full (let's make that 2s flat), and showing the bar reset on
     inputs… The pop-up can also increase in brightness from like 30% to 90% gradually as the timer goes"** — built
     as NT (`DESIGN.md` §4.5): the rule under the source line fills over a 2.0 s grace in 8 steps of 80–186 B, the
     ink fades in, an input's reset rides that input's own flush.
   - **S_heard after an app update with the lens's lease still live** (the lens kept S 37, the phone seeded 0): since
     0.80 seeded from RIGHT's own read when it shows the lease live with time to spare.
   - **One folded step in every motion at T ≥ 10** — not the COMMIT (it always lands after the motion); the first
     step's cost or stock's own work per gesture: open; a test for him (`Scroll length` 600 with `Frames` 10).
3. **The rules' fuzz, run longer (8,000 sequences):** one real defect — a gap in S found after a SETTLE was charged
   in full as echo owes although the missing reports' stock messages had already come, and an owe swallowed a real
   tap; fixed (the unreported messages are kept across a SETTLE and counted against a gap first). Two older shapes
   are DECLARED and counted apart: an echo later than its burst's SETTLE (measured on his glasses the same day: the
   stock message 2–44 ms after its report on 9 isolated gestures; in 10 of 35 bursts FEWER stock messages than
   reports, none late — a small sample, to be read again from a day of use), and a COMMIT that never ran on RIGHT
   behind a refused mode 27.
4. **APK 0.80 (staged 17:51; the PC on it since 17:51) = 0.79 + items 2 and 3 + `Scroll length` 300 ms by default.**
   The whole battery: core 232 classes / 1,806 tests / 0 failures, none from cache · desktop 14 / 53 · `--selfcheck`
   486 PASS twice · `--local-check` 64 cases · the snapshot 0 px outside the mask but for ONE scene, as intended —
   `07-notification-arrived`, the notice at the timer's first step (looked at; that scene is refreshed in the
   judge's base, the old renders kept) · node 200 · lint 0 · wiring 79. `research/mutations-c2.json`: 190 rows, all
   applying; the new rows were each watched to fail in their rounds; the whole list has not been swept on this tree.
5. **The animation plan, ruled ("Let's set this one in stone!"):** `MOTION.md` §7; `REPLAN.md` §17.3 item 8. Not
   started as a build; its phase-1 spec and the firmware build's design pass were begun the same evening.
6. **"Do not hold new work, keep going full throttle, I intend to use my reset so don't hold back"** (17:55; the
   lead had said it would hold new work for the weekly allowance). In work from that word: S1-4's first half
   (`wip/s14-k`; lane P's player process done on `wip/s14-p`), the staged-record split on today's tree
   (`wip/081-split`), the two documents of item 5, and the fork's `tools/verify.py` gaps (§92.8).

## 96. The third look at C2's scroll: APK 0.81; the animation plan's first phase specified; the effects build C3 designed and its contract read twice (2026-11-19)

Everything "on the glasses" is his phone's journal of the 0.80 session (18:51–19:01; saved under the gitignored
`private/journal/pull-20261119/`); the rest is the simulator, the PC, or a model, and says so. Rulings:
`private/build072/C2-decisions.md` parts BF–BH, `private/c3-design/C3-decisions.md` A–G.

1. **His third look (APK 0.80, his words):** "there's definitely some jank still. The animations work, but the
   animation from end-of-list down to start-of-list has a very noticable delay, it's not subtle at all. Also, I
   noticed several times (but somewhat rare, not consistent) the animations got a little messed up. Sometimes they
   jump back a notch, sometimes the left and right eyes don't agree for a split second". Measured in that session:
   the wrap's motion began a median 555 ms after the edge report (18 wraps, 205–675 ms; modeled before: 110–260);
   five "divergence … keyframing" in ten minutes; the largest step of a local motion at a median 43.6 ms where 0.79
   measured 39.8 at the same height and period. Motions with a folded step, by build and step count at P 46: 0.79
   T 6 0 of 142 · 0.79 T 10 59 of 59 · 0.79 T 13 10 of 10 · 0.80 T 5 8 of 21 · 0.80 T 6 24 of 37 · 0.80 T 13 24 of
   24 · 0.80 T 17 14 of 14.
2. **The causes, each shown by a test (G4):**
   - **The wrap:** its PLAY rode the pump that assembled the wrap's frame (Main's whole list repainted behind the
     held cells: 100–160 ms of the phone's loop). It now leaves in a 46 B flush of its own ahead of the frame
     (`Shell.mainWrapFirst`); modeled start 80–160 ms after the notch. A staging flush already on the link can
     still delay it (up to 23.9 KB, about 1.1 s, on 0.80).
   - **The keyframes:** a re-stage's write closed a notch's motion on the lens before its COMMIT (a pan's read range
     runs from its strip through the programs, so it covers the other strip, every band slot and the item table:
     any re-stage write closes it, `FIRMWARE.md` §5.6); the lens's own closed body (END CRC 0) then reached the
     phone after the COMMIT had been sent and was compared with the COMMIT's CRC. Such a body is no longer
     compared; closed with every step drawn: nothing; closed short: the list's areas repainted, never a keyframe.
   - **The slower steps:** the two margin rows 0.80 added to each strip for the wrap. The firmware walks a record
     whole at every step and two tracks draw the strip (the fork's source, read by C3's designer): +7,536 B walked
     → +3.8 ms, about 0.5 µs a byte. And after a put, a re-plan that finds the next step already due waits a whole
     period, so a step longer than the period is a fold — 0.80's folds. **The period now follows the measured
     step** (the last 8 complete motions' largest step × 1.10; raised at once, lowered after 8 motions and by at
     least 3 ticks; three SETs, 69 B, outside a burst). At 300 ms that is about 5 frames where 0.79 drew 6, until
     the wrap's rows leave the strips (0.82).
   - Open: 0.79's one fold in every motion at T 10 and T 13 with none at T 6 (not the first step's deadline).
3. **One focused read of G4's three mechanisms (a fresh reader, code only):** nothing that stalls, leaves a wrong
   picture or repeats a keyframe on a path his use reaches. Four findings for 0.82: the wrap's END paint now runs
   outside the try that used to answer a throw with one keyframe (latent; no real input reaches it); with `Frames`
   fixed the measured period can go below the period his length gave (so the fold test with fixed frames is not
   asked on 0.81); a false `snapback cause=moved` record and an extra DISCARD at every cover over Main; the
   closed-short repaint repairs nothing a COMMIT's or DISCARD's present does not.
4. **APK 0.81 = 0.80 + item 2.** The whole battery on its tree: core 232 classes / 1,809 tests / 0 failures, none
   from cache · desktop 14 / 53 · `--selfcheck` ALL PASS twice · `--local-check` 64 cases hold · `--motion-check`
   · the snapshot 94 + 66 renders, 0 px outside the mask · lint 0 · wiring · the tools' self-tests. The rules'
   fuzz: 0 failures in 8,000 outside the two declared counts. `research/mutations-c2.json`: 196 rows (G4's six;
   five watched to fail, one declared with no pin). **Deployed:** the PC service on 0.81 since 20:55;
   **APK 0.81 staged 20:54** (his phone runs 0.80 until he installs); 0.80's jar and APK kept in `~/.damage/backup/`.
5. **The fork's checker** (`tools/verify.py` on `c2`, `785605d`, not pushed): the preamble's CRC-32 and every other
   stored checksum and size recomputed (the code must first reproduce all 20 stored values of the stock image);
   patches classed by file offset, never by description. 44 checks, the self-test 103 of 103, the image pin
   unchanged; run again by the lead. §92.8's two listed gaps are closed.
6. **The animation plan's first phase, specified** (`private/build081/K1-spec.md`; rulings BG). What today's
   firmware can draw: Scroll effects on every bound list; every list scrolling like Main with the band's own
   picture one flush after the motion; the notice's timer as one engine program. What it cannot: a screen that
   leaves can only be drawn from something staged, and a window with nothing staged cannot be animated in — so
   Select / Back / Lock are built once, on the next firmware build, not twice. **Built, not merged:** the notice's
   timer on the engine (`wip/k1-4a`: 17 steps of 125 ms on the glasses' clock, END at full ink by §5.4; an input's
   restart is 18 B in that input's own flush; needs Cached text, the 256 KiB cache and BIND, else 0.80's
   phone-drawn steps).
7. **The effects build C3: designed, its contract written and read twice; nothing built.** The design
   (`private/c3-design/C3-design.md`), the contract (`FIRMWARE.md` §7 on `wip/c3d1`), the build spec
   (`C3-spec.md`). What it carries: an OWNING instance (a transition holds its area of the panel while the phone's
   frames land in the picture behind; its last step lands that picture), PLAY-AFTER (the in half starts when the
   out half has drawn its last step, on each lens), PIECES and SHRINK in place for the leaving screen, a two-axis
   scaled DRAW with a source window, GLYPHS (cells and rain from the atlas, a stateless hash), a ring list (the
   wrap fired by the glasses), the late-step rule, stage 5 = flag bit 6 EFFECTS. **The independent read of the
   text before any lane built from it** found 16 places the two lanes would have built differently and 9 misdraws,
   among them the largest: an in-place pan in a BOUND program is relative to what the panel holds — after a notch
   that closes the earlier motion mid-way it ends short, and a phone present inside a burst shows uncommitted
   notches undone. Ruled: **in-place verbs in OWN programs only; the scroll stays absolute, and its speed comes
   from DRAW itself** (one walk per instance in place of four per step, a kept start, runs written as bytes:
   modeled 39.8 → 7–9 ms for Main's pan at 352; the output identical, shown by the reader's own port of the
   installed renderer over 13,762 steps). Also ruled from the reads: a step budget in the firmware (a program whose
   modeled step exceeds the largest period is refused), everything new inert until stage 5, the late step only
   after a drawn step. Size told to him: about 35–45 % of his week.
8. **A Scroll effect he asked for (20:00), "if not too difficult" — Crush:** "first the next item in the list
   expands like normal and the top items move down a notch but the bottom items don't move resulting in 'crushing'
   the previous selection with a cool crush effect, then afterwards the list below moves down a notch expanding the
   crushed previous selection back to normal size." Answered: feasible; §7's DRAW gains a source window for it (it
   also gives Flip on lists with no band forms). Open with him: crushed flat, or the two phases overlapping.

## 97. APK 0.82; his look at 0.81; the effects build C3 through its fourth fork package, its model and vectors; Music's first half complete; the notice's timer through two reviews (2026-11-19 evening to 11-20 02:40)

Everything "on the glasses" is his phone's journal (saved under the gitignored `private/journal/pull-20261119/`); the
rest is the simulator, the PC's host harness, or a model, and says so. Rulings: `private/build072/C2-decisions.md` parts
BI, BJ; `private/c3-design/C3-decisions.md` parts D–P.

1. **His look at APK 0.81 (22:57–23:00), his words:** "the wrap on Main is still noticably delayed but better than
   before … if I scroll very quickly, the left and right lenses get out of sync and the behavior gets janky until I
   stop." In that session: **no divergence, no keyframe** (0.80: five in ten minutes); the period adapted 46 → 55 →
   49 → 51; 2 folds in 26 local motions. The wrap began a median 332 ms after the edge report by the journal's stamps
   (n 8) — **but those stamps are written when the shell's loop reaches an event, so where that lag sits is not
   known** (the lead first read it as "the flush leaves the phone 184–586 ms late" and corrected that to him); 0.82's
   `done` rows carry the transport's own send and answer times. Fast scrolling: the journal hears RIGHT only. In it:
   three period changes in 25 s, one closing a motion; two `lost-report` snap-backs (the stock scroll message handled
   before its 115), one drawing a phone frame into a list the glasses were animating; edge reports in bursts (three
   within 118 ms) where the wrap's motion is closed after one step. Open with him: a whole row apart, or the same row
   at different positions.
2. **APK 0.82 (the PC on it since 02:37; the APK staged 02:36; his phone runs 0.81 until he installs):** the staged
   records split across flushes (the largest flush a gesture waits behind 3,069 B, modeled, where 20–24 KB went in
   one); room on rows that change (a row's change about 1 KB plus about 1 KB in the wrap's record; 13 KB measured on
   0.80); the wrap's rows in a record of their own, so the local steps walk the shorter strip again (modeled −3.8 ms
   a step at 352); the period lowered only after 5 s with no input and by 4 ticks or more; no save on the loop
   during a burst; the four findings of the read of 0.81 (§96.3); `tools/journal_report.py`'s table of whole repaints
   by cause (on his 0.80 journal the largest class: 8 full stagings for a changed motion setting, 473 KB in 7.8 h).
   **One focused read before the deploy** found one defect of the class not shipped knowingly — a re-stage that fails
   or is abandoned before it is booked left half-written bytes that the next strip switch bound the list to — fixed
   before the deploy (the staging is dropped at all five sites; a test now fails a piece), and four cosmetic items
   listed for 0.83. **The battery, three runs, said as they were:** run 1 (before that fix): all green but one test of
   the new pieces code, a race in the test (the pump after a piece's ack running before the shell has learned of the
   session's end; 2 of 20 alone; the pin now reads what both lenses hold, 20 of 20). Run 2 (the final tree): all
   green — desktop 53, `--selfcheck` twice, `--local-check`, `--motion-check`, the snapshot 94 + 66 renders with 0 px
   outside the mask, lint 0, wiring, the tools' self-tests — but one core test of 1,828 in code 0.82 does not touch:
   `WorkingCopyTest.aPhoneRestart_…` (the copy's asynchronous save had not landed before the close; the test waits on
   the queue's file only; 0.81 has the same race; its rate is being measured; a clean close flushing the save is on
   0.83's list). Run 3 of the core suite on the final tree: 233 classes / 1,828 tests / 0 failures, none from cache.
   `research/mutations-c2.json`: 217 rows.
3. **The effects build C3: its contract settled in six rounds, four fork packages built, nothing flashed.**
   `FIRMWARE.md` §7 gained, from what each lane found building from the text alone: the meeting box over both lenses,
   one REVEAL between WAITs, codes 0 and 32 neither drawn, walked nor budgeted, the plan's W, the budget's count of
   waiters, and — from the fork lane's instruction-level reading that stock frees the container's image buffer under
   no lock (`0x004DCB24`, one caller at `0x00493DAC`, three of the five ways in stock's own) — **one new patch site**
   at that call: it passes straight to the stock function unless an owning instance is open, and then ends every
   owner first, so the arriving half of a transition can read the picture behind between the phone's frames (without
   it, arriving halves would be cuts). **Adam agreed to the site (2026-11-19: "I agree with your recommendation");
   the flash stays his word per lens.** Built on the fork's branch `c3` (not pushed), host harness only: F1
   (version-2 records, the owning instance, `new`; with no owner open the copy path is C2's, pinned first), F2 (the
   fast DRAW path — 40,000 differential cases against the installed renderer, 0 bytes differ; the site), F3 (PIECES
   and SHRINK in place for owning programs; the fold invariant over 210 random runs), F4 (GLYPHS; its text model
   equal at every step; rain in place 194 runs alike). The display task's stack: the first grown compile put its
   worst path at 2,438 B of 2,048 (the new verbs inlined; caught by the checker); ruled further that the engine's
   chain under the copy hook be at most 1,000 B — it is 996 B (C2: 572) with every large buffer in scratch at the
   context's tail, and the cost of an exception on that stack read at instruction level (212 B). Block 123,172 B
   (+32,656 over C2). F5 (the two-axis DRAW with its source window, PLAY-AFTER, the ring list, the late step, the
   budget, the checker round) is in its sweep. **Damage's side:** the vectors' inputs (20 `v5-*` files, the fuzz's
   `--c3`; `wip/083-v`, not to be merged before the lanes meet), the simulator's model from the text alone
   (`wip/083-s`: v1–v4 exact on 5,336 lens-steps at the widened feature bits), the phone's first package
   (`wip/083-p1`: at ladder stages 0–4 a bit-11 build is sent byte for byte what APK 0.81 sends; stage 5 adds one
   FLAGS_SET per arm; the motion DSL's version-2 records equal the vectors' bytes — 186 programs, 63 tables). The
   lanes have not met.
4. **His two answers:** the patch site (item 3); and Crush's form — "flat or sliver is so trivial I'd say go with
   whatever is easiest in the code": the two phases one after the other, the squash down to one pixel row
   (`MOTION.md` §7).
5. **Music on the PC's record, first half (S1-4, packages J, K, P): built, reviewed once by two readers, fixed,
   complete; not merged** (`wip/s14-k`). The readers found no path that makes sound at a start, a restore or a
   migration, and no way for the new code to signal or end a process it did not start; fixed from them: an away
   take-over ending in Spotify with the record still naming the PC; Spotify left playing after a move away; a
   relayed Play failing with nothing shown; the named device given in a form the player may ignore (now
   `pipewire/<node>` or a refusal in words); a missing upcoming file stalling the phone's Music link; the queue not
   shown after the update. The upgrade check on a copy of his PC's files, twice: 50 of 50 existing items equal, the
   old log's 520 lines byte-equal, his queue (1,415 entries) with the same ids in the same order, a second start
   writing nothing. A track change now writes the small `now` item alone (the queue was rewritten whole at every
   track); listed for before the page half: the queue as entries, not one value. It waits for its build and his
   sitting (he names the output device, listens once).
6. **The notice's timer on the engine (`wip/k1-4a`): two review passes.** The first found the picture he would have
   seen most (any phone write beside the box closing the timer, the box then at full ink with the bar whole and no
   focus) and a build defect its own ruling exposed (page strips and the notice's programs could overwrite each
   other: the notice now uses its slice only while no paging window is in front, so Reader loses nothing). The
   second explained the one red test of the fix stage (a race in the test) and found that an input put a handed-over
   timer back on the engine. Fix stage 2 is in its gate. Listed from it: a face's first use drops Reader's staged
   pages (Main's was cured in 0.79).
7. **The weekly allowance** reached its cap at about 21:36 on 11-19 and he reset it; three agents had stopped
   mid-step and went on from their saved work.

## 98. The effects build C3 to a final candidate and through its flash-readiness review; the transitions read twice; his fast-scroll session read against the rules (2026-11-20)

Everything "on the glasses" is his phone's journal (kept under the gitignored `private/`); the rest is the simulator,
the PC's host harness, an instruction-level read or a model, and says so. Nothing was flashed. Rulings:
`private/c3-design/C3-decisions.md` parts Q–AM; `private/build072/C2-decisions.md` parts BK–BM.

1. **The fork's side of C3, finished.** F5 built (the two-axis draw with its source window, PLAY-AFTER, the ring
   list, the late step, the budget); the model built from the text alone met the C on every vector at 0 mismatches
   after two causes were ruled against the text. **Two general passes (four readers) found nothing that should stop
   a flash**; what they found went into two fix rounds: the budget's close set by the meeting box; PIECES layer
   old's pieces set up once a band; a copy that left an owned rect out keeps the stale mark; the destroy withdraws
   any pending job; RAIN's glyph loop stops at the cell's bottom (8.1 M inner iterations a step for a 1×255 glyph in
   1×1 cells → 63 k, counted on the host); one redundant check removed. Declined and listed: a firmware cap on a
   glyph program's walk (the phone's DSL refuses it offline instead), a clear of telemetry 41, RAIN's per-cell
   term. **One focused read of the ten invented mechanisms and of every line the fix rounds changed: nothing.** It
   found the C cutting a wait cycle at its lowest slot where the text counted each member; ruled to the C (a cycle
   needs a reused tag, which the phone never sends, and its members never draw) — `FIRMWARE.md` §7.12.
2. **The instruments.** The mutation tool repaired for C3 and its whole default sweep run: **537 variants — 480
   caught, 57 not, none unbuilt, none ran away**, each uncaught row with its reason, each reason read again by the
   focused read (no row it would not flash without a pin). The sweep found three checks on the fast drawing path
   that nothing tested — there the only validation of a record — now pinned, and a fourth clause pinned after the
   read. 94 conformance vector files (the 86 before byte-identical, 8 new ones filled by the C: 222 steps) and four
   fuzz seed sets; host checks 562 pass; `tools/verify.py` 45 of 45, its self-test 108 of 108.
   **The candidate: fork `c3` at `40100be` (not pushed), pin
   `58741c4a70719f167202281afe7b3470f32c57e1fb9403fed527904bb004030b`**; the appended block 131,892 B; the display
   task's worst path 1,916 of 2,048 B (1,116 with bit 6 clear and 1,320 armed on the paths real use takes); the
   context 14,716 B a lens.
3. **Two stock facts read at instruction level.** The processor's watchdog is fed only by the idle task and
   restarts a lens after about 16 s with no idle moment across all tasks (the seconds from the nominal clock:
   inferred); a blocking wait costs nothing; a busy second or five costs a late picture. And address 0 is 256 KB of
   writable memory, so a store through a null pointer does not fault there: every new or changed store's base was
   read in the built image and is checked first.
4. **The flash-readiness review (two readers, the installed image against the candidate): nothing that should stop
   a flash.** Both pins reproduce. **The whole difference C2 → C3 is 6 header fields, 16 branch words and the
   appended block**; the boot program and the flash-receiving ranges hash the same in stock, C2 and C3; nothing new
   runs at start; nothing of C3 survives a restart (bit 6 is clear after every start). The one new site
   (`0x00493DAC`), read instruction by instruction: reached only for an image container of a page built from the
   phone's layout — not a start path, not the flash path; with no owner open it reads a few bytes, writes and calls
   nothing and tail-calls the stock destroy with its registers kept. With bit 6 clear a version-1 program takes
   C2's renderers, the budget passes it at once, the late step is C2's, the copy hook copies as C2's. What it asked
   of the ritual is in `FORK.md` §7 now: the capability value `0xdff`, a page change at stage 0, the stage-4 and
   stage-5 checks, no stage 5 before both lenses and the phone are ready, and **before any flash run on a lens that
   is already on C3: a read of that lens's heap figures** (the flash tool's storage test allocates from the heap
   the larger context uses, and formats the storage chip if it cannot). The candidate and the lead's green offline
   gates are kept in `fws/2.2.6.10-cfw-58741c4a/` beside the rollback `fws/2.2.6.10-cfw-b3f04453/`.
5. **Damage's side of C3.** The model and wire: one general pass (two readers), a fix round (the budget's waits
   after an operation's closes, the hold-back to stage 3 with the row keeping the stored stage, every C3 form
   refused by name with bit 6 clear, eight new vector files, two seed sets), its comparison with the C's answers
   running. **The transitions (Select, Back, the Lock Screen's clock; an out half and an in half, stage 5 only):**
   built, read twice, fixed twice — a transition plays in full (its writes leave both owners open and show at the
   in half's next step or at LAND), no wrap animation starts while one plays, a refused half closes at once, the
   out half's PLAY is the gesture's first flush in the journal; at stages 0–4 the acts write what the tree without
   them writes (a recorded comparison). A Select at stage 5 is four flushes, 367 B (modeled). **Encode and Matrix as
   transitions built** (cell lists from a screen's text runs, the reserve's owner, no other cache write during
   such a run, an offline bound on a glyph program's walk). The contract gained, from all of it: §7.3, §7.4, §7.5,
   §7.9, §7.11, §7.12, §7.13, §7.14 (`e33d8338` … `71c414b0`). The next package's spec is ruled (Crush, Flip,
   Scramble, Matrix as scroll effects; **the ring list for Main's wrap, now its first stage**).
6. **His fast-scroll session on 0.81, read against the code (355 notches; counts measured, the mechanism
   inferred — 0.81 does not journal a stock message's arrival).** No report was lost, there or in any older pull:
   **"a lost report about every ten minutes" in §97 and the rulings before it was a misreading of the cause NAME
   `lost-report`, and §97.1's "the stock scroll message handled before its 115" is not what the data shows either.**
   What he saw: **13 late echoes** — in a fast burst the stock firmware delivers its scroll messages late and paced
   (a run of eight 194–240 ms apart, up to 2.3 s after the last report); the phone has cleared their owes at the
   burst's SETTLE and counts each as a new notch, so the list walked on by itself (6 rows after his last notch) —
   and **edge bursts**: 17 of 19 jumps where a lens goes on from the cursor before the wrap. The table repair only
   re-sent entries; the lens kept its list. **Ruled:** the mechanism built for 0.83 on the lost-report premise (an
   unowed message held until a report pairs it) is removed whole; the scroll owes are carried past the SETTLE for
   as long as the queue can deliver (about 20 lines on 0.82's rules); two counters for the next sitting; the fuzz
   gains the row at rest against the ring's count as a gate, with a base on his session's profile. The edge bursts
   have no small phone-side rule: the ring list at stage 5 is their cure.
7. **0.83's other lanes.** `WorkingCopy`'s close flushes a pending save (the one red test of §97.2). The `Scroll
   effect` row for Main (None, Depth, Slide, Fall; a programs-only re-make) built, read once, fixed. A Files test's
   order dependence was a race in the test; with it, a folder opened before the PC's channel is up is listed again
   when it comes, and a failed listing no longer reads as an empty folder. The notice's timer through its second
   fix stage. All on `wip/083-int` or waiting behind the scroll gate; nothing of 0.83 is staged — **his phone still
   runs 0.81; 0.82 is staged and waits for his install.**
8. **The night.** The glasses' battery ran out at 23:23 on 11-19 (LEFT's link ended); the hold-back rule held
   stage 4 back as it would for a restart and lifted it at 03:43 after the case-in — as designed.

## 99. C3 flashed on both lenses; APK 0.82 on his phone; the first sessions and the stage-4 trial (2026-11-20)

Everything here is from the flash tool's logs (kept with the image in the gitignored `fws/2.2.6.10-cfw-58741c4a/`)
and his phone's journal and log (under the gitignored `private/journal/pull-20261120-c3/`).

1. **The flash, on his word** ("Ok phone Bluetooth is off, go ahead and flash. Don't wait for me to say go for each
   step, just check each one to ensure it's good then do the next until the whole flash is complete."). The stored
   stage set to 0 at 12:21:35 (his phone's link down since 12:18:20, so the lease had lapsed); the PC service stopped
   and no build job running during the writes; link checks on both lenses 12:22–12:24. **LEFT 12:24:44–12:27:33: 6
   components verified in 142 s, 0 resends, back in discovery 38 s later, authenticated 12:28:37. RIGHT
   12:29:27–12:32:15: 143 s, 0 resends, authenticated 12:33:20.** Both logs equal the C2 sitting's line for line
   but for the image's path, its 893 blocks and its CRC (`0x0fe99152`, the readiness review's figure). **The
   installed image is the fork's C3 build, pin `58741c4a…`** (branch `c3` at `40100be`, not pushed); the rollback is
   C2's `b3f04453…` in `fws/2.2.6.10-cfw-b3f04453/`.
2. **The first session and a link loss that was not the firmware.** He had installed APK 0.82 at 13:13:28. 13:13:54,
   stage 0: `DamageCaps contract 2 features 0xdff`; RIGHT's uptime 2,489 s (started at its flash's end); arena 20 at
   61 KiB free with a largest block of 61 at the lease point (the review predicted about 62); 2M on both lenses; 11
   flushes, none failed. 13:14:06.9: LEFT's link "ended by phone" — a first for LEFT — the app's disconnect of RIGHT
   answered "Invalid request", and for 6.5 minutes the phone found LEFT and never RIGHT (the PC, listening only,
   the same) while the glasses showed stock's menu. **The cause, found by him: a phone reboot that morning had
   re-enabled the old G2CC app, which was taking the glasses' Bluetooth; he uninstalled it and restarted
   Bluetooth.** 13:21:53: the session back — the same build value, RIGHT's uptime continuous through both sessions,
   two page teardowns and the stock menu (the new site with no owner open, on stock's own paths), 57 flushes, none
   failed. The lesson for the next "one lens invisible": ask first whether another app on the phone holds the
   glasses.
3. **Stage 4 again, on his word** ("let's enable all the new hotness"), 13:26:43 after a two-minute rest: the 256 KiB
   cache asked and given, flags 0x4 → 0xc → 0x2c → 0x3c, each answered by RIGHT. **His trial (13:27–13:30), his
   words:** "It took a minute before it went from old style delayed input and jank to the new animated hotness but
   once it switched it worked pretty well. The wrap notch is still a little jank but the rest of the scrolling
   works." In the journal: Main opened 13:27:26, its list offered 13:27:38 (the atlas first, then 65,468 B staged in
   3 KB pieces — 0.82's form) — 12 s of phone-driven scroll once per session start, and the session had sat 42 s on
   the clock before (staging Main behind the clock is proposed to him, not built); then 58 notches drawn by the
   glasses, 13 edges, 2 taps, 248 flushes with none failed, no S skipped. **A local step took a median 36.6 ms
   (p90 38.1, worst 39.3; 2 of 306 steps folded) where 0.81 on C2 had about 42–44 ms** — the C2-path renderers in
   C3 cut runs and rows to the clip before walking them, as the readiness review read. 9 wrap motions: 5 whole, 4
   closed by his next notch (two after 1 step of 6, two after 5) — the "little jank"; its cure is the ring list at
   stage 5. Arena 13 at 130 KiB free with a largest block of 114, arena 20 at 62: C2's figures but for the larger
   context. No restart of either lens since the flash.
4. **Stage 5 is not armed.** It needs the phone build with the C3 branch (0.83). On the model's side its condition
   is met: every transition the phone ships, as its shell sends it, was put into 46 vector files, answered by the
   fork's C on the host and compared — 141 files, 9,338 lens-steps, 0 disagreements (`wip/083-c3` `65f85e3e`).

## 100. APK 0.83: the scroll rules, Main's scroll effects, the notice on the engine and the transitions in one build, staged; the ring list built and read once (2026-11-20 evening to 11-21)

Everything here ran on the simulator's model unless it says otherwise; nothing was flashed. The rulings are in the
gitignored `private/build072/C2-decisions.md` parts BU–CC and `private/c3-design/C3-decisions.md` parts AY–AZ.

1. **What 0.83 is.** §98.6–§98.7's lanes (the scroll owes carried past a burst's SETTLE, Main's `Scroll effect`
   row with None, Depth, Slide and Fall, Main staged behind the clock, the Files relist, `WorkingCopy`'s close), the
   notice box's timer and arrivals as programs the glasses play (`Popup ·` rows), and the C3 branch: the transitions
   of §98.5 (Select, Close / Back, Lock Screen; Depth, Warp, Flip, Fall, Glitch, Explode, Fade, Build, Encode,
   Matrix), which play at stage 5 only. With them two repairs: **the engine-refusal gate** (a refused engine message
   with more of its batch behind it is answered by the whole table again and one keyframe) and **the cache count's
   two rules on every cache write** (booked at send, counted at ack; the false keyframe a race in the count had
   produced is gone). The `Animations` page reads in `MOTION.md` §7's order: Scroll, the three tiers at stage 5, Popups.
2. **The integration's three joins, each pinned and read once.** Where the shell lanes met the effects lanes: the
   notice lane's cache writes wait while a glyph run holds the cache; Encode's lists, when they take the notice's
   slice of the reserve, make its programs leave the books and they are written again after the hold; **the notice's
   tags moved to `0xE000 + n`** — in the shared `0xC000` range a transition's END record could close on a live notice
   timer's tag whenever the two counters matched (they live as long as the shell, not one session). The read's one
   finding was a test's: the stage-5 walk had been made to wait out each notice's timer, so no gesture landed inside
   one (161 acts → 133); it now compares with the timer's areas left out while it draws, and holds 39/45/35/42 again.
3. **The focused read of the gate and the count, and its fix stage.** The gate's span and the batch-14 re-send's span
   keep a time floor (two reads can be answered before RIGHT handles a batch, and the refusal then read as alone); a
   mode-26 repair always asks its keyframe (the flag that tried to save one is removed: a transition half refused on
   RIGHT costs two keyframes on the link's order, one on an instant link); no repair at a read whose flags show BIND
   gone; **an acked atlas write RIGHT never took is sent again at a re-base and at a carried rebuild** — before, such a
   glyph could stay wrong on RIGHT alone until the atlas was next reset; after, about 0.5–3 s (modeled), one 136 B
   message and a keyframe in the typical case. The sequence fuzz's one red sequence (424201267) is declared exactly
   (a standing judgement on an induced refusal of a message that was not the repair's own): 8,000 sequences at the
   four bases and 2,000 on his profile, 0 failures. `FIRMWARE.md` §6.7 (P1, P9), §6.11 and §7.11 say what the code does.
4. **Ship vectors for what 0.83 sends at stage 4.** Main's scroll effects and the notice's programs, as the shell
   really sends them: 38 files (30 scroll, 8 notice; 910 steps), filled by the fork's C on the host — no refusal, the
   other 171 byte-identical, `tools/verify.py` 45 of 45 at `58741c4a…` — and compared: **209 files, 12,064
   lens-steps, 0 disagreements**; the re-play row holds 114 acts. What the files showed against the brief's
   expectations: at 480 his eight rows fit and Main does not wrap there (the wrap's programs are at 288 and 352); the
   uncover of a notice carries no CLOSE; a notch under a notice box is passed on by the hook; None's one-step pan
   sends the COMMIT's body only.
5. **Two tests failed once each under four lanes' load; neither was left on "load".** (a) An Encode Select row: the
   transition rig's `up()` returned with the notice lane mid-way and a program's write landed in the recording (3 of
   20 alone; 20 of 20 once the rig waits for the idle lanes). The product question behind it — a notice program's
   write sent and not yet acked when an Encode act's lists take its slice — was built as a deterministic sequence and
   holds (the late ack marks nothing written, the programs are written again after the hold with no input, the count
   stays right); two rows keep it. (b) A quick-Back row, "LEFT belief != glass at (18,6)": not reproduced by CPU
   contention (60 of 60), **reproduced with LEFT's engine 30 ms behind RIGHT's (2 of 10, one with the same message)
   and gone by itself after 0.1–0.25 s** — the shell learns a half's end from RIGHT's body alone, and the two rigs
   that play transitions compared panels at the shell's quiescence. Both now ask, in the evaluation that reads the
   panels, that no lens still draws a transition's half. **The lesson (§30's class): a rig that compares the glass
   asks the glass's engines too, per lens; a one-time red is traced to a mechanism before a build goes on.**
6. **The mutation list is one list of 438 rows, every one applying** (the effects lanes' 145 rows in; 52 run at the
   merge, five not caught as written and corrected — two of them older rows that had stopped seeing their guard at
   earlier stages; the fix lane's nine). `burst-gate` stays: after a burst's last adopted notch about 250 ms are
   held by it alone (caught on a re-made pin).
7. **The gate on `f81afd38`:** core 243 classes / 2,032 tests, desktop 14 / 53, 0 failed; `--selfcheck` twice;
   `--motion-check` (8 programs, 3 notice programs, 28 transitions, Main's scroll effects) and `--local-check` (128
   cases) hold; the snapshot's 94 + 66 scenes at 0 px outside the mask; lint 0; the node tests 200; the APK's wiring
   check; the tools' self-tests. **Deployed: the PC runs 0.83 since 11-21 06:00; APK 0.83 is staged for his install;
   his phone runs 0.82 until then.** Stage 5 is armed only on his word after that install (`FORK.md` §7's checks).
8. **The ring list (stage DM-0, for the build after 0.83).** Built on `wip/084-dm0`: at stage 5, where Main's paint
   wraps (his eight rows: 288 and 352), the list is bound with LIST-RING, the strip carries margins of the other
   end's rows and no wrap record, and the phone's adoption and tap rules measure the cursor modulo the count. On the
   model: 4,000 ring sequences, 3,123 wrap notches fired on the lens and adopted, no wrap PLAY; his profile's ring
   half has no lost or snapped-back notch at the list's end against 47 in the plain half; the staging writes 3.4–4.8
   KB less at 256 KiB. **Its first review pass: nothing that should stop it; no tap can act on a row he does not
   see.** Ruled from it: the fallback wrap PLAY on a ring staging and the "no wrap PLAY while a transition is in
   hand" guard are unreachable (LIST-RING goes ahead of the SETs, no plain LIST is written for a ring staging) and
   come out; a pitch-only LIST built ahead of its use comes out; the stale-cursor adoptions that rose on a ring list
   are the rig's start race showing in both directions (the phone follows RIGHT's cursor; one notch uncounted, no
   jump); `FORK.md` §7 gains one line (a stored stage 5 is lowered before the phone reconnects between the two lenses
   of a sitting that changes the capability bit). Its merge onto 0.83's tree and fix stage are running; then the
   second pass, ship vectors for the ring forms, and the fast-path fit as its own stage.
9. **Reddit in Feed (§91.5's open question, answered 11-21).** Reddit ended its public RSS feeds on 2026-11-13
   (announced 2026-09-30; read in two news reports) and is closing its public API. Measured from the PC on 11-21 with
   a neutral client name, one request a minute: `https://www.reddit.com/r/popular/.rss` answers HTTP 404 with an Atom
   body titled "Not Found" through the VPN and on the direct path alike (the two requests left by different public
   addresses). So it is not this network path; the last good fetch (11-17 11:45) fits a staged shutdown (inferred).
   Nothing changed: the Feed keeps its last Reddit items with their age and the engine asks again every 15 minutes.
   What takes the source's place is Adam's call (`FEED.md` §2; the suspension of Feed work stands until he says).

## 101. Stage 5 on his glasses; APK 0.84: the ring list, the fast-path fit, Crush and Flip, a new Matrix, sub menus for Animations, the transitions' end rule (2026-11-21)

Everything here ran on the simulator's model unless it says "measured"; nothing was flashed. The rulings are in the
gitignored `private/c3-design/C3-decisions.md` parts BA–CI; each stage's report is beside it.

1. **Stage 5 armed on his word** (12:41, APK 0.83 installed that morning): `c1=5` and a session start; RIGHT's flags
   0x3c → 0x7c. **Measured over his first 22 minutes:** 139 transitions; flags 0x7c on all 333 telemetry reads; field
   40 (the effect slots' owner) 0 at rest and 0x4 / 0x8 / 0x8c during transitions; field 41 (stack free) 776–944
   against the 132 it needs; no reset, no hold-back, no refusal, no failed report. His verdict the same hour: the
   effects are approved as they look, with two amendments (items 6 and 7).
2. **What that session showed, each measured in the phone's journal:**
   - **119 of the 139 transitions ended by the phone's backstop** ("no in-half body by its nominal end plus one
     period"), the in half's report arriving a median 75 ms after it; 118 had drawn every step, one was closed at
     step 3 of 5. RIGHT's out half ends about 195 ms later than the rule counted from the out PLAY's ack. **The rule
     now counts from RIGHT's out-half body** (plus T periods and 500 ms; without that body the acks' rule with 750
     ms): replayed on his times it ends none of the 132 whole in halves early (stage TR1; `FIRMWARE.md` §7.11).
   - **A flush that carries a motion PLAY spent a median 170–216 ms inside the phone's own write call** (10–15 ms for
     other flushes): after the bytes leave, the phone's mirror re-runs the glasses' engine per pixel and the serial
     image lane waits. The mirror's loops are cheaper now with byte-identical output, pinned against the plain loops
     by a replay (stage ML1; on this PC an out PLAY's apply 3.4 → 1.35 ms, a PLAY-AFTER frame 2.9 → 0.2). The same
     loops run 70–93 times slower on his phone than on the PC; the debug build is suspected (not measured): **the
     APK's `release` variant (same key, not minified) is the next thing to try, with him there.**
   - **Warp's and Flip's out halves took 58.6 and 60.3 ms a step in a 45-ms period** (one step folded each time, and
     the glasses' message task starved: 7 in halves started late, the worst 240 ms). Their fit is raised to those
     figures: at his Select (450 ms, 10 frames) they play 3 even steps a half (stage X1MX2).
   - **Two acts of 262 and 299 ms of the phone's loop** were Selects with Encode, whose plan is built in the act's
     handler with each program's cost worked out about seven times. Listed for the next stage (item 9). An adjust
     notch in Settings painted the content twice — once now; the phone's glyph-coverage answers are kept per face.
3. **The ring list for Main's wrap is through the protocol** (two general passes, two fix stages and a follow-up, one
   focused read and its fix): the batch-14 re-send writes no LIST; a scroll refused 19 is no repair evidence (cause
   `owner`); a report handled while a cover is up is not "in front" whatever the last pump told the rules; the
   riding LIST has an end-to-end case again. **The fork's C filled 22 more ship vectors and the model equals it: 230
   files, 14,120 lens-steps, 0 disagreements.**
4. **The fast-path fit** (`FIRMWARE.md` §7.12): at stage 5 Main's Depth plays 19 steps at a 16-tick period where C2's
   fit gave 5–7 at 39–59 (three modeled coefficients; the 114's field 9 corrects the period on glass).
5. **The sequence fuzz ran a 47-ms motion in every sequence; it now also runs his two real timings** (6 steps at 46
   ticks; 19 at 16): 8,000 + 2,000 sequences each, 0 failures, with three more exactly-declared classes (a tap inside
   a COMMIT's held wait acts on the row the cursor names — S33's shape at every such wait; the badge in the refused
   LIST's shadow read; a stated residual reaching liveness). No rule changed for them.
6. **`Animations` in Settings is one row per tier, each opening that tier's sub menu** (his word: "a sub menu for
   each tier, rather than dozens of options in one enormous list"); inside one a row drops the tier's name. No
   stored key, default or row behaviour changed (`DESIGN.md` §4.2).
7. **Matrix is rain that wipes** (his word: "rain-like vertical lines of characters … those lines should wash away
   the screen we transition from and create the one we are transitioning to"): on the installed verbs — drops
   enter over the old screen from the act, then the same columns fall on with the old screen below every head and
   the new one above every trail. One phone rule is bent at one step (`FIRMWARE.md` §7.11). The rain sits at the
   nearer of the two screens' planes (the Lock Screen's 0).
8. **Also in the tree:** Crush (his design) and Flip as Main's scroll effects at stage 5, on one shared ease-out
   split at the step nearest half, with the pitch switch between program forms; the switcher's wheel, its offline
   half only (cell records, the drum's programs, strips — nothing bound; at stage 5 the switcher's panel gains a
   black margin of its depth, and below stage 5 the centre band's plane region now follows the band as painted:
   the old fixed region put the top inner rule 8 px apart between the lenses on a face whose band is not 88
   rows); the list holder (`ListBind`, Main its only instance — a refactor that changes no byte, shown on the
   shipped acts, the goldens, the local check's files and the fuzz key for key); `tools/ladder.py` (item 10).
9. **Not done, said plainly.** (a) **No filled vector holds Crush's, Flip's or the new Matrix's programs, nor
   Warp's and Flip's at the raised fit: 18 shipped acts are under a named exception (`MX2_MOVED`) and the vector
   lane's inputs were being written when this record was made** — on his glasses those effects are checked by the
   model and its pins only. (b) Owed reviews: Matrix's second general pass, the focused reads after Crush's and
   Flip's two fix stages, any pass of the list holder beyond its instruments. (c) A known defect: a scroll effect
   changed through several values in one go under a cover comes back as the first value for a moment; its fix
   and Encode's plan computed once are a stopped stage (`wip/084-x3b`, work in progress). (d) Main on one strip
   with per-row band slots (`wip/084-k12s1`, work in progress), window lists, the wheel bound: the builds after.
   (e) Four tests fail about once in a hundred runs or once in a whole-suite run with no change of theirs
   (`MotionTransportTest` AH1 and `aDraw2HoldBack…_C1Q`, one transition shell test, `GlyphSubsetShellTest.
   aReBaseThatSwallowsAReSendKeyframes` — 12 of 12 passes alone): their rigs decide on a race; not yet read.
10. **`python3 tools/ladder.py state|4|5`** sets the phone's ladder stage and arms it without a Claude session
    (`DAILY.md`): stage 4 is the way back if stage 5 misbehaves on a day nobody can send the probe.

## 102. APK 0.85, staged and installed 2026-11-27: window lists, the wheel, Matrix and Scramble played by the glasses, deflated cache writes, Music, Games and Settings on the PC's record, the health view (2026-11-22 → 27)

Everything here ran on the simulator's model or the PC's rigs unless it says "measured on his glasses"; nothing was
flashed. The build is on his PC and phone since 2026-11-27 (item 3); nothing of it is reported from the glasses yet. The rulings are in the gitignored `private/c3-design/C3-decisions.md` parts
CJ–FR and the stage files under `private/c3-design/`, `private/build084/` and `private/build085/`; each stage's report
is beside its brief.

1. **What 0.85 carries beyond 0.84** (`main` `f9ddf1b4` → `e2147fac`, versionCode 85):
   - **A window's own list played by the glasses** (K1-2, stages 1–5): at stage 5 on a 256 KiB session a window's list
     of two rows or more is staged and bound as list 1 beside Main's, its rows kept current, each app with its own
     `Scroll effect` row; Main on one strip with band slots per row (its region about 100 → 65 KB on the test rows,
     measured on the rig). The fork's C answers its vectors as the model does.
   - **The switcher's wheel drawn by the glasses** (C3 DW): its pictures resident at the end of Main's region, bound as
     a third list while the switcher is open; the `Switcher` row (Drum, None). Its vectors compared at 0.
   - **Matrix as Main's scroll effect** (C3 DM-2a with its fix stage): Depth's move with noise glyphs raining down
     through the rows, one picture on both lenses, its records part of Main's staging (`FIRMWARE.md` §6.9, §7.11).
   - **Scramble as Main's scroll effect** (C3 DM-2b with its fix stages): the rows stay in place and their letters
     change in random order to the new ones, one seed for both lenses; its records (the rows' cells and private copies
     of the glyphs they use) part of Main's staging as Matrix's are, so the first staging at 256 KiB is 57–78 KB with
     the PC's faces (counted offline), about 7–10 s on the phone's link (modeled; `FIRMWARE.md` §6.9). After a row's
     text changes its noise sits on the earlier letters until Main is staged again; the settled row is exact. A play's
     body counted above its planned steps is noted in the journal (`DAILY.md` says how to read it).
   - **Every cache write that shrinks goes deflated** (C3 OM): since 0.83 a record's later pieces had gone plain
     (deflated later pieces: 279 of 499 on 0.82, 0 of 62 on 0.83, measured on his glasses); now each goes as mode 25,
     and a refused one is a missing write the count finds and writes again (`FIRMWARE.md` §5.9). Modeled on his
     records: about 1.1 s less link time at each session start and each wake. A refusal on LEFT alone is not reported
     (§5.7's class): the sign is text or a row that differs between the eyes and stays.
   - **The transitions:** each fills its tier's length (Warp and Flip 444 and 448 ms of a 450-ms Select, modeled); the
     rain's plane never behind Global `Depth`; a scroll effect changed in several steps under a cover is switched once,
     on the return (§101.9 (c)); Encode's costs computed once an act.
   - **Music:** its first half (S1-4: on the PC's record, the PC as an output) and its motion update's stages L and S —
     the progress bar and Scope played by the glasses at stage 5 (`MUSIC.md` §14).
   - **S1-5:** Games and Settings on the PC's record, the Settings page in the browser, the old phone–PC sync removed
     (code and tests 1,640 lines smaller); `Profiler`, `Diag overlay` and `Head tracking` removed, `Battery alert`
     hidden (his word of 11-23). The record's migration runs at the PC's first start on 0.85.
   - **The health view** (R-b, `REPLAN.md` §17.4): the PC's health record as thirteen lines on a page of their own, the
     phone's own lines sent to the PC, a tag in the glasses' link cell.
   - **The links:** a lens the phone still holds a link to is connected by its remembered address (BL, after the
     morning of 11-25); a wake from Silent Mode keeps both links and asks the start gates again (BW).
   - **The test rigs:** reads of the shell's collections on its loop, one shared clock, tests that decided on a race
     made to decide once, the "Open on PC" opener a required argument (a test walk had opened a file-manager window
     on his desktop), temp folders under the build directory, the walk's stalls a failure; a pong's ping answered
     before its number is written. Two findings of the rig, cured, neither in what runs on his devices: the
     simulator's slow-glass test hook (set only by tests) could draw a step early and count it again (decisions FM,
     FN); the ship capture could place a ring input one step early, its read and its input in separate holds of the
     model's lock (decisions FR).
2. **The battery on `e2147fac`** (2026-11-27, 09:23–11:14 CST, measured on the PC): the core suite 2,276 tests and the
   desktop suite 77, none failed; the conformance step 278 tests over 268 vector files, every file filled by the
   fork's runner, the model agreeing with the firmware's C at 0 mismatches (18,734 lens-steps); `LocalSequenceFuzzTest`
   59 at each of its three timings and in the gate's fuzz step; the oracle walk twice; `--selfcheck` twice, ALL CHECKS
   PASS; `--local-check` and `--motion-check` ALL HOLD; the snapshot judge twice, 99 PC and 98 phone scenes, 0 px
   against `11cf6103`; the games, feed, music and epub checks pass; the phone build and `check_apk_wiring.py` exit 0;
   node 217 of 217; the five selftests; the mutation list 752 rows, all applying; lint 0; no `oom_kill`. The upgrade
   check on a fresh copy of his PC data: 23 checks of 23 (11:14).
3. **Staged and installed 2026-11-27, on his word** ("Stage 0.85", 11:47), by `DAILY.md`'s way for a deploy that
   changes the record, from `main` `34d97e25` (the battery's tree and the documents). Both artifacts were built before
   anything of his changed; 0.84's jar and APK went to `~/.damage/backup/`, and `record.json`, `oplog.jsonl`,
   `state.json` and `record.seq` to `pre-0.85/` there, copied with the service stopped. The PC's first start on 0.85
   (11:52, measured): the record opened with its epoch kept, 51 entries; the migration wrote 13 Settings rows, 19 Music
   and 54 Games from the PC's store; no error line. The 0.84 phone connected at once and the PC said `different builds`
   for games, music and settings (the app lane's protocol is 4 on both builds); the PC's setup log shows the staged APK
   fetched at 12:29 and the phone's lane back with no difference said. What he is asked to look at: `REMINDER.md`.

## 103. APK 0.86, staged 2026-11-28: a window's list loaded during its opening transition; the text-rate probe; the end design of the lists sized, not started

1. **His look at 0.85 (2026-11-27).** Matrix and Scramble on Main: fine. On every other window the scroll effects
   looked "much worse" (K1-2's smaller form: the selection box still, the row's second text gone during the motion),
   and "the first couple notches of scroll after opening an app or window don't use the animation". His rule, the same
   day: consistency across the whole WM, every window as good as Main, and no interim form that leaves the same
   problem for later. From his journal (measured): a window's list was offered a median 1.96 s after the act over 14
   opens (1.42–2.86 s); one open traced note by note showed the load starting only after the transition's end and one
   fixed 500 ms re-ask of the stage check — about 1.4 of 1.8 s.
2. **The reads** (reports under `private/c3-design/`; rulings in `C3-decisions.md` Parts GA–GP). `C3-WF2-read.md`: band
   cells give Main's pixels to lists of 3 to about 30 rows (modeled); a larger cache is a format change and a flash
   for 64 KiB at most. `TX-spec.md`: the fork already draws glyphs by runs, so the number that decides whether the
   glasses can draw a list's text rows themselves needs no firmware build — a probe measures it; its §1.3 holds the
   thresholds; the whole firmware text stage is sized there (modeled), one flash sitting. `OF-spec.md` (every window's
   list by Main's code): SHELVED on his word — the lead had started it on a misreading of "fix it properly", which
   meant the agreed plan carried out in full, not a new interim build.
3. **The plan he agreed (11-27):** 0.86 = the load-order fix and the probe; after the probe's number a staged plan for
   the end design goes to him with the specs' prices; nothing of the firmware text stage starts without his word.
4. **TXB, the probe `txbench`** (phone code only; `TxBench.kt`, `TxBenchRun.kt`; reports `C3-TXB-built.md`,
   `C3-TXBF-built.md`): `probe txbench=<list>` plays six test programs five times each on slot 2 (about 35 s) from the
   free span above Main's staging and writes `txbench` notes and `motion` reports (tags 0x9…) to the journal. From
   them: X_off = (B1 − B0)/512, X_text = (B2 − B0)/512, R_pic = (B2 − B0)/(B4 − B0). **The ask to him:** stage 5, Main
   in front and quiet, Main's `Scroll effect` not Scramble; open the list once in the session (Settings → Global),
   back to Main, then `python3 tools/glassdrive.py aphone TOKEN probe:txbench=global`, hands off about 35 s. Built,
   reviewed, fixed, its vectors filled by the fork's runner; landed 11-27 22:12.
5. **LO-1, the load order** (`private/packs/LO-1.md`; reports `C3-LO1*-*.md`): a window list's records are written
   inside the opening transition's run; the stage check is read at the last ack, a short reading asked again once
   after 150 ms and then at 500 ms; the wheel's block waits behind a window list that is owed. Built, two review
   passes (no defect in its product code after the fix), one focused read; the twelve ship acts it moved were filled
   again by the fork's runner and compared at 0 mismatches. Its last chain had one red, the rig's capture of
   `v5-ship-ring-burst-352` (1 in 300 alone). Caught twice in 300 with the failure text carrying RIGHT's slot 0
   (measured): the test rig's wake loop reads its clock outside the model's lock, so a pan could draw one step and
   fold the rest, and a wait for "a pan in motion" never saw one. Test-only cure (`3bf8935b`: the wait is met by the
   recorder's count; the two other waits of that shape too), watched 3 of 3 red on the old wait and 3 of 3 green,
   then 300 of 300. Staging on a rest in Main (LO-2) is not built. **Staged 2026-11-28 03:29–03:32** from `main`
   `8edbfb1d` after the whole battery on that tree (01:40–03:28; the counts: `REMINDER.md`): both artifacts built
   first, 0.85's jar and APK to `~/.damage/backup/`, the record files to `pre-0.86/`, the PC's first start with its
   epoch kept and no error line. The install is his.
6. **Owed, and what it cost.** After the reset of Mon 2026-11-30 15:00, with other changes: the local-rules race
   (Part GJ 6: cure (a), the fuzz harness's lane model on LO-1's timing, seed 100101104 at `stage5`) — his word of
   11-27, "can wait until Monday"; the K12S3a rate job; the rig's clock read moved inside the lock (it touches every
   test on the rig); `FIRMWARE.md`'s statement that glyphs go "a pixel at a time". Declined and listed: Page staging's
   first strip behind the wheel's write (GP 2). His week reached 100 % on 11-27 about 15:20; from there the lanes ran
   on his usage credits: $125.00 at list by the ledger (21 lanes, 15:22 on 11-27 to 01:37 on 11-28, measured), the
   lead's own turns beside that. The live handler stopped at its $185 cap on 11-27 21:11; the lead took its results.

## 104. 2026-11-29, no build: the end state designed and written (`final_form.md`); the order of work re-ordered against it (`REPLAN.md` §18); four old sessions that had used his usage credits ended

The glasses, the PC and the phone are as §103 left them.

1. **The end state.** Adam asked for the design of the system's final form, from his scrapped `aria2`, Damage and
   his notes on his home (three Opus readers left cited packs in `private/swarm/`). After three rounds his verdict:
   "I love it! I think this design is perfect!". It is written whole in `final_form.md` on his word (`0e5963d0`),
   then audited against its sources and corrected on his second word (`c86b76fe`); what is specific to his home is
   in a private annex. His six rulings, and the scope rule for older rulings (the glasses' exclusions bind the
   glasses, not the whole system), are its §0.
2. **The order of work, re-ordered** (`REPLAN.md` §18, which wins on the order from here). His order: the glasses
   interface first, to the state of his showoff video; then the remaining glasses windows; then the system entire;
   nothing built that will be built again. To the lead's route and five calls he ruled "Yes to everything you
   proposed/recommended": S2 and S3 behind the glasses work; a new window built glasses-first as a headless core
   with its presenter; Mail, SMS and chat as one Messages window; the next firmware build one build (Pulse, the
   firmware-owned chrome, the text stage if the probe picks it); a lint rule against new imports between the kernel
   side and the glasses side. The documents that state the order were brought to it the same evening.
3. **What had used his usage credits with nobody at the keyboard** (measured, from the session transcripts). The
   lead session of 11-17 was still open, with eight Opus sub-sessions of 11-19 to 11-21 alive inside it, each
   holding 390k–782k tokens and leftover background wait commands. At 03:57 on 11-29 Claude Code stopped those
   commands ("the system is running low on memory"; the kernel log has no `oom` line); every stop sent its owner a
   notice; each sub-session woke, summarised its whole context (4.53M tokens together: about $18–23 at list,
   modeled — a summary's own usage is not in a transcript) and replied ($2.20, measured). "You've hit your monthly
   spend limit" is logged at 03:59:20. Three more idle sessions were open; all four were ended on his word at
   19:34. Not the cause: the lanes (the ledger's last run 11-28 01:00), the handler (the API key's credits), cron,
   Damage's own calls. Not explained: 18:06–19:03 the same day, when he saw the balance fall and no session on the
   PC logged a request.
4. **Where the usage goes, and the test cycle he asked about** (measured from 365 session transcripts since 11-17
   and the commits since 11-10; put to him, nothing ruled). At list prices the sessions come to about $6,700:
   sessions that changed product code $2,845, sessions that changed no source (reviews, reads, packs, comparisons)
   $1,759, the lead $1,281, sessions that changed only tests $816. By kind of token: re-reading context 53 %, writing
   it 26 %, output 21 %; whole-context re-writes after a session's start $891 — $685 of it sessions woken after
   their turn had ended, $122 foreground commands that ran past five minutes; waits polled inside a turn $76. Of 143
   commits whose subject names a fix
   and that touch code, 45 change only test files; their recurring cause is one class, a wait in a test rig that
   runs the shell, the lanes and two simulated lenses on real threads and a real clock. In the test-only fix commits
   assertion lines went +483 and −91: the tests were not weakened to pass. One whole run of the core suite logged
   67 minutes, the battery 108. His rulings on the lead's proposals: item 6.
5. **What it cost.** No lane on the plan; three reader lanes $17.18 at list; the lead's own turns are in
   `private/RESUME.md`'s lines of that evening (from its transcript). All of it on his usage credits, his week being
   at 100 % since 11-27.
6. **His rulings on how the work is run** (the same evening: "I agree with 1-3, and A B and C, and possibly 4 if it
   doesn't take too much time or tokens or saves a significant amount of either"). They are rules now, in `CLAUDE.md`
   (Gates; "Running builds on this machine") and in the builder's agent file: a red is triaged before it is diagnosed
   (its class alone twenty times on the new tree and on the base tree; an intermittent red on both goes on the flake
   list and blocks nothing); a cure that changes no product file re-runs the classes it changed, not the battery; the
   core suite is split by measured time (a session's gate the fast set, a merge everything); no session is woken or
   left open — a lane is one turn, and what follows goes to a fresh lane with its state file (item 4's $685 and $122
   are the measurement behind it, refined that evening); a second review reader only where a count of accepted
   findings says it finds things; on his usage credits the lead keeps the handoff current and he compacts before a
   pause. The controlled clock for the test rig is conditional on a sizing read. The whole mutation sweep was not
   ruled and stays the owed item it was. The tooling still to build: `REMINDER.md`, Next, item 0.


## 105. 2026-11-30 → 12-03, no build: C4's phone side built on branches, two landings, how the work was run, and the week's meter ending on 12-03

Nothing in this section reached his devices: no APK was staged, no jar deployed, nothing flashed. Figures are
measured on the simulator, the PC's rigs or the PC's host harness for the fork's C, or modeled where said; none is
from the glasses. The lead's dated decisions are `private/build087/decisions.md` (D1–D155).

**105.1 His rulings.**
- **2026-11-30.** C4 has his go: text rows on every window (ROWS, ladder stage 6), Scramble's roles, the tighter
  glyph walk, Pulse (stage 7); no firmware clock. No release for a small change: it rides with C4's APK, the
  `release` variant. Nineteen animations are ruled — thirteen transitions (The Batman, Melt, Fire, Squeeze-pop,
  Swarm, Vector 3D, Hyperspace, Lightning, CRT off/on, Dust, Shatter, Hologram, Wobble) and six scroll effects
  (Phosphor trails, Split-flap, Shimmer, Arc, Dust, Drum) — with no option menus per effect; each family ends in a
  simulator clip he sees before its engine code is frozen; one flash with what is built, reviewed and seen by then.
- **2026-12-01, on usage** (the rules are in `CLAUDE.md`, "Running builds"): lanes batch their calls, no model
  waits in the build queue, the readers' count; refused, anything that takes context from a lane ("context
  matters"). Long machine runs are run by the job and read by a fresh lane. On the first five clips: "it all looks
  great!!" — the look of The Batman and CRT off/on is ruled.
- **2026-12-02.** The film tool "will do the job"; the video's choreography is his own. "The reader and tmux
  scrolling upgrades come before the video" (they "are essential, they must be smooth and responsive", the large
  images in his books included). The order: C4 and the flash → the remaining animation families, Music's
  visualizers, Pulse → the scrolled bodies (`private/build087/SCR-size.md`, S1–S5) → the consistency pass → his
  video → the lyrics upgrade and the remaining windows. A question about his settings is answered from his
  journals first (his height is 352 in every window, measured). A fourth build slot, and more "as reasonable …
  without freezing my computer". **16 GiB is a soft cap** ("allowed to finish but nothing new takes even more
  memory until back under the soft cap"); the kernel's ceiling for the group is 20 GiB (the lead's number). Every
  agent and job stays tracked with a ceiling.
- **2026-12-03, about 17:00, the meter at 100 %.** A small credit "not so that you can continue working, but so
  that you have more turns so you can wind down cleanly and still do whatever doesn't use tokens"; reading the
  result files and bringing the documents to date are part of winding down.

**105.2 What was built and where it is.** On `main`: the landings of 12-01 (C4's stages K1 and K2, the race cure,
the popover's first stage, the film tool's first stage, documents) and of 12-03 (the film tool's cue sheet and
verdicts; SCR S1 — Tmux's scrollback on the kernel's slide with 100 context lines and Reader laid out from its
images' headers, the first flush of a notch that brings a figure into reach 517–1,043 B → 110–163 B, measured on
the rig at 352). Merged on the integration branch and not on `main`: Music L2 and the first animation family A1
(105.4). On branches, built, reviewed and waiting for a merge
stage: K3 (`wip/087-k3`), K4 (`wip/087-k4df`), K5 (`wip/087-k5g`), FZ (`wip/087-fz`), the lyric wipe W
(`wip/087-wf`), the popover line P2–P4b (`wip/087-pop4b`), AK1 (`wip/087-ak1c`). The fork: `c4` (`0bfb369`,
features `0x3dff`) and `anim1` (`88204a1`, `0x11fdff`, the candidate's source), local and not pushed.
- **K4** (every list on text rows behind stage 6): a window's list resident beside Main's; a list of 33–64 rows
  that does not fit as a window of 48 or 32; Matrix on text rows by his words in `MOTION.md` (the rows move one
  place under the rain); a cut third line placed once at every stage. Its nineteen recorded ship acts were filled
  by the fork's host runner: 19 of 19 on both firmware builds, no refusal, no step passed over; Matrix draws 10
  steps a notch at 28.1 % of the engine's budget at most. Matrix's frames at 352 are 9 steps (modeled) against his
  bar of 19: the fit prices a step at about 28 ms where stage 5 measured about 10 ms on his glasses, so it is
  fitted again from RIGHT's step times after the flash and the rain is not thinned.
- **FZ** (the differential fuzz for ROWS, the roles, `box` and PULSE): 840 files, 1,187,282 lens-steps, no process
  ended early and no mismatch between the two firmware builds; a second set of 260 files had 5 disagreements, all
  of the trailing-check form the model states as its limit. The host harness has no bounds instrument (owed to
  the fork's next tool lane).
- **The film tool:** its simulated transport needed a mirror of its own, as the phone's has; without it a batch
  written while a slot draws closed a play.

**105.3 How the work was run: what was learned.**
- **The count before the diagnosis works, and has two traps** (the lead's own, 12-03): a count folder's
  `compile.rc` is not a run (a partial count was reported as 6 red of 7; it was 6 of 6); and two counts, or a
  count beside any other gradle run, never share a tree (each run clears the tree's result files: 13 runs were
  lost). Rows and counts run in clones.
- **The build lock is taken per run, in three classes** (a lane's run or a gate step, then a count, then a
  mutation row), with four slots. Measured 12-02 20:23–23:22: load median 11.8 and p90 20.7 of 24 threads, the
  group at 12.5 GiB at most, no `oom_kill`: the count stays at four. A whole gate beside rows and counts takes
  about three hours.
- **Every job gates a lane start on fewer than six running lanes, and a lane's name is used once** (a name used
  twice collided).
- **A signal goes only to a process the sender started** (a stray one ended another job's run; the role files
  carry the rule).
- **A removal written with a variable is refused by the harness and is never worked around:** a job starts only
  where its folders do not exist.
- **A stage's `runs.sh` is read before it is trusted:** one had its clone command behind a `#` on the same line,
  and its snapshot pair did not run until the lead ran the steps as a job of their own.
- **A branch with several row files gets them all spliced before the list is checked** (a landing stopped at 882
  of 884 rows applying).
- **One post-fill for K4:** K4 was built on K3's line ahead of the popover's landing; K3's seven ship vectors are
  replaced by K4's nineteen in K4's one post-fill commit.
- **Reviews corrected the lead twice on Matrix:** his own words decide the look (the rows move under the rain),
  and of the 1,572 notches checked, Matrix's are 350.
- **Usage:** about $20 of Opus lane work is 1 % of his week (measured 12-01); the week stood at 26 % after twelve
  hours, at 96 % on 12-03 10:25 and at 100 % at about 17:00. Each tracked background job that ends wakes the lead
  once: near the end of a week no lane is chained behind a machine job, and machine runs go into few jobs.

**105.4 Open at the stop** (`REMINDER.md`, Next, "From here"): the whole gate over Music L2 and A1 on the
integration branch ended red on 12-03 at 19:15 in three tests —
`GlyphSubsetShellTest.anAtlasMessageRightNeverTookGoesAgainUnderAKeptAtlas_B1` (the `shell` step),
`ConformanceVectorTest.theShipVectorsHoldTheProgramsTheShellSends_X3D` and
`StagingTest.aLostStageWriteIsReBasedBeforeTheNextStrip` (the `vec` step) — all three green in the same gate's
whole-suite step on the same tree (2,397 / 0); `main` was not moved; each class is counted alone, twenty times, on
that tree and on `main` before anything is diagnosed, and while the integration branch holds the two merges no
other landing goes through it (these documents were merged into `main` by hand, on lint). Then: K4's one more
recorded act; the mutation rows not
caught, one lane for all; the merge stages K3 → K5 → K4 → FZ → the popover line → AK1; the documents stage; the
battery, C4's APK and the fork's verification; the flash sitting, which is his.

**105.5 The machine-only days, 12-03 night → 12-05** (his word of 12-03, about 23:00: "it would be a good time to
try and get through as much no-token stuff as we can"; no lane ran; measured on the PC's rigs and on the fork's host
harness, `oom_kill 0` throughout; the lead's decisions D157–D162).
- **The whole mutation list** (owed since 0.77's tree): `main`'s 867 rows at `82e2748a` — 823 caught, 32 declared
  without a pin, 2 that no longer compile (`FR2-F1-no-drop`, `band-in-place`), 10 not caught; K3's and K4's 164
  rows on K4's final tree `06298f38` — 154 caught, 10 not. About 29 hours, in four streams beside the other runs.
- **Whole suites on the six branch heads that wait for a merge stage:** K4, the lyric wipe, the popover line and
  AK1 green; K5 and FZ red in `WindowListShellTest.aReorderOnScreenIsReStagedRowByRowWithTheMarkKept_K12S3b`. That
  class alone is red 20 of 20 on K5's, FZ's and K3's heads and 0 of 20 on `main`'s code: K3's line leaves the test
  red and K4's line carries its cure, so K3 lands with K4. A stage's gate runs the fast set; this test is in the
  slow set, which only a whole run reads.
- **L2 + A1.** The first whole gate's three reds: `GlyphSubsetShellTest` alone is red 3 of 80 on the merged tree and
  4 of 80 on the base (the rig's; the flake list), the other two were not red again in 20. The second whole gate,
  run with the row streams held, was red in
  `MusicLaneShellTest.scopeIsMusicModesHeldLaneTheGlassesPanItAndTheLyricsMoveOn`; that class alone, 40 times: 1
  red on the merged tree (another of its tests), 0 on the base. Held for a lane.
- **The differential fuzz, new seeds:** 20 sets, 3,220 files, 5,015,828 lens-steps. The two firmware builds agree
  on every file. The simulator and the C disagree on 35 (a file counted once a set): 9 agree on the copy with AK1's
  `MotionSim` lines, 17 are the trailing-check form the tool states as its limit, and 9 — seven distinct files —
  are of no known form (`fuzzc4-11059`, `-20172` and `-25140` in well-formed sets; `-9602`, `-9920`, `-9941` and
  `-9970` in corrupted sets): the panel's or the shadow's CRC from one step on, the C's panel being one same
  value in three of them. Which side departs from `FIRMWARE.md` is not known; a reader judges it from the
  contract's text before anything is flashed.
- **Counts closed:** `ChromeFlushTest` and `WindowListShellTest`, 0 red of 20 on `main`'s code.
- **The web pages:** the page a new browser waits on prints `desktop --approve CODE full`, which is not a command
  on his PATH; the deployed form is `java -jar ~/.damage/damage.jar --approve CODE LEVEL` (`DAILY.md`). For C4's
  release.


## 106. 2026-12-07 → 12-08, no build: two landings put C4's K line, the fuzz's simulator stage, the popover line and AK1 on `main`

Nothing here reached his devices (no APK staged, no jar deployed, nothing flashed; the ladder is at stage 5, nothing
arms 6 or 7). Figures are measured on the PC's rigs (the simulator) or its host harness for the fork's C, or modeled
where said; none is from the glasses. The lead's dated decisions: D166–D179 in the file §105 names.

**106.1 Two landings.** **12-07, 20:11** (`main` `0cdb29a2`): Music L2 and A1 (§105.4); L2's two reds cured in the
test (a wait that read the loop through its own queued message; a window count that passed by timing, because the
lyric line's repaint was not armed when lyrics load inside Music Mode — a product defect on his glasses that WF cures,
so the lyric Wipe W + WF landed with it); the flake batch's rig cures, each shown by a forced-order probe red before
and green after. Rows 895 → 926; whole gate green (core 2,421 / 0, conformance 284, ALL HOLD, lint 0). **12-08**
(`main` `a2a987bc`): the K line (K3 the engine's twin, K4 every list on text rows at stage 6, K5 Pulse at stage 7),
the fuzz's C4 pieces and its simulator stage, the popover line P2–P4bF, AK1. Rows 926 → 1,340 (414 added, 52
replaced), all applying; whole gate green (core 2,666 / 0, desktop 100 / 0, conformance 298, sequence fuzz 60, both
walks, ALL HOLD, lint 0).

**106.2 Two merge stages, one reader each; neither found a defect.** The K line with G1: six one-hunk conflicts, and
git had merged both sides' `val auto` in `Transitions.timingFor` into two declarations (made one); the reader modeled
`timingFor` over 10,400 cases, each giving its owning parent's timing. Six stage-6 ship acts moved — they draw
Settings' root, whose `Animations` count is 37 on the K line and 43 with A1's six tier rows (a probe without A1's rows
in the count gave the files' bytes) — and the fork's host runner filled them again (every vector matching on both
builds and lenses). Then the popover line and AK1 on that head: two sites git did not flag were cured (a Tmux test
confirming on a level P4a removed; FZS's vector taking AK1's longer feature list), and that vector was filled again.

**106.3 Two reds that were a count in a test**, each counted first (the class alone 20 times on both trees: 20 of 20
against 0) and cured in the test. `WindowRowsTest…_K4b`: the same root count; `main`'s line with no K stage gives all
twelve values of the merged tree, so below stage 6 the K stages change no byte, and the four values were taken there.
Ruled: the pin and the acts stay on Settings' real root; a stage that adds a tier row re-pins and refills them as a
known step. `Version2MotionTest`'s census of `v5-` and `v6-ship-` files lacked FZS's new one; a pin now also compares
that file's program with the Motion DSL's bytes (watched red on one changed byte).

**106.4 The fuzz reader and the simulator stage.** The seven files of §105.5 are three causes, judged against
`FIRMWARE.md`'s text; none is a case the shell sends (inferred), nothing holds the flash. A: with a done owner's rect
held and the lease lapsed unnoticed, the C copies a mode-3 frame except inside the rect (§7.3); the model copied it
whole — FZS drops that one condition, with the reduced case as a vector the fork's runner filled. B: after a top-level
message with no handler the C's next refresh takes the stock path, a case the text left open — the model now clears
its direct-frame mark there (§4's sentence graded as measured on the host build; the glasses' own stock path not
read). C: the simulator's stated inflate limit, now the scratch tool's known form for any zlib data error. The corpus
on the new simulator: 35 files disagreed, now 28; A's 3 and B's 4 agree to the end, nothing new.

**106.5 A gap in an instrument, and the read-only run.** git joins two fills of one vector as text, with no flag:
`v5-dm-cells-fire` and `v5-dm-rain-fire` came out of the merge with the K line's answers under AK1's five-word list.
The class was checked by the fork's runner, read-only, over the whole merged folder (334 files), each file at every
host build on hand whose word it names (`0xdff` 294 files, `0x3dff` 123, `0x11fdff` 74, `0xfdff` 114, `0x1fdff` 118):
every vector matches, none left unrun. Not measured: `0x3fdff` (no build on hand) — to the fork's verification, with
which list is right where AK1's v3–v5 files name no `0x11fdff`.

**106.6 How the work was run.** No count beside another build in one tree (§105.3), and a script's use of a tree is
read whole before a job goes beside it: a corpus run whose first check ran gradle in the counted tree cleared two of
its result files (both runs repeated apart). A fill is per build, by the feature words a file names: each file is
filled at the first build its list names and checked at every one it names. A stage that lays in a new `v5-` or
`v6-ship-` file adds the census line in the same commit.

**106.7 Open.** For the consistency pass, not built: at 480 a window list mid-notch plus The Batman's in half sum to
8.10 M against the 8.00 M cap (modeled; 79 % at 352, his height). The meter: 0 % at the reset (12-07 15:00), 6 % on
12-08 at 03:02; the lanes about 3.2 % of his week (modeled), the rest the lead's own turns. Next: `REMINDER.md`.

## 107. 2026-12-11 12:36 CST, no build: POP P7, the popover family's record and its checks (branch `wip/087-pop7`)
- **`desktop --popover-check DIR`** (`PopoverCheck.kt`, test `PopoverCheckTest`): every box of the family on the simulator
  — a menu, a notice with rows, a confirm of one step and of two, a text deck and a long one, a deck from a menu row, three
  charts, a picture card, two asks, a card from Claude from its notice, its ask and Files — at the four heights, both
  contracts, Cached text on and off: 240 lines, each gesture's flushes priced with `REMINDER.md`'s bands (modeled) and
  judged against `POPOVER.md` §3.9 where it has a bound (Cached text on). Byte-equal across runs; reads no file of his.
- **Findings, measured on the simulator, not cured (29 of 240 lines):** a confirm opened from a menu row 1,039–1,287 B
  (> 1 KB: the menu's uncovered strips go as pixels); a long deck's notch at 288 and 480 1,088–1,091 B (> 500 B: the
  entering line goes as pixels beside the copy); a card closed over the ask it came from 4.0–6.3 KB (> 3 KB), its
  figures moving a few bytes a pass; a deck's open at 416–480 1,035–1,154 B (contract 1; the long deck at 480 on contract 2 too). Figures: §3.9.
- **The selfcheck's popover leg** (`SelfCheck.popoverChecks`): a menu, a confirm that asks twice, a card from Claude from
  its notice with a notch, an ask with a notice arriving beneath it, answered; the grace stepped by hand.
- **Tests:** `OracleWalkTest`'s walk opens a confirm that asks twice over its menu, moves to the act and cancels, under the
  oracle; `OverlayCachedPaintTest` pins a canvas moved under a notice in its grace as one copy (watched red with the copy's
  rule of `eeaf2af0`: no copy); its "nothing is landed on a closed box" assertion removed.
- **Records:** `POPOVER.md` said as built in place (§1 and §10 untouched); what is still spec is named in its §8 only.
- **POP P7G (the fix stage on the same branch; `private/build087/POP-P7G-built.md`):** a box that holds a picture is never
  narrower than its picture + 16 (the cap gives; at the `Claude` row's 248 a 304-wide picture had lost 72 columns); no
  stack step is reserved beneath a box (608 − 2 × its own plane); the selfcheck leg's card fetch attached; the check holds
  the link's readout and prices each flush whole as his journal does — the two runs inside `PopoverCheckTest` are
  byte-equal — judges contract 2 only, judges a box from a menu's row as the menu's close plus its own open, and judges a
  cursor's notch; 22 of its lines FAILED (`POPOVER.md` §3.9's open list), the test asserting exactly that set.
