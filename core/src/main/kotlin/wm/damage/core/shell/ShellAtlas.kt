// The shell's cached text: the glyph atlas on the glasses and its growth.
// Extensions of `Shell`, cut from Shell.kt by tools/move_functions.py: the state they read and write, the nested
// types and the companion stay in Shell.kt.
package wm.damage.core.shell

import kotlinx.coroutines.launch
import kotlinx.serialization.json.add
import wm.damage.core.comp.CachedText
import wm.damage.core.comp.GlyphAtlas
import wm.damage.core.transport.DisplayOp
import wm.damage.core.transport.LinkState
import wm.damage.core.comp.Journal
import wm.damage.core.text.FontSpec
import wm.damage.core.transport.atlasCapacity
import wm.damage.core.wire.CfwModes
import wm.damage.core.transport.draw2
import wm.damage.core.transport.bind
import wm.damage.core.transport.TransportEvent
import wm.damage.core.util.Log
import wm.damage.core.shell.Shell.AtlasWrite
import wm.damage.core.shell.Shell.Mode
import wm.damage.core.shell.Shell.Msg
import wm.damage.core.shell.Shell.Companion.ATLAS_GROW_HEADROOM
import wm.damage.core.shell.Shell.Companion.ATLAS_RECENT_FRAMES
import wm.damage.core.shell.Shell.Companion.ATLAS_REPACK_PACE_MS
import wm.damage.core.shell.Shell.Companion.ATLAS_UNDELIVERED_LIMIT

// ------------------------------------------------------------ cached text (§40)
/**
 * §54 (2026-09-15), Adam's ruling of `HANDOFF.md` §51.8 — the bounded atlas
 * skip. Every session start used to throw the atlas away and upload it again:
 * 16 KB on the silent clock and up to 63 KB in a window, ~20 s of link, a
 * dozen times a day (§42.4). The glasses keep the texture cache across a
 * rebuild whenever the new acquire is a RENEWAL on both lenses — written
 * inside the previous lease's 90 s (`CLAIMS.md`: freed on expiry, FB_RELEASE,
 * a fresh acquire and mode 11, never on a renewal) — so when the transport
 * says its first acquire was one ([LinkState.leaseCarried]) and the last
 * cache write through it was this shell's, the atlas stays as it is: the
 * fonts the glasses hold are live from the first compose, the chunk that was
 * in flight at the link end goes again, the keyframe follows as always. Every
 * other case resets: an adopted session (another shell may have uploaded into
 * the same lease), cached text off, no atlas yet, a release (the Silent-Mode
 * wake included — the shell dropped the lease on purpose), a gap past the
 * window, or another writer. An `atlas` note goes to the journal either way
 * with the transport's gaps, so the saving is measured and a wrong keep is
 * traceable. No firmware flag is involved: CACHE_KEEP stays unarmed, only
 * RIGHT could report it, and the renewal rule holds for both lenses by
 * construction.
 */
internal fun Shell.atlasAtSessionStart(adopted: Boolean) {
    val unjudged = atlasUnproven.toList()   // B1: read before the start's count reset empties the books
    stageSessionStart()             // §66: staged records never cross a session boundary
    val ct = cachedText
    val a = atlas
    val st = transport.state.value
    atlasForeignWriter = st.cacheWriter      // a writer already on record is this decision's; only a later one drops the atlas
    val reset: String? = when {
        ct == null -> null                                  // no cache path on this host: nothing to say
        a == null -> "no atlas from a previous session"
        adopted -> "an adopted session (a takeover or handback): another shell may have written the cache"
        settings.cachedText != "on" -> "cached text is off"
        !st.leaseCarried -> "the acquire was not a renewal on both arms — " +
            st.leaseCarry.ifEmpty { "the transport reports no carry-over" }
        a.v2 != st.draw2 || a.capacity != st.atlasCapacity ->
            "the session's contract differs (atlas ${if (a.v2) "v2" else "v1"} ${a.capacity / 1024} KiB, session ${if (st.draw2) "v2" else "v1"} ${st.atlasCapacity / 1024} KiB)"
        st.cacheWriter != atlasTag -> "the last cache write through the transport was not this shell's" +
            (if (st.cacheWriter.isEmpty()) "" else " (${st.cacheWriter})")
        else -> null
    }
    if (ct != null && a != null && reset == null) { atlasKeep(ct, a, st, unjudged); return }
    atlasReset()
    if (reset == null) return
    // the transport's gaps ride every reset note too, unless the reason already quotes them
    val facts = if (st.leaseCarry.isEmpty() || reset.contains(st.leaseCarry)) "" else " (${st.leaseCarry})"
    journal.note("atlas", "reset — $reset$facts")
}

/** The kept path of [atlasAtSessionStart]: the glasses hold [a]'s acked bytes — but for [unjudged], the messages acked
 *  and not yet judged when the link ended, which may have reached LEFT alone: they go again (B1). */
private fun Shell.atlasKeep(ct: CachedText, a: GlyphAtlas, st: LinkState, unjudged: List<AtlasWrite>) {
    ct.target = comp.composed
    wm.damage.core.gfx.IconPaint.recorder = ct
    // §73: the frame stamps and the icons stay — cleared, every resident face and icon read
    // as stale at once (the frame clock runs on across sessions) and the first face that
    // needed room after a kept rebuild evicted what was in use
    ct.clearSeen(keepUse = true)
    ct.endFrame()
    atlasQueue.clear()
    atlasInFlight = null
    // a new session over a cache carried from the last one: the mark the previous session's
    // answer left says nothing about this session, so the next upload — the rewound chunk, a
    // font appended later — asks for its own round trip instead of matching that mark
    // (2026-09-16 review). Asking HERE, with nothing to upload, was tried and taken back out:
    // the carry decision already reads RIGHT's cache presence and generation at the acquire,
    // and the read-back reads the same lens, so a check there could not be made to fail.
    atlasCheckOwed("a session carried across the rebuild")      // the count was reset by the start: nothing to drop here
    atlasLapsedOwed = false
    atlasPendingSpecs.clear()
    atlasSeenVersion = -1
    atlasWantVersion = -1
    atlasBytesSent = 0L
    atlasFailed = false            // a link end, not a refusal, took the last chunk's ack
    atlasUndelivered = 0
    atlasRetryAtFrame = -1L
    atlasFullShown = false
    a.rewindToAcked()              // what was in flight at the link end goes again — an extension's table patch too (§73)
    val held = a.specs().filter { a.isAcked(it) }.toSet()
    val heldImages = a.imageKeys().filter { a.isImageAcked(it) }.toSet()
    for (spec in a.specs()) if (spec !in held) atlasPendingSpecs.add(spec)
    ct.live = held
    ct.liveImages = heldImages
    comp.cachedText = if (held.isEmpty() && heldImages.isEmpty()) null else ct
    val (again, bytes) = atlasResendUnjudged(unjudged)          // B1: after atlasCheckOwed's clears
    journal.note("atlas", "kept across the rebuild (${st.leaseCarry}): ${held.size} font(s) and " +
        "${heldImages.size} icon(s) live, ${a.ackedBytes} B on the glasses, ${a.used - a.ackedBytes} B to go again" +
        (if (again > 0) "; $again message(s) acked and not judged when the link ended, $bytes B, go once more (the keyframe follows their count)" else ""))
}

internal fun Shell.atlasReset() {
    stageClear("the atlas was reset")
    val ct = cachedText ?: return
    ct.target = comp.composed
    ct.live = emptySet()
    ct.liveImages = emptySet()
    ct.atlas = null
    wm.damage.core.gfx.IconPaint.recorder = ct     // §41: icons through the cache too
    ct.clearSeen()
    ct.endFrame()
    comp.cachedText = null
    atlas = null
    atlasQueue.clear()
    atlasInFlight = null
    atlasCheckOwed("the layout was replaced")      // a fresh atlas owes its own read-back; mid-session, the count re-bases
    atlasLapsedOwed = false
    atlasPendingSpecs.clear()
    atlasSeenVersion = -1
    atlasWantVersion = -1
    atlasExtRefusedSaid.clear(); atlasSaid.clear()
    atlasBytesSent = 0L
    atlasFailed = false
    atlasUndelivered = 0
    lastAtlasRepackMs = 0L
    atlasRetryAtFrame = -1L
    atlasFullShown = false
}

/** [rederive]: false when the caller re-derives every layout itself right after (the row's change). */
internal fun Shell.atlasEnable(rederive: Boolean = true) {
    val ct = cachedText
    if (ct == null) {
        journal.note("atlas", "cached text asked for, but this host's rasterizer is not a CachedText — pixels")
        return
    }
    if (atlas == null) {
        // contract 2 (`FIRMWARE.md` §4): with DRAW2 in force the atlas is a v2 layout over the
        // session's cache (mode 19, 224-entry tables, per-lens draws); otherwise the v1 one
        val st = transport.state.value
        atlasForeignWriter = st.cacheWriter  // a fresh atlas writes over whatever is there
        // build C1: a build with the riders allocates up to 256 KiB (the ladder's stage 2), so its atlas may be wider
        atlas = GlyphAtlas(ct.base, v2 = st.draw2, capacity = st.atlasCapacity,
            maxCache = if (st.damageFeatures and wm.damage.core.wire.DamageMsg.FEATURE_RIDERS != 0) CfwModes.CACHE2_MAX_RIDERS else CfwModes.CACHE2_MAX)
        ct.atlas = atlas
        // §73: the layout metric lays out for the atlas's contract (which codes a run may
        // hold, so which pairs kern). It moves only when a session's contract differs from
        // the last atlas's — never on the daily path: a start that rests (Silent Mode, no
        // flags in force) builds no atlas (fix round 2, R2.4; the wake's session does) — and
        // every layout made under the other rule is re-derived: accented text re-measured in
        // place was cut by its own fit.
        if (ct.metricV2 != st.draw2) {
            ct.metricV2 = st.draw2
            if (rederive && ct.cacheMetric) {
                clockWKey = null; statusWKey = null
                relayoutEverything()
            }
        }
        journal.note("atlas", "built for ${if (st.draw2) "contract 2 (per-lens draws, ${st.atlasCapacity / 1024} KiB)" else "the v1 cache (64 KiB, flat draws)"}")
    }
    atlasGrow()
}

/** The upload's last chunk is acked: on a build with telemetry, read the cache back before the
 *  fonts go live — the size the glasses allocated, the flags in force and the last image-lane
 *  refusal — and keep cached text off for the session if the bytes are not there. The read is
 *  one control round trip off the shell loop; the fonts go live on the loop either way, so a
 *  build that cannot answer behaves exactly as before. RIGHT answers; the left lens cannot, so
 *  this proves one lens (`CLAIMS.md`, the senders' lens rule).
 *
 *  The check is owed by BYTES, not by a layout number (2026-09-15, the third review): every
 *  `GlyphAtlas` starts at upload generation 0, so keying it on that number read the second
 *  atlas of a process as already checked — and the second atlas is the one a rebuild after a
 *  lens reset builds, which is exactly the session §59 lost. It is owed again whenever bytes
 *  are acked past the watermark the last answer covered, so a font appended mid-session is
 *  proven too. One check is in flight at a time; a batch that lands under it waits for its
 *  own, since an answer taken before its bytes were acked says nothing about them.
 *
 *  A byte count alone is not enough either (2026-09-16 review). [atlasCheckEpoch] is bumped by
 *  every event after which an answer, or the mark an answer left, says nothing about what the
 *  glasses hold: a repack (the SAME `GlyphAtlas`, every record at a new offset, `ackedBytes`
 *  back at the guard — so the old mark covered a byte axis that no longer exists), a lapse, a
 *  session carried across a rebuild, a fresh atlas. An answer whose epoch is stale is dropped
 *  rather than applied, which is also what releases the in-flight flag those events used to
 *  leave standing. */
private fun Shell.atlasCheckThenLive() {
    // 0.64 R1 (review 1a, RC-6): nothing is asked of a sleeping pair and nothing goes live there. The
    // release at a sleep frees the glasses' cache on purpose and RIGHT still answers op 4 — with no
    // cache to report, which read as "the glasses hold no texture cache": cached text off and a
    // fault notice for a sleep that was asked for. [enterSleep] already drops a read-back that was
    // out (its epoch) and a chunk in flight; this is the read-back ASKED while asleep — a grow with
    // nothing to upload (the Cached text row off and on during the sleep). Either reason. The
    // wake is a session start: [atlasAtSessionStart] decides keep or reset afresh.
    if (glassesSilent) return
    val a = atlas ?: return goLive()
    val st = transport.state.value
    // an upstream build has nothing to answer with, and an upload with nothing acked yet has
    // nothing to prove (a repack drops the queue: the old layout's ack lands on the new one)
    if (st.damageContract <= 0 || a.ackedBytes <= a.uploadStart) return goLive()
    // §73: owed by MESSAGES as well as by bytes — a message that only rewrites table entries
    // (a face gained a glyph the cache already held) acks without moving the byte mark, and
    // its entries must not go live on a read-back taken before it
    if (a === atlasCheckedAtlas && atlasCheckedEpoch == atlasCheckEpoch &&
        a.ackedBytes <= atlasCheckedBytes && a.ackedMsgs <= atlasCheckedMsgs) return goLive()
    if (atlasCheckInFlight) { atlasCheckWanted = true; return }
    atlasCheckInFlight = true
    atlasCheckWanted = false
    val target = a
    val epoch = atlasCheckEpoch
    val covered = a.ackedBytes
    val coveredMsgs = a.ackedMsgs
    // §66: the atlas lays out over the cache less the staging reserve, so the size the glasses
    // allocated must be at least the atlas's capacity plus that reserve (C1-Q: at least, not equal)
    val wantSize = if (a.v2) a.capacity + CfwModes.STAGE_RESERVE else null
    val wantDraw2 = a.v2
    scope.launch {
        var why0: String? = null
        val t = try { transport.cacheCheck() } catch (e: Exception) { why0 = e.message ?: e.toString(); null }
        post(Msg.Run {
            val cur = atlas
            // identity, not the generation: two atlases of one process share generation 0.
            // The epoch covers what identity cannot: a repack keeps the object and moves
            // every record, and a lapse or a carried session changes what the glasses hold
            // (2026-09-16 review — applying this answer then would vouch for the wrong bytes,
            // or report a lapse the shell had already handled as a refusal)
            if (cur !== target || epoch != atlasCheckEpoch || !running) return@Run
            // the test FIRST, the flag after (0.64 R1, review 1a RC-5 — the order the count's reader
            // has): an answer clears only its OWN flag. Every event that makes it stale has released
            // the flag itself ([atlasCheckOwed]: a reset, a repack, a lapse, a kept start, a sleep),
            // so a newer read-back may be out when a stale answer lands; cleared up here, the stale
            // one released both cache-write lanes under the newer one and spent its "asked again" mark.
            atlasCheckInFlight = false
            val again = atlasCheckWanted
            atlasCheckWanted = false
            // cached text failed under this read-back (a refused chunk, an undeliverable one): nothing
            // goes live on its answer — and not on NO answer either, which is why this stands above
            // the branch below (it used to follow it: `goLive()` there put the fonts back)
            if (atlasFailed) return@Run
            if (t == null) {
                // three different facts used to arrive as one silent null. Say which: the
                // fonts go live on bytes nothing vouched for either way, and the next batch
                // asks again (2026-09-15, the third review)
                journal.note("atlas", if (!transport.cacheCheckSupported)
                    "this transport cannot read the cache back — $covered B go live unproven"
                // and WHY it did not answer, where there is a reason to give: a silent null
                // on the one path whose job is to make a silent refusal loud is what the third
                // review split into three messages; this is the third of them, and it was the
                // only one that still said nothing about its cause (2026-09-16 review)
                else "the cache read-back did not answer" + (why0?.let { " ($it)" } ?: "") +
                    " — $covered B go live unproven")
                goLive(); return@Run
            }
            // 0.64: this answer no longer carries the generation count into the ledger. The count
            // has ONE reader ([pumpLedger], op 1), launched under one lane rule and one pace; this
            // read-back was launched from the ack's own handler (never settled) and from the
            // grow's held path (possibly with a STAGE flush in flight), and two settled short
            // readings could arrive inside one pace. It judges presence, size and flags only.
            // (The `atlasFailed` test that stood here is above the "no answer" branch now.)
            val size = t.cacheSize
            // the two conditions that are THIS upload's, and not sticky: the cache's presence and
            // size, and the flag every mode-19 write needs. The refusal record (fields 23-25) is
            // sticky until the next refusal or a mode-7 sub-0 — a vector run's own refusal would
            // read as this upload's — so it is journaled beside the record, never acted on
            val why = when {
                size == null -> "the glasses hold no texture cache — every write was refused"
                // C1-Q: smaller, not "not equal" — RIGHT may keep a bigger cache carried from an earlier session
                // while this session lays out over the size it asked (LEFT may hold only that), and takes every write
                wantSize != null && size.toInt() < wantSize ->
                    "the glasses' cache is ${size / 1024} KiB, the atlas is laid out over ${wantSize / 1024} KiB"
                wantDraw2 && (t.flags ?: 0L) and wm.damage.core.wire.DamageMsg.FLAG_DRAW2.toLong() == 0L ->
                    "the v2 ops are not armed on the glasses (flags 0x${(t.flags ?: 0L).toString(16)}), so every mode-19 write was refused"
                else -> null
            }
            journal.note("glass", "atlas check: ${t.describe()}" +
                (t.refusal?.takeIf { (it.mode and 0x7F) == 12 || (it.mode and 0x7F) == 19 }
                    ?.let { " — the record still names a cache write: ${it.describe()} (sticky; not this upload's unless the size or the flags above say so)" } ?: ""))
            if (why == null) {
                atlasCheckedAtlas = cur
                atlasCheckedEpoch = epoch
                atlasCheckedBytes = covered
                atlasCheckedMsgs = coveredMsgs
                // bytes or messages acked while the answer was on its way are not covered by it
                if (again || cur.ackedBytes > covered || cur.ackedMsgs > coveredMsgs) atlasCheckThenLive() else goLive()
                return@Run
            }
            atlasFailed = true
            atlasDisable(why)
            if (wantDraw2 && (t.flags ?: 0L) and wm.damage.core.wire.DamageMsg.FLAG_DRAW2.toLong() == 0L) {
                // the glasses say DRAW2 is not in force while the link state says it is (a fresh
                // acquire the phone could not see, a lens that restarted): EVERY v2 op is being
                // refused there, not only the cache writes — a fill, a per-lens draw, a hint. The
                // ack precedes the decode, so nothing else will say so. v1 shapes for the rest of
                // this session, and a keyframe for whatever a refused fill already left behind
                // (`HANDOFF.md` §69: found when a fault notice's own hole was such a fill).
                v2RefusedThisSession = true
                journal.note("glass", "DRAW2 is not armed on the glasses — v1 shapes until the next session; keyframing")
                comp.requestKeyframe("DRAW2 not armed")
            }
            raiseFault("atlas", "cached text is off for this session — the atlas check failed: $why")
            Log.e("shell", "atlas check failed: $why")
        })
    }
}

/** The atlas's acked fonts go live (the upload's own step, split out for [atlasCheckThenLive]). */
private fun Shell.goLive() {
    // the setting can go off while a chunk is in flight; its ack must not put cached text back
    // (2026-09-15, the third review — `pumpAtlas` and `atlasGrow` already check it)
    if (settings.cachedText != "on") return
    val ct = cachedText ?: return
    val a = atlas
    // §73: the faces whose new glyphs the glasses now hold take their new entries FIRST, so a
    // repaint below draws with them. "Hold" is as proven as a font's first upload and no more:
    // the message was acked and the read-back found the cache present, the right size and
    // DRAW2 armed. Neither says the glasses APPLIED that message (the ack precedes the decode);
    // one they dropped leaves the table naming the tofu, drawn with no refusal — an accepted
    // exposure, graded in `CLAIMS.md`. Since 0.64 it is bounded in time and said, still with no
    // gate here (Adam's ruling, `HANDOFF.md` §75.1): the count is read after every batch
    // ([pumpLedger]), and a message it does not show is a notice and ONE re-send ([atlasShortfall]).
    // Nothing is repainted or dropped for a promotion alone:
    // the host-drawn character went out as pixels, so belief already equals glass; a record
    // or a staged strip made before it is proven against the truth when it is used; the next
    // paint of that text blits the cached glyph and the diff carries any difference.
    val promoted = a?.promote() ?: emptyList()
    if (promoted.isNotEmpty()) {
        atlasExtensionsLive += promoted.size
        atlasWantVersion = -1          // the characters that waited behind these get their turn on the next idle pump
        journal.note("atlas", "${promoted.size} face(s) gained glyphs — " + promoted.joinToString(", ") {
            "${specName(it.spec)} +\"${it.codes}\" (${it.bytes} B, ${it.entry.packedCount} packed)" })
        post(Msg.Pump)
    }
    val held = a?.specs()?.filter { a.isAcked(it) }?.toSet() ?: emptySet()
    val heldImages = a?.imageKeys()?.filter { a.isImageAcked(it) }?.toSet() ?: emptySet()
    atlasPendingSpecs.removeAll(held)
    if (held != ct.live || heldImages != ct.liveImages) atlasLive(held, heldImages, "uploaded")
}

private fun Shell.specName(s: FontSpec): String =
    "${s.face} ${s.sizePx}" + (if (s.bold) " bold" else "") + (if (s.italic) " italic" else "") + (if (s.raw) " raw" else "")

/** Everything an answer could have vouched for is now in doubt: the gate is owed again, and an
 *  answer already on its way is dropped when it lands (its epoch will not match).
 *
 *  0.64, the count's half: the atlas messages acked and not yet covered by an agreed reading
 *  leave the books here — their offsets belong to a layout that is going or their ranges can no
 *  longer be sent again — and the next reading re-bases ([CacheLedger.rebaseNext]), so an
 *  interval never spans two layouts and a shortfall is never answered by sending a whole
 *  repacked layout again for a message of the one before it. Dropped unjudged, one of them may
 *  not have landed while a draw already used it: belief then equals the truth and a repaint
 *  sends no difference (the compositor diffs shadow against truth), so the lens is put right
 *  by a keyframe, and the journal says so. [why] is the note's reason. At a session start and
 *  a lapse [ledgerReset] ran first and this half is a no-op.
 *
 *  [keyframe] false is the sleep's entry ([enterSleep], 0.64 P4): the messages leave the books
 *  the same way, but no keyframe is asked for — nothing may be sent into a sleeping pair (§36;
 *  a rest has released the lease), the pump sends nothing while asleep, and every wake is a
 *  session rebuild whose start keyframes by itself. The note says so instead of "keyframing". */
internal fun Shell.atlasCheckOwed(why: String, keyframe: Boolean = true) {
    atlasCheckEpoch++
    atlasCheckedAtlas = null
    atlasCheckedEpoch = -1
    atlasCheckedBytes = -1
    atlasCheckedMsgs = -1
    atlasCheckWanted = false
    atlasCheckInFlight = false
    val dropped = atlasUnproven.size
    val resendOwed = atlasResendMissing > 0L        // read BEFORE the clears: queued, in the air, or acked and unjudged
    atlasUnproven.clear()
    atlasResendMissing = 0L
    atlasLastAcked = null
    if (cacheLedger.unjudged > 0) cacheLedger.rebaseNext()
    // 0.64 R1 (review 1a, RC-1): a shortfall re-bases the count and empties the books, so between it
    // and its re-send's ack nothing is "acked and unjudged" — and a repack or a mid-session reset in
    // that window dropped the re-send (`repack` / `forgetUpload` clear the atlas's own list, a reset
    // drops the atlas) with no note and no keyframe, while the row drawn from the entry the glasses
    // never held stayed as it was. The re-send owed is the reason too, said in words of its own.
    if (!resendOwed && !(dropped > 0 && cacheLedger.unjudged > 0)) return
    // R2 (`R1-verify.md` §5.2 g): at a sleep the layout has not left — the wake's session start keeps or resets it
    val what = if (dropped > 0) "count re-based — $dropped atlas message(s) acked before it are not judged ($why)"
        else if (!keyframe) "re-send unjudged — the re-send owed after a shortfall is not judged before the sleep; the wake's session start keeps or resets its layout ($why)"
        else "re-send unjudged — the re-send owed after a shortfall left with its layout ($why)"
    if (!keyframe) journal.note("atlas", "$what; no keyframe: nothing is sent while asleep, and the wake's session start keyframes")
    else {
        journal.note("atlas", "$what; keyframing")
        comp.requestKeyframe("atlas: " + what.substringBefore(" —"))
    }
}

internal fun Shell.atlasDisable(why: String) {
    stageClear("cached text went off ($why)")
    val ct = cachedText ?: return
    comp.cachedText = null
    ct.live = emptySet()
    ct.liveImages = emptySet()
    atlasQueue.clear()
    // §73: the queued messages are dropped, so the atlas's own hand-out record goes back to
    // the acked mark with them — it kept their chunk ends and the sent mark, and a re-enable
    // then never sent those bytes while the acks of later messages moved the acked mark over
    // them. A chunk still in flight belongs to the old generation: its ack moves nothing and
    // its bytes go again.
    atlas?.rewindToAcked()
    atlasSeenVersion = -1
    atlasWantVersion = -1
    atlasPendingSpecs.clear()
    journal.note("atlas", "cached text off — $why")
    // 0.64 R1 (RC-1's sibling): switched off for the SESSION ([atlasFailed] — a refused or undeliverable
    // chunk, a read-back that found no cache), nothing reads the count again ([ledgerReadable]), so the
    // messages acked and unjudged and a re-send still owed are never judged: one of them may not have
    // landed while a draw used it, belief equals the truth there, and only a keyframe puts the lens
    // right. Said once: the books are emptied here. With the row merely off they stay, and are judged
    // when it is back.
    if (atlasFailed && (atlasResendMissing > 0L || atlasUnproven.isNotEmpty())) {
        val n = atlasUnproven.size
        val resend = atlasResendMissing > 0L
        atlasUnproven.clear(); atlasResendMissing = 0L
        journal.note("atlas", "count ended — cached text is off for this session with $n atlas message(s) acked and not judged" +
            (if (resend) " and a re-send owed" else "") + "; keyframing")
        comp.requestKeyframe("atlas: the count ended")
    }
}

/** The lease lapsed: the firmware freed the cache. Every font is pixels
 *  again until the whole atlas has gone up once more — which waits for
 *  the lease to be held again (a mode-12 write needs it; one refused
 *  under a lapse would switch the feature off for the session). */
internal fun Shell.atlasLapsed() {
    stageClear("the lease lapsed — the cache is gone")
    ledgerReset()                   // the count starts over with the cache; a reading on its way is dropped
    val ct = cachedText ?: return
    val a = atlas ?: return
    comp.cachedText = null
    ct.live = emptySet()
    ct.liveImages = emptySet()
    atlasQueue.clear()
    atlasInFlight = null            // its ack would read as this layout's upload finishing (2026-09-15, the third
    atlasCheckOwed("the lease lapsed") // review): the check would then report the lapse as a refusal — and one
                                    // already in flight would do the same when it landed (2026-09-16)
    atlasPendingSpecs.clear()
    // NOT `atlasSeenVersion = -1` here: that would have `pumpAtlas` call `atlasGrow` on the
    // next frame and write mode-19 chunks into a lease that is gone — refused (3), and a
    // refused chunk turns cached text off for the session. The restart belongs to
    // `atlasLeaseBack`, which the lease-held event now reaches unconditionally.
    atlasLapsedOwed = true
    a.forgetUpload()
    journal.note("atlas", "the lease lapsed — the cache is gone; ${a.used} B go up again once the lease is back")
}

/** The lease is held again after a lapse: the atlas goes up again. Guarded by the lapse
 *  itself rather than by the status line, and a no-op when no lapse is owed. */
internal fun Shell.atlasLeaseBack() {
    if (!atlasLapsedOwed) return
    atlasLapsedOwed = false
    val a = atlas ?: return
    if (settings.cachedText == "on" && a.sentBytes <= a.uploadStart) atlasGrow()
}

/** Add every font seen since the last look — the ones drawn on plane 0
 *  first, since only those can ship as draws and the cache is 64 KiB —
 *  and queue the bytes they need. */
private fun Shell.atlasGrow() {
    val ct = cachedText ?: return
    val a = atlas ?: return
    if (atlasFailed || settings.cachedText != "on") return
    val growT0 = time.nanos()
    val growNow = time.millis()
    atlasSeenVersion = ct.seenVersion
    atlasWantVersion = ct.wantVersion
    var added = 0
    val addedNames = ArrayList<String>()
    // the heaviest faces first (§41): every plane is served now, so the
    // cue is the pixels a face draws, not whether it sat on plane 0 — a
    // 64 KiB cache holds about a dozen faces, and the rows', the lens's
    // and the bars' are where a notch's bytes are
    val wanted = ct.seenSpecs().sortedByDescending { ct.usageOf(it) }
    var stillFull = false
    var repacked = false
    val clock = ct.useClock
    for (spec in wanted) {
        if (a.has(spec) || a.isRefused(spec)) continue
        // §73: a face is packed with the characters it has drawn, never its whole table
        val codes = ct.codesFor(spec)
        // §47: a face nobody has drawn for a window of frames takes no
        // room from one that is being drawn — it is packed only into
        // room that is free anyway, never after the repack that just
        // made room for the current window's faces
        val recent = clock - ct.lastUseOf(spec) <= ATLAS_RECENT_FRAMES
        // §73: "room that is free anyway" has a second claimant now — the faces in use grow
        // into it — so a face nobody is drawing is not packed inside a repack's pace window
        // (it would take straight back the room its own eviction made, and the next new
        // characters would repack again: measured on the simulator before this line), and
        // never into the last [ATLAS_GROW_HEADROOM] of the cache
        if (!recent && (repacked || (lastAtlasRepackMs != 0L && growNow - lastAtlasRepackMs < ATLAS_REPACK_PACE_MS) ||
                a.price(spec, codes) > a.free - ATLAS_GROW_HEADROOM)) continue
        val named = { addedNames += "${specName(spec)} ${a.entry(spec)?.packedCount ?: 0} codes ${a.bytesOf(spec)} B" }
        if (a.add(spec, codes)) { added++; named(); continue }
        // full — evict the faces the current window is not drawing and
        // try once more, or say why not (deferred, nothing stale)
        if (recent && atlasEvictFor(spec, a, ct) && a.add(spec, codes)) { added++; named(); repacked = true; continue }
        if (atlasSaid.add("$spec|full")) journal.note("atlas", "font $spec stays pixels — the cache is full (${a.used} B)")
        stillFull = true
    }
    // §73: a resident face gains the glyphs it has drawn since it was packed — appended and
    // patched into its table in place, one extension per face at a time (the rest wait for
    // its promotion, which re-arms this cue). When the cache has no room, a face the window
    // is drawing gets what a NEW face gets (§47): the faces nobody has drawn for a window of
    // frames are evicted and the cache repacked, under the same pace and the same "only if
    // it frees enough" rule — a face left with half its glyphs ships every line as fragments
    // around the host's pixels, which is worse than either all draws or all pixels (the
    // self-check on a full cache: 43 refused extensions, `too-many-draws` and `proof` misses
    // where there had been none). A face nobody is drawing waits, and says so once.
    var extended = 0
    val extendedNames = ArrayList<String>()
    for (spec in a.specs().sortedWith(atlasFaceOrder)) {
        if (a.pendingExt(spec) != null) continue
        val want = a.missing(spec, ct.codesFor(spec))
        if (want.isEmpty) continue
        var x = a.extend(spec, want)
        val inUse = clock - ct.lastUseOf(spec) <= ATLAS_RECENT_FRAMES
        // need > 0: a face whose glyphs could not be RENDERED answers Refused with need 0, and
        // an eviction "for 0 bytes" would repack for nothing
        if (x is GlyphAtlas.Extended.Refused && x.first && x.need > 0 && !repacked && inUse &&
            atlasEvictFor(spec, a, ct, need = x.need)) {
            repacked = true
            // the repack folded every extension that was on its way: the characters that
            // waited behind one have no promotion coming to re-arm the cue, so it is re-armed here
            atlasWantVersion = -1
            x = a.extend(spec, a.missing(spec, ct.codesFor(spec)))
        }
        // a face IN USE that is still refused gets another try a window of frames on, whatever
        // made this one fail (a repack already ran in this grow, the eviction was deferred or
        // freed too little, the face was away when it was first refused): the only booking used
        // to be inside the eviction attempt, and a refusal that never reached one was never
        // looked at again — the face shipped every line as fragments for the life of the atlas.
        // A face nobody is drawing books nothing (`pumpAtlas` books for it when it is drawn again).
        if (x is GlyphAtlas.Extended.Refused && x.need != 0 && inUse && atlasRetryAtFrame < 0)
            atlasRetryAtFrame = clock + ATLAS_RECENT_FRAMES + 1
        when (x) {
            is GlyphAtlas.Extended.Queued -> {
                extended++; atlasExtensionsQueued++
                atlasExtRefusedSaid.remove(spec)
                extendedNames += "${specName(spec)} +\"${x.ext.codes}\" ${x.ext.bytes} B"
            }
            is GlyphAtlas.Extended.Live -> {
                atlasExtRefusedSaid.remove(spec)
                journal.note("atlas", "${specName(spec)} gained \"${x.codes}\" with nothing to send — the cache already held those records where its table names them")
            }
            // said once per face until it gains them or the atlas is rebuilt: the retry a window
            // of frames on forgets the refusal and asks again, and a full cache then wrote this
            // line for every waiting face every thirteen frames (215 in one self-check pass)
            is GlyphAtlas.Extended.Refused -> if (x.first && atlasExtRefusedSaid.add(spec))
                journal.note("atlas", if (x.need > 0)
                    "${specName(spec)} cannot gain \"${x.codes}\" — ${x.need} B needed, ${x.free} B free; they stay the host's pixels until the cache has room"
                else "${specName(spec)} cannot gain \"${x.codes}\" — its glyphs could not be rendered (the log says why); they stay the host's pixels")
            GlyphAtlas.Extended.Busy, GlyphAtlas.Extended.None -> {}
        }
    }
    // a full atlas is a latency condition, not a fault, and on today's cache it is an everyday
    // one (`HANDOFF.md` §66: the day's faces do not fit): the journal says it once per episode,
    // and neither the cell nor a box does (§69) — a box here interrupted several times a day
    // The episode lasts while ANY seen face stands refused, not only one refused in this grow:
    // a grow cued by a first-seen character skips a refused face at the top of the loop, read
    // "not full" and closed the episode, and the next retry opened it again with a new line.
    if (!stillFull) stillFull = wanted.any { a.isRefused(it) }
    if (stillFull && !atlasFullShown) {
        atlasFullShown = true
        journal.note("atlas", "full — the faces that did not fit stay pixels until it repacks")
    } else if (!stillFull && atlasFullShown) atlasFullShown = false
    // §41: icons — drawn at least twice, heaviest first, into what the
    // fonts leave (a quarter of the cache at most, `GlyphAtlas.IMAGE_BUDGET`)
    var icons = 0
    val paced = lastAtlasRepackMs != 0L && growNow - lastAtlasRepackMs < ATLAS_REPACK_PACE_MS
    for (key in ct.seenImageKeys().filter { ct.imageUses(it) >= CachedText.PACK_AFTER_USES }
        .sortedByDescending { ct.imageUsage(it) }) {
        if (a.hasImage(key) || a.isImageRefused(key)) continue
        val img = ct.imageOf(key) ?: continue
        // §73, the fonts' rule for their sibling: an icon nobody is drawing is not packed
        // straight back by the grow whose repack evicted it, nor inside the pace window, nor
        // into the headroom (`pumpAtlas` books the grow when it is drawn again)
        if (clock - ct.imageLastUse(key) > ATLAS_RECENT_FRAMES &&
            (repacked || paced || img.encode().size > a.free - ATLAS_GROW_HEADROOM)) continue
        if (a.addImage(key, img)) icons++
        // once per icon until the atlas is repacked or rebuilt, like the fonts' lines: the
        // retry forgets icon refusals too, and this line was then written every thirteen frames
        else if (atlasSaid.add("icon|$key")) journal.note("atlas", "icon ${img.w}x${img.h} stays pixels — icons hold ${a.imageBytes} B, ${a.used} B used")
    }
    // §41: fonts the glasses already HOLD go live at once. The off→on
    // flip used to find nothing to upload and return before re-attaching
    // the compositor, so the setting stayed dark until a new font came
    // along (2026-09-06, 18:01–18:08 on glass: two flips, no draws).
    val held = a.specs().filter { a.isAcked(it) }.toSet()
    val heldImages = a.imageKeys().filter { a.isImageAcked(it) }.toSet()
    atlasPendingSpecs.clear()
    for (spec in a.specs()) if (spec !in held) atlasPendingSpecs.add(spec)
    val chunks = a.takeUpload()
    for (c in chunks) atlasQueue.addLast(c to a.uploadGen)
    // held fonts go live here only when no upload is running: mid-upload
    // the last chunk's ack does it once (0.38 on glass: each grow during
    // the first upload re-lit a few fonts and repainted the surface).
    // §73: and only THROUGH the read-back's gate — this used to light them directly, which
    // put acked bytes live while their read-back was still on its way, or after an
    // undelivered chunk's rewind had emptied the queue, with no read-back at all. The gate
    // goes live at once when the last answer already covers every acked byte and message.
    if (atlasQueue.isEmpty() && atlasInFlight == null &&
        (held != ct.live || heldImages != ct.liveImages)) atlasCheckThenLive()
    if (chunks.isEmpty()) return
    journal.note("atlas", "$added font(s) and $icons icon(s) packed, ${a.used} B in the atlas (${a.imageBytes} B icons), ${chunks.size} chunk(s) queued" +
        (if (extended > 0) "; $extended face(s) gaining glyphs" else "") +
        " — ${(time.nanos() - growT0) / 1_000_000} ms" +
        (if (addedNames.isEmpty() && extendedNames.isEmpty()) "" else " [" + (addedNames + extendedNames).joinToString(", ") + "]"))
    post(Msg.Pump)
}

/**
 * §47 (2026-09-12): the cache is full and [spec] needs room. Evict every
 * resident face not drawn in the last [ATLAS_RECENT_FRAMES] frames — if
 * together they free [spec]'s price — then repack the survivors
 * (heaviest first, as they were packed) and the icons drawn in the same
 * window of frames. True when the caller may try `add` again. The measured case: ten faces and 23 icons filled the
 * 64 KiB by 12:59 on 2026-09-12 and the tmux window's mono faces
 * stayed pixels for the afternoon, with only a journal line to say so.
 *
 * What makes it safe: every font and icon comes off the live sets
 * BEFORE the rewrite (a mode-14 draw against a half-written table would
 * draw the wrong glyphs), so the glasses draw pixels until the whole new
 * content is acked — the lapse path's discipline (§40). Paced: at most
 * one repack per [ATLAS_REPACK_PACE_MS] (a repack is up to 64 KiB of
 * link), never while a chunk is in flight (its ack would move the
 * watermark of a cache that no longer exists — deferred to the next
 * grow instead). A face drawn within the last [ATLAS_RECENT_FRAMES] flushes is never a
 * victim. That is not "every face on screen": a frame that repaints only chrome cells
 * advances the clock too, so after about a minute idle the page's own faces read as stale.
 * The eviction's own whole repaint stamps everything on screen, and the grow that follows
 * packs those faces again with the rest (same upload, same go-live) — a second batch only
 * on the new-face path, once per full-cache repack.
 */
private fun Shell.atlasEvictFor(spec: FontSpec, a: GlyphAtlas, ct: CachedText, need: Int? = null): Boolean {
    val now = time.millis()
    val clock = ct.useClock
    // every "not now" answer books a retry a window of frames ahead
    // (pumpAtlas honours it): by then a chunk has landed, the pacing is
    // up, or the faces around the refused one have gone stale
    atlasRetryAtFrame = clock + ATLAS_RECENT_FRAMES + 1
    // each "not now" is said once per face and reason until the atlas is repacked or rebuilt
    // (§73): the retry runs every thirteen frames while a face waits, and the phone's journal
    // is never rotated
    if (atlasInFlight != null) {
        if (atlasSaid.add("$spec|in-flight")) journal.note("atlas", "repack for $spec deferred — a chunk is in flight")
        return false
    }
    if (lastAtlasRepackMs != 0L && now - lastAtlasRepackMs < ATLAS_REPACK_PACE_MS) {
        if (atlasSaid.add("$spec|paced")) journal.note("atlas", "repack for $spec deferred — one ran ${(now - lastAtlasRepackMs) / 1000} s ago")
        return false
    }
    val residents = a.specs().sortedWith(atlasFaceOrder)       // the kept faces' ties in use are packed in this order
    val stale = residents.filter { clock - ct.lastUseOf(it) > ATLAS_RECENT_FRAMES }.sortedBy { ct.lastUseOf(it) }
    if (stale.isEmpty()) {
        if (atlasSaid.add("$spec|none-stale")) journal.note("atlas", "nothing to evict for $spec — every resident face was drawn in the last $ATLAS_RECENT_FRAMES frames")
        return false
    }
    // [need]: what a resident face's new glyphs take (§73); else the whole face's price
    @Suppress("NAME_SHADOWING") val need = need ?: a.price(spec, ct.codesFor(spec))
    // EVERY stale face goes, not just enough for this one: a repack costs
    // the same rewrite however many leave, the window in use is about to
    // ask for its other faces too, and the pacing would hold those for
    // 45 s if this repack left them no room
    val evict = stale
    val freed = evict.sumOf { a.bytesOf(it) }
    if (freed < need) {
        if (atlasSaid.add("$spec|too-little")) journal.note("atlas", "evicting ${evict.size} stale font(s) would free $freed B; $spec needs $need B — stays pixels")
        return false
    }
    atlasRetryAtFrame = -1L
    atlasSaid.clear(); atlasExtRefusedSaid.clear()      // a repacked atlas: every refusal is a new one
    val keep = residents.filter { it !in evict }.sortedByDescending { ct.usageOf(it) }
    // an icon's key is its bitmap (identity hash): ties in use are packed in the order the layout being replaced held them
    val keepImages = a.imageKeys().filter { clock - ct.imageLastUse(it) <= ATLAS_RECENT_FRAMES }
        .sortedWith(compareByDescending<Any> { ct.imageUsage(it) }.thenBy { a.image(it)?.offset ?: Int.MAX_VALUE })
    val droppedIcons = a.imageKeys().size - keepImages.size
    // off the glasses first: pixels everywhere until the new content is acked
    atlasLive(emptySet(), emptySet(), "repacking — ${evict.size} font(s) not drawn in $ATLAS_RECENT_FRAMES frames ($freed B) and $droppedIcons icon(s) evicted for $spec")
    // chunks of the layout being replaced carry bytes for offsets that are about to move: they
    // are dropped rather than sent, and the generation tag stops a late ack of one from moving
    // the new layout's watermark (2026-09-15, the second review)
    atlasQueue.clear()
    val evictedNames = evict.joinToString(", ") { "${specName(it)} ${a.bytesOf(it)} B" }
    val repackT0 = time.nanos()
    val used = a.repack(keep, keepImages)
    // the SAME GlyphAtlas, every record at a new offset and `ackedBytes` back at the guard:
    // the mark the last answer left covered a byte axis that no longer exists, so keying the
    // gate on identity + bytes alone skipped the whole repacked layout (2026-09-16 review)
    atlasCheckOwed("the layout was replaced")
    lastAtlasRepackMs = now
    journal.note("atlas", "repacked: ${keep.size} font(s) and ${keepImages.size} icon(s) kept, $used B in use, ${a.free} B free for $spec (needs $need B)" +
        " — ${(time.nanos() - repackT0) / 1_000_000} ms; evicted [$evictedNames]")
    return true
}

/** [specs] and [images] are on the glasses: the recorder blits from them
 *  from now on and the compositor may ship them as draws. The surface
 *  repaints once so belief holds the atlas's pixels — what the glasses
 *  draw from here. */
private fun Shell.atlasLive(specs: Set<FontSpec>, images: Set<Any>, how: String) {
    val ct = cachedText ?: return
    // §66: a record's pixels were painted under the previous live set; a live repaint now draws
    // them differently, so the records go (they are re-staged in a moment)
    if (specs != ct.live || images != ct.liveImages) {
        // decisions AU.2: Main's records are pictures (no atlas offset in them; its programs name only its own region)
        // and its END and `Same` run on the phone's own copies, so the change costs Main nothing but rows whose live
        // paint may now differ (a face it draws went live): every row is painted again and compared, and only a row
        // that differs is re-staged, by the paced re-stage path
        stagePagesClear("the live font set changed")
        for (h in lists) h.listBind.recheckAll()
        for (p in windowList.parked) p.bind.recheckAll()
        wheel.liveChanged()             // V1-DW1a F2: its cells are painted again, and only a part that differs is written
    }
    ct.live = specs
    ct.liveImages = images
    comp.cachedText = if (specs.isEmpty() && images.isEmpty()) null else ct
    journal.note("atlas", "$how — ${specs.size} font(s) and ${images.size} icon(s) live, $atlasBytesSent B sent this session")
    if (mode != Mode.SILENT) composeContent()
    chrome.invalidate(); chromeDirty = true
    post(Msg.Pump)
}

/** One chunk, when the link is otherwise idle. True when one was sent.
 *  The submit happens ON the loop, like every other flush's, so its id
 *  is known before its completion can possibly arrive. */
internal suspend fun Shell.pumpAtlas(st: LinkState): Boolean {
    val ct = cachedText ?: return false
    if (settings.cachedText != "on" || atlasFailed || glassesSilent) return false
    if (cacheWritesHeld()) return false               // C3 DM-T (D6): an Encode or Matrix run reads the fonts
    // §73: nothing grows and nothing is sent while the lease is gone. The lapse path leaves
    // `atlasSeenVersion` alone on purpose (a grow there hands out the whole forgotten layout
    // and its first chunk is refused, which switches cached text off for the session) — and
    // that held only while nothing else called the grow; a first-seen character is a cue too
    // now, and a lapse's own notice draws some. [atlasLeaseBack] is the one restart.
    if (atlasLapsedOwed || !st.leaseHeld) return false
    // §73: a face (or an icon) in use that no cue will ever speak for. A face whose extension was refused
    // while nobody drew it books nothing; a face a repack evicted, or one passed over as stale
    // (the pace window, the headroom), is simply not in the atlas — and coming back to either
    // draws no NEW character and no new font, so nothing cues a grow: the window's text stayed
    // pixels until some other face happened to. The retry is booked here, for this pump, when
    // such a face is being drawn; the grow below then packs it, makes room, or books the next
    // try a window of frames on (`atlasEvictFor`, the extension pass). Looked at once per frame.
    // A refused ICON is not looked for: nothing books its next try, so the look would fire on
    // every frame it is drawn — it goes again with any retry (`unrefuseAll`), as it always has.
    if (atlasRetryAtFrame < 0 && ct.useClock != atlasInUseLookedAt) {
        atlasInUseLookedAt = ct.useClock
        val a = atlas
        if (a != null && (ct.specsInUse(ATLAS_RECENT_FRAMES).any { !a.has(it) || a.isExtRefused(it) } ||
                ct.imagesInUse(ATLAS_RECENT_FRAMES).any { !a.hasImage(it) && !a.isImageRefused(it) })) atlasRetryAtFrame = ct.useClock
    }
    if (atlasRetryAtFrame >= 0 && ct.useClock >= atlasRetryAtFrame) {
        // §47: a refused face gets its retry — the refusals are
        // forgotten so `add` prices it again against a cache whose
        // stale faces may now be evictable
        atlasRetryAtFrame = -1L
        atlas?.unrefuseAll()
        atlasGrow()
    } else if (ct.seenVersion != atlasSeenVersion || ct.wantVersion != atlasWantVersion) atlasGrow()
    if (atlasInFlight != null || atlasQueue.isEmpty()) return false
    if (st.inFlight != 0 || comp.hasPending || comp.needsKeyframe) return false
    // §66: a generation reading on its way speaks for the writes acked at its send and no
    // other — nothing else is written until it lands (the reading re-asks on the pacing tick
    // and a session end fails it, so this holds nothing for ever). Nor under a STAGE flush:
    // the count's reader judges the lanes still by the shell's own books.
    if (atlasCheckInFlight || ledgerReadInFlight || stageInFlight != null) return false
    // 0.64: the count's base is read BEFORE a cache write whenever it is owed — a session's
    // first chunk (so the first batch is judged like every other), after a lost write, after a
    // repack or a mid-session reset, the row switched on mid-session. One round trip.
    if (ledgerBaseOwed(st)) return tryLedgerRead(st)
    val (chunk, gen) = atlasQueue.removeFirst()
    val write: DisplayOp = if (atlas?.v2 == true) DisplayOp.CacheWrite2(chunk) else DisplayOp.CacheWrite(chunk)
    val id = try {
        submitCacheWrite(write, "ATLAS", atlas = true)
    } catch (e: Exception) {
        Log.e("shell", "atlas chunk submit failed", e)
        atlasFailed = true
        atlasDisable("a chunk could not be submitted: ${e.message}")
        return false
    }
    atlasInFlight = id
    atlasInFlightGen = gen
    atlasBytesSent += chunk.size
    // §42: the chunk is a flush like any other in the journal — with its label
    // and transport — so the report prices the upload where it happened
    journal.flushSubmitted(id, comp.epoch, listOf(write), "ATLAS", st.transportName,
        Journal.Timing(win = current?.id ?: "", mode = mode.name))     // package G (E4): on every submit record
    journal.note("atlas", "chunk of ${chunk.size} B submitted as flush $id (${atlasQueue.size} to go)")
    return true
}

internal fun Shell.atlasDone(ev: TransportEvent.FlushDone) {
    atlasInFlight = null
    journal.flushDone(ev.id, ev.ok, ev.ackMs, ev.bytes, ev.error, ev.tookAtMs, ev.wroteAtMs, ev.ackAtMs)
    val ct = cachedText ?: return
    if (!ev.ok) {
        // §66: what landed is unknown; the next reading re-bases (booked as lost at [completeFlush], X6T)
        if (ev.error?.contains("ImgResCmd") != true && ++atlasUndelivered < ATLAS_UNDELIVERED_LIMIT) {
            // §54: not the glasses' answer but the link's end or the session's
            // sweep (the ack never came): the chunk may or may not have landed,
            // so it goes again from the acked mark — in this session if the
            // link is still up, or in the next under the kept atlas. Bounded:
            // a third such failure in a row is treated like a refusal below
            // (no unbounded re-send of a chunk the transport cannot carry)
            atlas?.rewindToAcked()
            atlasQueue.clear()
            atlasSeenVersion = -1
            atlasWantVersion = -1
            journal.note("atlas", "chunk ${ev.id} not delivered (${ev.error}) — it goes again from ${atlas?.ackedBytes ?: 0} B")
            return
        }
        atlasFailed = true
        if (ev.error?.contains("ImgResCmd") == true) {
            atlasDisable("the glasses refused a cache write: ${ev.error}")
            raiseFault("atlas", "cached text is off for this session — the glasses refused a cache write: ${ev.error}")
        } else {
            atlasDisable("$atlasUndelivered chunks in a row were not delivered, the last: ${ev.error}")
            raiseFault("atlas", "cached text is off for this session — $atlasUndelivered atlas chunks in a row were not delivered, the last: ${ev.error}")
        }
        return
    }
    atlasUndelivered = 0
    // §66: one non-empty mode-12/19 message per atlas flush — counted (and the settle window restarted) at
    // [completeFlush], before this runs (X6T: every cache write's ack in one place)
    // null: a chunk of a layout a repack replaced, or of a cut since rewound — it moves no
    // watermark; it is counted all the same, and there is nothing of it to send again
    val done = atlas?.acked(atlasInFlightGen)
    if (done != null) atlasLastAcked = done
    val st = transport.state.value           // ONE read for the two decisions below
    // 0.64: remembered until a reading of the count covers it — what a shortfall sends once more
    if (ledgerJudges(st)) atlasUnproven.addLast(AtlasWrite(cacheLedger.acked, done))
    // 0.64 R1 (RC-1's second sibling): a shortfall's re-send acked where nothing judges it any more
    // (the count went off with the re-send still queued). The keyframe belongs HERE, at its ack: one
    // asked for when the count went off would go out before the re-send's bytes had landed.
    // R2 (item 31; `R1-verify.md` §5.2 a): at the LAST message of the re-send only — one keyframe for a re-send
    // of N messages, after all of their bytes have landed — and the owed re-send the count-off kept ends here
    if (done?.resend == true && !ledgerJudges(st) && (atlas?.resendsQueued ?: 0) == 0) {
        atlasResendMissing = 0L
        journal.note("atlas", "re-send unjudged — a re-send was acked with the count off for this session: nothing judges it; keyframing")
        comp.requestKeyframe("atlas: a re-send went unjudged")
    }
    countStateChanged(st)
    if (atlasQueue.isEmpty()) {
        // the last chunk of this batch: every font whose bytes are acked
        // is on the glasses (the acked watermark, §41 — never the queued
        // one, which runs ahead of the radio). The ack says the message
        // ARRIVED, not that the firmware took it (the ack precedes the
        // decode), so on a build that can answer, the cache is read back
        // before anything is drawn from it (2026-09-15, second review).
        atlasCheckThenLive()
    }
    post(Msg.Pump)
}
