package com.bronx.ai.audit.repository;

import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import com.bronx.ai.audit.entity.AiAuditLog;

public interface AiAuditLogRepository extends JpaRepository<AiAuditLog, UUID> {

    Page<AiAuditLog> findByCompanyIdOrderByCreatedAtDesc(long companyId, Pageable pageable);

    Page<AiAuditLog> findByCompanyIdAndEventTypeOrderByCreatedAtDesc(
            long companyId, String eventType, Pageable pageable);
}
