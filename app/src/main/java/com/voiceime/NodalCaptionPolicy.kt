package com.voiceime

/**
 * The text model for a live take: what the caption shows, and how a finalized
 * transcript updates the text.
 *
 * Both rules here come from Google's Live transcription documentation for
 * `gemini-3.5-transcribe-live`, and both are mode-dependent — which is the whole
 * reason this is its own seam rather than a line inside a callback.
 *
 * **The caption is not a second lane.** `interim_input_transcription` is what the
 * recogniser currently hypothesises; Google documents it for "responsive live UI
 * subtitles or preview captions". It is *replaced* by the next update, never
 * appended, and in [Mode.SMART] it "streams the literal spoken instruction rather
 * than the edited document" — so it is shown and never committed.
 *
 * **The buffer discipline follows the mode.** In [Mode.VERBATIM] the finalized
 * `input_transcription` is this segment and "callers append to their transcript
 * buffer". In [Mode.SMART] it is "the entire cumulative session transcript so
 * far … replace its active transcript buffer with each finalized
 * `input_transcription` instead of appending, **or earlier turns will be
 * duplicated**". The app ships SMART on (`SettingsStore.smartMode` defaults to
 * true on purpose — it is the cleaned-output mode), so [Mode.SMART] is the
 * branch that runs in practice; VERBATIM exists because the setting toggles.
 *
 * **This is the only place the mode may be consulted.** Reading
 * [SettingsStore.smartMode] at a call site and hard-coding append there is what
 * produced duplicated transcripts; the tests in `NodalCaptionPolicyTest` name
 * the Google sentence each branch enforces.
 *
 * Pure and framework-free: strings in, strings out. No Android types, no I/O.
 */
internal object NodalCaptionPolicy {

    /** Which transcription mode the session was opened in. */
    enum class Mode { VERBATIM, SMART }

    /** What a finalized transcript does to the text already produced. */
    enum class BufferOp {
        /** VERBATIM: this segment is new text. Append it to the buffer. */
        APPEND_SEGMENT,

        /** SMART: this text replaces everything the session produced so far. */
        REPLACE_ALL,
    }

    /**
     * The buffer operation this mode requires. Getting this wrong duplicates
     * earlier turns in SMART mode, which is the failure Google names. The
     * service must not append directly — it calls [nextBuffer], which routes
     * through here.
     */
    fun bufferOpFor(mode: Mode): BufferOp = when (mode) {
        Mode.VERBATIM -> BufferOp.APPEND_SEGMENT
        Mode.SMART -> BufferOp.REPLACE_ALL
    }

    /**
     * Normalises a finalized transcript before it reaches the buffer.
     *
     * A null or absent final means the server said nothing new — but in SMART
     * mode it also means the text was *cleared*: Google states that "If a voice
     * edit clears all text, `text` is unset (treat as `\"\"`)" — the documented
     * case being a spoken "Delete everything". A client that skips an unset field
     * keeps text the user just asked to remove, so the cleared case is resolved
     * here where it can be tested rather than at the call site.
     *
     * [sessionHasText] is whether the buffer currently holds anything. Only a
     * mode that replaces is allowed to interpret an absent final as a clear:
     * under VERBATIM an absent final is simply nothing to append, and treating it
     * as a clear would wipe a good transcript on a quiet turn.
     */
    fun normalizeFinal(raw: String?, mode: Mode, sessionHasText: Boolean): String {
        val text = raw.orEmpty()
        if (text.isEmpty() && mode == Mode.SMART && sessionHasText) return ""
        return text
    }

    /**
     * Whether a normalized final should reach the buffer at all.
     *
     * An empty result under VERBATIM is nothing to append and the caller skips it;
     * under SMART it is a deliberate clear and must be applied.
     */
    fun shouldApplyFinal(normalized: String, mode: Mode): Boolean =
        normalized.isNotEmpty() || mode == Mode.SMART

    /**
     * The buffer after one finalized transcript — the one call the service makes.
     *
     * This is the whole point of the seam: [bufferOpFor], [normalizeFinal] and
     * [shouldApplyFinal] are only correct *together*, and a caller that applies
     * them by hand can drop one. Appending unconditionally is the specific bug
     * that duplicated every earlier turn under SMART.
     */
    fun nextBuffer(current: String, raw: String?, mode: Mode): String {
        val normalized = normalizeFinal(raw, mode, sessionHasText = current.isNotEmpty())
        if (!shouldApplyFinal(normalized, mode)) return current
        return when (bufferOpFor(mode)) {
            BufferOp.APPEND_SEGMENT -> current + normalized
            BufferOp.REPLACE_ALL -> normalized
        }
    }

    /**
     * The caption to display for a live hypothesis.
     *
     * Trimmed, and empty when there is nothing to show — the view decides what an
     * empty caption looks like. Deliberately mode-independent: the field carries
     * the literal instruction in SMART mode and the document preview in VERBATIM,
     * and both are shown to the user. The mode only decides that it is never
     * written into the text, which [nextBuffer] handles.
     */
    fun captionFor(interim: String): String = interim.trim()

    /**
     * Whether a caption should be shown at all.
     *
     * A caption whose words the text already holds would repeat them on screen in
     * a second typeface, which reads as a stutter rather than as progress.
     *
     * **`endsWith` is not enough**, and that was a real defect: after a final
     * lands, the buffer ends `"…tomorrow."` while the stale hypothesis still says
     * `"…tomorrow"`. `endsWith` compares raw strings, so the full stop made it
     * false and the *prefix* of the committed text was drawn again above it.
     * SMART makes this the normal case rather than an edge case, because its
     * buffer and its interim are both cumulative — the interim is very often a
     * prefix of the text that has just replaced it.
     *
     * So the comparison ignores case, punctuation and spacing, and asks whether
     * the text already *contains* the hypothesis anywhere. Containment is the
     * right question: an interim carries no new words if the committed text
     * already says them.
     *
     * The deliberate trade-off: a genuinely new phrase that happens to appear
     * earlier in a long transcript is hidden rather than repeated. Hiding is the
     * safe direction — the failure it prevents is showing the same words twice,
     * and the content is still in the field where it was committed.
     */
    fun shouldShowCaption(interim: String, committedText: String): Boolean {
        val caption = comparable(captionFor(interim))
        if (caption.isEmpty()) return false
        val committed = comparable(committedText)
        if (committed.isEmpty()) return true
        return !committed.contains(caption)
    }

    /**
     * Lowercase letters and digits only, so punctuation and spacing cannot make
     * two spellings of the same words look different — `"Tomorrow."` and
     * `"tomorrow"` are the same caption.
     */
    private fun comparable(value: String): String =
        buildString(value.length) {
            for (c in value) {
                if (c.isLetterOrDigit()) append(c.lowercaseChar())
            }
        }
}