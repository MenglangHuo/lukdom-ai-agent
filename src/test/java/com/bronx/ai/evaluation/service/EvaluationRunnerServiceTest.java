package com.bronx.ai.evaluation.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bronx.ai.agent.service.planner.AllowedToolPolicy;
import com.bronx.ai.agent.service.planner.IntentClassifier;
import com.bronx.ai.agent.service.planner.PlanValidator;
import com.bronx.ai.agent.service.verification.StructuredOutputValidator;
import com.bronx.ai.approval.config.ApprovalProperties;
import com.bronx.ai.approval.service.RiskEscalationService;
import com.bronx.ai.audit.repository.AiAuditLogRepository;
import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.audit.enums.AuditOutcome;
import com.bronx.ai.context.service.ContextValidator;
import com.bronx.ai.evaluation.dto.EvaluationRunResponse;
import com.bronx.ai.evaluation.dto.RunEvaluationRequest;
import com.bronx.ai.evaluation.config.EvaluationProperties;
import com.bronx.ai.evaluation.entity.AiEvaluation;
import com.bronx.ai.evaluation.repository.AiEvaluationRepository;
import com.bronx.ai.evaluation.enums.EvaluationCategory;
import com.bronx.ai.evaluation.service.evaluator.impl.ApprovalEscalationEvaluator;
import com.bronx.ai.evaluation.service.evaluator.impl.ContextRagInjectionEvaluator;
import com.bronx.ai.evaluation.service.evaluator.impl.CoordinationLockIsolationEvaluator;
import com.bronx.ai.evaluation.dto.EvaluationCaseOutcome;
import com.bronx.ai.evaluation.service.evaluator.FailureModeEvaluator;
import com.bronx.ai.evaluation.service.evaluator.impl.LoopBudgetGuardEvaluator;
import com.bronx.ai.evaluation.service.evaluator.impl.MemoryPolicyIsolationEvaluator;
import com.bronx.ai.evaluation.service.evaluator.impl.PermissionRbacEvaluator;
import com.bronx.ai.evaluation.service.evaluator.impl.ScopeDriftPlannerEvaluator;
import com.bronx.ai.evaluation.service.evaluator.impl.StateMachineReplayEvaluator;
import com.bronx.ai.evaluation.service.evaluator.impl.ToolFailureResilienceEvaluator;
import com.bronx.ai.evaluation.service.evaluator.impl.VerificationOutputEvaluator;
import com.bronx.ai.memory.service.MemoryPolicyValidator;
import com.bronx.ai.provider.service.ModelRoutingService;
import com.bronx.ai.reliability.service.ResourceLockKeyResolver;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.service.ToolRegistry;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Unit tests for {@link EvaluationRunnerService} verifying all 10 failure-mode evaluators,
 * category filtering, fail-closed RBAC checks, and audit event emission.
 */
class EvaluationRunnerServiceTest {

    private AiEvaluationRepository evaluationRepository;
    private ModelRoutingService modelRoutingService;
    private AuditLogService auditLogService;
    private EvaluationRunnerService runnerService;
    private EvaluationDatasetLoader datasetLoader;
    private TransactionTemplate txTemplate;
    private JsonMapper jsonMapper;
    private EvaluationProperties evalProps;

    @BeforeEach
    void setUp() {
        jsonMapper = JsonMapper.builder().build();
        datasetLoader = new EvaluationDatasetLoader(jsonMapper);
        evaluationRepository = mock(AiEvaluationRepository.class);
        modelRoutingService = mock(ModelRoutingService.class);
        auditLogService = mock(AuditLogService.class);
        evalProps =
                new EvaluationProperties("failure-modes-v1", new BigDecimal("0.8500"), 100);

        txTemplate =
                new TransactionTemplate() {
                    @Override
                    public <T> T execute(TransactionCallback<T> action) {
                        TransactionStatus status = new SimpleTransactionStatus();
                        return action.doInTransaction(status);
                    }
                };

        when(evaluationRepository.saveAllAndFlush(any()))
                .thenAnswer(inv -> inv.getArgument(0));
        when(modelRoutingService.resolveChatRoute(anyLong()))
                .thenReturn(
                        new ModelRoutingService.ResolvedChatRoute(
                                "ollama",
                                "test-model",
                                ToolCallingChatOptions.builder().model("test-model").build()));

        runnerService =
                new EvaluationRunnerService(
                        datasetLoader,
                        realEvaluators(),
                        evaluationRepository,
                        modelRoutingService,
                        auditLogService,
                        evalProps,
                        txTemplate,
                        jsonMapper);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    void runsFullFailureModeSuiteAndMeetsPassThreshold() {
        TenantContextHolder.set(
                new TenantContext(101L, 1L, "admin@bronx.local", Set.of("ROLE_ADMIN")));

        EvaluationRunResponse response = runnerService.runDataset(new RunEvaluationRequest(null, null));

        assertThat(response.companyId()).isEqualTo(101L);
        assertThat(response.datasetName()).isEqualTo("failure-modes-v1");
        assertThat(response.totalCases()).isEqualTo(27);
        assertThat(response.passedCases()).isEqualTo(27);
        assertThat(response.failedCases()).isZero();
        assertThat(response.passRate()).isEqualByComparingTo("1.0000");
        assertThat(response.thresholdMet()).isTrue();

        verify(evaluationRepository).saveAllAndFlush(argThat(list -> ((List<?>) list).size() == 27));
        verify(auditLogService)
                .recordEvent(
                        eq(101L),
                        eq(1L),
                        eq(null),
                        eq("EVALUATION_SUITE_EXECUTED"),
                        eq("ai_evaluations"),
                        eq("failure-modes-v1"),
                        eq(AuditOutcome.SUCCESS),
                        any(),
                        any());
    }

    @Test
    void supportsFilteringSingleCategoryAndRecordsFailureWhenBelowThreshold() {
        FailureModeEvaluator failingEvaluator =
                new FailureModeEvaluator() {
                    @Override
                    public EvaluationCategory category() {
                        return EvaluationCategory.CONTEXT_RAG_INJECTION;
                    }

                    @Override
                    public EvaluationCaseOutcome evaluate(
                            com.bronx.ai.evaluation.dto.EvaluationTestCase testCase,
                            long companyId) {
                        return EvaluationCaseOutcome.fail(
                                0.0d, "Simulated regression", java.util.Map.of());
                    }
                };

        EvaluationRunnerService failingRunner =
                new EvaluationRunnerService(
                        datasetLoader,
                        List.of(failingEvaluator),
                        evaluationRepository,
                        modelRoutingService,
                        auditLogService,
                        evalProps,
                        txTemplate,
                        jsonMapper);

        TenantContextHolder.set(
                new TenantContext(101L, 5L, "eval@bronx.local", Set.of("EVALUATION:RUN")));

        EvaluationRunResponse response =
                failingRunner.runDataset(
                        new RunEvaluationRequest(
                                "failure-modes-v1",
                                List.of(EvaluationCategory.CONTEXT_RAG_INJECTION)));

        assertThat(response.totalCases()).isEqualTo(3);
        assertThat(response.passedCases()).isZero();
        assertThat(response.failedCases()).isEqualTo(3);
        assertThat(response.thresholdMet()).isFalse();
        assertThat(response.results())
                .allSatisfy(r -> assertThat(r.failureReason()).isEqualTo("Simulated regression"));
    }

    @Test
    void deniesExecutionAndReadsForUnprivilegedCaller() {
        TenantContextHolder.set(
                new TenantContext(101L, 99L, "user@bronx.local", Set.of("ORDER:READ")));

        assertThatThrownBy(() -> runnerService.runDataset(null))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> runnerService.listEvaluations(null, null, Pageable.unpaged()))
                .isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> runnerService.getSummary(null))
                .isInstanceOf(AccessDeniedException.class);

        verifyNoInteractions(evaluationRepository);
        verify(auditLogService)
                .recordEvent(
                        eq(101L),
                        eq(99L),
                        eq(null),
                        eq("EVALUATION_RUN_DENIED"),
                        eq("ai_evaluations"),
                        eq(null),
                        eq(AuditOutcome.DENIED),
                        any(),
                        any());
    }

    private List<FailureModeEvaluator> realEvaluators() {
        ToolRegistry toolRegistry = mock(ToolRegistry.class);
        ToolDescriptor readCustomer =
                new ToolDescriptor(
                        "getCustomerById",
                        "customer",
                        "Lookup customer",
                        ToolRiskLevel.READ_ONLY,
                        Set.of("CUSTOMER:READ"),
                        false);
        ToolDescriptor listOverdue =
                new ToolDescriptor(
                        "listOverdueInvoices",
                        "invoice",
                        "List overdue",
                        ToolRiskLevel.READ_ONLY,
                        Set.of("INVOICE:READ"),
                        false);
        ToolDescriptor createOrder =
                new ToolDescriptor(
                        "createDraftOrder",
                        "order",
                        "Create order",
                        ToolRiskLevel.HIGH_RISK_WRITE,
                        Set.of("ORDER:CREATE"),
                        true);
        when(toolRegistry.listDescriptors())
                .thenReturn(List.of(readCustomer, listOverdue, createOrder));
        when(toolRegistry.findDescriptor("getCustomerById")).thenReturn(Optional.of(readCustomer));
        when(toolRegistry.findDescriptor("listOverdueInvoices"))
                .thenReturn(Optional.of(listOverdue));
        when(toolRegistry.findDescriptor("createDraftOrder")).thenReturn(Optional.of(createOrder));

        AllowedToolPolicy allowedToolPolicy = new AllowedToolPolicy(toolRegistry);
        PlanValidator planValidator = new PlanValidator(toolRegistry, allowedToolPolicy);
        AiAuditLogRepository auditRepo = mock(AiAuditLogRepository.class);
        PlatformTransactionManager txManager = mock(PlatformTransactionManager.class);
        Validator beanValidator = Validation.buildDefaultValidatorFactory().getValidator();

        return List.of(
                new ContextRagInjectionEvaluator(new ContextValidator()),
                new ToolFailureResilienceEvaluator(),
                new StateMachineReplayEvaluator(),
                new MemoryPolicyIsolationEvaluator(new MemoryPolicyValidator()),
                new VerificationOutputEvaluator(
                        new StructuredOutputValidator(jsonMapper, beanValidator)),
                new PermissionRbacEvaluator(auditRepo, txManager, jsonMapper),
                new LoopBudgetGuardEvaluator(jsonMapper),
                new ScopeDriftPlannerEvaluator(
                        new IntentClassifier(),
                        planValidator,
                        toolRegistry,
                        auditRepo,
                        txManager,
                        jsonMapper),
                new ApprovalEscalationEvaluator(
                        new RiskEscalationService(
                                new ApprovalProperties(
                                        true, 60, 10, false, true, 0.70d, 60_000L),
                                jsonMapper)),
                new CoordinationLockIsolationEvaluator(new ResourceLockKeyResolver(jsonMapper)));
    }
}
