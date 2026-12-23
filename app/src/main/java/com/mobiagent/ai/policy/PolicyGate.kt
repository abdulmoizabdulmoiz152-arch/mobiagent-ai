package com.mobiagent.ai.policy

import com.mobiagent.ai.tools.RiskLevel
import com.mobiagent.ai.tools.ToolDescriptor

class PolicyGate {
    fun requiresConfirmation(descriptor: ToolDescriptor): Boolean = descriptor.requiresConfirmation ||
        descriptor.risk == RiskLevel.HIGH || descriptor.risk == RiskLevel.MEDIUM
    fun isAllowed(descriptor: ToolDescriptor): Boolean = descriptor.risk != RiskLevel.BLOCKED
}