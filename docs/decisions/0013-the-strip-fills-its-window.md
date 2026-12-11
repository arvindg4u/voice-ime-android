---
status: accepted
date: 2026-12-11
deciders: owner, agent
---

# The strip fills its window

## Context and Problem Statement

ADR 0012 capped the keyboard's content column at 560dp and centred it, on the reasoning that a
tablet is wide enough that an edge-to-edge strip loses the line-length discipline a phone layout
has. The cap was applied correctly (the earlier `android:maxWidth` attempt had been inert), and it
did what it was told.

It also left **visible side gaps in landscape on both form factors** — the phone, because a phone
in landscape is often wider than the cap, and the tablet, always. The owner's report was immediate
and is the whole of the problem statement: *"why not covering complete area in landscape in both
device, want full stretch."*

The interesting part is not the preference. It is that the reasoning 0012 used was **borrowed from
the wrong surface**, and that borrowing is what this decision corrects.

## Decision Drivers

* **The keyboard's window width is the keyboard's width.** An IME does not sit inside a larger
  content area the way an app's list item or dialog does — it *is* the bottom of the display. A gap
  at either side is not restraint, it is unpainted window, and it reads as a rendering fault
  rather than as a margin.
* **Google's "don't stretch" guidance is about app content, not the IME surface.** The Tier 2
  adaptive guidance reads: "Don't stretch UI elements (text fields, buttons, dialogs) to fill extra
  space", and the sub-rule spells out "Text fields and boxes don't stretch to full width on large
  screens". "Text fields" there means *input fields inside an app*; the rule is about a form control
  that has grown absurdly wide next to a single line of label. It is not about the keyboard, and
  every system keyboard — Gboard included — fills its window edge to edge on a tablet in landscape.
  0012 read one level too deep and applied an app-content rule to the app's chrome.
* **The strip's *height* already changes with configuration, and that is the axis that matters.**
  Landscape and tablet-landscape both give vertical room back (`values-land/`,
  `values-sw600dp-land/`), which is the scarce resource ADR 0010's half-screen rule is about. The
  width needs no such handling: the transcript simply gets more characters per line, and the block
  keeps the newest ones visible through `layoutTail` regardless.
* **Fewer moving parts.** The cap needed a Kotlin width-setter, a layout-change listener, a
  re-application from `onConfigurationChanged`, a dimen in two folders, a policy function, and a
  test. Removing it removes all seven, and the layout goes back to being declarative.

## Considered Options

1. **Keep the cap and raise it (for example 560dp to 800dp).** Rejected: it moves the same gap to a
   different width rather than removing it. A cap that only binds on some devices is a cap whose
   behaviour depends on the device, which is the thing being fixed.
2. **Cap the cap to landscape only, keep portrait centred.** Rejected: the gap is the defect, and
   the axis it appears on does not change what it is. Two rules for one row is also two rules to
   keep true.
3. **Cap only the *text* block, not the transport bar and plate.** Rejected, but it was the closest
   call. A long measure is a real readability cost, and this is the only place in the app where a
   line can run the full width of a tablet. It is rejected because the owner asked for full stretch
   and because the transcript is a *subtitle*, not body copy — it is read at a glance while
   speaking, not read in a column, and `layoutTail` already keeps only a window of it on screen.
4. **Remove the cap; everything `match_parent`.** Chosen.

## Decision Outcome

* **No cap, no centring.** The root and its content column are both `match_parent`, with the root's
  own `voice_horizontal_padding` as the only inset. `applyContentWidth`, the
  `OnLayoutChangeListener` that drove it, the `imeContent` id, the `voice_content_max_width` dimen
  (in both `values/` and `values-sw600dp/`), and `ImeLayoutPolicy.contentWidthPx` with its test are
  all removed.
* **The heights keep their qualifier folders.** `values-land/`, `values-sw600dp/` and
  `values-sw600dp-land/` are untouched by this change: the finding that a tablet in landscape is
  its own configuration stands, and it is the half of ADR 0012 that was right.
* **`NodalCaptionView`'s width handling keeps the fix, not the cap.** It still resolves its own
  width from the measure spec before laying out, so it lays the text out against the width it is
  actually given — a split-screen divider narrows it just as a cap did.
* **The reversal is recorded rather than silently applied**, because 0012's argument is the
  argument someone will re-make: the cap is a reasonable instinct, and the reason it is wrong here
  is that this surface is not the one the guidance is about. The layout file carries the same note
  in one paragraph so the next reader does not have to find this ADR.

## Consequences

* **The transcript measure is now unbounded on a large tablet.** At `sw600dp` in landscape the block
  can run to roughly 1200dp of text width. This is the accepted cost of the decision, not an
  oversight, and it is the one thing to re-open if the tablet rendering reads badly on hardware —
  option 3 above is the shape the fix should take, applied to `imeCaption` alone.
* **A file and a policy function are gone**, along with a test that could not have caught the
  defect either way: it asserted the arithmetic of a cap whose *existence* was the problem.
* **`.git` history still contains the cap**, and ADR 0012 still describes it in full. That is the
  point of the pair — the reasoning is kept, and the reversal is kept next to it.

**Device-verified (2026-12-11).** The owner reported the build "working fantastic" on hardware. That
is the check this decision most needed, because its whole argument was that the earlier reasoning
had been borrowed from the wrong surface — a claim about *fit* rather than about arithmetic, and
therefore not provable by any test this repository can run. Rendering the edge-to-edge strip on a
real display is what confirms the reading.

**Not verified, and therefore not claimed:** that the unbounded measure reads well on a 10in tablet
in landscape. The device report is from the owner's own device, which the earlier work treated as a
phone-and-tablet pair rather than the 10in specifically; the argument for removing the cap is about
which surface the guidance applies to, not about a measurement of the resulting line length. If a
10in landscape rendering ever reads badly, option 3 above is the shape the fix takes, applied to
`imeCaption` alone — `NodalCaptionView` already carries the width handling that would need.

## Verified

* **The "don't stretch" guidance is about app content, and says so in its own examples** — *Large
  screen app quality*, Tier 2 / LS-U2 and *Adaptive optimized*: "Bottom sheets are not full width on
  large screens. (Apply a maximum width to avoid stretching.) … Buttons are not full width on large
  screens … Text fields and boxes don't stretch to full width on large screens." Every example is a
  control inside a wide app window; the keyboard is the window.
* **The half-screen vertical rule is the one that applies to an IME** — *Create an input method*,
  "Handle multiple screen sizes", quoted in ADR 0010. It constrains height, not width.
* **A qualifier folder only overrides when its folder is a better match** — *App resources
  overview*, Table 2 "in order of precedence", which is why `values-sw600dp-land/` from ADR 0012 is
  kept (LEARNINGS 32).
* **`android:maxWidth` is inert on a `ViewGroup`** — `TextView#setMaxWidth`; recorded in
  LEARNINGS 31 and unaffected by this reversal.

## References

* ADR 0012 — the cap this supersedes in part, and the tablet-landscape folder it keeps
* ADR 0010 — the text block's height ceiling, the constraint that does apply to an IME
* LEARNINGS 31 — an attribute read by another class is inert
* `app/src/main/res/layout/ime_voice_view.xml` — the edge-to-edge note
* `app/src/main/res/values-sw600dp-land/dimens.xml` — the surviving half
