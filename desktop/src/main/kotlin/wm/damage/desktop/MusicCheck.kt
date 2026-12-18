package wm.damage.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import wm.damage.core.windows.music.AudioProfile
import wm.damage.core.windows.music.MusicDb
import wm.damage.core.windows.music.Rules

/**
 * `--music-check` (`MUSIC.md` §10): a read-only pass (bar the additive schema
 * migration the service applies at start) against the real Postgres / Qdrant / cache — counts, the catalog build, a sample query per
 * lane that exists, how many of the library's tracks map to a file of the
 * legacy cache, one art extraction. The `--epub-check` shape; not part of
 * `:core:test`. Exit 1 on any failure.
 */
object MusicCheck {
    private val failures = ArrayList<String>()

    private fun check(what: String, ok: Boolean) {
        println("  ${if (ok) "PASS" else "FAIL"}  $what")
        if (!ok) failures.add(what)
    }

    /** How many of [tracks] cache names map to a file of the legacy cache; [files] is how many files it holds, null
     *  when the directory is absent. Absent or holding no file, it has nothing to map: said, and not a failure. */
    class LegacyCount(val mapped: Int, val tracks: Int, val files: Int?) {
        val ok: Boolean get() = files == null || files == 0 || mapped >= 1
        val line: String get() = when (files) {
            null -> "the directory is absent — nothing to map"
            0 -> "the directory holds no file — nothing to map"
            else -> "$mapped of $tracks tracks map to an existing file (the directory holds $files)"
        }
    }

    /** [names] (one a track: the file name its key gives) against [dir], listed once. */
    fun legacyCacheCount(names: List<String>, dir: Path): LegacyCount {
        if (!Files.isDirectory(dir)) return LegacyCount(0, names.size, null)
        val held = Files.list(dir).use { s -> s.filter { Files.isRegularFile(it) }.map { it.fileName.toString() }.toList() }.toHashSet()
        return LegacyCount(names.count { it in held }, names.size, held.size)
    }

    fun run(cfg: Config): Nothing {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val lib = cfg.musicLibrary(scope)
            val db = lib.db
            val t0 = System.currentTimeMillis()
            val counts = db.counts()
            println("postgres ${cfg.musicDb} over ${cfg.musicSocketDir}: " + counts.entries.joinToString(" · ") { "${it.key} ${it.value}" })
            check("tracks table has rows", (counts["tracks"] ?: 0) > 0)
            // the ONE write this pass makes: the additive schema migration the
            // service applies at every start anyway (a column + an index on
            // `lyrics`), recorded once in damage_schema — said here, never hidden
            db.migrate()
            println("  additive migrations applied/recorded: ${MusicDb.MIGRATIONS.joinToString { it.first }}")
            val v = db.catalogVersion()
            val t1 = System.currentTimeMillis()
            // through the LIBRARY, not the bare db: `MusicDb.catalog`'s default
            // art predicate answers false for every track, so a catalog built
            // from it would report "0 likely have art" whatever the shelf held,
            // and the art extraction below would always fall back to track 0.
            // The library wires `Art.likelyHas`, which is what the
            // service and the phone actually see.
            lib.refreshCatalog(force = true)
            val cat = lib.catalog()
            val t2 = System.currentTimeMillis()
            val blob = cat.encode()
            println("catalog $v: ${cat.tracks.size} tracks · ${cat.artists.size} artists · ${cat.albums.size} albums · " +
                "${cat.playlists.size} playlists · ${cat.vocab.size} vocab terms · ${cat.recent.size} recent · " +
                "${blob.size / 1024} KB JSON · version ${t1 - t0} ms · build ${t2 - t1} ms")
            check("catalog builds", cat.tracks.isNotEmpty())
            check("catalog round-trips its JSON", wm.damage.core.windows.music.Catalog.decode(blob).tracks.size == cat.tracks.size)
            check("every track has a title", cat.tracks.all { it.title.isNotEmpty() })
            val withLyrics = cat.tracks.count { it.hasLyrics }
            // `hasArt` is the CHEAP bit: a folder image beside the file or an
            // already-cached extract. It cannot see an EMBEDDED picture without
            // running ffmpeg, so a low count on a shelf of embedded art is
            // correct, not broken — say which it is measuring.
            println("  $withLyrics tracks carry lyrics · ${cat.tracks.count { it.hasArt }} with folder/cached art " +
                "(embedded art is extracted on demand) · ${cat.tracks.count { it.folder.isEmpty() }} at the root")
            // a sample search
            val q = cat.tracks.firstOrNull { it.artist.isNotEmpty() }?.artist?.split(' ')?.first() ?: "a"
            val hits = db.search(q)
            println("  search \"$q\": ${hits.size} hits (${hits.take(3).joinToString(" · ") { Rules.Cand::title.get(it) }})")
            check("search answers", hits.isNotEmpty())
            // lane-1 style random with the rules
            val rnd = lib.randomLibrary(25)
            println("  library random: ${rnd.size} tracks (${rnd.take(3).joinToString(" · ") { it.title }})")
            check("library random answers with the rules applied", rnd.isNotEmpty())
            // vocab lane check
            val term = cat.vocab.firstOrNull { it.kind == "genre" }?.term
            if (term != null) {
                val byTerm = db.candsByTerm(term)
                println("  moods & genres \"$term\": ${byTerm.size} tracks")
                check("a vocab term lists its tracks", byTerm.isNotEmpty())
            }
            // playlists
            val pls = db.playlists()
            println("  playlists: ${pls.size} (${pls.count { it.adaptive }} adaptive) — " + pls.take(3).joinToString(" · ") { "${it.name} (${it.count})" })
            if (pls.isNotEmpty()) check("a playlist lists its tracks", db.playlistTracks(pls.first().id).size == pls.first().count)
            // adaptive playlists (MUSIC.md §9.8): what a refresh WOULD do — read-only;
            // the service refreshes at start, after a grab and after a rescan
            val tAd = System.currentTimeMillis()
            val planned = lib.adaptive.plan()
            val moving = planned.filter { it.next != null }
            println("  adaptive: ${planned.size} rules · ${planned.count { it.corrupt }} corrupt · ${moving.size} would change " +
                "(+${moving.sumOf { it.next!!.added }} −${moving.sumOf { it.next!!.removed }}) in ${System.currentTimeMillis() - tAd} ms — read-only here")
            for (m in moving.take(5)) println("    ${m.name}: ${m.current} → ${m.next!!.ids.size} (+${m.next!!.added} −${m.next!!.removed})")
            check("every adaptive rule parses", planned.none { it.corrupt })
            if (planned.isNotEmpty()) check("an adaptive rule materializes members", planned.any { it.members > 0 })
            // the cache-key mapping over the whole library against the legacy cache: each track's
            // name there is the cache's own (`MediaCache.pathFor`: its key, then the profile's extension)
            val legacy = legacyCacheCount(db.trackFiles().map { lib.cache.keyFor(it) + "." + AudioProfile.LEGACY.ext(it.ext) },
                Path.of(cfg.musicLegacyCache))
            println("  legacy cache (${cfg.musicLegacyCache}): ${legacy.line}")
            check("the legacy cache key mapping holds", legacy.ok)
            check("the default profile's directory is ours", lib.cache.dirFor(AudioProfile.DEFAULT).startsWith(Path.of(cfg.musicCache)))
            // one art extraction (writes only into our own art cache dir).
            // A track the catalog FLAGS as having art must actually produce
            // some: printing "none" and passing is the silent failure this
            // pass exists to have none of.
            val flagged = cat.tracks.firstOrNull { it.hasArt }
            val artTrack = flagged ?: cat.tracks.first()
            val ta = System.currentTimeMillis()
            val art = try { lib.art(artTrack.id, 56) } catch (e: Exception) { println("  art: ${e.message}"); null }
            println("  art for #${artTrack.id} \"${artTrack.title}\": ${if (art == null) "none" else "${art.size} B packed"} in ${System.currentTimeMillis() - ta} ms")
            if (flagged != null) check("a track flagged hasArt extracts an image", art != null && art.isNotEmpty())
            else println("  (no track on this shelf carries art — the extraction is unasserted)")
            // lyrics from the table only (no fetch chain in this pass)
            val lyTrack = cat.tracks.firstOrNull { it.hasLyrics }
            if (lyTrack != null) {
                val ly = db.lyrics(db.trackFile(lyTrack.id)!!)
                println("  lyrics for #${lyTrack.id} \"${lyTrack.title}\": ${if (ly == null) "none" else if (ly.synced != null) "synced ${ly.synced!!.lines().size} lines" else "plain"}")
                check("a track flagged hasLyrics reads its lyrics", ly != null && ly.found)
            }
            // Qdrant
            try {
                val qd = wm.damage.core.windows.music.Qdrant(cfg.musicQdrant, cfg.musicQdrantCollection)
                val (points, dim) = qd.info()
                println("  qdrant ${cfg.musicQdrantCollection}: $points points · $dim-dim")
                check("qdrant collection is populated with 384-dim vectors", points > 0 && dim == 384)
                val seed = cat.recent.firstOrNull() ?: cat.tracks.first().id
                val sim = lib.similar(listOf(seed), emptyList(), 5)
                println("  radio from #$seed: ${sim.joinToString(" · ") { it.title }}")
                check("recommend answers for a seed", sim.isNotEmpty())
            } catch (e: Exception) {
                check("qdrant reachable (${e.message})", false)
            }
            // the deterministic lane through the real resolver: no model, no embedder
            val lane1 = wm.damage.core.windows.music.Resolver(db, null, null, null, cfg.musicQueueSize)
            for (q in listOf("pink floyd", "random", cat.vocab.firstOrNull { it.kind == "mood" }?.term ?: "calm")) {
                val a = lane1.ask(q)
                println("  ask \"$q\": ${a.lane} · ${a.tracks.size} tracks · ${a.detail}")
                check("lane 1 answers \"$q\"", a.tracks.isNotEmpty())
            }
            // one visualizer precompute through viz.py (writes only into our own viz dir)
            if (lib.ingester == null) check("viz.py reachable (enrichment wired)", false) else {
                val t = db.trackFile(cat.tracks.minByOrNull { it.durMs.takeIf { d -> d > 0 } ?: Int.MAX_VALUE }!!.id)!!
                val tv = System.currentTimeMillis()
                val v = try { lib.viz(t.id) } catch (e: Exception) { println("  viz: ${e.message}"); null }
                println("  viz for #${t.id} \"${t.title}\" (${t.durMs / 1000} s): ${if (v == null) "none" else "${v.fps} fps · ${v.bands} bands · ${v.frameCount} frames · ${v.beatsMs.size} beats"} in ${System.currentTimeMillis() - tv} ms")
                check("viz.py computed a blob for a real track", v != null && v.frameCount > 0)
            }
            println("  media endpoint would bind :${cfg.mediaPort}; viz dir ${lib.vizDir} holds ${Files.list(lib.vizDir).use { it.count() }} blobs")
        } catch (e: Throwable) {
            e.printStackTrace()
            failures.add("music-check crashed: $e")
        } finally {
            scope.cancel()
        }
        println()
        if (failures.isEmpty()) { println("music-check: ALL CHECKS PASS"); kotlin.system.exitProcess(0) }
        println("music-check: ${failures.size} FAILURE(S):")
        for (f in failures) println("  - $f")
        kotlin.system.exitProcess(1)
    }
}
