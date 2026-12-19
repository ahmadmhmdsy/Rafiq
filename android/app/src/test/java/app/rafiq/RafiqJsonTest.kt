package app.rafiq

import app.rafiq.core.contracts.Task
import app.rafiq.core.contracts.TaskState
import app.rafiq.data.local.RafiqJson
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class RafiqJsonTest {

    @Test
    fun `json configuration ignores unknown keys and omits explicit nulls`() {
        val parsed = RafiqJson.decodeFromString<Task>(
            """
            {
              "id": "t1",
              "title": "Check build",
              "state": "working",
              "agent": "dsh",
              "created_at": "2026-12-17T00:00:00Z",
              "updated_at": "2026-12-17T00:00:00Z",
              "unexpected_field": 123
            }
            """.trimIndent(),
        )
        assertEquals(TaskState.WORKING, parsed.state)
        val encoded = RafiqJson.encodeToString(parsed)
        assertFalse(encoded.contains("null"))
    }
}
