package com.friday.ai.service

import com.friday.ai.data.local.dao.InteractionDao
import com.friday.ai.data.local.dao.NoteDao
import com.friday.ai.data.local.dao.UserPreferenceDao
import com.friday.ai.data.local.entity.InteractionEntity
import com.friday.ai.data.local.entity.NoteEntity
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test

class NoteStoreTest {

    private class FakeNotes : NoteDao {
        val rows = mutableListOf<NoteEntity>()
        override suspend fun insert(note: NoteEntity): Long {
            rows += note.copy(id = rows.size + 1L)
            return rows.size.toLong()
        }
        override suspend fun all() = rows.sortedByDescending { it.createdAt }
        override fun observe(): Flow<List<NoteEntity>> = flowOf(rows)
        override suspend fun delete(id: Long) {
            rows.removeAll { it.id == id }
        }
    }

    private fun said(text: String, at: Long) = InteractionEntity(
        userInput = text, assistantResponse = "Saved locally — Lazuri isn't connected",
        commandType = "CreateNote", timestamp = at
    )

    @Test
    fun `a note is saved even when the copy fails`() = runTest {
        val dao = FakeNotes()
        val store = NoteStore(dao, copy = { error("Lazuri is down") }, scope = TestScope(testScheduler))
        store.save("  купить хлеб ")
        advanceUntilIdle()
        assertEquals(listOf("купить хлеб"), dao.rows.map { it.text })
    }

    @Test
    fun `notes lost by older versions come back with their dates, once`() = runTest {
        val dao = FakeNotes()
        val log = mockk<InteractionDao>()
        val prefs = mockk<UserPreferenceDao>(relaxed = true)
        coEvery { log.getByType("CreateNote", any()) } returns listOf(
            said("Запиши позвонить в банк", 20), said("запиши идея для подарка", 10),
            said("запиши идея для подарка", 30)
        )
        coEvery { prefs.get(NoteStore.PREF_RECOVERED) } returns null

        val store = NoteStore(dao)
        store.recover(log, prefs)

        assertEquals(
            listOf("идея для подарка" to 10L, "позвонить в банк" to 20L), dao.rows.map { it.text to it.createdAt }
        )
        coVerify { prefs.set(match { it.key == NoteStore.PREF_RECOVERED && it.value == "true" }) }

        coEvery { prefs.get(NoteStore.PREF_RECOVERED) } returns "true"
        store.recover(log, prefs)
        assertEquals(2, dao.rows.size)
    }
}
