package com.bronx.ai.tools.api;

import com.bronx.ai.tools.api.dto.ToolDescriptorDto;
import com.bronx.ai.tools.api.dto.ToolExecutionDto;
import com.bronx.ai.tools.ToolRegistry;
import com.bronx.ai.tools.audit.ToolExecutionService;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.util.List;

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
