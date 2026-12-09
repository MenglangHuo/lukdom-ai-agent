package com.bronx.ai.tools.api;

import com.bronx.ai.tools.api.dto.ToolDescriptorDto;
import com.bronx.ai.tools.api.dto.ToolExecutionDto;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * Thin REST router for inspecting registered CRM tools and tenant-scoped execution logs.
 */
@RestController
@RequestMapping("/api/v1/tools")
public class ToolController {

    private final ToolApplicationService toolService;

    public ToolController(ToolApplicationService toolService) {
        this.toolService = toolService;
    }

    @GetMapping
    public List<ToolDescriptorDto> listRegisteredTools() {
        return toolService.listTools();
    }

    @GetMapping("/executions")
    public Page<ToolExecutionDto> listToolExecutions(@PageableDefault(size = 20) Pageable pageable) {
        return toolService.listExecutions(pageable);
    }
}
