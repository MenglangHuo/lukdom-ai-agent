package com.bronx.ai.conversation.service;

import com.bronx.ai.common.exception.InvalidStateTransitionException;
import com.bronx.ai.common.exception.ResourceNotFoundException;
import com.bronx.ai.context.service.TokenEstimator;
import com.bronx.ai.conversation.entity.AiConversation;
import com.bronx.ai.conversation.repository.AiConversationRepository;
import com.bronx.ai.conversation.entity.AiMessage;
import com.bronx.ai.conversation.repository.AiMessageRepository;
import com.bronx.ai.conversation.enums.ConversationStatus;
import com.bronx.ai.conversation.enums.MessageRole;
import com.bronx.ai.memory.config.MemoryProperties;
import com.bronx.ai.memory.service.MemoryService;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * Manages tenant- and user-owned multi-turn conversations, bounded working-memory windows
 * for Spring AI {@code ChatClient}, and rolling {@code CONVERSATION_SUMMARY} compression.
 */
@Service
public class ConversationService {

    private static final int MAX_TITLE_LEN = 80;
    private static final int MAX_SUMMARY_CHARS = 1600;

    private final AiConversationRepository conversationRepository;
    private final AiMessageRepository messageRepository;
    private final MemoryService memoryService;
    private final MemoryProperties memoryProperties;
    private final TokenEstimator tokenEstimator;

    public ConversationService(
            AiConversationRepository conversationRepository,
            AiMessageRepository messageRepository,
            MemoryService memoryService,
            MemoryProperties memoryProperties,
            TokenEstimator tokenEstimator
    ) {
        this.conversationRepository = conversationRepository;
        this.messageRepository = messageRepository;
        this.memoryService = memoryService;
        this.memoryProperties = memoryProperties;
        this.tokenEstimator = tokenEstimator;
    }

    @Transactional
    public AiConversation createForCurrentUser(String title) {
        TenantContext tenant = TenantContextHolder.get();
        return conversationRepository.saveAndFlush(
                new AiConversation(tenant.companyId(), tenant.userId(), normalizeTitle(title)));
    }

    @Transactional
    public UUID resolveConversationForRun(
            long companyId,
            long userId,
            UUID requestedConversationId,
            boolean createConversation,
            String initialQuery
    ) {
        if (requestedConversationId != null) {
            AiConversation conv = requireOwnedConversation(requestedConversationId, companyId, userId);
            if (conv.getStatus() == ConversationStatus.ARCHIVED) {
                throw new InvalidStateTransitionException(
                        "Cannot submit runs to archived conversation: " + requestedConversationId);
            }
            return conv.getId();
        }
        if (createConversation) {
            AiConversation created = conversationRepository.saveAndFlush(
                    new AiConversation(companyId, userId, deriveTitle(initialQuery)));
            return created.getId();
        }
        return null;
    }

    @Transactional(readOnly = true)
    public AiConversation requireOwnedConversation(UUID conversationId, long companyId, long userId) {
        return conversationRepository.findByIdAndCompanyIdAndUserId(conversationId, companyId, userId)
                .orElseThrow(() -> new ResourceNotFoundException("Conversation not found: " + conversationId));
    }

    @Transactional(readOnly = true)
    public Page<AiConversation> listForCurrentUser(Pageable pageable) {
        TenantContext tenant = TenantContextHolder.get();
        return conversationRepository.findByCompanyIdAndUserIdOrderByUpdatedAtDesc(
                tenant.companyId(), tenant.userId(), pageable);
    }

    @Transactional(readOnly = true)
    public List<AiMessage> listMessagesForCurrentUser(UUID conversationId) {
        TenantContext tenant = TenantContextHolder.get();
        requireOwnedConversation(conversationId, tenant.companyId(), tenant.userId());
        return messageRepository.findByCompanyIdAndConversationIdOrderByCreatedAtAsc(
                tenant.companyId(), conversationId);
    }

    @Transactional(readOnly = true)
    public List<Message> loadRecentSpringAiMessages(long companyId, long userId, UUID conversationId) {
        if (conversationId == null) {
            return List.of();
        }
        requireOwnedConversation(conversationId, companyId, userId);
        List<AiMessage> desc = messageRepository.findByCompanyIdAndConversationIdOrderByCreatedAtDesc(
                companyId,
                conversationId,
                PageRequest.of(0, memoryProperties.maxHistoryMessages())
        );
        List<AiMessage> chronological = new ArrayList<>(desc);
        Collections.reverse(chronological);

        List<Message> messages = new ArrayList<>(chronological.size());
        for (AiMessage msg : chronological) {
            if (msg.getRole() == MessageRole.USER) {
                messages.add(new UserMessage(msg.getContent()));
            } else if (msg.getRole() == MessageRole.ASSISTANT) {
                messages.add(new AssistantMessage(msg.getContent()));
            }
        }
        return List.copyOf(messages);
    }

    @Transactional
    public void recordTurnExchange(
            long companyId,
            long userId,
            UUID conversationId,
            UUID runId,
            String userText,
            String assistantText,
            String citationsJson,
            Integer assistantCompletionTokens
    ) {
        if (conversationId == null) {
            return;
        }
        AiConversation conversation = requireOwnedConversation(conversationId, companyId, userId);

        int userTokens = tokenEstimator.estimateTokens(userText);
        int replyTokens = assistantCompletionTokens != null
                ? assistantCompletionTokens
                : tokenEstimator.estimateTokens(assistantText);

        String runMeta = "{\"runId\":\"" + runId + "\"}";
        messageRepository.save(new AiMessage(
                companyId, conversationId, MessageRole.USER, userText, userTokens, "[]", runMeta));
        messageRepository.save(new AiMessage(
                companyId, conversationId, MessageRole.ASSISTANT,
                assistantText != null ? assistantText : "",
                replyTokens, citationsJson, runMeta));

        conversation.touch();
        conversationRepository.save(conversation);

        long totalCount = messageRepository.countByCompanyIdAndConversationId(companyId, conversationId);
        if (totalCount >= memoryProperties.summaryTriggerMessages()) {
            compressOlderTurnsIntoSummary(companyId, userId, conversationId);
        }
    }

    @Transactional
    public AiConversation archiveForCurrentUser(UUID conversationId) {
        TenantContext tenant = TenantContextHolder.get();
        AiConversation conv = requireOwnedConversation(conversationId, tenant.companyId(), tenant.userId());
        conv.archive();
        return conversationRepository.save(conv);
    }

    private void compressOlderTurnsIntoSummary(long companyId, long userId, UUID conversationId) {
        List<AiMessage> all = messageRepository.findByCompanyIdAndConversationIdOrderByCreatedAtAsc(
                companyId, conversationId);
        int window = memoryProperties.maxHistoryMessages();
        if (all.size() <= window) {
            return;
        }
        List<AiMessage> older = all.subList(0, all.size() - window);
        StringBuilder summary = new StringBuilder();
        summary.append("Earlier turns summary (").append(older.size()).append(" messages): ");
        for (AiMessage m : older) {
            String snippet = m.getContent().replaceAll("\\s+", " ").strip();
            if (snippet.length() > 140) {
                snippet = snippet.substring(0, 140) + "...";
            }
            String entry = m.getRole().name() + ": " + snippet + "; ";
            if (summary.length() + entry.length() > MAX_SUMMARY_CHARS) {
                break;
            }
            summary.append(entry);
        }
        memoryService.upsertConversationSummary(companyId, userId, conversationId, summary.toString().strip());
    }

    private static String normalizeTitle(String title) {
        if (title == null || title.isBlank()) {
            return "New Conversation";
        }
        String stripped = title.strip();
        return stripped.length() <= MAX_TITLE_LEN ? stripped : stripped.substring(0, MAX_TITLE_LEN);
    }

    private static String deriveTitle(String query) {
        if (query == null || query.isBlank()) {
            return "New Conversation";
        }
        String clean = query.replaceAll("\\s+", " ").strip();
        return clean.length() <= MAX_TITLE_LEN ? clean : clean.substring(0, MAX_TITLE_LEN) + "...";
    }
}
