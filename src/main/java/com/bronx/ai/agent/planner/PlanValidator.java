package com.bronx.ai.agent.planner;

import com.bronx.ai.tools.ToolDescriptor;
import com.bronx.ai.tools.ToolRegistry;
import com.bronx.ai.tools.ToolRiskLevel;
import java.util.Objects;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Validates planned tool allowlists against {@link AgentIntent} invariants before LLM turns start.
 */
@Component
public class PlanValidator {

    private final ToolRegistry toolRegistry;
    private final AllowedToolPolicy allowedToolPolicy;

    public PlanValidator(ToolRegistry toolRegistry, AllowedToolPolicy allowedToolPolicy) {
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry");
        this.allowedToolPolicy = Objects.requireNonNull(allowedToolPolicy, "allowedToolPolicy");
    }

    public AgentPlan buildAndValidate(IntentClassifier.Classification classification) {
        AgentIntent intent =
                classification.intent() != null ? classification.intent() : AgentIntent.GENERAL_CHAT;
        Set<String> allowedTools = allowedToolPolicy.resolveAllowedToolNames(intent);

        validateInvariants(intent, allowedTools);

        boolean writesPermitted = intent.allowsWrites() && !classification.confirmationRequired();
        return new AgentPlan(
                intent,
                allowedTools,
                writesPermitted,
                classification.confirmationRequired(),
                classification.confirmationPrompt());
    }

    public void validateInvariants(AgentIntent intent, Set<String> allowedTools) {
        if (!intent.allowsWrites()) {
            for (String toolName : allowedTools) {
                ToolDescriptor descriptor = toolRegistry.findDescriptor(toolName).orElse(null);
                if (descriptor != null && descriptor.riskLevel() != ToolRiskLevel.READ_ONLY) {
                    throw new IllegalStateException(
                            "Scope violation in planner: non-READ_ONLY tool '"
                                    + toolName
                                    + "' cannot be exposed for intent "
                                    + intent);
                }
            }
        }
    }
}
