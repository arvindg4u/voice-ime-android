---
status: superseded by 0008
date: 2026-12-10
deciders: owner, agent
---

# Two lanes instead of a transport bar

> **Superseded by [0008](0008-silence-commits-not-release.md).** The two-lane presentation
> survived; the commit primitive did not. This record proposed **release-to-commit**, which
> streaming ASR guidance contradicts — a phrase commits on a silence, not on a finger
> lifting. It is kept because the record of having been wrong is the point, and because the
> superseding decision only makes sense against it.

## Context and Problem Statement

The IME's input surface is a transport bar: five targets — back, a pill holding the
mic/stop icon and timer, a ghost cancel, a clip-history badge, and Enter — plus a status
line and the NODAL plate above them. Every one of those five does something to the
*recording*. None of them shows what was *heard*.

Current voice-interface guidance says the transcript is the primary feedback surface in a
speech-to-text UI, and that it "shows whether the product heard someone more clearly than a
waveform can." The screen renders no transcript. The service receives live partials and
holds them (the `LiveSessionGuard` session gate and `FinalAccumulator` exist precisely to
order them), and the rendered surface shows a status string instead. On success the words
are copied to the clipboard and committed; on failure they are **discarded**, which is the
one outcome a transcription error can least afford.

So the plate replaced the waveform, and stands beside controls that do something the
research says a figure cannot.

## Decision Drivers

* **Words are the product.** A keyboard whose job is to produce text should render the
  text, not an abstraction of the audio that produced it.
* **Provisional and committed text are different states and the UI does not say so.**
  `FinalAccumulator` already enforces the ordering in data; nothing shows it.
* **An error must not cost what was already right.** The current error path throws away the
  transcript and offers Retry, so a network failure at the end of a long dictation loses
  the whole thing.
* **Fewer things to aim at.** The research on thumb reach favours the bottom zone and notes
  a target flush to the screen edge has an effective height larger than its visible height.
* **The voice that produces text can operate it**, once the text is on screen.

## Considered Options

1. **Keep the transport bar and add a transcript line.** Rejected: it makes an already
   five-target row taller and leaves the controls, which the transcript makes largely
   redundant, in place.
2. **Remove the plate entirely; the transcript is the only feedback.** Rejected: the plate
   still answers "is it listening" at a glance and in the periphery, which is what calm
   technology asks of a status signal. It is demoted, not deleted.
3. **A press-and-hold strip with two lanes — loose (provisional) and set (committed) —
   with the plate drawn behind the words at low opacity.** Chosen.
4. **Add a command-mode toggle, as the guidance suggests, so spoken commands are
   distinguishable from dictation.** Rejected: this keyboard has no other mode to toggle
   into. Dictation is the entire surface, and inventing a mode would create a distinction
   the product does not have.

## Decision Outcome

* **One target replaces five.** The whole strip is a single `pointerdown`/`pointerup`
  (keyboard: hold space or enter). Press and hold to capture, release to settle. Nothing is
  aimed at, so nothing can be missed.
* **Two lanes, one model.** A loose lane holds what the recogniser is still free to rewrite,
  set in a lighter wider italic (weight 200, `opsz` 120, `SOFT` 100, at 72–95% opacity). A
  set lane holds committed text, heavier and tighter (weight 400, `opsz` 96, `SOFT` 30). A
  phrase crosses when it stops being rewritten — the visual transition and the data
  transition are the same event.
* **The plate becomes ground, not hero.** Drawn behind the words at ~50% opacity, its mode
  still driven by state. It answers one question now instead of standing beside the answer.
* **Error keeps the words.** The set lane survives a failure and the error is appended
  beneath it, so Retry adds to a result rather than restarting one.
* **Four spoken commands, and no more.** `scratch that` drops the last set phrase; `new
  line` / `new paragraph` commits a break; `send it` fires the enter action the field's
  `imeOptions` already names; `hold on` stops capturing and holds the plate without
  setting. Punctuation stays the recogniser's job via the existing custom prompt rather
  than becoming a vocabulary to memorise.
* **The palette is carried over unchanged** from ADR 0004, because the plate is still on
  screen behind the words. `loose` (`#A8A296`, 7.9:1) joins the existing `set` (`#E8E0D0`,
  15.3:1).

## Consequences

* **The status string and the timer lose their home.** The transport pill's label and the
  elapsed clock have to live somewhere in the strip — most likely the lane label row —
  and that is unresolved here.
* **Cancel, back, and the clip badge need a new affordance or none.** The design removes
  the row that held them without yet deciding whether they are missed; back in particular
  is the only way to reach the previous keyboard.
* **"The words are on screen, so the screen can be operated by the same voice" is a claim
  about a pipeline that does not exist yet.** The four commands need command recognition
  inside the existing transcript flow, and nothing in the current transport distinguishes a
  command from dictation.
* **Copy-to-clipboard becomes ambiguous.** Today every transcript is copied and the toast
  says "Copied — tap to paste". With the words visibly set, a copy is less obviously needed
  and the toast is unexplained.
* **A two-lane strip is taller than the bar it replaced.** The plate's 40dp, the status row
  and the 56dp transport row come to roughly 120dp; the strip is specified at 132dp
  minimum. On a short screen that is real estate taken from the app above it.

## Verified

* **The touch-target claim was measured, and did not hold.** The obvious argument for this
  design is that five 48dp targets cannot fit a keyboard. They fit: 5 × 48dp plus four 8dp
  gaps is 272dp against 336dp available at 360dp wide, and the current transport row's
  measured widths leave the pill 118dp even at that width. The reasoning was therefore
  rewritten around aim rather than size, and the measurement is in the concept page.
* **The research claims were checked against their sources, not paraphrased from memory.**
  The transcript-as-primary-feedback claim, the subtle interim/confirmed distinction, the
  "Try again alongside Edit and send" recovery shape, and the bottom-zone/edge-target
  guidance each come from a current voice-UI or touch-target source cited in the page.
* **The page's logic was exercised**: HTML escaping, the loose/set split (head is the
  committed portion, tail the firming word), and the empty-state fallback were run against
  sample inputs. The page's JavaScript passes a syntax check and its tags balance.
* **What is NOT verified.** The page has never been rendered — this machine has no browser,
  no Playwright and no Puppeteer — so its appearance, its layout at phone width, and its
  behaviour under a real pointer are all unproven. Nothing here has been implemented in
  Kotlin: this is a design decision, and the IME still renders the transport bar.

## References

* `docs/design/serif.html` — the concept, with its four findings and their sources
* ADR 0002 — the plate is drawn, not themed; this decides how it is used
* ADR 0004 — one committed world; the palette is carried over rather than extended
* `docs/decisions/0004-one-committed-world.md` — the measured ratios reused here
* `app/src/main/java/com/voiceime/VoiceImeService.kt` — `liveGuard` and the live-partial
  callback, where the loose lane's text already arrives and is discarded