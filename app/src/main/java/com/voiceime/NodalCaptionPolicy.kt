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
 * duplicated**". The app defaults to VERBATIM; the SMART branch exists so the
 * mode cannot be switched without this class changing too.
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
     * earlier turns in SMART mode, which is the failure Google names.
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
     * The caption to display for a live hypothesis.
     *
     * Trimmed, and empty when there is nothing to show — the view decides what an
     * empty caption looks like. Deliberately mode-independent: the field carries
     * the literal instruction in SMART mode and the document preview in VERBATIM,
     * and both are shown to the user. The mode only decides that it is never
     * written into the text, which is [shouldApplyFinal]'s job.
     */
    fun captionFor(interim: String): String = interim.trim()

    /**
     * Whether a caption should be shown at all. A caption equal to the text
     * already committed would repeat it on screen, which reads as a stutter
     * rather than as progress.
     */
    fun shouldShowCaption(interim: String, committedText: String): Boolean {
        val caption = captionFor(interim)
        if (caption.isEmpty()) return false
        return !committedText.trim().endsWith(caption)
    }
}