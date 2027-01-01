package com.elymbot.android.plugins.tasks

import com.elymbot.core.contract.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Test

class ReadingPlanStorageTest {
    @Test
    fun roundTripsAccountBoundPlanAndReadHistory() {
        val identity = ToolInstallationIdentity("platform", "installation")
        val read = ScheduledTaskToolGrant(identity, "read", "account", ScheduledTaskGrantOrigin.APP_MAIN)
        val write = ScheduledTaskToolGrant(identity, "mention", "account", ScheduledTaskGrantOrigin.APP_MAIN)
        val plans = listOf(
            ScheduledTaskReadingPlan(ScheduledReadingKind.DAILY_BROWSING, read, ScheduledReadingSource.Section("section"), 3),
            ScheduledTaskReadingPlan(ScheduledReadingKind.DELEGATION, read, ScheduledReadingSource.Search("theme", "tag"), 2,
                ScheduledReadingDelivery.PublicMention("person", write)),
            ScheduledTaskReadingPlan(ScheduledReadingKind.DELEGATION, read, ScheduledReadingSource.Author("profile"), 1,
                ScheduledReadingDelivery.AppLink),
        )
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            plans.forEach { ReadingPlanStorage.write(out, it) }
            ReadingPlanStorage.write(out, null)
            ReadingPlanStorage.writeIds(out, setOf("one", "two"))
        }
        DataInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
            plans.forEach { assertEquals(it, ReadingPlanStorage.read(input)) }
            assertEquals(null, ReadingPlanStorage.read(input))
            assertEquals(setOf("one", "two"), ReadingPlanStorage.readIds(input))
        }
    }
}
