package com.bronx.ai.provider.controller;

import com.bronx.ai.provider.dto.ModelConfigResponse;
import com.bronx.ai.provider.dto.ModelRoutingSummaryResponse;
import com.bronx.ai.provider.dto.UpsertDefaultModelRequest;
import com.bronx.ai.provider.service.ModelConfigApplicationService;
import jakarta.validation.Valid;
import java.util.Objects;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * REST endpoints for inspecting and updating active AI chat/embedding model routing
 * per company or platform-wide.
 */
@RestController
@RequestMapping("/api/v1/models")
public class ModelConfigController {

    private final ModelConfigApplicationService modelConfigService;

    public ModelConfigController(ModelConfigApplicationService modelConfigService) {
        this.modelConfigService = Objects.requireNonNull(modelConfigService, "modelConfigService");
    }

    @GetMapping
    public ModelRoutingSummaryResponse getRoutingSummary() {
        return modelConfigService.getRoutingSummary();
    }

    @PutMapping("/default")
    public ModelConfigResponse upsertDefaultRoute(@Valid @RequestBody UpsertDefaultModelRequest request) {
        return modelConfigService.upsertDefaultRoute(request);
    }

    @DeleteMapping("/{configId}")
    public ResponseEntity<Void> deleteOverride(@PathVariable UUID configId) {
        modelConfigService.deleteOverride(configId);
        return ResponseEntity.noContent().build();
    }
}
