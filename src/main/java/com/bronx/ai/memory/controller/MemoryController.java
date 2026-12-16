package com.bronx.ai.memory.controller;

import com.bronx.ai.memory.dto.MemoryResponse;
import com.bronx.ai.memory.dto.UpsertMemoryRequest;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;
import com.bronx.ai.memory.service.MemoryApplicationService;

/**
 * Thin REST router for tenant- and user-scoped non-authoritative AI memories.
 */
@RestController
@RequestMapping("/api/v1/memories")
public class MemoryController {

    private final MemoryApplicationService memoryApplicationService;

    public MemoryController(MemoryApplicationService memoryApplicationService) {
        this.memoryApplicationService = memoryApplicationService;
    }

    @PutMapping("/preferences")
    public MemoryResponse upsertUserPreference(@Valid @RequestBody UpsertMemoryRequest request) {
        return memoryApplicationService.upsertUserPreference(request);
    }

    @PutMapping("/company")
    public MemoryResponse upsertCompanyMemory(@Valid @RequestBody UpsertMemoryRequest request) {
        return memoryApplicationService.upsertCompanyMemory(request);
    }

    @GetMapping
    public List<MemoryResponse> listVisibleMemories() {
        return memoryApplicationService.listActiveVisibleMemories();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteMemory(@PathVariable UUID id) {
        memoryApplicationService.deleteMemory(id);
        return ResponseEntity.noContent().build();
    }
}
