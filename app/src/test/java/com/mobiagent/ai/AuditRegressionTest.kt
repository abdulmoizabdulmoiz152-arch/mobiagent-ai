package com.mobiagent.ai

import com.mobiagent.ai.agent.ApprovalCoordinator
import com.mobiagent.ai.agent.PendingApproval
import com.mobiagent.ai.data.ApprovalDao
import com.mobiagent.ai.data.ApprovalRecordEntity
import com.mobiagent.ai.data.LocalNoteDao
import com.mobiagent.ai.data.LocalNoteEntity
import com.mobiagent.ai.data.TaskDao
import com.mobiagent.ai.data.TaskEntity
import com.mobiagent.ai.data.TaskStepDao
import com.mobiagent.ai.data.TaskStepEntity
import com.mobiagent.ai.data.deleteTaskCascade
import com.mobiagent.ai.security.SecretString
import com.mobiagent.ai.tools.CreateLocalNoteTool
import com.mobiagent.ai.tools.RiskLevel
import com.mobiagent.ai.tools.ToolErrorCode
import com.mobiagent.ai.tools.UriValidator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class AuditRegressionTest {
    private class FakeLocalNoteDao : LocalNoteDao {
        val inserted = mutableListOf<LocalNoteEntity>()
        var failInsert: Throwable? = null
        var corruptRead: Boolean = false
        private var nextId = 1L

        override suspend fun insert(note: LocalNoteEntity): Long {
            failInsert?.let { throw it }
            val stored = note.copy(id = nextId)
            inserted += stored
            return nextId++
        }

        override suspend fun getById(id: Long): LocalNoteEntity? {
            val stored = inserted.firstOrNull { it.id == id } ?: return null
            return if (corruptRead) stored.copy(body = "changed after write") else stored
        }

        override fun observeRecent(): Flow<List<LocalNoteEntity>> = flowOf(inserted.toList())

        override suspend fun deleteById(id: Long) {
            inserted.removeAll { it.id == id }
        }

        override suspend fun deleteAll() {
            inserted.clear()
        }
    }

    private class CascadeDaos {
        val calls = mutableListOf<String>()
        var failApprovalDelete: Throwable? = null

        val taskDao = object : TaskDao {
            override suspend fun insert(task: TaskEntity): Long = 1L
            override suspend fun update(task: TaskEntity) {}
            override suspend fun getById(id: Long): TaskEntity? = null
            override fun observeRecent(): Flow<List<TaskEntity>> = flowOf(emptyList())
            override suspend fun deleteById(id: Long) { calls += "task:$id" }
            override suspend fun deleteAll() {}
        }
        val stepDao = object : TaskStepDao {
            override suspend fun insert(step: TaskStepEntity): Long = 1L
            override suspend fun update(step: TaskStepEntity) {}
            override fun observeForTask(taskId: Long): Flow<List<TaskStepEntity>> = flowOf(emptyList())
            override suspend fun getForTask(taskId: Long): List<TaskStepEntity> = emptyList()
            override suspend fun deleteForTask(taskId: Long) { calls += "step:$taskId" }
            override suspend fun deleteAll() {}
        }
        val approvalDao = object : ApprovalDao {
            override suspend fun insert(record: ApprovalRecordEntity): Long = 1L
            override suspend fun getForTask(taskId: Long): List<ApprovalRecordEntity> = emptyList()
            override suspend fun deleteForTask(taskId: Long) {
                failApprovalDelete?.let { throw it }
                calls += "approval:$taskId"
            }
            override suspend fun deleteAll() {}
        }
    }

    private fun pending(id: String) = PendingApproval(
        approvalId = id,
        taskId = 1L,
        stepId = "s1",
        toolId = "share_text_to_app",
        toolName = "Share text",
        risk = RiskLevel.R3_EXTERNAL_SIDE_EFFECT,
        target = "Share sheet",
        payloadSummary = """{"text":"hello"}""",
        reason = "Share draft",
        payloadHash = "hash-$id"
    )

    @Test
    fun createLocalNoteSavesAndVerifiesStoredRow() = runBlocking {
        val dao = FakeLocalNoteDao()
        val tool = CreateLocalNoteTool(dao)

        val result = tool.execute(JSONObject().put("title", " Groceries ").put("body", " Milk, eggs "))

        assertTrue(result.success)
        assertEquals("Groceries", dao.inserted.single().title)
        assertEquals("Milk, eggs", dao.inserted.single().body)
        assertTrue(result.evidence?.contains("id=1") == true)
    }

    @Test
    fun createLocalNoteDefaultsBlankTitleAndRejectsMissingBody() = runBlocking {
        val dao = FakeLocalNoteDao()
        val tool = CreateLocalNoteTool(dao)

        val saved = tool.execute(JSONObject().put("body", "Call mom"))
        assertTrue(saved.success)
        assertEquals("Quick note", dao.inserted.single().title)

        val rejected = tool.execute(JSONObject().put("title", "No body"))
        assertFalse(rejected.success)
        assertEquals(ToolErrorCode.INVALID_ARGUMENTS, rejected.errorCode)
        assertEquals(1, dao.inserted.size)
    }

    @Test
    fun createLocalNoteVerificationFailureIsReported() = runBlocking {
        val dao = FakeLocalNoteDao().apply { corruptRead = true }
        val tool = CreateLocalNoteTool(dao)

        val result = tool.execute(JSONObject().put("body", "Milk"))

        assertFalse(result.success)
        assertEquals(ToolErrorCode.POSTCONDITION_NOT_MET, result.errorCode)
    }

    @Test
    fun createLocalNoteStorageFailureIsReadableAndDoesNotThrow() = runBlocking {
        val dao = FakeLocalNoteDao().apply {
            failInsert = IllegalStateException("database exploded with internal details")
        }
        val tool = CreateLocalNoteTool(dao)

        val result = tool.execute(JSONObject().put("body", "Milk"))

        assertFalse(result.success)
        assertEquals(ToolErrorCode.INTERNAL_ERROR, result.errorCode)
        assertTrue(result.message.contains("Could not save note"))
        assertFalse(result.message.contains("internal details"))
    }

    @Test
    fun createLocalNotePropagatesCancellation() = runBlocking {
        val dao = FakeLocalNoteDao().apply {
            failInsert = CancellationException("task stopped")
        }
        val tool = CreateLocalNoteTool(dao)

        try {
            tool.execute(JSONObject().put("body", "Milk"))
            fail("CancellationException must not be converted into a tool result")
        } catch (e: CancellationException) {
            assertEquals("task stopped", e.message)
        }
    }

    @Test
    fun approvalResolvesOnlyForMatchingIdAndClearsPending() = runBlocking {
        val coordinator = ApprovalCoordinator()
        var resolved: Boolean? = null
        val job = launch { resolved = coordinator.request(pending("approval-1")) }
        yield()

        assertEquals("approval-1", coordinator.pending.value?.approvalId)
        assertFalse(coordinator.resolve("different-id", true))
        assertNull(resolved)
        assertTrue(coordinator.resolve("approval-1", true))
        job.join()

        assertEquals(true, resolved)
        assertNull(coordinator.pending.value)
        assertFalse(coordinator.resolve("approval-1", true))
    }

    @Test
    fun approvalCancelPendingResolvesFalse() = runBlocking {
        val coordinator = ApprovalCoordinator()
        var resolved: Boolean? = null
        val job = launch { resolved = coordinator.request(pending("approval-2")) }
        yield()

        coordinator.cancelPending()
        job.join()

        assertEquals(false, resolved)
        assertNull(coordinator.pending.value)
    }

    @Test
    fun approvalCanceledCoroutineCleansPending() = runBlocking {
        val coordinator = ApprovalCoordinator()
        val job = launch { runCatching { coordinator.request(pending("approval-3")) } }
        yield()

        assertNotNull(coordinator.pending.value)
        job.cancel()
        job.join()

        assertNull(coordinator.pending.value)
    }

    @Test
    fun secondApprovalDoesNotGetClearedByFirstRequestFinally() = runBlocking {
        val coordinator = ApprovalCoordinator()
        var firstResult: Boolean? = null
        var secondResult: Boolean? = null
        val first = launch { firstResult = coordinator.request(pending("approval-a")) }
        yield()
        val second = launch { secondResult = coordinator.request(pending("approval-b")) }
        yield()

        first.join()
        assertEquals(false, firstResult)
        assertEquals("approval-b", coordinator.pending.value?.approvalId)
        assertTrue(coordinator.resolve("approval-b", false))
        second.join()

        assertEquals(false, secondResult)
        assertNull(coordinator.pending.value)
    }

    @Test
    fun secretStringNeverRevealsKeyPrefixOrSuffix() {
        val key = "unit-test-dummy-key-tail99"
        val masked = SecretString(key).toString()

        assertTrue(masked.contains("••••"))
        assertFalse(masked.contains("tail99"))
        assertFalse(masked.contains("unit-test"))
        assertEquals(key, SecretString(key).reveal())
    }

    @Test
    fun uriValidatorRejectsEmbeddedWhitespaceAndControlCharacters() {
        assertNotNull(UriValidator.validate("https://example.com/a b"))
        assertNotNull(UriValidator.validate("https://example.com/a\nb"))
        assertNotNull(UriValidator.validate("https://example.com/a\tb"))
        assertNull(UriValidator.validate("https://example.com/clean?q=1"))
    }

    @Test
    fun deleteTaskCascadeRemovesStepsApprovalsAndTask() = runBlocking {
        val daos = CascadeDaos()

        deleteTaskCascade(daos.taskDao, daos.stepDao, daos.approvalDao, taskId = 42L)

        assertEquals(listOf("step:42", "approval:42", "task:42"), daos.calls)
    }

    @Test
    fun deleteTaskCascadePropagatesStorageFailureWithoutDeletingTask() = runBlocking {
        val daos = CascadeDaos().apply {
            failApprovalDelete = IllegalStateException("database locked")
        }

        try {
            deleteTaskCascade(daos.taskDao, daos.stepDao, daos.approvalDao, taskId = 7L)
            fail("Expected storage failure to propagate")
        } catch (e: IllegalStateException) {
            assertEquals("database locked", e.message)
        }
        assertEquals(listOf("step:7"), daos.calls)
    }
}
