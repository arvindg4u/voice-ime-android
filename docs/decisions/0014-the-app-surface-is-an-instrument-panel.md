---
status: accepted
date: 2026-12-13
deciders: owner, agent
---

# The app surface becomes an instrument panel, not a form

## Context and Problem Statement

The keyboard was designed twice — the NODAL plate (ADR 0002, 0011) and the strip
that carries it (ADR 0012, 0013) — and the report behind this decision says
plainly that the keyboard and the floating button are what people use. The app
around them is not. That app is three things and one of them is a settings screen
with a clipboard screen behind a button.

The report: *"not ime, just like raw settings and clipboard screen … I want that
you completely redesign our app … a professional, minimalistic, aesthetic look …
not messy."*

`docs/design/settings.html` already argued for an instrument-panel shape. It was
written, and then not built: `activity_settings.xml` is still nine blocks in one
scroller with five always-open `TextInputLayout` fields, and
`activity_clipboard_history.xml` is a switch, a search field and two clear
buttons above a list that, on a first run, is empty. The two screens also inherit
Material 3 dynamic colour, so the only surfaces in the app that report state
change hue with the phone's wallpaper while the keyboard beside them does not.

There is a measurement worth recording because it is the reason this is not just
a restyle: the tertiary text token on both screens, `?attr/colorOnSurfaceVariant`
at 60% opacity in practice, resolves to roughly **2.9:1** on the page ground. It
carries real text — a clip's age, the privacy note, the supporting line under
every row. It fails WCAG AA, and nothing in the current build notices, because
there is no gate that computes contrast.

## Decision Drivers

* **A settings page for a voice keyboard has one job.** Answer "does this work"
  and get out of the way. Everything else is used once per install. The current
  screen gives the same area to an API-key field as to the fact that the keyboard
  is not enabled, which is the first-run blocker.
* **State has to be form before it is prose.** The keyboard learned this: a rail,
  a hue, a shape. A settings page whose verdict is three scrolls down and written
  in two paragraphs is a page that will be misread.
* **A form's Save contract is a lie in a screen with instant switches.** Today the
  clipboard switch commits on tap while the settings page has a Save button, so
  the same gesture means two different things one screen apart.
* **The privacy invariants are not negotiable.** `FLAG_SECURE`, the obscured-tap
  guard, the accessibility data-sensitivity flag, `allowBackup=false`, keys only
  in `EncryptedSharedPreferences`. A redesign that weakens one of them is not a
  redesign of this app.
* **No new machinery.** The brief says "we don't need some heavy things". Compose,
  Material 3 Expressive, a navigation library and a charting library are all
  available and all refused; the constraint is that the build file does not change.
* **Contrast is a floor and it applies to the quiet parts too.** ADR 0004's own
  words. A token used for "quiet" text still has to clear 4.5:1 against the worse
  of the two grounds it can sit on.

## Considered Options

1. **Restyle the existing layouts.** Keep the nine blocks, fix spacing and colour.
   Rejected: the problem is the information architecture, not the padding. This is
   the option that produces a screen which looks tidier and still hides its answer.
2. **Reuse `docs/design/settings.html` as specified.** That concept is right about
   the shape and was never built. Rejected as-is because it predates two things it
   could not know: the IME's light/dark NODAL pair (ADR 0011), which the app
   surface should be the light half of; and the fact that it left the clipboard
   screen out entirely, while the report names both screens.
3. **Rewrite both activities in Compose.** Rejected: two screens, a new toolkit, a
   theme migration, and the IME stays in Views regardless — so the app would carry
   two UI toolkits to draw eleven rows.
4. **An instrument panel: a status card, an evidence card, nine rows in three
   groups, one shared sheet; a scanning-first clipboard; fixed paper-and-ink
   tokens with three state hues.** Chosen.
5. **An instrument panel that keeps dynamic colour.** Rejected for the same reason
   ADR 0004 rejected it for the plate: a surface reporting state must not take its
   hues from the wallpaper, and the app surface would then disagree with the
   keyboard six inches below it.

## Decision Outcome

* **Two surfaces, one material.** `app_*` tokens in `values/colors.xml` (light) and
  `values-night/colors.xml` (dark), never `ime_*` and never `?attr/`. Paper ground,
  ink figure, **three** state hues (signal / warn / fault) and **one** accent
  (`app_rule`) that marks a quote and a pin. The keyboard's four hues stay the
  keyboard's: the app surface does not have a "listening" state to report.
* **`Theme.VoiceIme` stops being `DynamicColors`.** It keeps the semantic slots —
  `colorPrimary`, `colorError`, `colorSurface` — mapped to the three state hues, so
  a stray platform widget cannot reach a wallpaper colour, and it paints the window
  its own ground so there is no white flash before the first frame.
* **The settings screen is a verdict, then evidence, then rows.** The status card
  is a rule + chip + one sentence + two labelled facts, and its hue is applied
  through one value so the rule, the chip and the app-bar dot cannot disagree.
  The rule is 3dp across the card's **top** edge, not a vertical bar at its leading
  edge: a vertical bar needs `layout_height="match_parent"` inside a
  `wrap_content` container, and that measures against an unresolved AT_MOST spec
  and fills the screen. A fixed height cannot. See LEARNINGS 40. The
  evidence card is the newest saved clip, read from the existing `ClipboardStore`
  rather than from a new "last transcript" preference, so history stays one store
  with one retention rule and one erase.
* **There is no global Save.** A switch commits on its tap; a sheet commits on
  Done. The one exception is `customPrompt`, which writes on every keystroke
  because `SettingsStore.MAX_CUSTOM_PROMPT` truncates at save time and a Done-time
  write would silently drop the tail.
* **Five rare settings share one sheet** (`sheet_app.xml` + `openSheet` in
  `SettingsActivity`): keys, model, endpoint, custom instruction, and the
  connection test. One chrome means one place for the keyboard inset, one place for
  the obscured-tap guard on the key field, and one place for the "a commit can be
  refused" path.
* **The pinned action bar exists only while the keyboard is not enabled.** It is
  the single first-run blocker this screen can resolve; showing it always would be
  the "always-enabled button" mistake the Save button made.
* **The clipboard screen scans rather than reads.** Taller rows, larger text, two
  controls per row (copy, pin), the switch in the app bar, and one empty state with
  three sets of words — history off, nothing saved, no matches — instead of three
  layouts. The destructive footer is hidden whenever there is nothing to delete.
* **`SwitchView` replaces `MaterialSwitch`.** 40 × 22dp, two rounded rectangles and
  an animated circle, ~90 lines. `MaterialSwitch` is 52 × 32dp with a 40dp state
  halo and derives from theme component tokens; on a 72dp row it is the tallest
  element and pulls the eye off the label. The **row** is the target and carries
  the accessible state, so TalkBack announces one node, not two.
* **One inset owner per node, and `fitsSystemWindows` nowhere.** targetSdk 35 is
  edge-to-edge on Android 15+, and under edge-to-edge the window stops resizing for
  the keyboard, so `adjustResize` is a no-op. Each surface applies
  `max(systemBars, ime)` — max, not sum, because the IME inset already spans the
  navigation bar — and takes the display cutout as well as the status bar, because
  in landscape the notch is on a vertical edge.
* **Every ratio is computed against both grounds.** The rule caught a real defect
  in this change: an early `app_ink_ghost` of `#8B8F96` measured 2.87:1 on the
  ground and was replaced by `#6A6E75` (4.52 / 4.89). `app_ink_dim` and the three
  state hues all clear 4.5:1 on both grounds in both configurations; the table is
  in `docs/design/app-surface.html`.
* **The keyboard is untouched.** `ime_voice_view.xml`, `NodalPlateView`,
  `NodalCaptionView` and the `ime_*` tokens are not edited. The IME runs under
  `Theme.DeviceDefault.InputMethod` and may not read a `?attr/`; nothing in this
  decision changes that.

## Consequences

* **The app no longer inherits Material You.** Some users will read that as a
  regression, and it is the cost of the app surface agreeing with the keyboard
  instead of with the wallpaper. This is the same trade ADR 0004 made, made again
  six inches away.
* **The custom prompt commits continuously.** It is the one setting that cannot
  batch, because the store truncates. Anyone who expected "cancel" to revert a
  prompt edit is right to, and does not get it.
* **`SwitchView` is view code this repo now owns.** It is not a Material component
  and has no upstream to fix it; its accessibility contract is that the row
  announces state, which means `SwitchView` must stay
  `IMPORTANT_FOR_ACCESSIBILITY_NO` and every row must set its own description.
  The clipboard screen is the one exception and opts the switch in, because there
  is no row around it.
* **Insets are now each screen's own problem.** No `fitsSystemWindows`, no
  inherited safe area. A future screen that forgets its listener will draw under
  the status bar, and nothing will fail a build — this is a convention with a
  comment, not a gate.
* **`app_ink_ghost` is louder than the old tertiary.** It has to be: it carries
  text. Quiet text at 2.9:1 reads as disabled, which is what it was.
* **The layout files are larger.** Nine rows with a style per part is more XML than
  five `TextInputLayout`s, and `activity_settings.xml` is the biggest file in
  `res/layout`. The trade is that a row is now four lines of XML instead of
  fourteen.

## Verified

* **Every `R.*` reference resolves.** With no Android SDK on this machine, the
  grep in AGENTS.md ("What can be tested where") was run in its extended form: each
  `R.id.` / `R.string.` / `R.color.` / `R.plurals.` / `R.drawable.` / `@style` /
  `@dimen` in `app/src/main` was matched against the XML that defines it, and each
  `values*` folder was checked for a duplicate `name=`.
* **Every ratio in `docs/design/app-surface.html` is computed**, not estimated,
  from the hex values in the two colour files, with WCAG relative luminance, against
  both `app_ground` and `app_surface`.
* **The touch targets are counted.** Every row is 56 or 72dp; every icon button is
  48dp; the switch row's whole 72dp is the target.
* **Not verified, and therefore not claimed:** that any of this reads well on a
  device. There is no emulator and no device here, as ADR 0004, 0011 and 0013 all
  record for their own changes. The type scale, the sheet's animation and the
  switch's 180 ms travel are judgements; the arithmetic above is not.

## References

* `docs/design/app-surface.html` — the concept, the before/after, the measured
  tables
* ADR 0004 — one committed world, and the rejection of wallpaper-driven colour
* ADR 0011 — the keyboard's light material, which this is the light half of
* ADR 0013 — the keyboard fills its window, which the app surface deliberately does
  not (a capped reading column is a *page* property)
* `app/src/main/res/values/colors.xml`, `values-night/colors.xml` — the tokens
* `app/src/main/res/layout/activity_settings.xml`, `sheet_app.xml`,
  `activity_clipboard_history.xml`, `item_clipboard_entry.xml`
* `app/src/main/java/com/voiceime/SettingsActivity.kt`,
  `ClipboardHistoryActivity.kt`, `ui/SwitchView.kt`
* Android Developers, *Settings* pattern guidance (group, prioritise, subscreens,
  headings between groups) and *Lists* / *Top app bar* specs (56/72/88dp rows,
  64dp small bar, a row that opens ends in nothing on Android)
* Android Developers, *Display content edge-to-edge in views* — the inset types and
  the `CONSUMED`/double-padding trap
