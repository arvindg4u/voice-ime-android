---
status: superseded in part by 0013
date: 2026-12-11
deciders: owner, agent
---

# The tablet strip is capped and centred, and landscape is its own folder

> **Superseded in part by [ADR 0013](0013-the-strip-fills-its-window.md), 2026-12-11.** The
> second half of this decision stands: a tablet in landscape is its own configuration
> (`values-sw600dp-land/`), and so does the finding that `android:maxWidth` on a
> `ViewGroup` is inert. What was reversed is the cap itself — the strip is edge to edge
> again on the owner's call, because a keyboard's window width *is* the keyboard's width.
> Read the first half of this document as the argument 0013 answers, not as a decision that
> still holds.

## Context and Problem Statement

The IME was written against a phone and never checked against a tablet. Two defects reached a
device, and they have different causes:

1. **Every strip ran edge to edge.** The content column was capped with
   `android:maxWidth="@dimen/voice_content_max_width"` on a `LinearLayout`. That is a `TextView`
   attribute; `ViewGroup.LayoutParams` reads only `layout_width` and `layout_height`, so the
   attribute was dropped at inflation. On a phone the column was narrower than the cap anyway, so
   nothing looked wrong; on a tablet a 560dp cap that never applied meant a full-width transcript
   line and a transport pill stretched across the display.
2. **A tablet in landscape got the portrait heights.** `values-sw600dp/dimens.xml` overrode the
   strip's lengths for tablets and `values-land/dimens.xml` for landscape, and each leaves the
   other's axis unspecified. Qualifier precedence — not composition — decides the tie, and
   smallest width outranks orientation (Table 2 is titled "in order of precedence"), so the tablet
   folder won on a tablet in landscape and handed the shortest IME on the platform its **tallest**
   chrome: a 52dp transport bar and a 40dp plate.

Neither is a styling preference. The first makes a tablet's line length unreadable and its key row
absurd; the second spends the vertical budget the app above the IME needs, which is the same
constraint ADR 0010 was written for.

## Decision Drivers

* **Google's IME guidance is a hard rule.** "The UI for your IME must be able to scale for
  different screen sizes and handle both landscape and portrait orientations. In non-fullscreen
  mode, leave sufficient space for the application to show the text field and any associated
  context, so that no more than half the screen is occupied by the IME." Landscape on a tablet is
  where that budget is thinnest, because the app keeps most of the height.
* **Stretched elements on a large screen are a named defect, not a style preference.** Google's own
  guidance for the resizability changes says it directly: "Ensure buttons, textfields, and other
  elements aren't stretched on large screens. You may have set buttons, text fields, and cards to
  `fillMaxWidth` or `match_parent`. On a phone, this looks great. However, on a tablet or foldable
  in landscape, UI elements stretch across the entire large screen." This app is `match_parent` in
  exactly that place, and the cap that was supposed to bound it never applied.
* **The platform is moving this way.** Apps targeting Android 16 (API 36) can no longer lock
  orientation or resizability on screens with a smallest width of 600dp or more. This app is on
  `targetSdk 34` and is not bound yet, so nothing here is a compliance fix — but a strip whose
  layout only works in phone portrait is the shape of change that rule exists to force, and
  `values-sw600dp-land/` is the cheap half of it.
* **`ImeLayoutPolicy.contentWidthPx` already existed and was already tested.** It encodes exactly
  this cap (`minOf(availablePx, maxWidthPx)`), and **nothing in `src/main` called it** — LEARNINGS
  14's shape, a tested rule that no caller calls is a comment. Wiring the tested policy is smaller
  than writing a new cap.
* **The qualifier system is still the right layer.** The strip heights already come from
  `values*/dimens.xml`; adding a folder is the zero-code way to express a configuration, whereas a
  `Configuration` branch in Kotlin would ignore split-screen, freeform, DeX and font scale, which
  the platform handles for free.
* **No theme may enter the IME window.** Anything that fixes this must use system colours,
  framework widgets, and `@color/ime_*` — no `?attr/` and no Material (ADR 0002).

## Considered Options

1. **Keep `android:maxWidth` and add the cap elsewhere in XML.** Rejected: the attribute is not
   read by any `ViewGroup`, so there is no XML spelling of "cap this container's width" without a
   custom view.
2. **A custom `MaxWidthLinearLayout` subclass.** Rejected: a whole view class for one cap, and the
   policy that computes the cap already exists and is tested.
3. **Set the column's width from Kotlin on the first layout, using the tested policy, and let
   `layout_gravity="center_horizontal"` centre it.** Chosen — one call, no new view, reuses
   `ImeLayoutPolicy.contentWidthPx`, and re-applies on every window size change so split-screen and
   folds are handled by the same path as rotation.
4. **`values-sw600dp-land/dimens.xml` for the tablet-landscape strip heights.** Chosen, alongside
   3 — the folder is the natural expression of "on a big screen, held the other way", and it needs
   no code.
5. **Branch on `Configuration.SCREEN_WIDTH_DP` to pick the values.** Rejected for the same reason
   ADR 0010 rejected an orientation branch: it puts a layout decision in the wrong layer and
   ignores every configuration axis except the one it reads.

## Decision Outcome

* **The cap is applied in code and the centring is left to the layout.** `applyContentWidth()` sets
  the content column's width to `ImeLayoutPolicy.contentWidthPx(root.width - padding, cap)`,
  assigning to `layoutParams` (`setLayoutParams` is what marks the parent for a re-measure —
  mutating the existing object would change the value and never re-lay out). It runs from an
  `OnLayoutChangeListener` on the root, because a view has no width before its first layout, and
  again from `onConfigurationChanged`, because a rotation, a divider drag or a fold changes the
  available width. `layout_gravity="center_horizontal"` centres the narrower child: the root is
  vertical, so `layout_gravity` places an exact-width child in the middle of its row.
* **`android:maxWidth` is removed and the comment says why**, so it is not re-added by someone who
  reads the old line as intent.
* **`values-sw600dp-land/dimens.xml` carries the tablet-landscape lengths**: the transport bar and
  the plate shrink to their landscape weights, while the tablet's wider padding and row spacing
  stay. It is a third folder rather than a change to either existing one, because the correct
  values for the other three combinations do not move.
* **`NodalCaptionView.onMeasure` resolves its width before laying out**, so a parent that hands it
  less than the spec allows (the new cap, a split-screen divider) lays the text out against the
  width it will actually be given, once.

## Consequences

* **The three strip heights now read as one family**: phone portrait 28dp, phone landscape 24dp,
  tablet portrait 40dp, tablet landscape 30dp. The rule is *landscape gives height back*, and it
  holds in both families without a code branch.
* **The cap binds only when it should.** When the available width is already under 560dp,
  `contentWidthPx` returns the available width and the column is set to `MATCH_PARENT`, so a phone
  lays out exactly as before — the change is inert below the cap.
* **The measured width is now honest.** `NodalCaptionView` reports `resolveSize(specSize, spec)`,
  the lesser of spec and content, which is what a real `wrap_content` view does. The previous code
  returned the spec size unconditionally, so a captive parent would have had the block claim more
  width than it was given.
* **A larger tablet is still uncapped per device.** `sw720dp` (10in) uses the same 560dp cap as
  `sw600dp`. That is deliberate — the cap is a readable measure, and a readable measure does not
  grow with the screen — but it means the 10in layout is *more* inset relative to its width than
  the 7in one.

**Device-verified (2026-12-11), and what that does and does not settle.** The owner reported the
build "working fantastic" on hardware, which was the one thing this decision could not establish
locally and the reason the caveat below existed. It settles the *shape* — the four strip heights
render as one family, and landscape gives height back in both families. It does not settle the
*values*: the report is a single device the owner keeps, so "44dp and 30dp look right" is not
"44dp and 30dp are right on every tablet", and the 10in inset above is still unobserved by anyone.

**Not verified, and therefore not claimed:** which of the four strip heights is *optimal*. The
landscape values follow the existing ratio rather than a measurement. What the device report buys
is that the ratio is not wrong to the eye that uses it daily — not that a better set does not
exist. The plateau is that they are changeable per configuration, in the obvious folder, with no
code.

## Verified

* **`android:maxWidth` is a `TextView` attribute** — `TextView` reference, `setMaxWidth(int)`:
  "Makes the TextView be at most this many pixels wide". `ViewGroup.LayoutParams` documents only
  `layout_width` and `layout_height` as mapped attributes, which is why the container ignored it.
* **Qualifiers have a fixed order of precedence, and precedence outranks the match count** —
  *App resources overview*, "Provide alternative resources": Table 2 "lists the valid configuration
  qualifiers, in order of precedence", and "The precedence of the qualifier (in Table 2) is more
  important than the number of qualifiers that exactly match the device." Smallest width precedes
  screen orientation, which is the tablet-landscape defect.
* **An unspecified qualifier is not defaulted** — same page: a folder is a candidate only if none
  of its qualifiers contradicts the device, so a folder that leaves an axis unspecified competes on
  that axis by precedence rather than contributing a value.
* **The half-screen rule** — *Create an input method*, "Handle multiple screen sizes", quoted in
  the Decision Drivers.
* **Stretched elements on large screens** — Android Developers Blog, "Prepare your app for the
  resizability and orientation changes in Android 17" (2026-02), quoted in the Decision Drivers.
* **Screens of smallest width 600dp+ cannot be orientation-locked from API 36** — same blog and the
  Android 16 large-screen behaviour change; context for why the split is worth having regardless of
  this app's current `targetSdk`.
* **`?attr/` does not resolve in the IME window** — ADR 0002, which is why the cap cannot be an XML
  style reference.

## References

* ADR 0002 — the plate is drawn, not themed (why this cannot be a themed XML layout)
* ADR 0010 — the text block's height is budgeted (the half-screen ceiling this change re-reads)
* LEARNINGS 14 — a tested rule that no caller calls is a comment (`contentWidthPx`)
* LEARNINGS 31 — an attribute read by another class is inert
* LEARNINGS 32 — an unspecified qualifier is not a neutral one
* `app/src/main/java/com/voiceime/VoiceImeService.kt` — `applyContentWidth`
* `app/src/main/java/com/voiceime/ImeLayoutPolicy.kt` — `contentWidthPx`
* `app/src/main/res/values-sw600dp-land/dimens.xml`
