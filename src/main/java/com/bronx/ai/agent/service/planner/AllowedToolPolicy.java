package com.bronx.ai.agent.service.planner;

import com.bronx.ai.agent.enums.AgentIntent;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.service.ToolRegistry;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Component;

/**
 * Capability-attenuation policy filtering available {@link ToolCallback} schemas per
 * {@link AgentIntent}. Read-only and analytics intents receive strictly {@code READ_ONLY} tools.
 */
@Component
public class AllowedToolPolicy {

    private final ToolRegistry toolRegistry;

    public AllowedToolPolicy(ToolRegistry toolRegistry) {
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry");
    }

    public Set<String> resolveAllowedToolNames(AgentIntent intent) {
        Set<String> allowed = new LinkedHashSet<>();
        for (ToolDescriptor descriptor : toolRegistry.listDescriptors()) {
            if (isPermittedForIntent(intent, descriptor)) {
                allowed.add(descriptor.toolName());
            }
        }
        return Set.copyOf(allowed);
    }

    public List<ToolCallback> filterCallbacks(Set<String> allowedToolNames) {
        if (allowedToolNames == null || allowedToolNames.isEmpty()) {
            return List.of();
        }
        return Arrays.stream(toolRegistry.callbacks())
                .filter(cb -> allowedToolNames.contains(cb.getToolDefinition().name()))
                .toList();
    }

    private static boolean isPermittedForIntent(AgentIntent intent, ToolDescriptor descriptor) {
        if (intent == null || !intent.allowsWrites()) {
            return descriptor.riskLevel() == ToolRiskLevel.READ_ONLY;
        }
        if (descriptor.riskLevel() == ToolRiskLevel.READ_ONLY) {
            return true;
        }
        return switch (intent) {
            case ORDER_MUTATION -> "order".equalsIgnoreCase(descriptor.domain());
            case FINANCIAL_MUTATION ->
                    "invoice".equalsIgnoreCase(descriptor.domain())
                            || "payment".equalsIgnoreCase(descriptor.domain())
                            || "order".equalsIgnoreCase(descriptor.domain());
            default -> false;
        };
    }
}
