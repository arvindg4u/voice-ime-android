---
status: accepted
date: 2026-12-10
deciders: owner, agent
---

# One turn per take, and the transcript is a subtitle

> **Accepted 2026-12-11.** Recorded as `proposed` because it was written as a correction to ADR 0008
> and the implementation was still landing when it was committed. It has since landed and been
> device-verified: the turn boundary is the mic tap / Stop in the shipped build, the caption renders
> from `interim_input_transcription`, and the mode-dependent buffer discipline is the only path the
> service takes (`NodalCaptionPolicy.nextBuffer`). The two open questions below are unchanged and are
> not blockers — neither affects what shipped.

## Context and Problem Statement

[ADR 0008](0008-silence-commits-not-release.md) proposed that a phrase commits on a pause,
and that the client should split one capture into many turns. Both are contradicted by
Google's own Live API documentation for the model this app actually calls
(`gemini-3.5-transcribe-live`).

The turn boundary in this app is **not** a silence. It is the mic tap and the Stop button,
and that is deliberate — the transport says so explicitly:

> Manual VAD (push-to-talk): automatic activity detection is DISABLED because our mic tap /
> Stop button already marks turn boundaries — with auto-VAD the server keeps waiting for
> silence and the turn never finalizes.

Google describes exactly this configuration, and names it:

> "Manual VAD (Push-to-Talk) — For walkie-talkie interfaces or push-to-talk buttons, disable
> automatic VAD entirely and control turn boundaries explicitly using `activity_start` and
> `activity_end`."

So the app is already on the documented path. What was wrong was ADR 0008's model, which
imported a commit-on-silence rule from a different vendor's product and a per-phrase turn
splitting scheme that Google's guidance contradicts.

## Decision Drivers

* **Google explicitly warns against splitting turns at natural pauses.** On pairing voice
  editing with manual VAD: "Pair voice editing with Manual VAD … so natural pauses while
  thinking through an edit instruction do not split the turn early." Per-phrase splitting
  would break the feature it was meant to serve.
* **Google states the client's own threshold, and it is not small.** "To preserve audio
  quality with manual VAD, use an end-of-speech silence threshold of at least 500 ms in your
  client's voice activity detector. Thresholds below this value often cause fragmented audio
  that degrades transcription and model response quality."
* **The two transcription fields mean different things in the two modes.** In SMART mode
  `interim_input_transcription` streams "the literal spoken instruction rather than the
  edited document, so do not overwrite your active document buffer with interim text." A UI
  that treats both modes' interim text as a preview of the text is wrong in one of them.
* **The buffer discipline is mode-dependent and Google names the failure.** "When switching
  to `mode: "SMART"`, `server_content.input_transcription.text` returns the entire cumulative
  session transcript so far on each turn rather than a per-segment delta. Update your client
  to replace its active transcript buffer with each finalized `input_transcription` instead
  of appending, **or earlier turns will be duplicated**."
* **Voice editing already exists and is on by default.** "Voice editing is enabled by default
  whenever Smart transcription mode (`mode: "SMART"`) is active." Hand-rolling "scratch that"
  and "new line" invents a vocabulary the platform already implements.

## Considered Options

1. **Keep ADR 0008: commit on pause, split each phrase into its own turn.** Rejected — Google
   warns that splitting on natural pauses breaks voice editing, which is the feature the
   splitting was meant to enable.
2. **Switch to automatic VAD so the server owns boundaries.** Rejected: the app's own comment
   records the empirical result — with auto-VAD on, "the server keeps waiting for silence and
   the turn never finalizes".
3. **One turn per take on the existing manual-VAD path; the live surface renders interim
   caption text; buffer discipline follows the mode.** Chosen.
4. **Implement voice editing as a client-side command vocabulary.** Rejected: `source_text`
   plus SMART mode does it server-side, including carrying the previous turn's finalized text
   forward, and Google documents the clearing case (`"Delete everything"` → unset text).

## Decision Outcome

* **The turn boundary stays the mic tap / Stop button.** One capture is one turn, which is
  what the app already does and what Google documents as the push-to-talk path. Nothing about
  the boundary changes.
* **Turns are not split at phrases.** Google's warning above is the reason: a thinking pause
  inside an edit instruction must not end the turn.
* **The live surface renders interim text as a caption**, which is literally what Google says
  the field is for: "Use `interim_input_transcription` to render responsive live UI subtitles
  or preview captions." The app currently receives this and shows a status string instead.
* **Interim text is interpreted per mode.** In VERBATIM it previews the text; in SMART it is
  the spoken instruction, so it must not be written into the document buffer.
* **Buffer discipline follows the mode.** VERBATIM appends per-segment finals ("which callers
  append to their transcript buffer"); SMART replaces the buffer with the cumulative text, or
  earlier turns duplicate. Both halves are implemented in `NodalCaptionPolicy.nextBuffer`,
  which is the *only* place the mode is consulted: SMART is the mode this app ships with
  (`SettingsStore.smartMode` defaults to true), so the replace branch is the one that runs in
  practice. See LEARNINGS 14 — before this, the policy existed but the service appended
  directly, which is Google's named duplication failure.
* **Voice editing is reached through `source_text`, not through a spoken command list.** Up to
  64 KiB of pre-existing text can be passed, and SMART mode edits it by voice with the server
  maintaining the text context across turns.
* **If the client ever detects end of speech itself, the threshold is ≥ 500 ms**, per Google's
  stated floor — not the ~200 ms example Google calls out as the fragmenting case.

## Consequences

* **ADR 0008's undo-over-confirmation reasoning is unaffected and still stands**; only its
  commit model and its turn-splitting claim are withdrawn. Both were transport assumptions,
  not interaction ones.
* **The UI is smaller than ADR 0008 proposed.** With one turn per take there is no per-phrase
  commit to present, so the two-lane design (ADR 0007) has no cross-lane event to show. The
  live surface is a caption plus the committed text it is building, not two lanes racing.
* **The SMART duplication defect is fixed, and the reason it lived so long is recorded.** The
  service appended to its own buffer regardless of mode, and `NodalCaptionPolicy` — written to
  hold Google's two rules, with a test per sentence — was never called from `src/main` at all.
  The policy's own KDoc claimed the app defaulted to VERBATIM, which is false; SMART is on by
  default. Fixed in `NodalCaptionPolicy.nextBuffer` plus the socket's mode branch; the
  stale-caption echo (`endsWith` against a re-punctuated committed text) was fixed in the same
  pass. LEARNINGS 14 records both.
* **`source_text` is unused today**, so Smart mode is a half-feature: the toggle exists in
  settings ("removes fillers, fixes punctuation") and voice editing comes with it, but the app
  never supplies reference text for it to edit.
* **The undo window from ADR 0008 still has no implementation path.** `commitText` has no
  inverse; Google documents nothing about reversing an inserted transcript, because inserting
  text is the editor's business, not the API's. That risk is unchanged and unmitigated.

## Verified

Every claim above is quoted from Google's own documentation — `ai.google.dev/gemini-api/docs`
and `aistudio.google.com/docs`. Third-party summaries, blog posts, GitHub repositories and
skill catalogs that appeared in earlier research were discarded as evidence and are not cited.

* **Manual VAD is the documented push-to-talk path** — capabilities guide, *Disable automatic
  VAD* and *Manual VAD (Push-to-Talk)*.
* **The ≥ 500 ms client threshold** — capabilities guide, *Best practices for manual
  (client-side) VAD*.
* **Not splitting turns on natural pauses** — live-transcribe guide, voice editing callout.
* **Interim text is for captions, and means the instruction in SMART** — live-transcribe
  server response field reference.
* **Append in VERBATIM, replace in SMART, "or earlier turns will be duplicated"** —
  live-transcribe, *Smart transcription* warning callout.
* **`source_text` up to 64 KiB, voice editing enabled by default in SMART, unset text after
  "Delete everything" treated as `""`** — live-transcribe, *Voice editing*.
* **10-minute session duration** — live-transcribe, *Limitations*.

**Not verified, and therefore not claimed:**

* Whether `sessionResumption` and `contextWindowCompression` apply to
  `gemini-3.5-transcribe-live`. They are documented for Live API sessions generally; the
  live-transcription reference does not list them, so no claim is made about long-take
  recovery across the 10-minute cap.
* Why `buildLiveFinalizationMessages()` sends `audioStreamEnd` as well as `activityEnd`, when
  Google states "an `audioStreamEnd` isn't sent in this configuration". The app's comment calls
  the sequence "established", implying it was derived empirically; it may be harmless, necessary
  in practice, or leftover. Recorded as an open question rather than a defect.
* How the app should use the utterance-level timestamps the Live API emits — read, not designed.

## References

* ADR 0008 — the superseded model, and ADR 0007 beneath it
* ADR 0007 — the two-lane presentation, which loses its cross-lane event under this decision
* Google, *Live transcription with Gemini Live API* — `ai.google.dev/gemini-api/docs/live-api/live-transcribe`
* Google, *Live API capabilities guide* — `ai.google.dev/gemini-api/docs/live-api/capabilities`
* Google, *Audio transcription* — `ai.google.dev/gemini-api/docs/transcription` (voice editing,
  `source_text`, the verbatim/smart output comparison)
* `app/src/main/java/com/voiceime/GeminiTransports.kt` — `buildLiveSetupJson` (manual VAD,
  SMART/VERBATIM), `buildLiveFinalizationMessages`, `parseLiveInputTranscripts`
* `app/src/main/java/com/voiceime/FinalAccumulator.kt` — the append half of the buffer discipline
* `docs/LEARNINGS.md` 12 — applying one vendor's documented default to another vendor's API