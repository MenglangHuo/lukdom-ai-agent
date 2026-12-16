package com.bronx.ai.memory.service;

import com.bronx.ai.memory.dto.MemoryResponse;
import com.bronx.ai.memory.dto.UpsertMemoryRequest;
import com.bronx.ai.memory.entity.AiMemory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import com.bronx.ai.memory.controller.MemoryController;

/**
 * Application facade backing {@link MemoryController}.
 */
@Service
public class MemoryApplicationService {

    private final MemoryService memoryService;

    public MemoryApplicationService(MemoryService memoryService) {
        this.memoryService = memoryService;
    }

    public MemoryResponse upsertUserPreference(UpsertMemoryRequest request) {
        AiMemory saved = memoryService.upsertUserPreference(
                request.memoryKey(),
                request.content(),
                request.confidence(),
                request.ttlDays()
        );
        return MemoryResponse.from(saved);
    }

    public MemoryResponse upsertCompanyMemory(UpsertMemoryRequest request) {
        AiMemory saved = memoryService.upsertCompanyMemory(
                request.memoryKey(),
                request.content(),
                request.confidence(),
                request.ttlDays()
        );
        return MemoryResponse.from(saved);
    }

    public List<MemoryResponse> listActiveVisibleMemories() {
        return memoryService.listActiveVisibleMemoriesForCurrentUser().stream()
                .map(MemoryResponse::from)
                .toList();
    }

    public void deleteMemory(UUID id) {
        memoryService.deactivateMemory(id);
    }
}
