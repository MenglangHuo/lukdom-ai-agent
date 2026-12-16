package com.bronx.ai.observability.repository;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import com.bronx.ai.observability.entity.AiUsageRecord;

public interface AiUsageRecordRepository extends JpaRepository<AiUsageRecord, UUID> {

    Page<AiUsageRecord> findByCompanyIdOrderByCreatedAtDesc(long companyId, Pageable pageable);

    @Query("""
            SELECT COALESCE(SUM(u.totalTokens), 0)
            FROM AiUsageRecord u
            WHERE u.companyId = :companyId AND u.runId = :runId
            """)
    long sumTotalTokensByCompanyIdAndRunId(
            @Param("companyId") long companyId, @Param("runId") UUID runId);
}
