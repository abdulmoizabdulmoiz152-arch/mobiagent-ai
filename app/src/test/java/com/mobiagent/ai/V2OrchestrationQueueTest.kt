package com.mobiagent.ai

import com.mobiagent.ai.agents.AgentOrchestrator
import com.mobiagent.ai.agents.AgentResult
import com.mobiagent.ai.agents.AgentRole
import com.mobiagent.ai.agents.AgentTask
import com.mobiagent.ai.agents.OrchestrationContextGuard
import com.mobiagent.ai.agents.OrchestrationStatus
import com.mobiagent.ai.providers.AiProvider
import com.mobiagent.ai.providers.ProviderCapabilities
import com.mobiagent.ai.providers.ProviderError
import com.mobiagent.ai.providers.ProviderErrorCode
import com.mobiagent.ai.providers.ProviderResult
import com.mobiagent.ai.tasks.TaskDao
import com.mobiagent.ai.tasks.TaskEntity
import com.mobiagent.ai.tasks.TaskQueueExecution
import com.mobiagent.ai.tasks.TaskQueueManager
import com.mobiagent.ai.tasks.TaskQueuePolicy
import com.mobiagent.ai.tools.ToolRegistry
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V2OrchestrationQueueTest {

    // ---------- Agent orchestrator ----------

    private class ScriptedProvider(
        override val providerId: String,
        override val displayName: String = providerId,
        override val defaultModelId: String = "model-default",
        private val handler: suspend (String) -> ProviderResult<String>
    ) : AiProvider {
        override val privacyPolicyUrl = "https://example.invalid/privacy"
        override val capabilities = ProviderCapabilities(
            text = true, streaming = false, toolCalls = true, structuredOutput = true,
            vision = false, audioInput = false, tts = false, stt = false, searchGrounding = false
        )
        var calls = 0
            private set

        override suspend fun validateKey(apiKey: String): ProviderResult<Unit> = ProviderResult.Success(Unit)

        override suspend fun generateText(
            apiKey: String,
            modelId: String,
            prompt: String,
            systemInstruction: String?
        ): ProviderResult<String> {
            calls++
            return handler(prompt)
        }
    }

    @Test
    fun orchestratorRunsDeterministicPlanWithReviewerAndCompletes() = runBlocking {
        val provider = ScriptedProvider("fake") { prompt ->
            when {
                prompt.contains("Create a concise task plan") ->
                    ProviderResult.Failure(ProviderError(ProviderErrorCode.INVALID_REQUEST, "no plan"))
                prompt.contains("Review the research findings") ->
                    ProviderResult.Success("""{"consistent":true,"conflicts":[],"notes":"aligned"}""")
                else -> ProviderResult.Success("Eclipses occur when one body shadows another [1].")
            }
        }
        val orchestrator = AgentOrchestrator(provider, ToolRegistry())

        val report = orchestrator.runWorkflow("Explain solar eclipses", "key", "model")

        assertEquals("deterministic-fallback", report.planSource)
        assertEquals(listOf(AgentRole.RESEARCH, AgentRole.REVIEWER), report.plan.map { it.role })
        assertEquals(2, report.results.size)
        assertTrue(report.results.all { it.success })
        assertEquals(OrchestrationStatus.COMPLETED, report.status)
        assertTrue(report.review.consistent)
        assertEquals("aligned", report.review.notes)
        assertNull(report.conflictResolution)
        assertTrue(report.summary().contains("Goal: Explain solar eclipses"))
        assertTrue(report.summary().contains("Status: COMPLETED"))
        assertTrue(provider.calls >= 2)
    }

    @Test
    fun orchestratorUsesProviderPlanBlocksFailedDependencyAndFailsHonestly() = runBlocking {
        val planJson = """
            {"tasks":[
              {"role":"RESEARCH","prompt":"Find facts","dependsOn":[]},
              {"role":"CODING","prompt":"Write code","dependsOn":["RESEARCH"]}
            ]}
        """.trimIndent()
        val provider = ScriptedProvider("fake") { prompt ->
            if (prompt.contains("Create a concise task plan")) {
                ProviderResult.Success(planJson)
            } else {
                ProviderResult.Failure(ProviderError(ProviderErrorCode.AUTH_FAILED, "bad key"))
            }
        }
        val orchestrator = AgentOrchestrator(provider, ToolRegistry(), maxAttempts = 2, retryDelayMs = 0L)

        val report = orchestrator.runWorkflow("build a plan", "key", "model")

        assertEquals("provider", report.planSource)
        assertEquals(3, report.plan.size) // REVIEWER added by ensureReviewer
        assertEquals(OrchestrationStatus.FAILED, report.status)
        val research = report.results.first { it.role == AgentRole.RESEARCH }
        val coding = report.results.first { it.role == AgentRole.CODING }
        val reviewer = report.results.first { it.role == AgentRole.REVIEWER }
        assertFalse(research.success)
        assertEquals(1, research.attempts) // AUTH_FAILED is non-retryable
        assertTrue(research.error!!.contains("AUTH_FAILED"))
        assertFalse(coding.success)
        assertTrue(coding.error!!.contains("Blocked"))
        assertEquals(1, coding.attempts) // never called provider
        assertFalse(reviewer.success)
        assertFalse(report.review.consistent)
        assertTrue(report.review.conflicts.isNotEmpty())
        assertNotNull(report.conflictResolution)
        assertEquals(2, provider.calls) // plan + research only
    }

    @Test
    fun orchestratorFlagsReviewerConflictsWithoutAutoMerging() = runBlocking {
        val provider = ScriptedProvider("fake") { prompt ->
            when {
                prompt.contains("Create a concise task plan") ->
                    ProviderResult.Failure(ProviderError(ProviderErrorCode.INVALID_REQUEST, "no plan"))
                prompt.contains("Review the research findings") ->
                    ProviderResult.Success(
                        """{"consistent":false,"conflicts":["Source A disagrees with Source B"],"notes":"conflict found"}"""
                    )
                else -> ProviderResult.Success("Claim from source A")
            }
        }
        val orchestrator = AgentOrchestrator(provider, ToolRegistry())

        val report = orchestrator.runWorkflow("Research history", "key", "model")

        assertEquals(OrchestrationStatus.COMPLETED_WITH_WARNINGS, report.status)
        assertFalse(report.review.consistent)
        assertEquals(listOf("Source A disagrees with Source B"), report.review.conflicts)
        assertTrue(report.conflictResolution!!.contains("not auto-merged"))
    }

    @Test
    fun orchestratorRetriesTransientFailureAndFallsBackWithOwnKey() = runBlocking {
        val primary = ScriptedProvider("primary") { _ ->
            ProviderResult.Failure(ProviderError(ProviderErrorCode.NETWORK_UNAVAILABLE, "offline"))
        }
        val fallback = ScriptedProvider("fallback") { _ -> ProviderResult.Success("fallback answer") }
        val orchestrator = AgentOrchestrator(
            provider = primary,
            registry = ToolRegistry(),
            fallbackProvider = fallback,
            fallbackApiKey = "own-fallback-key",
            maxAttempts = 2,
            retryDelayMs = 0L
        )

        val results = orchestrator.runSequential(
            listOf(AgentTask(AgentRole.RESEARCH, "find facts")),
            apiKey = "primary-key",
            modelId = "model"
        )

        val result = results.single()
        assertTrue(result.success)
        assertEquals("fallback answer", result.output)
        assertEquals(3, result.attempts)
        assertTrue(result.usedFallback)
        assertEquals(2, primary.calls)
        assertEquals(1, fallback.calls)
    }

    @Test
    fun orchestratorDoesNotFallbackOnAuthFailureOrMissingFallbackKey() = runBlocking {
        val primaryAuth = ScriptedProvider("primary") { _ ->
            ProviderResult.Failure(ProviderError(ProviderErrorCode.AUTH_FAILED, "bad key"))
        }
        val fallback = ScriptedProvider("fallback") { _ -> ProviderResult.Success("should not be used") }
        val authOrchestrator = AgentOrchestrator(
            provider = primaryAuth,
            registry = ToolRegistry(),
            fallbackProvider = fallback,
            fallbackApiKey = "key",
            maxAttempts = 3,
            retryDelayMs = 0L
        )
        val authResult = authOrchestrator.runSequential(
            listOf(AgentTask(AgentRole.RESEARCH, "x")), "key", "model"
        ).single()
        assertFalse(authResult.success)
        assertEquals(1, authResult.attempts)
        assertFalse(authResult.usedFallback)
        assertEquals(0, fallback.calls)
        assertTrue(authResult.error!!.contains("AUTH_FAILED"))

        val primaryTransient = ScriptedProvider("primary") { _ ->
            ProviderResult.Failure(ProviderError(ProviderErrorCode.NETWORK_UNAVAILABLE, "offline"))
        }
        val noKeyOrchestrator = AgentOrchestrator(
            provider = primaryTransient,
            registry = ToolRegistry(),
            fallbackProvider = fallback,
            fallbackApiKey = null,
            maxAttempts = 2,
            retryDelayMs = 0L
        )
        val noKeyResult = noKeyOrchestrator.runSequential(
            listOf(AgentTask(AgentRole.RESEARCH, "x")), "key", "model"
        ).single()
        assertFalse(noKeyResult.success)
        assertEquals(2, noKeyResult.attempts)
        assertEquals(0, fallback.calls)
    }

    @Test
    fun orchestrationRedactsCredentialsAndBoundsDownstreamContext() {
        val raw = "token sk-SECRETSECRETSECRET and AIzaSy1234567890abcdefghij password=hunter2 card 4111111111111111"
        val redacted = OrchestrationContextGuard.redact(raw)
        assertTrue(redacted.contains("[REDACTED]"))
        assertFalse(redacted.contains("SECRETSECRET"))
        assertFalse(redacted.contains("hunter2"))
        assertFalse(redacted.contains("4111111111111111"))
        assertFalse(redacted.contains("AIzaSy"))

        val ok = AgentResult(AgentRole.RESEARCH, true, "facts sk-SECRETSECRETSECRET", attempts = 1)
        val failed = AgentResult(AgentRole.CODING, false, "secret failure body", attempts = 1)
        val context = OrchestrationContextGuard.downstreamContext(listOf(ok, failed), maxChars = 80)
        assertTrue(context.contains("[Research Agent]"))
        assertTrue(context.contains("[REDACTED]"))
        assertFalse(context.contains("SECRETSECRET"))
        assertFalse(context.contains("secret failure body"))
        assertTrue(context.length <= 90)
    }

    @Test
    fun orchestratorPlanParsingValidatesRolesDependenciesCyclesAndSize() {
        val orchestrator = AgentOrchestrator(
            ScriptedProvider("fake") { _ -> ProviderResult.Failure(ProviderError(ProviderErrorCode.UNKNOWN, "x")) },
            ToolRegistry()
        )
        val valid = orchestrator.parsePlan(
            """{"tasks":[{"role":"research","prompt":"r","dependsOn":[]},{"role":"coding","prompt":"c","dependsOn":["RESEARCH"]}]}"""
        )
        assertNotNull(valid)
        assertEquals(2, valid!!.size)
        assertEquals(listOf(AgentRole.RESEARCH), valid[1].dependsOn)

        assertNull(orchestrator.parsePlan("not json"))
        assertNull(orchestrator.parsePlan("""{"tasks":[]}"""))
        assertNull(orchestrator.parsePlan("""{"tasks":[{"role":"UNKNOWN","prompt":"x"}]}"""))
        assertNull(orchestrator.parsePlan("""{"tasks":[{"role":"RESEARCH","prompt":"a"},{"role":"RESEARCH","prompt":"b"}]}"""))
        assertNull(orchestrator.parsePlan("""{"tasks":[{"role":"RESEARCH","prompt":"a","dependsOn":["RESEARCH"]}]}"""))
        assertNull(
            orchestrator.parsePlan(
                """{"tasks":[{"role":"RESEARCH","prompt":"a","dependsOn":["CODING"]},{"role":"CODING","prompt":"b","dependsOn":["RESEARCH"]}]}"""
            )
        )
        assertNull(orchestrator.parsePlan("""{"tasks":[{"role":"RESEARCH","prompt":""}]}"""))
        val tooMany = (1..9).joinToString(",") { """{"role":"RESEARCH","prompt":"p$it"}""" }
        assertNull(orchestrator.parsePlan("""{"tasks":[$tooMany]}"""))
        assertNull(orchestrator.parsePlan("""{"tasks":[{"role":"RESEARCH","prompt":"a","dependsOn":["MISSING"]}]}"""))
    }

    @Test
    fun orchestratorFallbackPlanMatchesGoalAndReviewParserIsStrict() {
        val orchestrator = AgentOrchestrator(
            ScriptedProvider("fake") { _ -> ProviderResult.Failure(ProviderError(ProviderErrorCode.UNKNOWN, "x")) },
            ToolRegistry()
        )
        val gameRoles = orchestrator.fallbackPlan("Build a game with HTML5").map { it.role }
        assertEquals(listOf(AgentRole.RESEARCH, AgentRole.GAME_DEV, AgentRole.TESTING, AgentRole.REVIEWER), gameRoles)

        val webRoles = orchestrator.fallbackPlan("create a website").map { it.role }
        assertEquals(listOf(AgentRole.RESEARCH, AgentRole.WEB_DEV, AgentRole.TESTING, AgentRole.REVIEWER), webRoles)

        val simpleRoles = orchestrator.fallbackPlan("explain gravity").map { it.role }
        assertEquals(listOf(AgentRole.RESEARCH, AgentRole.REVIEWER), simpleRoles)

        val review = orchestrator.parseReview("""prefix {"consistent":false,"notes":"check","conflicts":["one", ""]} suffix""")
        assertNotNull(review)
        assertFalse(review!!.consistent)
        assertEquals("check", review.notes)
        assertEquals(listOf("one"), review.conflicts)
        assertNull(orchestrator.parseReview("prose only"))
        assertNull(orchestrator.parseReview("""{"notes":"missing consistent"}"""))
        assertNull(orchestrator.parseReview("""{"conflicts":[]}"""))
    }

    // ---------- Persistent task queue ----------

    private class FakeTaskDao : TaskDao {
        val rows = mutableListOf<TaskEntity>()
        private var nextId = 1L

        private fun sorted(list: List<TaskEntity>): List<TaskEntity> =
            list.sortedWith(compareByDescending<TaskEntity> { it.priority }.thenBy { it.createdAt }.thenBy { it.id })

        override suspend fun insert(t: TaskEntity): Long {
            val id = if (t.id == 0L) nextId++ else t.id
            val stored = t.copy(id = id)
            rows.removeAll { it.id == id }
            rows += stored
            return id
        }

        override suspend fun update(t: TaskEntity) {
            val index = rows.indexOfFirst { it.id == t.id }
            if (index >= 0) rows[index] = t else rows += t
        }

        override suspend fun all(): List<TaskEntity> = sorted(rows)

        override fun observeAll(): Flow<List<TaskEntity>> = flowOf(sorted(rows))

        override suspend fun byStatus(status: String): List<TaskEntity> = sorted(rows.filter { it.status == status })

        override suspend fun byId(id: Long): TaskEntity? = rows.firstOrNull { it.id == id }

        override suspend fun findActiveByDedupe(key: String): TaskEntity? =
            rows.filter { it.dedupeKey == key && it.status in setOf("queued", "running", "blocked") }
                .minByOrNull { it.id }

        override suspend fun dueQueued(now: Long): List<TaskEntity> =
            sorted(rows.filter { it.status == TaskEntity.STATUS_QUEUED && it.nextRunAt <= now })

        override suspend fun delete(id: Long) {
            rows.removeAll { it.id == id }
        }

        override suspend fun clearAll() {
            rows.clear()
        }
    }

    @Test
    fun taskQueuePolicyBackoffAndDedupeAreStable() {
        assertEquals(1_000L, TaskQueuePolicy.backoffMs(1))
        assertEquals(2_000L, TaskQueuePolicy.backoffMs(2))
        assertEquals(4_000L, TaskQueuePolicy.backoffMs(3))
        assertEquals(60_000L, TaskQueuePolicy.backoffMs(7))
        assertEquals(60_000L, TaskQueuePolicy.backoffMs(100))
        assertEquals(1_000L, TaskQueuePolicy.backoffMs(0))
        assertEquals(TaskQueuePolicy.dedupeKey("Build  My App"), TaskQueuePolicy.dedupeKey("  build my app "))
        assertFalse(TaskQueuePolicy.dedupeKey("Build App") == TaskQueuePolicy.dedupeKey("Build Other"))
    }

    @Test
    fun taskQueueEnqueueValidatesDedupesAndClamps() = runBlocking {
        val dao = FakeTaskDao()
        val manager = TaskQueueManager(dao, now = { 1_000L })
        assertNull(manager.enqueue("   "))
        assertNull(manager.enqueue("x".repeat(4001)))

        val first = manager.enqueue("  Build My App ")!!
        assertFalse(first.duplicate)
        val duplicate = manager.enqueue("build my app")!!
        assertTrue(duplicate.duplicate)
        assertEquals(first.id, duplicate.id)
        assertEquals(1, dao.rows.size)
        val stored = dao.rows.single()
        assertEquals("Build My App", stored.goal)
        assertEquals(TaskQueuePolicy.dedupeKey("build my app"), stored.dedupeKey)
        assertEquals(1_000L, stored.nextRunAt)
        assertEquals(0, stored.attempts)
        assertEquals(3, stored.maxAttempts)
        assertEquals(TaskEntity.STATUS_QUEUED, stored.status)

        val clamped = manager.enqueue("other", priority = 9999, maxAttempts = 99)!!
        assertFalse(clamped.duplicate)
        val other = dao.rows.first { it.id == clamped.id }
        assertEquals(1000, other.priority)
        assertEquals(10, other.maxAttempts)
    }

    @Test
    fun taskQueueExecuteNextCompletesAndDedupesOnlyActiveGoals() = runBlocking {
        val dao = FakeTaskDao()
        val notifications = mutableListOf<String>()
        val manager = TaskQueueManager(
            dao = dao,
            now = { 1_000L },
            notifier = { title, _ -> notifications += title }
        )
        val queued = manager.enqueue("Do thing")!!
        var seen: TaskEntity? = null
        val outcome = manager.executeNext { task ->
            seen = task
            TaskQueueExecution(success = true, summary = "done summary")
        }!!
        assertEquals(queued.id, outcome.taskId)
        assertEquals(TaskEntity.STATUS_COMPLETED, outcome.status)
        assertEquals(1, outcome.attempts)
        assertNotNull(seen)
        assertEquals(TaskEntity.STATUS_RUNNING, seen!!.status)
        assertEquals(1, seen!!.attempts)
        val stored = dao.byId(queued.id)!!
        assertEquals(TaskEntity.STATUS_COMPLETED, stored.status)
        assertEquals("done summary", stored.resultSummary)
        assertEquals("done", stored.checkpoint)
        assertEquals(1, stored.attempts)
        assertEquals("", stored.errorMessage)
        assertEquals(listOf("Task completed"), notifications)
        assertNull(manager.executeNext { TaskQueueExecution(true) })

        // A completed goal no longer blocks a fresh enqueue of the same goal.
        val next = manager.enqueue("Do thing")!!
        assertFalse(next.duplicate)
        assertTrue(next.id != queued.id)
    }

    @Test
    fun taskQueueRetriesWithBackoffThenFailsAtMaxAttempts() = runBlocking {
        val dao = FakeTaskDao()
        var now = 1_000L
        val failures = mutableListOf<String>()
        val manager = TaskQueueManager(
            dao = dao,
            now = { now },
            notifier = { title, _ -> if (title == "Task failed") failures += title }
        )
        val id = manager.enqueue("Flaky", maxAttempts = 2)!!.id

        val first = manager.executeNext { TaskQueueExecution(false, error = "boom") }!!
        assertEquals(TaskEntity.STATUS_QUEUED, first.status)
        assertEquals(1, first.attempts)
        assertEquals(2_000L, first.nextRunAt)
        assertEquals("boom", first.error)
        val afterFirst = dao.byId(id)!!
        assertEquals(TaskEntity.STATUS_QUEUED, afterFirst.status)
        assertEquals(1, afterFirst.attempts)
        assertEquals("boom", afterFirst.errorMessage)
        assertEquals(2_000L, afterFirst.nextRunAt)

        // Not due before backoff elapses.
        assertNull(manager.executeNext { TaskQueueExecution(true) })
        now = 1_999L
        assertNull(manager.executeNext { TaskQueueExecution(true) })

        now = 2_000L
        val second = manager.executeNext { TaskQueueExecution(false, error = "still broken") }!!
        assertEquals(TaskEntity.STATUS_FAILED, second.status)
        assertEquals(2, second.attempts)
        assertEquals("still broken", second.error)
        val afterSecond = dao.byId(id)!!
        assertEquals(TaskEntity.STATUS_FAILED, afterSecond.status)
        assertEquals(2, afterSecond.attempts)
        assertEquals(0L, afterSecond.nextRunAt)
        assertEquals(listOf("Task failed"), failures)
        assertNull(manager.executeNext { TaskQueueExecution(true) })
    }

    @Test
    fun taskQueueCancellationDuringExecutionWinsAndNeverClaimsCompletion() = runBlocking {
        val dao = FakeTaskDao()
        val manager = TaskQueueManager(dao, now = { 1_000L })
        val id = manager.enqueue("Cancel me", maxAttempts = 1)!!.id
        val outcome = manager.executeNext { task ->
            assertTrue(manager.cancel(task.id))
            TaskQueueExecution(success = true, summary = "late result")
        }!!
        assertEquals(TaskEntity.STATUS_CANCELLED, outcome.status)
        assertEquals(1, outcome.attempts)
        val stored = dao.byId(id)!!
        assertEquals(TaskEntity.STATUS_CANCELLED, stored.status)
        assertEquals("", stored.resultSummary)
        assertEquals("Cancelled by user", stored.errorMessage)
        assertFalse(manager.cancel(999L))
        assertFalse(manager.cancel(id)) // already cancelled: no state change claimed
    }

    @Test
    fun taskQueueCancelAllAndRecoverInterruptedTasks() = runBlocking {
        val dao = FakeTaskDao()
        var now = 5_000L
        val manager = TaskQueueManager(dao, now = { now })
        val queued = dao.insert(TaskEntity(goal = "q", status = TaskEntity.STATUS_QUEUED, nextRunAt = now))
        val running = dao.insert(TaskEntity(goal = "r", status = TaskEntity.STATUS_RUNNING))
        val blocked = dao.insert(TaskEntity(goal = "b", status = TaskEntity.STATUS_BLOCKED))
        val completed = dao.insert(TaskEntity(goal = "c", status = TaskEntity.STATUS_COMPLETED))

        manager.cancelAll()
        assertEquals(TaskEntity.STATUS_CANCELLED, dao.byId(queued)!!.status)
        assertEquals("Stopped by user", dao.byId(queued)!!.errorMessage)
        assertEquals(TaskEntity.STATUS_CANCELLED, dao.byId(running)!!.status)
        assertEquals(TaskEntity.STATUS_CANCELLED, dao.byId(blocked)!!.status)
        assertEquals(TaskEntity.STATUS_COMPLETED, dao.byId(completed)!!.status)
        assertFalse(manager.cancel(completed))

        val interrupted = dao.insert(
            TaskEntity(goal = "interrupted", status = TaskEntity.STATUS_RUNNING, attempts = 1, maxAttempts = 3)
        )
        val exhausted = dao.insert(
            TaskEntity(goal = "exhausted", status = TaskEntity.STATUS_RUNNING, attempts = 3, maxAttempts = 3)
        )
        assertEquals(2, manager.recoverInterrupted())
        val resumed = dao.byId(interrupted)!!
        assertEquals(TaskEntity.STATUS_QUEUED, resumed.status)
        assertEquals("recovered-after-interruption", resumed.checkpoint)
        assertEquals(5_000L, resumed.nextRunAt)
        assertEquals(TaskEntity.STATUS_FAILED, dao.byId(exhausted)!!.status)
        assertTrue(dao.byId(exhausted)!!.errorMessage.contains("maximum attempts"))
    }

    @Test
    fun taskQueueMarksExhaustedDueTaskFailedAndCatchesExecutorExceptions() = runBlocking {
        val dao = FakeTaskDao()
        val notifications = mutableListOf<String>()
        val manager = TaskQueueManager(
            dao = dao,
            now = { 1_000L },
            notifier = { title, _ -> notifications += title }
        )
        val exhausted = dao.insert(
            TaskEntity(
                goal = "exhausted", status = TaskEntity.STATUS_QUEUED,
                attempts = 3, maxAttempts = 3, nextRunAt = 0L
            )
        )
        assertNull(manager.executeNext { TaskQueueExecution(true) })
        assertEquals(TaskEntity.STATUS_FAILED, dao.byId(exhausted)!!.status)
        assertTrue(dao.byId(exhausted)!!.errorMessage.contains("Retry limit reached"))
        assertEquals(listOf("Task failed"), notifications)

        val id = manager.enqueue("throws", maxAttempts = 1)!!.id
        val outcome = manager.executeNext { throw IllegalStateException("exploded") }!!
        assertEquals(TaskEntity.STATUS_FAILED, outcome.status)
        assertEquals(1, outcome.attempts)
        assertEquals("IllegalStateException", outcome.error)
        assertEquals("IllegalStateException", dao.byId(id)!!.errorMessage)
    }

    @Test
    fun taskQueuePrioritisesHigherPriorityDueTasks() = runBlocking {
        val dao = FakeTaskDao()
        val manager = TaskQueueManager(dao, now = { 1_000L })
        val low = manager.enqueue("low", priority = 1)!!.id
        val high = manager.enqueue("high", priority = 10)!!.id
        val order = mutableListOf<TaskEntity>()
        manager.executeNext { task -> order += task; TaskQueueExecution(true) }
        manager.executeNext { task -> order += task; TaskQueueExecution(true) }
        assertEquals(listOf(high, low), order.map { it.id })
    }
}
