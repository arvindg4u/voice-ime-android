---
status: accepted
date: 2026-12-10
deciders: owner, agent
---

# The text block's height is budgeted, not guessed

## Context and Problem Statement

The take's text and its live caption are drawn by `NodalCaptionView`, a Canvas view, because
the IME window runs under `Theme.DeviceDefault.InputMethod` where a layout cannot reference
`?attr/` or Material 3 (ADR 0002).

Two sizing defects reached a device:

1. **The caption did not wrap to the expected number of lines.** The block's line cap was a
   `dp` width threshold in Kotlin (`width < 520dp ? 3 : 2`). On a portrait phone that reads as
   a width test that has nothing to do with the constraint the user was describing, and it
   made user-requested portrait-versus-landscape behaviour unreachable by resource override.
2. **Landscape did not collapse to one line.** `values-land/dimens.xml` had been added, and its
   own comment asserted the caption view needed no entry there because it was `wrap_content`
   and "reports the lines it needs". That was false: `wrap_content` reports the height of
   however many lines the *code* allowed, so a qualifier folder had nothing to override.

Both are the same mistake in different clothes — a layout budget expressed as a constant in
code, where the platform's configuration system cannot reach it.

## Decision Drivers

* **Google's IME guidance states a hard rule, not a preference.** "The UI for your IME must be
  able to scale for different screen sizes and handle both landscape and portrait
  orientations. In non-fullscreen IME mode, leave sufficient space for the application to show
  the text field and any associated context, so that **no more than half the screen is
  occupied by the IME**." A transcript block is the one part of this keyboard whose height is
  unbounded, so it is the part that has to obey that ceiling.
* **Landscape is not "portrait with less width".** In landscape the soft input sits under an app
  still showing its own content, and the vertical budget is the scarce resource. A multi-line
  transcript spends that budget on text the user cannot commit until they stop talking.
* **`values-land/` is how this app already expresses landscape.** The plate height and the
  transport height are already overridden there; a second mechanism for one view would be two
  answers to one question.
* **`InputMethodService` re-creates the input view on a configuration change.** The reference
  documents that the standard implementation regenerates the IME UI and calls
  `onCreateInputView()` again, so a qualifier-based budget is applied by construction — no
  `Configuration.ORIENTATION_LANDSCAPE` branch is needed, and adding one would put a layout
  decision in the wrong layer.
* **A line count is not a length.** It is a wrap decision, so it belongs in an `<integer>`, not
  a `<dimen>`. `StaticLayout.Builder.setMaxLines` takes the integer directly.

## Considered Options

1. **Keep a dp width threshold in the view.** Rejected: unreachable by qualifier, and the
   numbers it encodes (520dp) were never measured against anything the user could observe.
2. **Branch on `Configuration.ORIENTATION_LANDSCAPE` inside the view.** Rejected: the platform
   already selects qualifiers, and a code branch ignores every other configuration axis
   (split-screen, freeform, DeX) that the qualifier system handles correctly.
3. **`values/integers.xml` for the budget, `values-land/integers.xml` lowering it to 1, plus a
   height ceiling computed in `onMeasure`.** Chosen.
4. **Let the block grow without a ceiling and rely on `maxLines`.** Rejected: `maxLines` bounds
   lines, not pixels — a large font-scale setting turns three lines into most of a landscape
   screen, which is exactly the state Google's half-screen rule forbids.

## Decision Outcome

* **Line budgets are resources.** `ime_caption_max_lines` (3) and
  `ime_caption_max_caption_lines` (2) live in `values/integers.xml`;
  `values-land/integers.xml` sets both to 1. The caption's budget is lower in portrait because
  it is provisional text and the finalized text is the take's content.
* **`onMeasure` enforces the half-screen rule.** The ceiling is
  `displayMetrics.heightPixels / 2` less the chrome this view does not own — its root padding,
  the status row, the plate, the transport bar, the row spacing and the block gap — floored so
  a stunted screen still shows at least one line. The declared budgets are then fitted into
  whatever lines the ceiling allows, text first.
* **What is measured is what is drawn.** `onDraw` clips each block to the height `onMeasure`
  decided, so a layout built for the declared budget can never paint past the bound the ceiling
  set. The layouts stay built at the declared budget so a re-measure can raise it again without
  allocating on the layout path.
* **`values-land/dimens.xml`'s comment is corrected** to say what it actually does and why the
  caption's budget is a separate file.

## Consequences

* **Three lines in portrait is now a default, not a law.** It is still an unmeasured guess —
  nobody has looked at the rendering on a device to confirm three is the right number. It is
  now at least a *changeable* guess: one integer, in the obvious file.
* **The portrait/landscape split is expressed once**, so a future `values-w600dp-land` or a
  font-scale-aware variant is an added file rather than an edit to arithmetic.
* **The ceiling is approximate.** It subtracts the chrome it knows about by reading the same
  dimens the layout reads, but it does not measure sibling views. It is a guard rail on the one
  unbounded element, not a full layout pass — a correct trade for a view that must not allocate
  in `onDraw`, but it means the ceiling can be a few pixels off if the layout gains a row.
* **`ROOT_VERTICAL_PADDING_DP` and `STATUS_ROW_DP` are constants in the view**, not dimens,
  because the root padding is `@dimen/voice_row_spacing` applied to the container and the status
  row is `wrap_content`. They are named and commented rather than inlined; if either becomes a
  dimen, the ceiling should read it.

## Verified

* **The half-screen rule, quoted above** — Android Developers, *Create an input method*, "UI
  design considerations → Handle multiple screen sizes".
* **`setMaxLines` takes an integer and is "particularly useful in the case of ellipsizing"** —
  `android.text.StaticLayout.Builder` reference, API 23.
* **`InputMethodService` regenerates the input view on configuration change** — the
  `InputMethodService` reference for `onConfigurationChanged`: subclasses "generally don't need
  to deal directly with this on their own; the standard implementation here takes care of
  regenerating the input method UI".
* **`<integer>` resources** — *More resource types*, `res/values/filename.xml`.

**Not verified, and therefore not claimed:** that three lines in portrait is the right number.
It is a starting budget, chosen so the block can show a sentence or two without burying the
app; it was not measured against real transcript lengths on a device.

## References

* ADR 0002 — the plate is drawn, not themed (why this is a Canvas view at all)
* ADR 0009 — one turn per take, and the transcript is a subtitle (what the view displays)
* LEARNINGS 14 — a tested rule that no caller calls is a comment
* `app/src/main/res/values/integers.xml`, `app/src/main/res/values-land/integers.xml`
* `app/src/main/java/com/voiceime/NodalCaptionView.kt` — `onMeasure`, `applyLineBudget`,
  `textBlockCeilingPx`