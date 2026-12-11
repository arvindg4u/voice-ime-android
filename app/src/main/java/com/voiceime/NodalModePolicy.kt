package com.voiceime

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Pure, framework-free policy for the NODAL plate — the Chladni figure the IME
 * draws in place of a waveform.
 *
 * The conceit is physical, not decorative. Sand on a vibrating plate is shaken
 * off the moving antinodes and collects on the nodal lines, the curves where the
 * plate is still; raising the driving frequency adds nodal lines and the figure
 * gets denser. A voice keyboard is the same shape of problem: while you are
 * speaking nothing is settled, and the transcript only resolves once the sound
 * stops. So a mode here is a state of rest, and [Phase] selects which one.
 *
 * Everything is JVM-testable: unit-square coordinates in, mode numbers and
 * settled fractions out. A measure of the plate, nothing else — no audio, no
 * canvas, no Android types. The view owns pixels and the service owns state.
 */
object NodalModePolicy {

    /**
     * Which mode the plate is currently holding. These are the four states the
     * IME can be in; the plate never becomes a different screen, it just stops
     * shaking.
     */
    enum class Phase { IDLE, LISTENING, SETTLING, ERROR }

    /**
     * A vibration mode of a square plate: [m] nodal lines one way, [n] the
     * other. Denser as either rises.
     */
    data class Mode(val m: Int, val n: Int)

    /** A settled grain, in unit-square plate coordinates (`0f..1f`). */
    data class Grain(val u: Float, val v: Float)

    // ── plate geometry ───────────────────────────────────────────────────

    /**
     * Displacement of a free-edge rectangular plate at `(u, v)`, both in
     * `0f..1f`. The two-term cosine expansion is the standard closed form:
     *
     *     d = cos(m·π·u)·cos(n·π·v) − cos(n·π·u)·cos(m·π·v)
     *
     * Zero exactly on the nodal lines — which is where sand ends up, and the
     * only places the figure is legible.
     */
    fun field(m: Int, n: Int, u: Float, v: Float): Float {
        val pu = m * PI_F * u
        val pv = n * PI_F * v
        val qu = n * PI_F * u
        val qv = m * PI_F * v
        return (cos(pu) * cos(pv) - cos(qu) * cos(qv)).toFloat()
    }

    /**
     * Walk a grain downhill on `|field|` toward the nearest nodal line.
     *
     * `|field|` has a kink wherever it is zero, so the finite-difference
     * gradient is unreliable for a grain already sitting on a nodal line — a
     * naive fixed step pushes a few starts out of every four hundred back off
     * the line they began on (measured: 12/400 on mode 3·5). Two guards keep the
     * walk monotone:
     *
     * 1. a grain already inside [SETTLED_TOLERANCE] does not move at all, which
     *    is also what settled sand does;
     * 2. the walk returns the best position it saw, so a mid-path overshoot can
     *    never leave a grain worse off than where it started.
     *
     * [steps] is a cap, not a fixed cost: a grain that reaches the line early
     * stops early.
     */
    fun settle(m: Int, n: Int, u: Float, v: Float, steps: Int = SETTLE_STEPS): Grain {
        val start = Grain(clamp01(u), clamp01(v))
        var best = abs(field(m, n, start.u, start.v))
        if (best < SETTLED_TOLERANCE) return start

        var bestGrain = start
        var cu = start.u
        var cv = start.v
        var step = 0
        while (step < steps) {
            val d = abs(field(m, n, cu, cv))
            if (d < best) {
                best = d
                bestGrain = Grain(clamp01(cu), clamp01(cv))
            }
            if (d < SETTLED_TOLERANCE) break
            var gu = (abs(field(m, n, cu + GRAD_EPSILON, cv)) - d) / GRAD_EPSILON
            var gv = (abs(field(m, n, cu, cv + GRAD_EPSILON)) - d) / GRAD_EPSILON
            val g = sqrt(gu * gu + gv * gv)
            if (g == 0f) { gu = 0f; gv = 0f } else { gu /= g; gv /= g }
            cu -= gu * STEP_SIZE
            cv -= gv * STEP_SIZE
            if (cu < PLATE_MARGIN || cu > 1f - PLATE_MARGIN ||
                cv < PLATE_MARGIN || cv > 1f - PLATE_MARGIN
            ) break
            step++
        }
        // Never worse than the start — a grain must not end up further from the
        // line than it began.
        val walked = Grain(clamp01(cu), clamp01(cv))
        return if (abs(field(m, n, walked.u, walked.v)) > abs(field(m, n, bestGrain.u, bestGrain.v))) {
            bestGrain
        } else {
            walked
        }
    }

    /**
     * The share of [count] grains that end within [tolerance] of a nodal line
     * for [mode] — how resolved the figure is, `0f..1f`. Deterministic for a
     * given [seed], so the same mode always reports the same number and the view
     * can display a value it did not invent.
     *
     * [tolerance] defaults to [MEASURE_TOLERANCE], which is deliberately looser
     * than [SETTLED_TOLERANCE]. They answer different questions: the walk stops
     * when a grain is "close enough to bother", but a grain counts as visibly on
     * the line over a wider band. Using the walk's tolerance here undercounts
     * roughly two-to-one and would make the readout understate every figure.
     *
     * [spread] is the residual scatter: real sand never lands on a perfect line,
     * and widening it is what makes a listening plate read as unsettled.
     */
    fun settledFraction(
        mode: Mode,
        spread: Float,
        seed: Int,
        count: Int = SAMPLE_GRAINS,
        tolerance: Float = MEASURE_TOLERANCE,
        steps: Int = SETTLE_STEPS,
    ): Float {
        val random = Lcg(seed)
        var onNodal = 0
        var i = 0
        while (i < count) {
            val u = random.next()
            val v = random.next()
            val settled = settle(mode.m, mode.n, u, v, steps)
            val fu = clamp01(settled.u + (random.next() - 0.5f) * spread)
            val fv = clamp01(settled.v + (random.next() - 0.5f) * spread)
            if (abs(field(mode.m, mode.n, fu, fv)) < tolerance) onNodal++
            i++
        }
        return onNodal.toFloat() / count
    }

    // ── state ────────────────────────────────────────────────────────────

    /**
     * The mode each phase holds. Idle and settling are sparse and resolved;
     * listening is dense and scattered, because a plate being driven by a
     * moving frequency never settles; error is pinned to an asymmetric mode it
     * cannot leave.
     */
    fun modeForPhase(phase: Phase): Mode = when (phase) {
        Phase.IDLE -> Mode(1, 2)
        Phase.LISTENING -> Mode(5, 7)
        Phase.SETTLING -> Mode(3, 5)
        Phase.ERROR -> Mode(4, 9)
    }

    /** Residual grain drift for [phase]; only capturing phases move at all. */
    fun jitterForPhase(phase: Phase): Float = when (phase) {
        Phase.IDLE -> 0f
        Phase.LISTENING -> 0.030f
        Phase.SETTLING -> 0.004f
        Phase.ERROR -> 0f
    }

    /** Residual scatter applied when measuring [phase]'s settle. */
    fun spreadForPhase(phase: Phase): Float = when (phase) {
        Phase.IDLE -> 0.055f
        Phase.LISTENING -> 0.130f
        Phase.SETTLING -> 0.030f
        Phase.ERROR -> 0.075f
    }

    private fun seedForPhase(phase: Phase): Int = when (phase) {
        Phase.IDLE -> 11
        Phase.LISTENING -> 23
        Phase.SETTLING -> 31
        Phase.ERROR -> 43
    }

    /**
     * Measured settled fraction for [phase] — the share of grains that land on a
     * nodal line. Computed, never hardcoded, so the readout reports the plate
     * rather than asserting a value the drawing does not support.
     *
     * Measured on this implementation: idle 0.825, listen 0.204, settle 0.695,
     * err 0.254. [NodalModePolicyTest] pins the ordering and these magnitudes, so
     * changing a mode or a spread fails the suite instead of silently making the
     * readout lie.
     */
    fun crystallinityForPhase(phase: Phase): Float =
        settledFraction(modeForPhase(phase), spreadForPhase(phase), seedForPhase(phase))

    /**
     * Settled grains for [phase], as a flat `u, v` pair per grain. The view
     * draws these; regenerating per frame would be the whole cost of the effect
     * for no gain, so callers generate once per mode change.
     */
    fun dustForPhase(
        phase: Phase,
        count: Int = SAMPLE_GRAINS,
        seed: Int = seedForPhase(phase),
    ): FloatArray {
        val mode = modeForPhase(phase)
        val spread = spreadForPhase(phase)
        val random = Lcg(seed)
        val out = FloatArray(count * 2)
        var i = 0
        while (i < count) {
            val settled = settle(mode.m, mode.n, random.next(), random.next())
            out[i * 2] = clamp01(settled.u + (random.next() - 0.5f) * spread)
            out[i * 2 + 1] = clamp01(settled.v + (random.next() - 0.5f) * spread)
            i++
        }
        return out
    }

    // ── frequency ────────────────────────────────────────────────────────

    /**
     * Map a dominant frequency to the mode the plate would be holding.
     *
     * This is a deliberate simplification and worth being honest about: a real
     * plate only forms a clean figure at its own resonant frequencies, and there
     * is no simple frequency-to-mode-number law — between resonances the sand
     * just looks messy. The bands below quantise a live frequency onto the
     * nearest supported mode, which is the same settle-and-hold behaviour the
     * real plate shows, using a mapping rather than a physical model.
     *
     * Monotonic by construction: a higher frequency never yields a coarser
     * figure, which is the one property the research supports firmly.
     */
    fun modeForFrequency(hz: Float): Mode {
        val band = when {
            hz < BAND_1_HZ -> 0
            hz < BAND_2_HZ -> 1
            hz < BAND_3_HZ -> 2
            hz < BAND_4_HZ -> 3
            else -> 4
        }
        // m grows by 1 per band, n by 2: both counts rise, and n stays denser so
        // the figure keeps the asymmetric, lobed character of a real plate.
        return Mode(m = COARSE_M + band, n = COARSE_N + band * 2)
    }

    // ── live amplitude ───────────────────────────────────────────────────

    /**
     * One step of the level follower: fast attack, gradual release.
     *
     * The recorder pushes a level per audio chunk, and the amplitude inside a
     * single syllable swings several times, so driving the plate with the raw value
     * makes it strobe rather than move. Attack is immediate so a word lights the
     * plate on its first chunk; release is gradual so it fades instead of snapping
     * back. That asymmetry is what makes the plate read as driven by a voice rather
     * than as a needle on a meter.
     */
    fun followLevel(current: Float, next: Float): Float {
        val from = current.coerceIn(0f, 1f)
        val target = next.coerceIn(0f, 1f)
        val rate = if (target > from) ATTACK_RATE else RELEASE_RATE
        return from + (target - from) * rate
    }

    /**
     * How lively the plate is, `0f..1f`, from the input [level].
     *
     * **Deliberately convex**, and squared rather than linear. A straight mapping
     * makes a quiet room look busy: at a tenth of full volume it still asks for a
     * tenth of the motion, which on a dense grain field reads as "something is
     * happening" when nothing is. Squaring drops the low end hard — half volume
     * gives a third of the motion, near-silence gives almost none — so the plate
     * is still at rest until the speaker actually starts, and then moves *with*
     * them. The reported complaint was the reverse: motion at rest and no
     * difference between talking and not talking.
     *
     * [QUIET_FLOOR] is not zero on purpose: a plate under a live microphone is
     * never perfectly still, and a plate frozen solid looks broken rather than
     * attentive. It is small enough to read as rest.
     */
    fun intensityForLevel(level: Float): Float {
        val l = level.coerceIn(0f, 1f)
        return QUIET_FLOOR + (1f - QUIET_FLOOR) * l * l
    }

    /**
     * Movement of the grain field at [level]: the phase's base jitter, scaled by how
     * loud the voice is.
     *
     * **The figure deliberately does not change with loudness.** A plate's nodal
     * pattern is fixed by its mode; redrawing the pattern per syllable would read as
     * noise and would make the plate lie about what it depicts. What a voice changes
     * is how violently the *unsettled* grains are thrown — which is what
     * [jitterForPhase] models — so the level scales that.
     */
    fun jitterForLevel(baseJitter: Float, level: Float): Float =
        baseJitter * intensityForLevel(level)

    /**
     * Phase advance per frame at [level] — how fast the grains travel.
     *
     * Separate from jitter and density on purpose: those control how *far* a grain
     * wanders and how many are drawn, this controls how quickly it gets there. The
     * reported gap was that sustained speech only brightened the lattice — the field
     * was livelier but not visibly *faster*, and speed is what reads as a voice
     * driving the plate rather than a light switching on.
     *
     * The range is deliberately narrow ([DRIFT_STEP_MIN] to [DRIFT_STEP_MAX], a
     * little under double). Across a slow scatter, a fast one reads as noise rather
     * than as eagerness, and this is a keyboard a person is looking at while
     * composing a sentence.
     */
    fun driftStepForLevel(level: Float): Float =
        DRIFT_STEP_MIN + (DRIFT_STEP_MAX - DRIFT_STEP_MIN) * intensityForLevel(level)

    /**
     * How many of [totalGrains] to draw at [level].
     *
     * The field thins out as the voice drops, which is the other half of "less
     * particle moving when I am not speaking": a sparse scatter at rest, the full
     * settled figure once there is a voice driving it. Density is what makes the
     * plate look busy, so it is the natural thing to vary — and drawing fewer grains
     * is free, where generating a second field would not be. The subset is a
     * prefix of the stored field, which the LCG places uniformly, so the grains that
     * appear as the level rises are scattered across the plate rather than clumped.
     */
    fun visibleGrains(totalGrains: Int, level: Float): Int {
        if (totalGrains <= 0) return 0
        return (totalGrains * intensityForLevel(level)).toInt().coerceIn(0, totalGrains)
    }

    /**
     * Lattice brightness at [level]. The nodal lines glow as the plate is driven, so
     * the figure stays legible at a glance and the whole signal does not rest on
     * grain motion — which is subtle when the plate is small.
     */
    fun latticeAlphaForLevel(level: Float): Int =
        (LATTICE_ALPHA_MIN +
            (LATTICE_ALPHA_MAX - LATTICE_ALPHA_MIN) * level.coerceIn(0f, 1f)).toInt()

    /**
     * Drift cadence at [level]. A driven plate needs a faster frame than a slowly
     * settling one: at the settle cadence a loud syllable is over before it has been
     * drawn, which is the difference between a plate that follows a voice and one
     * that merely reacts to it.
     */
    fun frameDelayMs(level: Float): Long =
        if (level.coerceIn(0f, 1f) > LEVEL_ACTIVE) FAST_FRAME_MS else DRIFT_FRAME_MS

    // ── helpers ──────────────────────────────────────────────────────────

    private fun clamp01(x: Float): Float = x.coerceIn(PLATE_MARGIN, 1f - PLATE_MARGIN)

    /**
     * Deterministic 32-bit LCG. Same generator and constants as the concept
     * drawing, so a mode's measured crystallinity matches on both sides. Not a
     * security primitive and not used as one: it exists so a mode reproduces
     * exactly, frame after frame.
     */
    private class Lcg(seed: Int) {
        private var state: Int = seed

        fun next(): Float {
            state = state * LCG_MULTIPLIER + LCG_INCREMENT
            return ((state.toLong() and 0xFFFFFFFFL) / 4294967296.0).toFloat()
        }
    }

    // ── constants ────────────────────────────────────────────────────────

    private const val PI_F = Math.PI.toFloat()

    /** Maximum downhill steps per grain. A cap: grains settle early when they can. */
    const val SETTLE_STEPS = 26

    /** Step length of the downhill walk. */
    private const val STEP_SIZE = 0.012f

    /** Finite-difference epsilon for the gradient. */
    private const val GRAD_EPSILON = 0.0025f

    /**
     * A grain this close to a nodal line stops walking. Answers "close enough to
     * stop bothering", not "visibly settled" — see [MEASURE_TOLERANCE].
     */
    const val SETTLED_TOLERANCE = 0.05f

    /**
     * `|field|` below this reads as visually on the nodal line. Looser than
     * [SETTLED_TOLERANCE] on purpose: a grain the walk had to travel toward is
     * still visibly on the line over this wider band, and measuring at the
     * walk's tolerance halves every reported figure.
     */
    const val MEASURE_TOLERANCE = 0.15f

    /** Grains are kept off the very edge so the figure never clips. */
    private const val PLATE_MARGIN = 0.01f

    /** Grains sampled per crystallinity measurement. */
    const val SAMPLE_GRAINS = 3000

    private const val COARSE_M = 2
    private const val COARSE_N = 3

    private const val BAND_1_HZ = 200f
    private const val BAND_2_HZ = 400f
    private const val BAND_3_HZ = 800f
    private const val BAND_4_HZ = 1600f

    private const val LCG_MULTIPLIER = 1664525
    private const val LCG_INCREMENT = 1013904223

    /** Per-chunk rise of the level follower. Fast: a word lights the plate at once. */
    private const val ATTACK_RATE = 0.55f

    /** Per-chunk fall. Slower than the attack, so the plate fades rather than snaps. */
    private const val RELEASE_RATE = 0.18f

    /**
     * Share of the motion and density that survives at silence. Small enough to
     * read as rest, non-zero so the plate is not frozen. See [intensityForLevel].
     */
    private const val QUIET_FLOOR = 0.08f

    /** Phase advance at rest — the slow scatter the plate always had. */
    private const val DRIFT_STEP_MIN = 0.10f

    /** Phase advance at full level. Under double the resting value, on purpose. */
    private const val DRIFT_STEP_MAX = 0.18f

    /** Lattice alpha at silence and at full level. */
    private const val LATTICE_ALPHA_MIN = 16
    private const val LATTICE_ALPHA_MAX = 64

    /** At or above this level the drift runs at the fast cadence. */
    const val LEVEL_ACTIVE = 0.12f

    /** Drift cadence while a voice is driving the plate (~21fps). */
    private const val FAST_FRAME_MS = 48L

    /** Drift cadence for a slow scatter or a settle (~12fps). */
    private const val DRIFT_FRAME_MS = 80L
}