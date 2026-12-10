---
status: accepted
date: 2026-12-10
deciders: owner, agent
---

# The NODAL plate is drawn, not themed

## Context and Problem Statement

The NODAL concept replaces the keyboard's 48-bar waveform with a vibrating Chladni
plate: sand scatters while you speak and settles into a geometric figure only once the
sound stops. The obvious implementation is a theme — new colours, a new drawable, a new
layout — which is what the app does today through `values/ime_colors.xml` and its
`values-v31` wallpaper-driven override.

That approach cannot work here, for a reason recorded in the layout file itself:
`ime_voice_view.xml` reports that the IME window runs under the system's
`Theme.DeviceDefault.InputMethod`, and **any `?attr/` reference or Material 3 style
throws `UnsupportedOperationException` at inflation** — the keyboard never appears. The
redesign is therefore not a styling exercise at all.

## Decision Drivers

* **The IME window is not ours to theme.** The constraint is a framework one and it
  cannot be worked around by adding resources; only system colours and framework
  widgets are available at inflation time.
* **The figure is generated, not stored.** A Chladni mode is a function of two integers
  and a settled particle field; there is no asset to ship and no drawable that could
  express it.
* **The existing code already proves the pattern.** `WaveformView` draws its 48 bars in
  one `onDraw` with cached geometry and a reused `RectF`, and the app is happy with it.
* **A phone keyboard has no frame budget to spare.** The plate must not be a second cost
  on top of the recorder.

## Considered Options

1. **Restyle with `values-v31` colours and new drawables.** Rejected — it cannot express
   a mode, and the IME window will not inflate anything that needs our theme.
2. **Animated vector drawables or `ObjectAnimator` on a set of shape layers.** Rejected:
   a Chladni figure is thousands of points with positions derived from a function, not a
   handful of paths that can be tweened.
3. **A single `NodalPlateView` that draws one frame of the plate in `onDraw`, fed by a
   pure `NodalModePolicy`.** Chosen.
4. **A `SurfaceView` with a render thread.** Rejected for now: the existing idle cadence
   is ~12fps and the settled plate is static, so a `View` is sufficient. Kept as a
   documented escape hatch if the frame budget is ever missed on mid-range hardware.

## Decision Outcome

* **All plate maths lives in `NodalModePolicy`** — a pure object with no Android imports.
  It exposes `field`, `settle`, `settledFraction`, `dustForPhase`, `modeForFrequency`
  and the phase table. This is the same seam `ImeLayoutPolicy` uses for the waveform, and
  it is where the tests live.
* **The view draws and nothing else.** `NodalPlateView` owns pixels and a cached dust
  buffer; the service owns state. The view never decides which mode is showing.
* **Dust is generated once per mode change, never per frame.** Settling 3,000 grains is a
  one-off cost; per-frame regeneration would be the entire expense of the effect for no
  visual gain, which is exactly the failure the research warns about.
* **No `?attr/`, no Material 3 styles, no new drawable hierarchy.** Colours are plain
  resource values read once in `init`, following `WaveformView`'s existing approach.
* **The API surface matches `WaveformView`** (`setAmplitude`, `reset`, an idle
  self-pulse), so the drop-in swap is a one-line change in the service.

## Consequences

* **`values-v31/ime_colors.xml` stops being meaningful for the plate.** Wallpaper colour
  was the old identity; a plate has its own material and does not take the wallpaper's
  hue. Those tokens stay in the tree until the rest of the IME is migrated, so the two
  systems coexist briefly rather than in one risky commit.
* **Every visual change is now a code change**, which is slower than editing a colour
  resource but is the only option the inflation constraint allows.
* **The frame budget is now something to defend.** `onDraw` must not allocate; the dust
  buffer is a `FloatArray` reused across frames, and geometry is cached in
  `onSizeChanged`. A regression here shows up as keyboard jank, not as a test failure.
* **The policy is fully testable on the JVM**, so the maths can be verified without a
  device — which is how the tolerance bug in ADR 0003 was found before any device ran.

## Verified

* The research behind the physics is cited in `docs/design/nodal.html`: sand collects on
  nodal lines (ChemedX), and higher driving frequency gives denser figures (CYSF,
  CymaVis). The plate formula `d = cos(mπu)cos(nπv) − cos(nπu)cos(mπv)` is the standard
  free-edge expansion, and its nodal lines are where `d = 0`.
* `NodalModePolicy.field(1, 2, 0.5f, 0.5f)` returns 0 to within `1e-5`, and the field is
  antisymmetric in its coordinates — both asserted in `NodalModePolicyTest`.
* The Algorithm was taken through a standalone harness before the Kotlin existed, in the
  same way `ImeLayoutPolicy`'s math is JVM-verified rather than eyeballed on a device.

## References

* `app/src/main/res/layout/ime_voice_view.xml` — the header comment stating the
  `Theme.DeviceDefault.InputMethod` / `UnsupportedOperationException` constraint
* `app/src/main/java/com/voiceime/WaveformView.kt` — the `onDraw` pattern this follows
* ADR 0003 — the two tolerances, found while verifying this policy
* `docs/design/nodal.html` — the concept, with its research sources