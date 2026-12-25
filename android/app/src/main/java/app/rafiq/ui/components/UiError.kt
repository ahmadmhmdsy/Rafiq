package app.rafiq.ui.components

import android.content.Context
import androidx.annotation.StringRes
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource

/**
 * An error for the screen: a sentence in the app's language and, under it, the words of the server
 * or the system, which come in whatever language they were written in.
 */
data class UiError(
    @StringRes val messageRes: Int?,
    val detail: String? = null,
) {
    fun text(context: Context): String =
        listOfNotNull(messageRes?.let(context::getString), detail).joinToString("\n")
}

fun Throwable.toUiError(@StringRes messageRes: Int): UiError =
    UiError(messageRes, message?.takeIf(String::isNotBlank))

@Composable
fun UiError.text(): String =
    listOfNotNull(messageRes?.let { stringResource(it) }, detail).joinToString("\n")
