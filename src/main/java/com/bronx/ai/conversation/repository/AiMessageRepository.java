package com.bronx.ai.conversation.repository;

import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;
import com.bronx.ai.conversation.entity.AiMessage;

@Repository
public interface AiMessageRepository extends JpaRepository<AiMessage, UUID> {

    List<AiMessage> findByCompanyIdAndConversationIdOrderByCreatedAtAsc(long companyId, UUID conversationId);

    List<AiMessage> findByCompanyIdAndConversationIdOrderByCreatedAtDesc(
            long companyId,
            UUID conversationId,
            Pageable pageable
    );

    long countByCompanyIdAndConversationId(long companyId, UUID conversationId);
}
