package com.bronx.ai.conversation.service;

import com.bronx.ai.conversation.dto.ConversationMessageDto;
import com.bronx.ai.conversation.dto.ConversationResponse;
import com.bronx.ai.conversation.dto.CreateConversationRequest;
import com.bronx.ai.conversation.entity.AiConversation;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import com.bronx.ai.conversation.controller.ConversationController;

/**
 * Application facade backing {@link ConversationController}.
 */
@Service
public class ConversationApplicationService {

    private final ConversationService conversationService;

    public ConversationApplicationService(ConversationService conversationService) {
        this.conversationService = conversationService;
    }

    public ConversationResponse createConversation(CreateConversationRequest request) {
        String title = request != null ? request.title() : null;
        AiConversation created = conversationService.createForCurrentUser(title);
        return ConversationResponse.from(created, List.of());
    }

    public Page<ConversationResponse> listConversations(Pageable pageable) {
        return conversationService.listForCurrentUser(pageable)
                .map(conv -> ConversationResponse.from(conv, List.of()));
    }

    public ConversationResponse getConversation(UUID conversationId) {
        TenantContext tenant = TenantContextHolder.get();
        AiConversation conv = conversationService.requireOwnedConversation(
                conversationId, tenant.companyId(), tenant.userId());
        List<ConversationMessageDto> messages = conversationService.listMessagesForCurrentUser(conversationId)
                .stream()
                .map(ConversationMessageDto::from)
                .toList();
        return ConversationResponse.from(conv, messages);
    }

    public ConversationResponse archiveConversation(UUID conversationId) {
        AiConversation archived = conversationService.archiveForCurrentUser(conversationId);
        return ConversationResponse.from(archived, List.of());
    }
}
