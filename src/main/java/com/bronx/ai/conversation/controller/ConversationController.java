package com.bronx.ai.conversation.controller;

import com.bronx.ai.conversation.dto.ConversationResponse;
import com.bronx.ai.conversation.dto.CreateConversationRequest;
import jakarta.validation.Valid;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.UUID;
import com.bronx.ai.conversation.service.ConversationApplicationService;

/**
 * Thin REST router for tenant- and user-isolated conversation threads.
 */
@RestController
@RequestMapping("/api/v1/conversations")
public class ConversationController {

    private final ConversationApplicationService conversationApplicationService;

    public ConversationController(ConversationApplicationService conversationApplicationService) {
        this.conversationApplicationService = conversationApplicationService;
    }

    @PostMapping
    public ResponseEntity<ConversationResponse> createConversation(
            @Valid @RequestBody(required = false) CreateConversationRequest request
    ) {
        ConversationResponse created = conversationApplicationService.createConversation(request);
        return ResponseEntity
                .created(URI.create("/api/v1/conversations/" + created.id()))
                .body(created);
    }

    @GetMapping
    public Page<ConversationResponse> listConversations(@PageableDefault(size = 20) Pageable pageable) {
        return conversationApplicationService.listConversations(pageable);
    }

    @GetMapping("/{id}")
    public ConversationResponse getConversation(@PathVariable UUID id) {
        return conversationApplicationService.getConversation(id);
    }

    @PatchMapping("/{id}/archive")
    public ConversationResponse archiveConversation(@PathVariable UUID id) {
        return conversationApplicationService.archiveConversation(id);
    }
}
