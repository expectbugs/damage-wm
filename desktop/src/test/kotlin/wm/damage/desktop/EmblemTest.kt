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
}
