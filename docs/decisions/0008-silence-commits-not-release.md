---
status: superseded by 0009
date: 2026-12-10
deciders: owner, agent
---

# Silence commits, not release

> **Superseded by [0009](0009-one-turn-per-take.md).** Its commit model was imported from a
> different vendor's product and does not describe this app's transport, and its instruction
> to split a take into per-phrase turns is contradicted by Google's own guidance for the model
> this app calls. The undo-over-confirmation reasoning at its heart survives and is carried
> forward; the transport assumptions do not. Kept because a second wrong turn in the same
> area is worth being able to read.

## Context and Problem Statement

[ADR 0007](0007-two-lanes-not-a-transport-bar.md) proposed a press-and-hold strip whose
release **commits** the transcript. That is the wrong primitive, and the reason is in the
transport this app already speaks.

Streaming speech recognition commits on **silence**, not on a key release. ElevenLabs'
commit-strategy documentation says to "commit during silence or logical breaks (end of
sentence, speaker change)", and its voice-activity mode defaults to a **1.5-second silence
threshold** before a segment commits. Every dictation product surveyed behaves the same way:
the recogniser, not the finger, decides where a phrase ends.

This app already implements that ordering. `FinalAccumulator` with `LiveSessionGuard`
promotes a live tail to final text when the recogniser says the phrase is done. The data has
known where a phrase ends since before this design existed; only the surface assumed
otherwise, by putting the boundary on the user's release.

There is a second problem with committing on release: it makes the commit point something
the user has to *get right*. Release early and the phrase is cut in half; release late and a
breath becomes a commit.

## Decision Drivers

* **The boundary already exists and already works.** `FinalAccumulator` promotes on the
  recogniser's signal. A surface that invents its own boundary is fighting the pipeline.
* **A commit point the user must aim at is a defect, not an affordance.** Punctuation and
  phrase boundaries are the recogniser's job — the app already steers them through the
  custom prompt.
* **A confirmation asked before an action makes the person predict a mistake; an undo window
  lets them correct one they have noticed.** "Delayed commit over confirmation" states this
  directly: "Compared with a confirmation before sending, a visible Undo interval lets
  senders correct a discovered mistake while delivery can still be stopped." Aza Raskin's
  formulation is blunter — "Never use a warning when you mean undo."
* **Holding is comfortable for the sessions this keyboard actually gets.** Measured across
  50,000+ dictation sessions, the median is **8.2 seconds** and the 90th percentile **31
  seconds**. Hold-to-talk fatigue is a tail case, not the norm — but it is still a real case
  that needs an answer.
* **This is a messaging keyboard, not a document platform.** A four-lane model exists for
  collaborative editing with a formatting service; adopting it here would be architecture
  for a product this is not.

## Considered Options

1. **Keep release-to-commit (ADR 0007).** Rejected: it contradicts the transport, and hands
   the user a boundary the pipeline already computes.
2. **Commit on silence, and confirm before sending.** Rejected: confirmation asks the user
   to predict their own mistake. Repeated questions get dismissed unread.
3. **Commit on silence; send on an explicit action; keep a visible undo window after the
   send.** Chosen.
4. **Track phrases across the whole field with document-wide lanes.** Rejected as
   over-scoped. The unit is the current phrase, not the document.
5. **Force a trigger choice — hold or toggle — in settings.** Rejected: the research answer
   to the hold-versus-toggle question is a hybrid, not a preference.

## Decision Outcome

* **The commit point is the recogniser's silence, not the release.** A phrase stays in the
  loose state while it is still being rewritten and becomes set when the pipeline finalises
  it — the same event the existing accumulator already fires on. The finger starts and stops
  *capture*; it does not decide where a phrase ends.
* **Trigger is a hybrid, with no setting.** A release under ~600ms behaves as toggle; a
  longer hold behaves as push-to-talk. Short bursts and long passages both work without the
  user choosing, which is what the durations above call for.
* **Sending is explicit and reversible.** Commit fires the enter action the field's
  `imeOptions` already names, and a visible undo window follows it. No confirmation dialog.
* **The undo window is visible and time-bounded**, showing how long the reversal remains
  available, rather than a modal asking permission beforehand.
* **Scope is the current phrase.** The loose/settled distinction applies to the phrase being
  dictated and the text immediately around it, not to the whole field. A document-wide lane
  model is deferred as unnecessary.
* **The four spoken commands from ADR 0007 are dropped**, including `hold on`. That command
  existed to let someone release without committing, which is now the default behaviour and
  needs no gesture.

## Consequences

* **This is unimplementable in the current service without a new state.** `commitText` has no
  inverse: there is no undo on an `InputConnection`. A reversal has to be built from
  `deleteSurroundingText`, which means computing a character range across a boundary the
  field controls. Get that range wrong and the undo deletes text the user did not dictate.
  This is the largest risk in the decision and it is unverified.
* **A spoken send is ambiguous with dictation.** Saying "send it" puts those words in the
  transcript unless the pipeline distinguishes an instruction from content. The guidance is
  explicit that this boundary needs designing — a quick-dictation path that "never treats a
  trigger word as a command" — and nothing in the current transport does it. The safe
  fallback is a small explicit send target, which weakens the no-buttons claim.
* **Undo competes with the field's own undo.** The app is inserting text into someone else's
  editor; that editor may have its own undo stack, and a range-based deletion may not
  interoperate with it.
* **The 8.2-second median is desktop evidence.** Those 50,000 sessions are from a Mac
  dictation tool. A mobile keyboard's messages are shorter, which would make hold-to-talk
  *more* appropriate rather than less — but the number was not measured on this product or
  this form factor, and is used as a reason to keep hold as the default, not as proof.
* **ADR 0007's two-lane presentation still stands**; only its commit primitive is replaced.
  The loose lane becomes the in-flight phrase, and the set lane the text around it.

## Verified

* **The commit-on-silence behaviour is documented, not inferred.** ElevenLabs' transcript and
  commit-strategy reference states the commit instruction and the 1.5-second default VAD
  threshold; the same reference recommends committing at logical breaks.
* **The existing code already implements it.** `FinalAccumulator` and `LiveSessionGuard` in
  `VoiceImeService` promote a live tail to final text on the recogniser's signal — read in
  the source, not assumed from the file names.
* **"Delayed commit over confirmation" was read at its source**, including the citation of
  Raskin's rule, rather than paraphrased from a secondary summary.
* **The hold-versus-toggle durations were taken from a stated measurement** (50,000+ sessions,
  median 8.2 s, p90 31 s) rather than a general claim that holding is tiring.
* **A statistic was rejected rather than used.** An early search returned a precise-sounding
  claim — spacebar-swipe voice entry cutting completion time "by 42% for sentences >15 words
  (n = 87 engineers, median age 34)". It traces to a single SEO content page with no study
  and no corroboration; Google's own Gboard research blog reports no such figure. It is
  recorded in LEARNINGS 11 so it is not rediscovered and used.
* **What is NOT verified:** the undo window, the hybrid trigger threshold, and the
  instruction-versus-content boundary are all unbuilt and untested. The ~600 ms threshold is
  borrowed from another implementation rather than measured on this app.

## References

* ADR 0007 — the superseded proposal, kept for its presentation and its error
* `app/src/main/java/com/voiceime/VoiceImeService.kt` — `liveGuard`, `FinalAccumulator`, and
  the live-partial callback that already carries the loose lane's text
* `docs/LEARNINGS.md` 11 — the fabricated statistic, and how it was identified
* ElevenLabs, *Transcripts and commit strategies* — silence-driven commit, VAD default
* Interface Lineage, *Delayed commit over confirmation* — undo over confirm, and Raskin's rule