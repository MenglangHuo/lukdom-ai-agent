package com.bronx.ai.tools.api.dto;

import com.bronx.ai.tools.ToolDescriptor;
import com.bronx.ai.tools.ToolRiskLevel;

import java.util.Set;

public record ToolDescriptorDto(
        String toolName,
        String domain,
        String description,
        ToolRiskLevel riskLevel,
        Set<String> requiredPermissions,
        boolean requiresIdempotencyKey
) {
    public static ToolDescriptorDto from(ToolDescriptor descriptor) {
        return new ToolDescriptorDto(
                descriptor.toolName(),
                descriptor.domain(),
                descriptor.description(),
                descriptor.riskLevel(),
                descriptor.requiredPermissions(),
                descriptor.requiresIdempotencyKey()
        );
    }
}
