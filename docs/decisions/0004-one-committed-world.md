---
status: superseded in part by 0011
date: 2026-12-10
deciders: owner, agent
---

# One committed world, and no light mode

> **Superseded in part by [ADR 0011](0011-the-plate-under-light.md), 2026-12-11.** The
> decision to *replace* a fashionable light/dark pair with one committed world stands, and
> so does the rejection of wallpaper-driven plate colour. What changed is the last
> paragraph below: the light variant it left open has been taken. Read the reasoning here
> as the constraint 0011 works inside, not as a decision that was reversed.

## Context and Problem Statement

The NODAL concept needed a palette. The natural first draft — and the one I actually
built — was a warm cream ground with a serif display face and a terracotta accent, paired
with a dark variant for night. It looked considered, and both themes passed a contrast
check.

It was also the single most recognisable default in current generated design. The
artifact design guidance names that exact combination — warm cream, serif display,
terracotta accent — as its first anti-pattern, ahead of purple gradients and emoji
section markers. A light/dark pair would have shipped a keyboard that looked like every
other generated page while claiming to be a distinctive concept.

Meanwhile the existing app is committed to dynamic colour: `values-v31/ime_colors.xml`
maps every IME token to a wallpaper-derived `@android:color/system_*` value, so the
keyboard takes its accent from the user's wallpaper on Android 12+.

## Decision Drivers

* **A concept that could belong to any project is not a concept.** The plate's identity
  has to come from its own material, not from a palette that would suit a bakery.
* **The subject argues for the dark.** A plate in a lit room loses the light it reflects;
  the figure and the sand read against a dark ground, which is also why the research on
  this effect is uniformly presented that way.
* **The existing wallpaper inheritance conflicts with a fixed material.** A plate does not
  change its physics when the wallpaper changes. Keeping wallpaper-derived colour would
  make the concept decorative the moment the user themes their phone.
* **Contrast is a floor, not a design.** Both drafts passed WCAG; passing is not a reason
  to keep a default.

## Considered Options

1. **Light and dark, warm cream and near-black, terracotta accent.** Rejected — it is the
   named anti-pattern, and shipping it would have been the generic answer to a brief that
   asked for a new abstract concept.
2. **Keep dynamic colour, tint the plate with the wallpaper accent.** Rejected: the figure
   would change hue with the wallpaper, so the "material" would be a theme after all.
3. **One committed world — ink ground, sand figure, four state hues — with no light
   mode.** Chosen.
4. **Dark-first with an optional light variant for daylight legibility.** Rejected for
   this pass: an IME is used indoors and briefly, and a second theme doubles the surface
   that must be re-verified. Left open as a future decision rather than shipped unverified.

## Decision Outcome

* **Seven tokens, all defined against a single ink ground** (`#07080A`), measured rather
  than chosen by eye:

  | token | value | ratio on ink | role |
  | --- | --- | --- | --- |
  | ink | `#07080A` | — | the plate ground |
  | sand | `#E8E0D0` | 15.3:1 | settled figure, primary text |
  | sand dim | `#A8A296` | 7.9:1 | secondary text |
  | nodal line | `#5C616C` | 3.2:1 | lattice — non-text only |
  | ember | `#FF4D2E` | 6.1:1 | listening |
  | cyan | `#7FE3F0` | 13.5:1 | settling |
  | amber | `#FFC466` | 12.7:1 | error |

* **Colour carries state and is never decoration.** Four phases, four hues; no fifth
  colour is invented for a fifth mood.
* **Every text-bearing pair clears 4.5:1; the one non-text token clears 3:1.** Two drafts
  failed and were replaced rather than kept: a light-mode ember at 4.35:1 (raised to
  5.44:1) and a nodal line at 2.40:1 (raised to 3.23:1).
* **The wallpaper tint is dropped for the plate.** `values-v31` colour stays in the tree
  while the rest of the IME migrates, but the plate does not read it.
* **No light mode ships, and that is a decision rather than an omission** — the token set
  is complete and the ground is explicit, so a later light variant is additive.

## Consequences

* **The keyboard no longer matches the user's wallpaper**, which some users will notice
  as a regression even though it is the point. The counter-argument is that a plate with a
  borrowed accent is not a plate.
* **Daylight legibility is unproven.** All contrast figures are computed, and none have
  been checked outdoors on a real display. This is the weakest part of the decision and it
  is recorded as such rather than assumed to be fine.
* **Four hues now carry meaning, so they cannot be reused decoratively** — an ember accent
  on an unrelated button would read as "listening".
* **The palette is small enough to verify exhaustively**, which is why every ratio above
  is stated rather than sampled.

## Verified

* **Every ratio in the table was computed**, not estimated, and the page states the same
  numbers: sand 15.27, sand dim 7.89, nodal 3.23, ember 6.06, cyan 13.50, amber 12.73.
  A re-check confirmed all six to within 0.06 of their stated values.
* **The two failing colours were found by measurement, not by looking** — the light-mode
  ember and the nodal line failed thresholds that a screenshot would not have shown as
  broken.
* **What is not verified**: the palette has never been rendered on a device or seen by a
  human. Contrast is arithmetic; taste is not, and this decision rests partly on the
  latter.

## References

* ADR 0002 — the plate is drawn, so the palette is code rather than a theme
* `docs/design/nodal.html` — the concept, with the palette section stating the same
  measured ratios
* `app/src/main/res/values-v31/ime_colors.xml` — the wallpaper-driven tokens the plate
  deliberately does not use