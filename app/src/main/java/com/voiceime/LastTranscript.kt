package com.voiceime

import android.content.Context

/**
 * The last line the keyboard actually transcribed, held in memory only.
 *
 * This exists to prove the microphone works, not to keep a log. A status string
 * that says "recording" is a claim; the text the recogniser produced from that
 * recording is evidence, and it is the difference between a mic that is capturing
 * and one that is capturing silence.
 *
 * **Nothing here touches disk.** It is a process-scoped field, so the line dies
 * with the process, which is the strongest form of "not stored" available. There
 * is deliberately no preference, no file and no database behind it: a transcript
 * on disk is exactly what the privacy invariants forbid, and a counter or a
 * timestamp written to wake a listener would be a stored transcript by another
 * name.
 *
 * The cost of that choice is that the Settings screen refreshes on resume rather
 * than live. That is the right trade here — a person reads this line after
 * dictating, not while watching for it — and it keeps the whole mechanism to one
 * field and two functions.
 */
object LastTranscript {

    /** In-memory only, never persisted. Volatile: written from the service. */
    @Volatile
    private var line: String = ""

    /** What a two-line label can show; more would be clipped anyway. */
    private const val MAX_KEPT = 160

    /** The last transcript, or an empty string when there has been none. */
    fun get(@Suppress("UNUSED_PARAMETER") context: Context): String = line

    /**
     * Record a transcript for display.
     *
     * The text is truncated to what a two-line label can show, keeping the **end**
     * of it — the newest words are the ones that say what was heard, the same
     * rule the keyboard's own transcript block follows.
     */
    fun put(context: Context, text: String) {
        val trimmed = text.trim()
        line = if (trimmed.length > MAX_KEPT) {
            "… " + trimmed.takeLast(MAX_KEPT - 2)
        } else {
            trimmed
        }
    }
}
