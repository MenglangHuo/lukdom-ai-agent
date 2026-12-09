package com.bronx.ai.agent.domain;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AiAgentStepRepository extends JpaRepository<AiAgentStep, UUID> {

    List<AiAgentStep> findByCompanyIdAndRunIdOrderByStepNumberAsc(long companyId, UUID runId);

    Optional<AiAgentStep> findByIdAndCompanyId(UUID id, long companyId);

    Optional<AiAgentStep> findFirstByCompanyIdAndRunIdAndStepTypeAndStatusOrderByStepNumberAsc(
            long companyId,
            UUID runId,
            AgentStepType stepType,
            AgentStepStatus status
    );

    @Query("""
            SELECT COALESCE(MAX(s.stepNumber), 0)
              FROM AiAgentStep s
             WHERE s.companyId = :companyId
               AND s.runId = :runId
            """)
    int findMaxStepNumber(@Param("companyId") long companyId, @Param("runId") UUID runId);
}
