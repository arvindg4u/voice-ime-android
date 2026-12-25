---
status: accepted
date: 2026-12-25
deciders: owner, agent
---

# Window size classes size the column and the sheet

## Context and Problem Statement

The app surface was made "responsive" by pinning its reading column to a fixed
`@dimen/app_content_max_width` (720dp on a phone) and its sheet panel to a fixed
`@dimen/app_sheet_max_width` (560dp), each between two weighted spacers. That is
a fixed width, not a maximum. A 360dp phone got a 720dp column and a 560dp sheet:
both wider than the window, both clipped. The same fixed width was chosen from
`values-sw600dp` / `values-sw720dp`, i.e. the device's smallest width, so a
resized desktop window or split-screen pane stayed on the wrong tier and the two
activities — which declare `configChanges` and are not recreated — kept the old
geometry forever. The owner's report is the problem statement: *"not completely
adaptive. I want every type of screen size and orientation to be properly
supported — mobile, tablet, landscape, ultrawide, desktop."*

The official Android / Material 3 window size classes are the vocabulary the
platform recommends: **width** compact (<600dp), medium (600–839dp), expanded
(840–1199dp), large (1200–1599dp), extra-large (≥1600dp); **height** compact
(<480dp), medium (480–899dp), expanded (≥900dp). They are computed from the
**window's** available size, never the device's.

## Decision Drivers

* **A cap must be `min(available, cap)`.** Any other mechanism overflows the
  window it was meant to fit. A fixed width cannot be a cap (LEARNINGS 46).
* **Window, not device.** Split-screen, freeform desktop windows, foldables and
  rotation change the window while the device stays the same; the class must be
  recomputed live, without relying on activity recreation.
* **One source of truth for each axis.** `sw` qualifiers already own the
  type/spacing tier (LEARNINGS 43); width-class geometry lives in one pure
  policy and is applied by one host view, not by hand-tuned XML per folder.
* **The tests must be able to prove it.** The policy is pure JVM and the layout
  tests measure real inflation at explicit window sizes.

## Considered Options

* **`layout-*` folders or `values-w*` folders for each class.** Rejected:
  `configChanges` includes `screenSize`, so inflated views never pick up a new
  layout, and mixing `sw` and `w` families was already a silent-precedence bug
  (LEARNINGS 43); the gate fails on overlapping names.
* **`ConstraintLayout` + `layout_constraintWidth_max`.** A new dependency for one
  constraint the app can express in a small view; and the rest of the surface is
  deliberately framework-only `LinearLayout`/`FrameLayout`.
* **`android:maxWidth`.** Still ignored on view groups (LEARNINGS 42).
* **A custom host that measures `min(available, cap)` from the window's size
  class and centres the child** (chosen). It reflows on every measure pass, so
  resize, rotation, fold and split-screen need no callback; the activities only
  re-apply chrome (gutters, sheet background/margin) on configuration change.
* **Keeping the fixed 560dp/720dp widths.** Rejected: they are the bug.

## Decision Outcome

* `WindowSizeClassPolicy` (pure, JVM-tested) defines the official breakpoints,
  the per-width-class reading-column cap (compact: no cap — the window is the
  cap; medium 680dp, expanded 720dp, large 840dp, extra-large 960dp), and the
  sheet's presentation: full-width bottom sheet on compact, floating capped at
  560dp and inset by a margin (24dp, or 16dp on compact height such as phone
  landscape) from medium up.
* `com.voiceime.ui.AdaptiveColumnLayout` is a single-child host that measures
  its child to that width and centres it. Settings' page column, the clipboard
  list column and the sheet panel use it; the sheet uses `Mode.SHEET` and lives
  in a `ScrollView` so a compact-height window (phone landscape, short desktop
  window) scrolls instead of clipping.
* Both activities re-request insets and re-apply their chrome on
  `onConfigurationChanged`; gutters and typography stay on the existing `sw`
  qualifier family (one family, no overlap).
* The gates remain green and new tests pin the breakpoints and measure the
  inflated column/sheet at compact, medium, expanded, large and extra-large
  window sizes.
