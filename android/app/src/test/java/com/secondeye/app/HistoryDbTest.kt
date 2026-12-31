package com.secondeye.app

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class HistoryDbTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private fun row(id: String = "one") = SavedAnalysis(id, "نمونه", true, "unknown", 1, "[\"first\",\"second\"]")
    @Test fun persistsAcrossReopen() = runBlocking {
        val name = "test-" + UUID.randomUUID()
        fun open() = Room.databaseBuilder(context, HistoryDb::class.java, name).build()
        try {
            val first = open()
            try {
                first.history().save(row().copy(guideIndex = 1, guideFinished = true))
                first.history().feedback("one", true)
            } finally { first.close() }
            val second = open()
            try {
                val saved = requireNotNull(second.history().find("one"))
                assertEquals(1, saved.guideIndex)
                assertTrue(saved.guideFinished)
                assertEquals(true, saved.helpful)
                assertEquals(listOf("first","second"), saved.steps())
            } finally { second.close() }
        } finally { context.deleteDatabase(name) }
    }
    @Test fun upsertAndDelete() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, HistoryDb::class.java).build()
        try {
            val dao = db.history()
            dao.save(row()); dao.save(row().copy(guideIndex = 1))
            dao.save(row("two").copy(savedAt = 2))
            assertEquals(listOf("two","one"), dao.list().map { it.id })
            assertEquals(1, requireNotNull(dao.find("one")).guideIndex)
            dao.delete("one"); assertNull(dao.find("one"))
            dao.deleteAll(); assertTrue(dao.list().isEmpty())
        } finally { db.close() }
    }
    @Test fun riskBlocksCachedGuide() {
        assertTrue(row().copy(risk = "high").steps().isEmpty())
        assertTrue(row().copy(risk = "emergency").steps().isEmpty())
        assertTrue(row().copy(risk = "unexpected").steps().isEmpty())
    }
}
