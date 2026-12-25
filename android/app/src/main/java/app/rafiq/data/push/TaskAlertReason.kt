package app.rafiq.data.push

import android.content.Context
import app.rafiq.core.contracts.Task
import app.rafiq.domain.asReasonPreview
import app.rafiq.domain.stopReason
import app.rafiq.domain.text

/** The second line of a task alert: why a task stopped or failed, or what it needs. */
internal fun Task.alertReason(context: Context): String? =
    stopReason()?.text(context)?.asReasonPreview() ?: needsYouReason?.takeIf { it.isNotBlank() }
