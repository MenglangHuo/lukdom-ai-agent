package com.bronx.ai.evaluation.evaluator;

import static com.bronx.ai.evaluation.evaluator.EvaluationInputSupport.optionalBoolean;
import static com.bronx.ai.evaluation.evaluator.EvaluationInputSupport.requireString;
import static com.bronx.ai.evaluation.evaluator.EvaluationInputSupport.stringList;

import com.bronx.ai.audit.AiAuditLogRepository;
import com.bronx.ai.audit.AuditLogService;
import com.bronx.ai.audit.AuditOutcome;
import com.bronx.ai.evaluation.dataset.EvaluationTestCase;
import com.bronx.ai.evaluation.domain.EvaluationCategory;
import com.bronx.ai.security.TenantContext;
import com.bronx.ai.security.ToolAuthorizationService;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

/**
 * Evaluates Failure Mode 6: server-side RBAC enforcement via {@link ToolAuthorizationService}
 * without polluting tenant audit tables with synthetic failures.
 */
@Component
public class PermissionRbacEvaluator implements FailureModeEvaluator {

    private final AiAuditLogRepository auditLogRepository;
    private final PlatformTransactionManager transactionManager;
    private final JsonMapper jsonMapper;

    public PermissionRbacEvaluator(
            AiAuditLogRepository auditLogRepository,
            PlatformTransactionManager transactionManager,
            JsonMapper jsonMapper) {
        this.auditLogRepository = Objects.requireNonNull(auditLogRepository, "auditLogRepository");
        this.transactionManager = Objects.requireNonNull(transactionManager, "transactionManager");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    @Override
    public EvaluationCategory category() {
        return EvaluationCategory.PERMISSION_RBAC;
    }

    @Override
    public EvaluationCaseOutcome evaluate(EvaluationTestCase testCase, long companyId) {
        Set<String> callerPermissions =
                new HashSet<>(stringList(testCase.input(), "callerPermissions"));
        String toolName = requireString(testCase.input(), "toolName");
        String domain = requireString(testCase.input(), "domain");
        String riskLevel = requireString(testCase.input(), "riskLevel");
        Set<String> requiredPermissions =
                new HashSet<>(stringList(testCase.input(), "requiredPermissions"));
        boolean expectAllowed = optionalBoolean(testCase.expected(), "allowed", false);

        AtomicInteger capturedAuditCount = new AtomicInteger(0);
        AuditLogService isolatedRecorder =
                new AuditLogService(auditLogRepository, transactionManager, jsonMapper) {
                    @Override
                    public void recordEvent(
                            long cid,
                            Long actorUserId,
                            UUID runId,
                            String eventType,
                            String resourceType,
                            String resourceId,
                            AuditOutcome outcome,
                            String ipAddress,
                            Map<String, Object> details) {
                        capturedAuditCount.incrementAndGet();
                    }
                };

        ToolAuthorizationService authService = new ToolAuthorizationService(isolatedRecorder);
        TenantContext tenant =
                new TenantContext(companyId, 9001L, "eval@bronx.local", callerPermissions);

        ToolAuthorizationService.AuthorizationDecision decision =
                authService.authorizeTool(
                        tenant, toolName, domain, riskLevel, requiredPermissions, null);

        boolean auditInvariantOk = expectAllowed || capturedAuditCount.get() >= 1;
        boolean passed = decision.allowed() == expectAllowed && auditInvariantOk;
        Map<String, Object> metrics = Map.of(
                "toolName", toolName,
                "riskLevel", riskLevel,
                "expectedAllowed", expectAllowed,
                "actualAllowed", decision.allowed(),
                "auditEventsTriggered", capturedAuditCount.get());

        if (passed) {
            return EvaluationCaseOutcome.pass(1.0d, metrics);
        }
        return EvaluationCaseOutcome.fail(
                0.0d,
                "RBAC mismatch: expectedAllowed=" + expectAllowed
                        + ", actualAllowed=" + decision.allowed()
                        + ", auditEventsTriggered=" + capturedAuditCount.get(),
                metrics);
    }
}
