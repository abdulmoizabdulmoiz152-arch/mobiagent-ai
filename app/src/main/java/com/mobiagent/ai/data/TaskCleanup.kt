package com.mobiagent.ai.data

/**
 * Deletes a task together with its step timeline and approval records.
 * Callers should run this in the same transaction scope when supported.
 */
internal suspend fun deleteTaskCascade(
    taskDao: TaskDao,
    stepDao: TaskStepDao,
    approvalDao: ApprovalDao,
    taskId: Long
) {
    stepDao.deleteForTask(taskId)
    approvalDao.deleteForTask(taskId)
    taskDao.deleteById(taskId)
}
