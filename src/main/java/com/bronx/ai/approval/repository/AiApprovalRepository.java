package com.bronx.ai.approval.repository;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.bronx.ai.approval.entity.AiApproval;
import com.bronx.ai.approval.enums.ApprovalStatus;

@Repository
public interface AiApprovalRepository extends JpaRepository<AiApproval, UUID> {

    Optional<AiApproval> findByIdAndCompanyId(UUID id, long companyId);

    Page<AiApproval> findByCompanyIdOrderByCreatedAtDesc(long companyId, Pageable pageable);

    Page<AiApproval> findByCompanyIdAndStatusOrderByCreatedAtDesc(
            long companyId, ApprovalStatus status, Pageable pageable);

    List<AiApproval> findByCompanyIdAndRunIdOrderByCreatedAtAsc(long companyId, UUID runId);

    List<AiApproval> findByStatusAndExpiresAtLessThanEqual(ApprovalStatus status, Instant cutoff);
}
