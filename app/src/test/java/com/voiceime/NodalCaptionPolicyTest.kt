package com.voiceime

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
        // The two documented behaviours are opposites, so if these ever converge
        // one of them is being implemented wrong. SMART is the mode that ships on
        // (SettingsStore.smartMode defaults true), so the live path is the
        // REPLACE_ALL one — which is exactly why appending at the call site
        // duplicated every earlier turn on a device.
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

    // ── the buffer, which is where the duplication was ────────────────────
    //
    // Reported on a device with SMART on (the default): the transcript showed the
    // same words twice. Google names this exact failure for the exact field this
    // app reads, so the test names the sentence back.

    @Test
    fun `SMART replaces the buffer with a cumulative final`() {
        // Google: In SMART mode input_transcription.text "returns the entire
        // cumulative session transcript so far on each turn rather than a
        // per-segment delta. Update your client to replace its active transcript
        // buffer with each finalized input_transcription instead of appending, or
        // earlier turns will be duplicated."
        val first = NodalCaptionPolicy.nextBuffer("", "Book the room.", S)
        assertEquals("Book the room.", first)

        // The server re-cleans earlier text as the session grows, so the second
        // cumulative final is not a clean superset of the first.
        val second = NodalCaptionPolicy.nextBuffer(first, "Book the room. And the train.", S)

        assertEquals("Book the room. And the train.", second)
        // Appending would have produced this, which is the bug.
        assertNotEquals("Book the room.Book the room. And the train.", second)
    }

    @Test
    fun `VERBATIM appends because each final is one segment`() {
        // Same page, verbatim column: the final "emits only the current speech
        // segment", and callers append it to their transcript buffer.
        val first = NodalCaptionPolicy.nextBuffer("", "Book the room.", V)
        val second = NodalCaptionPolicy.nextBuffer(first, " And the train.", V)
        assertEquals("Book the room. And the train.", second)
    }

    @Test
    fun `SMART final with unset text clears the buffer`() {
        // Google: "If a voice edit clears all text, text is unset (treat as \"\")"
        // — the documented case being a spoken "Delete everything". Keeping the
        // text would leave words the user just asked to remove.
        assertEquals("", NodalCaptionPolicy.nextBuffer("everything so far", null, S))
    }

    @Test
    fun `VERBATIM final with unset text leaves the buffer alone`() {
        // Under VERBATIM an absent final is nothing to append, not a clear.
        // Reading it as a clear would wipe a good transcript on a quiet turn.
        assertEquals("everything so far", NodalCaptionPolicy.nextBuffer("everything so far", null, V))
    }

    @Test
    fun `an empty buffer is not cleared into nothing by an absent final`() {
        // Nothing to lose, so nothing happens either way.
        assertEquals("", NodalCaptionPolicy.nextBuffer("", null, S))
    }

    // ── the stale caption, which was drawn as an echo ─────────────────────
    //
    // Reported on a device: after a final landed, the same words appeared again
    // above it in the caption's italic face. `endsWith` missed it because the
    // committed text had punctuation the hypothesis did not.

    @Test
    fun `a caption equal to the committed text but for punctuation is suppressed`() {
        // The exact shape of the report: committed ends "tomorrow.", the stale
        // hypothesis says "tomorrow" — endsWith compares the raw strings, so it
        // was false and the committed text's own prefix was drawn above it.
        assertFalse(
            NodalCaptionPolicy.shouldShowCaption(
                interim = "and we ship it tomorrow",
                committedText = "and we ship it tomorrow.",
            ),
        )
    }

    @Test
    fun `a caption differing only in case or spacing is suppressed`() {
        assertFalse(
            NodalCaptionPolicy.shouldShowCaption(
                interim = "And We Ship   It Tomorrow",
                committedText = "and we ship it tomorrow.",
            ),
        )
    }

    @Test
    fun `a caption the committed text already contains is suppressed`() {
        // SMART and its interim are both cumulative, so a hypothesis is very
        // often a prefix of the text that has just replaced it. Containment is
        // the right question: an interim with no new words is not progress.
        assertFalse(
            NodalCaptionPolicy.shouldShowCaption(
                interim = "book the room",
                committedText = "Book the room. And the train.",
            ),
        )
    }

    @Test
    fun `a caption with genuinely new words is still shown`() {
        // The suppression must not swallow real progress — the words the user is
        // speaking right now are not in the committed text.
        assertTrue(
            NodalCaptionPolicy.shouldShowCaption(
                interim = "and then the retro",
                committedText = "and we ship it tomorrow.",
            ),
        )
    }

    @Test
    fun `punctuation-only captions are not treated as content`() {
        // comparable() strips everything but letters and digits, so a caption of
        // pure punctuation has no words to show.
        assertFalse(NodalCaptionPolicy.shouldShowCaption("...", "and we ship it"))
    }
}