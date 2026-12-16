package com.bronx.ai.tools.service;

import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.annotation.CrmToolModule;

/**
 * Central registry of all CRM domain {@code @Tool} modules and their Spring AI callbacks.
 */
@Component
public class ToolRegistry {

    private final Map<String, ToolDescriptor> descriptorsByName;
    private final ToolCallbackProvider callbackProvider;

    public ToolRegistry(List<CrmToolModule> modules) {
        Map<String, ToolDescriptor> map = new LinkedHashMap<>();
        for (CrmToolModule module : modules) {
            for (ToolDescriptor descriptor : module.descriptors()) {
                map.put(descriptor.toolName(), descriptor);
            }
        }
        this.descriptorsByName = Map.copyOf(map);
        this.callbackProvider = modules.isEmpty()
                ? () -> new ToolCallback[0]
                : MethodToolCallbackProvider.builder()
                        .toolObjects(modules.toArray())
                        .build();
    }

    public List<ToolDescriptor> listDescriptors() {
        return List.copyOf(descriptorsByName.values());
    }

    public Optional<ToolDescriptor> findDescriptor(String toolName) {
        return Optional.ofNullable(descriptorsByName.get(toolName));
    }

    public ToolCallbackProvider callbackProvider() {
        return callbackProvider;
    }

    public ToolCallback[] callbacks() {
        return callbackProvider.getToolCallbacks();
    }

    public Optional<ToolCallback> findCallback(String toolName) {
        if (toolName == null || toolName.isBlank()) {
            return Optional.empty();
        }
        for (ToolCallback callback : callbackProvider.getToolCallbacks()) {
            if (toolName.equals(callback.getToolDefinition().name())) {
                return Optional.of(callback);
            }
        }
        return Optional.empty();
    }
}
