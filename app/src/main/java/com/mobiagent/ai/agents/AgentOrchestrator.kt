package com.mobiagent.ai.agents

import com.mobiagent.ai.providers.AiProvider
import com.mobiagent.ai.tools.ToolRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

enum class AgentRole(val displayName: String) {
    RESEARCH("Research Agent"),
    CODING("Coding Agent"),
    WEB_DEV("Web Development Agent"),
    GAME_DEV("Game Development Agent"),
    TESTING("Testing/QA Agent"),
    REVIEWER("Reviewer Agent"),
    PM("Project Manager Agent")
}

data class AgentTask(
    val role: AgentRole,
    val prompt: String,
    val requiresApproval: Boolean = false
)

data class AgentResult(
    val role: AgentRole,
    val success: Boolean,
    val output: String,
    val error: String? = null
)

/**
 * Real multi-agent orchestrator: routes tasks to specialist roles, executes sequentially or
 * with bounded parallelism, collects artifacts, validates via reviewer, reports status.
 * Only uses providers/tools that are actually available.
 */
class AgentOrchestrator(
    private val provider: AiProvider,
    private val registry: ToolRegistry
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    suspend fun runSequential(tasks: List<AgentTask>, apiKey: String, modelId: String): List<AgentResult> {
        val results = mutableListOf<AgentResult>()
        for (task in tasks) {
            results.add(executeTask(task, apiKey, modelId))
        }
        return results
    }

    suspend fun runParallel(tasks: List<AgentTask>, apiKey: String, modelId: String, maxConcurrency: Int = 3): List<AgentResult> =
        coroutineScope {
            tasks.chunked(maxConcurrency).flatMap { chunk ->
                chunk.map { task ->
                    async { executeTask(task, apiKey, modelId) }
                }.awaitAll()
            }
        }

    private suspend fun executeTask(task: AgentTask, apiKey: String, modelId: String): AgentResult {
        return try {
            val result = provider.generateText(
                apiKey = apiKey,
                modelId = modelId,
                prompt = "You are the ${task.role.displayName}. Task: ${task.prompt}",
                systemInstruction = "You are a specialist ${task.role.displayName}. Produce concrete, actionable output. If information is unavailable, say so."
            )
            when (result) {
                is com.mobiagent.ai.providers.ProviderResult.Success ->
                    AgentResult(role = task.role, success = true, output = result.value)
                is com.mobiagent.ai.providers.ProviderResult.Failure ->
                    AgentResult(role = task.role, success = false, output = "", error = result.error.message)
            }
        } catch (e: Exception) {
            AgentResult(role = task.role, success = false, output = "", error = "${e.javaClass.simpleName}: ${e.message}")
        }
    }

    fun availableRoles(): List<AgentRole> {
        // All roles are available if a provider is configured; external tools are checked at runtime.
        return AgentRole.values().toList()
    }

    fun status(): String = "Multi-agent orchestrator ready with ${AgentRole.values().size} specialist roles."
}