package com.bronx.ai.tools.dto;

import com.bronx.ai.tools.enums.ToolRiskLevel;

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
