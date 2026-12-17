package wm.damage.desktop

import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertTrue
import wm.damage.core.motion.Emblem

/**
 * Stage A1 (`private/build087/ANIM-A-spec.md` §2.1; decisions D27): the committed emblem ([Emblem.RESOURCE]) is what the
 * generator makes today from `design/brand/damage-logo.png` — so a new logo is one regeneration and no flash. Context for
 * the reader: Adam's own glasses on his own firmware fork; display-rendering work; this reads one PNG.
 *
 * `DAMAGE_EMBLEM_WRITE=FILE` writes the regenerated record to FILE (the resource's path in a tree, to commit after a look
 * at `--motion-check`'s Batman strips) instead of comparing.
 */
class EmblemTest {
    @Test
    fun theCommittedEmblemIsTheGeneratorsFromTheLogo_A1() {
        val logo = EmblemGen.readLogo(EmblemGen.logoPath())
        val now = EmblemGen.record(logo)
        System.getenv("DAMAGE_EMBLEM_WRITE")?.let { f ->
            Files.write(Path.of(f), now)
            println("EmblemTest: wrote ${now.size} B to $f (logo lit box ${logo.w}x${logo.h})")
            return
        }
        val committed = Emblem.record
        assertTrue(committed.contentEquals(now), "the committed emblem (${committed.size} B) is not the generator's today (${now.size} B) — " +
            "regenerate it with DAMAGE_EMBLEM_WRITE=<tree>/core/src/main/resources${Emblem.RESOURCE} and look at the Batman's strips")
        // and every size the clip tries is a record its block holds
        for (w in listOf(128, 160, 200)) {
            val r = EmblemGen.record(logo, w)
            Emblem.check(r, wm.damage.core.wire.CfwModes.EMBLEM_BLOCK)
            println("EmblemTest: ${w} px wide, ${r.size} B")
        }
    }

    /** Squeeze-pop's pop-burst ([Emblem.BURST_RESOURCE]) is the generator's 40 × 40 outline today, and the block's one
     *  layout — the emblem, then the burst — fits the block. `DAMAGE_BURST_WRITE=FILE` writes the regenerated record
     *  instead of comparing (the resource's path in a tree, to commit after a look at Squeeze-pop's clip). */
    @Test
    fun theCommittedBurstIsTheGeneratorsAndTheBlockHoldsBoth_AK1b2b() {
        val now = EmblemGen.burst()
        System.getenv("DAMAGE_BURST_WRITE")?.let { f ->
            Files.write(Path.of(f), now)
            println("EmblemTest: wrote the burst, ${now.size} B, to $f")
            return
        }
        val committed = Emblem.burst
        assertTrue(committed.contentEquals(now), "the committed burst (${committed.size} B) is not the generator's today (${now.size} B) — " +
            "regenerate it with DAMAGE_BURST_WRITE=<tree>/core/src/main/resources${Emblem.BURST_RESOURCE}")
        val lv = EmblemGen.burstLevels()
        assertTrue(lv[0].toInt() == 0 && lv[Emblem.BURST_W / 2 * Emblem.BURST_W + Emblem.BURST_W / 2].toInt() == 0, "a corner and the centre see-through")
        assertTrue(lv.count { it.toInt() == 15 } > 0, "a lit outline")
        val block = Emblem.block
        assertTrue(block.size <= wm.damage.core.wire.CfwModes.EMBLEM_BLOCK, "the block's ${block.size} B")
        assertTrue(block.copyOfRange(0, Emblem.record.size).contentEquals(Emblem.record) &&
            block.copyOfRange(Emblem.BURST_AT, Emblem.BURST_AT + committed.size).contentEquals(committed), "the emblem, then the burst at ${Emblem.BURST_AT}")
        println("EmblemTest: the burst ${committed.size} B at ${Emblem.BURST_AT}; the block ${block.size} of ${wm.damage.core.wire.CfwModes.EMBLEM_BLOCK} B")
    }
}
