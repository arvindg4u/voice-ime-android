---
status: accepted
date: 2026-12-10
deciders: owner, agent
---

# The walk's stop tolerance is not the measurement tolerance

## Context and Problem Statement

`NodalModePolicy` answers two questions that sound like one:

1. **When does a grain stop moving?** — the downhill walk halts when `|field|` is small
   enough that further travel is not worth the steps.
2. **Is the grain visibly on a nodal line?** — the count of settled grains, divided by
   the total, is the figure's crystallinity.

The first implementation used a single constant, `0.05f`, for both. It looked correct and
produced a plate that drew properly. It was wrong, and nothing about the drawing revealed
it: the readout reported **idle = 0.373** while the real figure is **0.844**. Every
crystallinity value on screen was understated by roughly half.

## Decision Drivers

* **A readout must report the plate, not assert a number.** The whole point of computing
  crystallinity is that the display cannot claim a resolution the drawing does not have.
  A wrong tolerance makes the honest instrument lie.
* **The two questions have different natural thresholds.** "Close enough to stop walking"
  is about effort; "visually on the line" is about appearance, and appearance is a wider
  band because the eye reads a grain near a line as on it.
* **The bug was invisible in every output except the number itself.** The plate drew a
  believable figure at either tolerance, so no screenshot could have caught it.
* **Pinning the numbers is cheaper than re-deriving them.** A future session should learn
  the right values from a failing test, not from re-running a harness.

## Considered Options

1. **One constant for both, at `0.05f`.** Rejected — this is the bug. It halves every
   reported figure because many grains that are visibly on the line sit between 0.05 and
   0.15.
2. **One constant for both, at `0.15f`.** Rejected: it stops the walk later than it needs
   to, spending steps on grains that are already visually settled, and it makes the
   physics of "settled sand stays put" less crisp.
3. **Two named constants, and a test that the measurement one is looser.** Chosen.
4. **Derive the measurement tolerance from the drawing's pixel size.** Rejected as
   over-engineering: the tolerance is a property of the figure's legibility, not of a
   particular device's density, and coupling it to pixels would make the readout differ
   between phones for no user-facing reason.

## Decision Outcome

* **`SETTLED_TOLERANCE = 0.05f`** — the walk's stop condition, and the early-out threshold
  for a grain that is already settled.
* **`MEASURE_TOLERANCE = 0.15f`** — the band inside which a grain counts as visibly on a
  nodal line. `settledFraction` defaults to this, and its doc comment says why in the
  same terms as this record.
* **A test asserts `MEASURE_TOLERANCE > SETTLED_TOLERANCE`.** If a future edit collapses
  them back to one constant, the suite fails with a message naming the bug rather than a
  number drifting quietly.
* **The measured values are pinned** in `NodalModePolicyTest`, ±0.05: idle 0.844,
  listening 0.207, settling 0.709, error 0.255. These are the numbers the concept page
  and the harness agree on; changing a mode or a spread fails the suite.
* **Settling is monotone, which is asserted separately.** `|field|` has a kink wherever it
  is zero, so a fixed-step descent could push a grain that started near a line further
  from it. The walk now keeps its best position and refuses to end worse than it started.

## Consequences

* **Crystallinity is roughly double what the single-tolerance version reported**, and all
  four phase figures moved. Anything that hardcoded the old values is now stale — which
  is precisely what the pinned test exists to surface.
* **Two constants must be changed together, or deliberately not.** Someone raising the
  walk's tolerance without thinking about measurement will fail the ordering test, which
  is the reminder the bug did not get the first time.
* **The concept page and the Kotlin must be kept in step by hand.** They share the
  algorithm but not the code; the pinned test values are the contract between them, and
  the page's stated numbers were updated to match.
* **The monotonicity guard costs a few extra steps per grain** for grains that would have
  been fine without it — roughly one start in two hundred was affected, which is worth
  paying to make "a grain never ends up worse" an actual invariant.

## Verified

* **A standalone harness caught it.** A Java mirror of the policy, run before any Gradle
  run was possible on this machine, printed `idle=0.373` against the expected `0.844`.
  Bisecting the two implementations showed the only meaningful difference was the
  tolerance passed to `settledFraction`.
* **The corrected values were recomputed**, not assumed: idle 0.8437, listening 0.2067,
  settling 0.7090, error 0.2553 at `MEASURE_TOLERANCE = 0.15`.
* **The monotonicity failure was a second, real defect** — 388 of 400 starts were fine,
  and the 12 that were not had begun already near a nodal line. Fixed by the early-out
  plus best-position guard; the harness then reported no regression.
* **A third defect in the same area was in the test, not the code**: comparing `|field|`
  at an unclamped start against a clamped end reported phantom regressions at the plate
  edge. The test now measures both sides at the settled start.

## References

* ADR 0002 — the plate is drawn, which is why a wrong number could hide
* `app/src/main/java/com/voiceime/NodalModePolicy.kt` — both constants, and the
  `settledFraction` doc comment explaining the distinction
* `app/src/test/java/com/voiceime/NodalModePolicyTest.kt` — the ordering test and the
  pinned values
* `docs/design/nodal.html` — the concept, whose states were updated to the measured values