package com.bronx.ai.tools.audit;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface AiToolExecutionRepository extends JpaRepository<AiToolExecution, UUID> {

    Page<AiToolExecution> findByCompanyIdOrderByCreatedAtDesc(long companyId, Pageable pageable);

    List<AiToolExecution> findByCompanyIdAndRunIdOrderByCreatedAtAsc(long companyId, UUID runId);

    Optional<AiToolExecution> findByIdAndCompanyId(UUID id, long companyId);
}
