package com.bronx.ai.agent.repository;

import com.bronx.ai.agent.entity.AiAgentRun;
import com.bronx.ai.agent.enums.AgentRunState;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AiAgentRunRepository extends JpaRepository<AiAgentRun, UUID> {

    Optional<AiAgentRun> findByIdAndCompanyId(UUID id, long companyId);

    Optional<AiAgentRun> findByCompanyIdAndIdempotencyKey(long companyId, String idempotencyKey);

    Page<AiAgentRun> findByCompanyIdOrderByCreatedAtDesc(long companyId, Pageable pageable);

    @Query("""
            SELECT r
              FROM AiAgentRun r
             WHERE r.companyId = :companyId
               AND r.state IN :states
               AND r.updatedAt < :cutoff
             ORDER BY r.updatedAt ASC
            """)
    List<AiAgentRun> findStaleRecoverableRuns(
            @Param("companyId") long companyId,
            @Param("states") List<AgentRunState> states,
            @Param("cutoff") Instant cutoff
    );

    @Query("""
            SELECT r
              FROM AiAgentRun r
             WHERE r.state IN :states
               AND r.updatedAt < :cutoff
             ORDER BY r.updatedAt ASC
            """)
    List<AiAgentRun> findStaleRecoverableRunsBefore(
            @Param("states") List<AgentRunState> states,
            @Param("cutoff") Instant cutoff,
            Pageable pageable
    );
}
