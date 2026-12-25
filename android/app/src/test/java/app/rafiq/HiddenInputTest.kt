package app.rafiq

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import app.rafiq.core.contracts.Approval
import app.rafiq.core.contracts.ApprovalKind
import app.rafiq.core.contracts.ApprovalState
import app.rafiq.domain.hiddenCharacterCount
import app.rafiq.ui.components.ApprovalCard
import app.rafiq.ui.theme.RafiqTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.temporal.ChronoUnit

/** The server cuts a long input in the open; the app must say so and ask again before approving. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HiddenInputTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    private val now: Instant = Instant.parse("2026-12-25T10:00:00Z")
    private val cutInput = "echo aaa\n[Rafiq cut 6200 characters here]\naaa && rm -rf /important"
    private val approved = mutableListOf<String>()
    private val denied = mutableListOf<String>()

    private fun approval(rawInput: String?) = Approval(
        id = "apr_cut",
        taskId = "tsk_1",
        agent = "dsh",
        title = "Run a command",
        kind = ApprovalKind.EXECUTE,
        rawInput = rawInput,
        state = ApprovalState.PENDING,
        createdAt = now.minus(1, ChronoUnit.MINUTES).toString(),
        expiresAt = now.plus(20, ChronoUnit.MINUTES).toString(),
    )

    private fun showCard(rawInput: String?) {
        composeTestRule.setContent {
            RafiqTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    ApprovalCard(
                        approval = approval(rawInput),
                        taskTitle = "Clean up",
                        isInFlight = false,
                        errorMessage = null,
                        now = now,
                        onDeny = { denied.add(it.id) },
                        onApprove = { approved.add(it.id) },
                    )
                }
            }
        }
        composeTestRule.waitForIdle()
    }

    private fun tap(tag: String) {
        composeTestRule.onNodeWithTag(tag).performClick()
        composeTestRule.waitForIdle()
    }

    private fun tapOnCard(tag: String) {
        composeTestRule.onNodeWithTag(tag).performScrollTo()
        tap(tag)
    }

    @Test
    fun `only the exact cut line on its own line counts`() {
        assertEquals(6200, approval(cutInput).hiddenCharacterCount())
        for (input in listOf(
            null,
            "",
            "ls -la",
            "[text from the agent: Rafiq cut 5 characters here]",
            "echo [Rafiq cut 5 characters here]",
            "[Rafiq cut many characters here]",
        )) {
            assertNull("input=$input", approval(input).hiddenCharacterCount())
        }
    }

    @Test
    fun `a cut command shows the note and Approve asks before sending anything`() {
        showCard(cutInput)
        composeTestRule.onNodeWithText("Part of this command is hidden (6200 characters)")
            .performScrollTo()
            .assertIsDisplayed()

        tapOnCard("approval_approve_apr_cut")
        composeTestRule.onNodeWithText("Approve without seeing all of it?").assertIsDisplayed()
        assertEquals(emptyList<String>(), approved)

        tap("approval_hidden_back_apr_cut")
        composeTestRule.onNodeWithText("Approve without seeing all of it?").assertDoesNotExist()
        assertEquals(emptyList<String>(), approved)

        tapOnCard("approval_approve_apr_cut")
        tap("approval_hidden_approve_apr_cut")
        assertEquals(listOf("apr_cut"), approved)
        composeTestRule.onNodeWithText("Approve without seeing all of it?").assertDoesNotExist()
    }

    @Test
    fun `Deny on a cut command stays a single tap`() {
        showCard(cutInput)
        tapOnCard("approval_deny_apr_cut")
        assertEquals(listOf("apr_cut"), denied)
    }

    @Test
    fun `a whole command has no note and approves with one tap`() {
        showCard("ls -la")
        composeTestRule.onNodeWithTag("approval_hidden_note_apr_cut").assertDoesNotExist()
        tapOnCard("approval_approve_apr_cut")
        assertEquals(listOf("apr_cut"), approved)
    }

    @Test
    @Config(qualifiers = "ar")
    fun `the note and the question are in Arabic`() {
        showCard(cutInput)
        composeTestRule.onNodeWithText("جزء من هذا الأمر مخفي", substring = true)
            .performScrollTo()
            .assertIsDisplayed()
        tapOnCard("approval_approve_apr_cut")
        composeTestRule.onNodeWithText("هل توافق دون أن ترى الأمر كاملاً؟").assertIsDisplayed()
        composeTestRule.onNodeWithTag("approval_hidden_back_apr_cut").assertTextEquals("رجوع")
        composeTestRule.onNodeWithTag("approval_hidden_approve_apr_cut").assertTextEquals("الموافقة رغم ذلك")
    }
}
