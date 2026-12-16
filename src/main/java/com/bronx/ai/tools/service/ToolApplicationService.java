package com.bronx.ai.tools.service;

import com.bronx.ai.tools.dto.ToolDescriptorDto;
import com.bronx.ai.tools.dto.ToolExecutionDto;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.util.List;
import com.bronx.ai.tools.controller.ToolController;

/**
 * Application orchestration service backing {@link ToolController}.
 */
@Service
public class ToolApplicationService {

    private final ToolRegistry toolRegistry;
    private final ToolExecutionService toolExecutionService;

    public ToolApplicationService(ToolRegistry toolRegistry, ToolExecutionService toolExecutionService) {
        this.toolRegistry = toolRegistry;
        this.toolExecutionService = toolExecutionService;
    }

    public List<ToolDescriptorDto> listTools() {
        return toolRegistry.listDescriptors().stream()
                .map(ToolDescriptorDto::from)
                .toList();
    }

    public Page<ToolExecutionDto> listExecutions(Pageable pageable) {
        return toolExecutionService.listExecutionsForCurrentCompany(pageable)
                .map(ToolExecutionDto::from);
    }
}
