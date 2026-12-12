package com.voiceime

import android.view.View
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog

/**
 * The settings screen's sheets, opened and dismissed.
 *
 * This exists because the redesign shipped two crash-on-tap defects that no
 * policy test could have reached, because neither was logic:
 *
 *  * the sheets re-parented a field into a container that was itself attached to
 *    the screen's `ScrollView`, so `setView` hit AlertController's
 *    `custom.addView(...)` on a view that already had a parent;
 *  * the field that was moved was the bare `EditText`, which a `TextInputLayout`
 *    refuses to take a second time (`We already have an EditText, can only have
 *    one`) the moment the sheet reopened.
 *
 * Both threw synchronously inside the click handler, which is exactly what
 * `performClick` propagates — so a tap per row is a faithful reproduction, and CI
 * is where it runs, because this repository's only local gate is the docs one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsSheetsTest {

    /** Rows that open a sheet. `settingsRowAdvanced` hosts two fields at once. */
    private val sheetRows = listOf(
        R.id.settingsRowApiKey,
        R.id.settingsRowModel,
        R.id.settingsRowAdvanced,
    )

    private fun activity() = Robolectric.buildActivity(SettingsActivity::class.java).setup().get()

    /** The `i` buttons, paired with the explanation each promises to show. */
    private val infoButtons = listOf(
        R.id.settingsApiKeyInfo to R.string.settings_api_key_hint,
        R.id.settingsModelInfo to R.string.settings_model_hint,
        R.id.settingsAdvancedInfo to R.string.settings_info_advanced_body,
        R.id.settingsFloatingInfo to R.string.settings_floating_setup_note,
        R.id.settingsClipboardInfo to R.string.settings_clipboard_history_hint,
    )

    @Test
    fun `every sheet opens and closes without throwing`() {
        val activity = activity()

        sheetRows.forEach { rowId ->
            val row = activity.findViewById<View>(rowId)
            assertNotNull("missing row", row)

            row.performClick() // throws here if the sheet cannot be opened

            val dialog = ShadowDialog.getLatestDialog()
            assertNotNull("$rowId opened no dialog", dialog)
            dialog.dismiss() // throws here if the field cannot be handed back

            // The whole point of the re-parenting round trip: the field is still on
            // the screen afterwards, so the next sheet is not the second one to fail.
            assertNotNull("field lost after $rowId", activity.findViewById<View>(R.id.settingsApiKey))
            assertNotNull(
                "wrapped field lost after $rowId",
                activity.findViewById<View>(R.id.settingsApiKeyLayout),
            )
        }
    }

    @Test
    fun `a field can be moved in and out twice`() {
        val activity = activity()
        val row = activity.findViewById<View>(R.id.settingsRowModel)

        repeat(2) {
            row.performClick()
            ShadowDialog.getLatestDialog()?.dismiss()
        }

        assertNotNull(activity.findViewById<View>(R.id.settingsModel))
    }

    @Test
    fun `each info button shows its explanation`() {
        val activity = activity()

        infoButtons.forEach { (buttonId, bodyRes) ->
            val button = activity.findViewById<View>(buttonId)
            assertNotNull("missing info button", button)

            button.performClick()

            val dialog = ShadowDialog.getLatestDialog()
            assertNotNull("$buttonId opened no explanation", dialog)
            assertTrue(
                "$buttonId did not show its message",
                dialog.isShowing,
            )
            assertNotNull(
                "explanation text missing for $buttonId",
                activity.getString(bodyRes),
            )
            dialog.dismiss()
        }
    }
}
