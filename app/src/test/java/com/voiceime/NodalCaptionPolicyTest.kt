package com.voiceime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Contract for the live-take text model.
 *
 * Each test names the Google statement it enforces, because the two rules here
 * are mode-dependent and the failure of getting one wrong (duplicated earlier
 * turns) is silent until a session runs long enough to have earlier turns.
 */
class NodalCaptionPolicyTest {

    private val V = NodalCaptionPolicy.Mode.VERBATIM
    private val S = NodalCaptionPolicy.Mode.SMART

    // ── buffer discipline ────────────────────────────────────────────────

    @Test
    fun `verbatim appends the segment`() {
        // Google: in VERBATIM the finalized text "represents the model's
        // authoritative transcription of that speech segment (which callers
        // append to their transcript buffer)".
        assertEquals(NodalCaptionPolicy.BufferOp.APPEND_SEGMENT, NodalCaptionPolicy.bufferOpFor(V))
    }

    @Test
    fun `smart replaces the whole buffer`() {
        // Google's warning: SMART returns "the entire cumulative session
        // transcript so far … replace its active transcript buffer with each
        // finalized input_transcription instead of appending, or earlier turns
        // will be duplicated".
        assertEquals(NodalCaptionPolicy.BufferOp.REPLACE_ALL, NodalCaptionPolicy.bufferOpFor(S))
    }

    @Test
    fun `the two modes never share a buffer operation`() {
        // The defect this guards is dormant today (the app defaults to VERBATIM)
        // and only fires once someone switches the mode. If these ever converge,
        // one of the two documented behaviours is wrong.
        assertTrue(NodalCaptionPolicy.bufferOpFor(V) != NodalCaptionPolicy.bufferOpFor(S))
    }

    // ── the cleared-text case ────────────────────────────────────────────

    @Test
    fun `an unset final under smart clears the text`() {
        // Google: "If a voice edit clears all text, `text` is unset (treat as
        // \"\")", the documented case being a spoken "Delete everything".
        assertEquals("", NodalCaptionPolicy.normalizeFinal(null, S, sessionHasText = true))
        assertTrue(
            "a clear must be applied, not skipped as empty",
            NodalCaptionPolicy.shouldApplyFinal("", S),
        )
    }

    @Test
    fun `an absent final under verbatim does not wipe a good transcript`() {
        // VERBATIM has no clear semantics, so an absent final is just nothing to
        // append. Treating it as a clear would destroy a transcript on a quiet
        // turn — the opposite failure, and worse.
        val normalized = NodalCaptionPolicy.normalizeFinal(null, V, sessionHasText = true)
        assertFalse(
            "an empty VERBATIM final must not reach the buffer",
            NodalCaptionPolicy.shouldApplyFinal(normalized, V),
        )
    }

    @Test
    fun `an unset final with no session text is not a clear`() {
        // Nothing to clear. Resolving it as an empty string here would still be
        // harmless, but the flag exists so the intent is explicit rather than
        // inferred from an empty buffer.
        assertEquals("", NodalCaptionPolicy.normalizeFinal(null, S, sessionHasText = false))
    }

    @Test
    fun `a real final passes through unchanged in both modes`() {
        assertEquals("hello there", NodalCaptionPolicy.normalizeFinal("hello there", V, true))
        assertEquals("hello there", NodalCaptionPolicy.normalizeFinal("hello there", S, true))
        assertTrue(NodalCaptionPolicy.shouldApplyFinal("hello there", V))
        assertTrue(NodalCaptionPolicy.shouldApplyFinal("hello there", S))
    }

    // ── the caption ──────────────────────────────────────────────────────

    @Test
    fun `a caption is trimmed`() {
        assertEquals("and the metrics", NodalCaptionPolicy.captionFor("  and the metrics  "))
    }

    @Test
    fun `an empty caption is never shown`() {
        assertFalse(NodalCaptionPolicy.shouldShowCaption("", "some text"))
        assertFalse(NodalCaptionPolicy.shouldShowCaption("   ", "some text"))
    }

    @Test
    fun `a caption that repeats the committed text is suppressed`() {
        // The interim field repeats the running hypothesis. Once that text has
        // been committed, showing it again reads as a stutter rather than as
        // progress — this is what makes the caption a caption and not an echo.
        assertFalse(NodalCaptionPolicy.shouldShowCaption("the metrics are green", "the metrics are green"))
    }

    @Test
    fun `new speech after committed text is shown`() {
        assertTrue(NodalCaptionPolicy.shouldShowCaption("and the retro", "let's push the launch"))
    }

    @Test
    fun `a caption extending the committed text is shown`() {
        // The hypothesis usually grows past what has settled; that growth is
        // exactly the progress the caption exists to show.
        assertTrue(
            NodalCaptionPolicy.shouldShowCaption(
                "let's push the launch to the fourteenth",
                "let's push the launch",
            ),
        )
    }

    @Test
    fun `caption handling is mode-independent`() {
        // The caption is displayed in both modes — in SMART it carries the spoken
        // instruction. The mode decides only that it is never written into the
        // text, which is shouldApplyFinal's job, asserted above.
        for (mode in NodalCaptionPolicy.Mode.values()) {
            assertEquals("shown text", NodalCaptionPolicy.captionFor("shown text"))
            assertTrue(NodalCaptionPolicy.shouldShowCaption("shown text", ""))
            assertEquals("x", NodalCaptionPolicy.normalizeFinal("x", mode, true))
        }
    }
}