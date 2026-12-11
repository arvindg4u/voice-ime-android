---
status: accepted
date: 2026-12-11
deciders: owner, agent
---

# The plate gets a light variant, as a second material rather than a brightened one

## Context and Problem Statement

[ADR 0004](0004-one-committed-world.md) committed the keyboard to one world: an ink ground, a
sand figure, four state hues, and **no light mode**. It named the reason — a light/dark pair in
warm cream and terracotta would have been the most recognisable generated-design default — and it
named this exact follow-up as the thing it was *not* deciding:

> "**Dark-first with an optional light variant for daylight legibility.** Rejected for this pass:
> an IME is used indoors and briefly, and a second theme doubles the surface that must be
> re-verified. **Left open as a future decision rather than shipped unverified.**"

A report asks for it directly: the keyboard should follow the system's light and dark setting.

The question this ADR answers is therefore not *whether* to add a light variant — that was left
open and is now wanted — but *what a light variant of a committed material is*. The tempting
answer, and the wrong one, is to invert the dark palette.

## Decision Drivers

* **A plate is lit, not printed.** The dark theme works because the figure is sand catching light
  against an ink ground. Invert those values and the plate becomes a printed diagram: the
  material's whole conceit — particles on a vibrating surface — disappears.
* **Lamp colours are not pigments.** `ime_nodal_settle` is `#7FE3F0`, a pale cyan that reads as a
  glow *because* it sits on near-black. The same hue on paper is nearly invisible: it measures
  1.3:1 against `#EDEEF2`. Every state hue has to be re-derived darker, not lightened.
* **The qualifier system exists and the IME can use it.** `night` is selected when
  `uiMode & UI_MODE_NIGHT_MASK == UI_MODE_NIGHT_YES`, and Google documents the complementary trap
  for exactly this case: view code that "reads colors directly from
  `ContextCompat.getColor(context, R.color.my_red)`" gets night resources only "if the color
  itself is defined in a night-specific resource file". Both custom views read colours that way,
  so the mechanism works with no code path per theme.
* **The IME context is created before the app knows the night mode.** The input view is inflated
  with the **service's** context, and an IME's window theme is the system's
  (`Theme.DeviceDefault.InputMethod`). A `-night` qualifier is a property of the *configuration*,
  so a context captured with the wrong one resolves the wrong palette no matter what the views do.
* **Contrast is a floor and it still applies.** ADR 0004's own words: "Contrast is a floor, not a
  design." A light palette that fails it is not a design either.

## Considered Options

1. **Invert the dark palette.** Rejected — it produces a printed diagram rather than a lit plate,
   and the pale state hues fall to 1.3:1 on paper.
2. **Keep one dark world and ignore the system setting.** This is ADR 0004's shipped state.
   Rejected now because the behaviour was asked for; it is still the reason the dark palette was
   not *replaced*.
3. **A second material: paper ground, pigment hues, same four meanings, every ratio re-derived.**
   Chosen.
4. **Tint one palette toward the system accent.** Rejected: the plate is a material with physics,
   and ADR 0004 already rejected letting the wallpaper drive it for the same reason.

## Decision Outcome

* **`values/` carries the light palette and `values-night/` the dark one**, under the same token
  names. The resource system selects between them; no Kotlin reads a colour conditionally and no
  view re-derives a palette for a theme.
* **The direction of the qualifier was inverted on the first attempt.** The dark palette was left
  in `values/` and the light one put in `values-night/`, which is backwards: `-night` matches the
  *night configuration*, so in dark mode the device got paper and in light mode it got ink. The
  net effect was that switching the system theme changed nothing the user could recognise —
  reported as "no auto theme switching". A qualifier folder is named for the configuration it
  matches, not for the variant it contains. LEARNINGS 28.
* **The four state hues keep their meanings and change their nature.** On paper each is a
  *pigment*: `listen` a deep red rather than a red-orange emission, `settle` a deep teal rather
  than a pale cyan glow, `error` a dark amber. The association — capturing, settling, failed — is
  unchanged, which is what makes it the same material under different light.
* **`values-night-v31/` exists as well.** A device can match `night` and `v31` together, and
  without that directory the key would be wallpaper-coloured in light mode on API 31+ while being
  fixed violet in dark — a difference that reads as a bug, not as a theme working.
* **The service does not touch its own context.** An `attachBaseContext` override that rebuilt
  the base from a copied `Configuration` was written here and removed: copying the configuration
  *pins* it, so a later theme change never reaches the resources — the opposite of the intent.
* **A day/night flip re-inflates the input view.** Both custom views resolve their colours in
  `init` (the plate builds a hue map, the caption builds two paints), so a view that has already
  run `init` cannot be told to forget them. `onConfigurationChanged` detects the night bit
  changing and calls `setInputView(onCreateInputView())`, which Google documents for exactly this:
  "you only need to call this when dynamically changing the view".
* **The dark palette is unchanged.** This adds a variant; it does not revise the committed world.
  Anyone who never enables light mode sees the keyboard they had.

## Consequences

* **ADR 0004's "no light mode" is superseded in part, and its reasoning is not.** It rejected a
  *fashionable* light/dark pair; this is a second derived material with measured ratios. Its
  rejection of wallpaper-driven plate colour still stands and is why `values-night-v31/`
  deliberately does **not** list the NODAL tokens.
* **The verifiable surface doubled, which ADR 0004 named as the cost.** Every ratio is computed
  against `#EDEEF2`, and every value in `values-night/` has a counterpart in `values/`, so a
  missing default would fail the same grep that already checks the other qualifier folders.
* **The palettes were swapped late, after the mechanism was already thought correct.** The
  resources, the qualifier spelling and the context handling were all checked and all passed —
  and the feature was still inverted, because nothing checked *which folder held which palette*.
  A directory name carries meaning that no linter reads.
* **A light theme cannot be verified here.** As with every rendering change in this project, there
  is no device: the ratios are measured, the mechanism is documented, and whether it *looks* right
  is a report only the user can give. This is the smallest claim the feature can be shipped on.
* **Three qualifier directories now exist for two colour files** (`values/`, `values-night/`,
  `values-night-v31/`). That is the resource system's shape, not a choice, and it is the kind of
  duplication that rots silently — the completeness check is the mitigation, and it is a grep, not
  a gate.

## Verified

* **`night` qualifier behaviour and the direction of the trap** — Android Developers, *Implement
  dark theme* ("Use theme attributes or night-qualified resources instead") and *App resources
  overview* (`values-night/` selected when the night bit is set).
* **Qualifier ordering** — *App resources overview*: "you must add them ... in the order they are
  listed in the table", with `night` before the API-level qualifier, so `values-night-v31` is the
  valid spelling and `values-v31-night` is not. Google's own example is `drawable-en-rUS-night`.
* **`InputMethodService.setTheme`** exists for customising the IME window theme — noted in the
  research and **not used**: this change needed no new theme, only a correctly configured context.
  Recorded because it is the next step if a custom input-view theme is ever wanted.

**Not verified, and therefore not claimed:** that the light palette *reads* well on a device. The
contrast floors are met by computation; the aesthetic judgement is not, and cannot be, made here.

## References

* ADR 0004 — the committed world, and the "left open" this decides
* LEARNINGS 26 — two wrong approaches to the tail before the right one
* LEARNINGS 27 — a qualifier resolved before the views exist
* `app/src/main/res/values/ime_colors.xml` (light), `values-night/ime_colors.xml` (dark),
  `values-v31/ime_colors.xml` (light), `values-night-v31/ime_colors.xml` (dark)
* `app/src/main/java/com/voiceime/VoiceImeService.kt` — `attachBaseContext`,
  `refreshNightModeCaches`
