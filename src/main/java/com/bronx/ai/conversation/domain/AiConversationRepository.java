package com.bronx.ai.conversation.domain;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface AiConversationRepository extends JpaRepository<AiConversation, UUID> {

    Optional<AiConversation> findByIdAndCompanyIdAndUserId(UUID id, long companyId, long userId);

    Page<AiConversation> findByCompanyIdAndUserIdOrderByUpdatedAtDesc(
            long companyId,
            long userId,
            Pageable pageable
    );
}
