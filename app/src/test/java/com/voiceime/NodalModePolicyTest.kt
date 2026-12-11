package com.voiceime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract for the NODAL plate drawing.
 *
 * These are the numbers measured off the reference implementation (see
 * docs/design/nodal.html) and re-confirmed by a standalone harness before the
 * Kotlin was written: idle 0.825, listen 0.204, settle 0.695, err 0.254. The
 * tolerances below are wide enough not to be brittle about the last grain and
 * tight enough that swapping a mode number or a spread fails here rather than
 * silently making the on-screen readout lie.
 *
 * Comparisons go through Double on purpose: JUnit's float overload is the one
 * that is easy to reach for by accident here, and it is deprecated.
 */
class NodalModePolicyTest {

    private val allPhases = NodalModePolicy.Phase.values().toList()

    private fun crystallinity(phase: NodalModePolicy.Phase): Double =
        NodalModePolicy.crystallinityForPhase(phase).toDouble()

    // ── the plate ────────────────────────────────────────────────────────

    @Test
    fun `field is zero on a known nodal line`() {
        // For mode (1,2): d(0.5, v) = cos(pi/2)cos(2pi v) - cos(pi)cos(pi v)
        //                         = 0 - (-1)cos(pi v) = cos(pi v),
        // so u = 0.5 and v = 0.5 is a node.
        assertEquals(0.0, NodalModePolicy.field(1, 2, 0.5f, 0.5f).toDouble(), 1e-5)
    }

    @Test
    fun `field is antisymmetric in its coordinates`() {
        // d(u,v) = -d(v,u) for every mode, by the two-term expansion.
        val forward = NodalModePolicy.field(3, 5, 0.3f, 0.7f).toDouble()
        val swapped = NodalModePolicy.field(3, 5, 0.7f, 0.3f).toDouble()
        assertEquals(0.0, forward + swapped, 1e-5)
    }

    @Test
    fun `no phase holds a degenerate mode`() {
        // m == n collapses the figure to diagonal lines, which is not a state we
        // ever draw; assert the phase table never reaches one, so an edit that
        // introduces a degenerate mode fails here.
        for (phase in allPhases) {
            val mode = NodalModePolicy.modeForPhase(phase)
            assertNotEquals("phase $phase must not be degenerate", mode.m, mode.n)
        }
    }

    // ── settling ─────────────────────────────────────────────────────────

    @Test
    fun `settle never leaves a grain further from the nodal line`() {
        // The kink in |field| at zero is why this is worth pinning: a naive
        // fixed-step descent pushed 12 of 400 starts back off the line they began
        // on (mode 3·5).
        //
        // Both sides are measured at the SETTLED start, not the raw one: settle
        // begins by clamping the grain onto the plate, so measuring `before` at an
        // unclamped edge coordinate compares two different points and reports a
        // phantom regression.
        val random = java.util.Random(7L)
        var worse = 0
        repeat(400) {
            val rawU = random.nextFloat()
            val rawV = random.nextFloat()
            val grain = NodalModePolicy.settle(3, 5, rawU, rawV)
            val start = NodalModePolicy.settle(3, 5, rawU, rawV, steps = 0)
            val before = kotlin.math.abs(NodalModePolicy.field(3, 5, start.u, start.v))
            val after = kotlin.math.abs(NodalModePolicy.field(3, 5, grain.u, grain.v))
            if (after > before) worse++
        }
        assertEquals("grains left worse off than they started", 0, worse)
    }

    @Test
    fun `a grain already on a nodal line does not move`() {
        val grain = NodalModePolicy.settle(1, 2, 0.5f, 0.5f)
        assertEquals(0.5, grain.u.toDouble(), 1e-4)
        assertEquals(0.5, grain.v.toDouble(), 1e-4)
    }

    @Test
    fun `settled grains stay inside the plate at the densest mode`() {
        val random = java.util.Random(99L)
        repeat(2_000) {
            val grain = NodalModePolicy.settle(6, 11, random.nextFloat(), random.nextFloat())
            assertTrue("u out of range: ${grain.u}", grain.u in 0f..1f)
            assertTrue("v out of range: ${grain.v}", grain.v in 0f..1f)
        }
    }

    // ── crystallinity: the plate's own measurement ───────────────────────

    @Test
    fun `idle is the most resolved phase`() {
        val idle = crystallinity(NodalModePolicy.Phase.IDLE)
        for (phase in allPhases - NodalModePolicy.Phase.IDLE) {
            assertTrue("idle ($idle) must exceed $phase (${crystallinity(phase)})", idle > crystallinity(phase))
        }
    }

    @Test
    fun `listening is the least resolved phase`() {
        val listening = crystallinity(NodalModePolicy.Phase.LISTENING)
        for (phase in allPhases - NodalModePolicy.Phase.LISTENING) {
            assertTrue(
                "listening ($listening) must be below $phase (${crystallinity(phase)})",
                listening < crystallinity(phase),
            )
        }
    }

    @Test
    fun `settling resolves further than listening`() {
        assertTrue(
            "settling must exceed listening",
            crystallinity(NodalModePolicy.Phase.SETTLING) > crystallinity(NodalModePolicy.Phase.LISTENING),
        )
    }

    @Test
    fun `measured crystallinity matches the reference implementation`() {
        // Pinned to the values the concept page and the harness agree on, ±0.05.
        // These are measured at MEASURE_TOLERANCE (0.15), not at the walk's own
        // stop tolerance — measuring at 0.05 reports roughly half of each figure.
        // Moving one of these means the drawing changed; update the page too.
        assertEquals(0.844, crystallinity(NodalModePolicy.Phase.IDLE), 0.05)
        assertEquals(0.207, crystallinity(NodalModePolicy.Phase.LISTENING), 0.05)
        assertEquals(0.709, crystallinity(NodalModePolicy.Phase.SETTLING), 0.05)
        assertEquals(0.255, crystallinity(NodalModePolicy.Phase.ERROR), 0.05)
    }

    @Test
    fun `the measurement tolerance is looser than the walk stop tolerance`() {
        // The bug this guards: using the walk's stop tolerance as the measurement
        // tolerance silently halved every reported figure (idle read 0.373
        // instead of 0.844). If these ever converge, the readout understates.
        assertTrue(
            "MEASURE_TOLERANCE (${NodalModePolicy.MEASURE_TOLERANCE}) must exceed " +
                "SETTLED_TOLERANCE (${NodalModePolicy.SETTLED_TOLERANCE})",
            NodalModePolicy.MEASURE_TOLERANCE > NodalModePolicy.SETTLED_TOLERANCE,
        )
    }

    @Test
    fun `crystallinity is deterministic for a phase`() {
        // The readout must not flicker: same mode, same seed, same number.
        val first = NodalModePolicy.crystallinityForPhase(NodalModePolicy.Phase.SETTLING)
        val second = NodalModePolicy.crystallinityForPhase(NodalModePolicy.Phase.SETTLING)
        assertEquals(first.toDouble(), second.toDouble(), 0.0)
    }

    @Test
    fun `crystallinity stays a fraction`() {
        for (phase in allPhases) {
            assertTrue("$phase out of range: ${crystallinity(phase)}", crystallinity(phase) in 0.0..1.0)
        }
    }

    // ── dust ─────────────────────────────────────────────────────────────

    @Test
    fun `dust is a flat uv pair per grain and stays on the plate`() {
        val dust = NodalModePolicy.dustForPhase(NodalModePolicy.Phase.SETTLING, count = 500)
        assertEquals("two floats per grain", 1_000, dust.size)
        for (i in dust.indices step 2) {
            assertTrue("u out of range: ${dust[i]}", dust[i] in 0f..1f)
            assertTrue("v out of range: ${dust[i + 1]}", dust[i + 1] in 0f..1f)
        }
    }

    @Test
    fun `dust is deterministic and stable across calls`() {
        // The view generates once per mode change; identical input must give
        // identical output or a redraw would reshuffle the figure.
        val a = NodalModePolicy.dustForPhase(NodalModePolicy.Phase.IDLE, count = 200)
        val b = NodalModePolicy.dustForPhase(NodalModePolicy.Phase.IDLE, count = 200)
        assertTrue(a.contentEquals(b))
    }

    @Test
    fun `different phases produce different figures`() {
        val idle = NodalModePolicy.dustForPhase(NodalModePolicy.Phase.IDLE, count = 200)
        val listening = NodalModePolicy.dustForPhase(NodalModePolicy.Phase.LISTENING, count = 200)
        assertTrue("idle and listening must not draw the same plate", !idle.contentEquals(listening))
    }

    // ── frequency ────────────────────────────────────────────────────────

    @Test
    fun `higher frequency never yields a coarser figure`() {
        // The one property the research supports firmly: raising the frequency
        // adds nodal lines. Monotonic in both counts, by construction.
        val bands = listOf(80f, 250f, 500f, 1_000f, 2_400f)
        var previous = NodalModePolicy.modeForFrequency(0f)
        for (hz in bands) {
            val mode = NodalModePolicy.modeForFrequency(hz)
            assertTrue("m fell at ${hz}Hz: ${previous.m} -> ${mode.m}", mode.m >= previous.m)
            assertTrue("n fell at ${hz}Hz: ${previous.n} -> ${mode.n}", mode.n >= previous.n)
            previous = mode
        }
    }

    @Test
    fun `zero and negative frequency fall back to the coarsest mode`() {
        val zero = NodalModePolicy.modeForFrequency(0f)
        assertEquals(zero, NodalModePolicy.modeForFrequency(-5f))
        // The coarsest mode is reached at and below the first band edge.
        assertEquals(zero, NodalModePolicy.modeForFrequency(10f))
        // ...and a higher band must leave it behind.
        assertNotEquals(zero, NodalModePolicy.modeForFrequency(2_000f))
    }

    @Test
    fun `mode numbers stay inside the drawable range across the spectrum`() {
        var hz = 0f
        while (hz < 8_000f) {
            val mode = NodalModePolicy.modeForFrequency(hz)
            assertTrue("m out of range at ${hz}Hz: ${mode.m}", mode.m in 1..9)
            assertTrue("n out of range at ${hz}Hz: ${mode.n}", mode.n in 1..11)
            hz += 37f
        }
    }

    // ── phase table ──────────────────────────────────────────────────────

    @Test
    fun `every phase has a mode, a jitter and a spread`() {
        for (phase in allPhases) {
            val mode = NodalModePolicy.modeForPhase(phase)
            assertTrue("$phase mode out of range", mode.m in 1..9 && mode.n in 1..11)
            assertTrue("$phase jitter out of range", NodalModePolicy.jitterForPhase(phase) in 0f..0.1f)
            assertTrue("$phase spread out of range", NodalModePolicy.spreadForPhase(phase) in 0f..0.2f)
        }
    }

    @Test
    fun `only capturing phases are in motion`() {
        // The concept's whole payoff: after the sound stops, nothing moves. Idle
        // is at rest, settling is winding down, and listening is the only phase
        // that drifts hard.
        assertEquals(0f, NodalModePolicy.jitterForPhase(NodalModePolicy.Phase.IDLE), 0f)
        assertEquals(0f, NodalModePolicy.jitterForPhase(NodalModePolicy.Phase.ERROR), 0f)
        assertTrue(NodalModePolicy.jitterForPhase(NodalModePolicy.Phase.LISTENING) > 0f)
        assertTrue(
            "listening must drift harder than settling",
            NodalModePolicy.jitterForPhase(NodalModePolicy.Phase.LISTENING) >
                NodalModePolicy.jitterForPhase(NodalModePolicy.Phase.SETTLING),
        )
    }

    // ── the voice drives the plate ────────────────────────────────────────
    //
    // This is the half that was missing: the plate selected its listening phase
    // from the amplitude but never used the value, so it reacted to *whether* the
    // user spoke and not to *how loud*. These pin the response the eye reads.

    @Test
    fun `the level rises fast on a new syllable`() {
        // Attack is immediate so a word lights the plate on its first chunks
        // rather than fading in behind the speaker.
        val afterOne = NodalModePolicy.followLevel(0f, 0.9f)
        assertTrue("one chunk should carry most of the way, was $afterOne", afterOne > 0.4f)
    }

    @Test
    fun `the level falls back gradually, not instantly`() {
        // A plate that snapped to zero between every word would read as flicker,
        // which is the classic visualizer defect the smoothing exists to prevent.
        //
        // Asserted as a *share* of what the level was, not as an absolute number:
        // the earlier version of this test required the value to stay above 0.5,
        // which was a threshold with nothing behind it. One attack step from 0 to
        // 0.9 lands at 0.495, so the test failed while the behaviour was correct.
        // The property that matters is that one quiet step removes less than half
        // of the level, whatever the rates are.
        val attack = NodalModePolicy.followLevel(0f, 0.9f)
        assertTrue("attack should have raised the level, was $attack", attack > 0f)
        val afterSilence = NodalModePolicy.followLevel(attack, 0f)
        assertTrue("must have fallen", afterSilence < attack)
        assertTrue(
            "one quiet step must keep most of the level, dropped to $afterSilence from $attack",
            afterSilence > attack * 0.5f,
        )
    }

    @Test
    fun `release is slower than attack over the same distance`() {
        val up = NodalModePolicy.followLevel(0.5f, 1.0f) - 0.5f
        val down = 0.5f - NodalModePolicy.followLevel(0.5f, 0.0f)
        assertTrue("attack $up must exceed release $down", up > down)
    }

    @Test
    fun `the level is clamped to the unit range`() {
        // The recorder is trusted but not beyond its contract: a pushed value
        // outside 0..1 must not drive a negative jitter or an alpha over 255.
        assertEquals(0f, NodalModePolicy.followLevel(0f, -5f), 0f)
        assertTrue(NodalModePolicy.followLevel(1f, 5f) <= 1f)
        assertEquals(0f, NodalModePolicy.followLevel(0f, -1f), 0f)
    }

    @Test
    fun `jitter scales with the level but never reaches zero while live`() {
        val base = NodalModePolicy.jitterForPhase(NodalModePolicy.Phase.LISTENING)
        val quiet = NodalModePolicy.jitterForLevel(base, 0f)
        val loud = NodalModePolicy.jitterForLevel(base, 1f)
        assertTrue("silence must still tremor, was $quiet", quiet > 0f)
        assertTrue("loud $loud must exceed quiet $quiet", loud > quiet)
        assertEquals("full level is the phase's own jitter", base, loud, 1e-6f)
    }

    // ── how much the plate moves ──────────────────────────────────────────

    @Test
    fun `the plate is nearly still at rest`() {
        // The reported defect was the opposite: visible motion while nobody was
        // talking. A live microphone is never perfectly quiet, so the floor is not
        // zero — but it has to read as rest, not as activity.
        val quiet = NodalModePolicy.intensityForLevel(0f)
        assertTrue("a resting plate must barely move, was $quiet", quiet < 0.10f)
        assertTrue("but must not be frozen solid", quiet > 0f)
    }

    @Test
    fun `a quiet room costs more than a linear mapping would`() {
        // Convex on purpose. Linear asks for a tenth of the motion at a tenth of
        // the level, which on a dense grain field still looks like something is
        // happening. Squaring is the difference between "at rest" and "busy".
        assertEquals(1f, NodalModePolicy.intensityForLevel(1f), 1e-6f)
        assertTrue(
            "half volume must ask for less than half the motion",
            NodalModePolicy.intensityForLevel(0.5f) < 0.5f,
        )
        assertTrue(
            "a tenth of volume must ask for far less than a tenth of the motion",
            NodalModePolicy.intensityForLevel(0.1f) < 0.1f,
        )
    }

    @Test
    fun `intensity rises with the level and clamps`() {
        val levels = listOf(0f, 0.2f, 0.4f, 0.6f, 0.8f, 1f)
        levels.zipWithNext { a, b ->
            assertTrue(
                "intensity must not fall from $a to $b",
                NodalModePolicy.intensityForLevel(a) <= NodalModePolicy.intensityForLevel(b),
            )
        }
        // A pushed value outside the contract must not drive an intensity the
        // drawing cannot use.
        assertEquals(NodalModePolicy.intensityForLevel(0f), NodalModePolicy.intensityForLevel(-3f), 1e-6f)
        assertEquals(NodalModePolicy.intensityForLevel(1f), NodalModePolicy.intensityForLevel(9f), 1e-6f)
    }

    @Test
    fun `fewer grains are drawn when the plate is quiet`() {
        // Density is what makes the field look busy, so it is the natural thing to
        // thin. The full settled figure returns at full level.
        //
        // The middle case derives its expectation from [intensityForLevel] instead
        // of a literal, because the first draft of this test said 300 where the
        // mapping produces 310 — a number picked to look plausible rather than one
        // derived from the code, which is LEARNINGS 19 again.
        //
        // Deriving it is only sound here because `intensityForLevel` is pinned
        // independently by the three tests above (floor, convexity, clamping). Had
        // it not been, this assertion would be circular: both sides would share the
        // same defect and agree with each other. The absolute bound below is the
        // second anchor, so the pair cannot drift together unnoticed.
        assertEquals(
            (1000 * NodalModePolicy.intensityForLevel(0.5f)).toInt(),
            NodalModePolicy.visibleGrains(1000, 0.5f),
        )
        assertEquals(1000, NodalModePolicy.visibleGrains(1000, 1f))
        assertTrue(
            "a quiet plate must draw far fewer grains",
            NodalModePolicy.visibleGrains(1000, 0f) < 150,
        )
    }

    @Test
    fun `visibleGrains never exceeds what the field holds`() {
        // The index loop walks a prefix of the stored array, so an over-count would
        // read past the end.
        for (level in listOf(0f, 0.3f, 0.7f, 1f, 2f, -1f)) {
            assertTrue(
                "level $level produced more grains than exist",
                NodalModePolicy.visibleGrains(500, level) <= 500,
            )
            assertTrue(NodalModePolicy.visibleGrains(500, level) >= 0)
        }
        assertEquals(0, NodalModePolicy.visibleGrains(0, 1f))
        assertEquals(0, NodalModePolicy.visibleGrains(-5, 1f))
    }

    @Test
    fun `a louder voice runs the drift faster`() {
        // The gap this closes: sustained speech used to brighten the lattice and
        // nothing else, so the plate looked lit rather than driven.
        val rest = NodalModePolicy.driftStepForLevel(0f)
        val loud = NodalModePolicy.driftStepForLevel(1f)
        assertTrue("full level must outrun rest, was $rest vs $loud", loud > rest)
        assertTrue("rest must still travel", rest > 0f)
    }

    @Test
    fun `the speed range stays narrow`() {
        // Deliberately under double. Across a slow scatter a fast one reads as
        // noise, not as eagerness, and this is a keyboard someone reads while
        // composing a sentence.
        val rest = NodalModePolicy.driftStepForLevel(0f)
        val loud = NodalModePolicy.driftStepForLevel(1f)
        assertTrue(
            "speed range ${loud / rest}x is too wide for a keyboard",
            loud / rest < 2f,
        )
    }

    @Test
    fun `speed follows the level and clamps`() {
        val levels = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
        levels.zipWithNext { a, b ->
            assertTrue(
                "speed must not fall from $a to $b",
                NodalModePolicy.driftStepForLevel(a) <= NodalModePolicy.driftStepForLevel(b),
            )
        }
        assertEquals(
            NodalModePolicy.driftStepForLevel(0f),
            NodalModePolicy.driftStepForLevel(-2f),
            1e-6f,
        )
        assertEquals(
            NodalModePolicy.driftStepForLevel(1f),
            NodalModePolicy.driftStepForLevel(7f),
            1e-6f,
        )
    }

    @Test
    fun `the lattice brightens within the byte range`() {
        assertEquals(16, NodalModePolicy.latticeAlphaForLevel(0f))
        assertEquals(64, NodalModePolicy.latticeAlphaForLevel(1f))
        // Out-of-range input must not produce an alpha argb() would reject.
        assertEquals(16, NodalModePolicy.latticeAlphaForLevel(-1f))
        assertEquals(64, NodalModePolicy.latticeAlphaForLevel(2f))
        assertTrue(NodalModePolicy.latticeAlphaForLevel(0.5f) in 17..63)
    }

    @Test
    fun `a loud level asks for the faster frame`() {
        // At the slow cadence a loud syllable is over before it has been drawn.
        assertEquals(80L, NodalModePolicy.frameDelayMs(0f))
        assertEquals(48L, NodalModePolicy.frameDelayMs(1f))
        assertEquals(80L, NodalModePolicy.frameDelayMs(-1f))
    }
}
