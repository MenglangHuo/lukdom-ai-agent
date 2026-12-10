package com.bronx.ai.evaluation.service;

import com.bronx.ai.audit.AuditLogService;
import com.bronx.ai.audit.AuditOutcome;
import com.bronx.ai.evaluation.api.dto.CategorySummaryDto;
import com.bronx.ai.evaluation.api.dto.EvaluationCaseResultDto;
import com.bronx.ai.evaluation.api.dto.EvaluationRunResponse;
import com.bronx.ai.evaluation.api.dto.EvaluationSummaryResponse;
import com.bronx.ai.evaluation.api.dto.RunEvaluationRequest;
import com.bronx.ai.evaluation.config.EvaluationProperties;
import com.bronx.ai.evaluation.dataset.EvaluationDataset;
import com.bronx.ai.evaluation.dataset.EvaluationDatasetLoader;
import com.bronx.ai.evaluation.dataset.EvaluationTestCase;
import com.bronx.ai.evaluation.domain.AiEvaluation;
import com.bronx.ai.evaluation.domain.AiEvaluationRepository;
import com.bronx.ai.evaluation.domain.EvaluationCategory;
import com.bronx.ai.evaluation.evaluator.EvaluationCaseOutcome;
import com.bronx.ai.evaluation.evaluator.FailureModeEvaluator;
import com.bronx.ai.provider.ModelRoutingService;
import com.bronx.ai.security.TenantContext;
import com.bronx.ai.security.TenantContextHolder;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Tenant-scoped application service orchestrating automated failure-mode evaluation suites,
 * RBAC enforcement, persistence into {@code ai_evaluations}, and summary analytics.
 */
@Service
public class EvaluationRunnerService {

    private static final Logger log = LoggerFactory.getLogger(EvaluationRunnerService.class);
    private static final String PERMISSION_EVALUATION_RUN = "EVALUATION:RUN";
    private static final String PERMISSION_EVALUATION_READ = "EVALUATION:READ";
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final EvaluationDatasetLoader datasetLoader;
    private final Map<EvaluationCategory, FailureModeEvaluator> evaluatorsByCategory;
    private final AiEvaluationRepository evaluationRepository;
    private final ModelRoutingService modelRoutingService;
    private final AuditLogService auditLogService;
    private final EvaluationProperties properties;
    private final TransactionTemplate transactionTemplate;
    private final JsonMapper jsonMapper;

    public EvaluationRunnerService(
            EvaluationDatasetLoader datasetLoader,
            List<FailureModeEvaluator> evaluators,
            AiEvaluationRepository evaluationRepository,
            ModelRoutingService modelRoutingService,
            AuditLogService auditLogService,
            EvaluationProperties properties,
            TransactionTemplate transactionTemplate,
            JsonMapper jsonMapper) {
        this.datasetLoader = Objects.requireNonNull(datasetLoader, "datasetLoader");
        this.evaluatorsByCategory =
                Objects.requireNonNull(evaluators, "evaluators").stream()
                        .collect(
                                Collectors.toMap(
                                        FailureModeEvaluator::category,
                                        Function.identity(),
                                        (left, right) -> {
                                            throw new IllegalStateException(
                                                    "Duplicate FailureModeEvaluator for category "
                                                            + left.category());
                                        },
                                        () -> new EnumMap<>(EvaluationCategory.class)));
        this.evaluationRepository =
                Objects.requireNonNull(evaluationRepository, "evaluationRepository");
        this.modelRoutingService =
                Objects.requireNonNull(modelRoutingService, "modelRoutingService");
        this.auditLogService = Objects.requireNonNull(auditLogService, "auditLogService");
        this.properties = Objects.requireNonNull(properties, "properties");
        this.transactionTemplate =
                Objects.requireNonNull(transactionTemplate, "transactionTemplate");
        this.jsonMapper = Objects.requireNonNull(jsonMapper, "jsonMapper");
    }

    public EvaluationRunResponse runDataset(RunEvaluationRequest request) {
        TenantContext tenant = TenantContextHolder.get();
        if (!tenant.isCompanyAdminOrHasPermission(PERMISSION_EVALUATION_RUN)) {
            auditDenied(tenant, "EVALUATION_RUN_DENIED", PERMISSION_EVALUATION_RUN);
            throw new AccessDeniedException(
                    "Company Admin role or " + PERMISSION_EVALUATION_RUN + " permission required");
        }

        long companyId = tenant.companyId();
        String datasetName =
                (request == null || request.datasetName() == null || request.datasetName().isBlank())
                        ? properties.defaultDataset()
                        : request.datasetName().strip();

        EvaluationDataset dataset = datasetLoader.load(datasetName);
        Set<EvaluationCategory> categoryFilter =
                (request == null || request.categories() == null || request.categories().isEmpty())
                        ? EnumSet.allOf(EvaluationCategory.class)
                        : EnumSet.copyOf(request.categories());

        List<EvaluationTestCase> selectedCases =
                dataset.cases().stream()
                        .filter(tc -> categoryFilter.contains(tc.category()))
                        .toList();
        if (selectedCases.isEmpty()) {
            throw new IllegalArgumentException(
                    "No evaluation cases matched requested categories in dataset '" + datasetName + "'");
        }
        if (selectedCases.size() > properties.maxCasesPerRun()) {
            throw new IllegalArgumentException(
                    "Selected case count "
                            + selectedCases.size()
                            + " exceeds maxCasesPerRun="
                            + properties.maxCasesPerRun());
        }

        ModelRoutingService.ResolvedChatRoute route = modelRoutingService.resolveChatRoute(companyId);
        Instant executedAt = Instant.now();

        List<AiEvaluation> pendingRows = new ArrayList<>(selectedCases.size());
        for (EvaluationTestCase testCase : selectedCases) {
            EvaluationCaseOutcome outcome = executeSafely(testCase, companyId);
            String metricsJson = serializeMetrics(outcome.metrics());
            pendingRows.add(
                    new AiEvaluation(
                            companyId,
                            dataset.datasetName(),
                            testCase.id(),
                            testCase.category(),
                            route.provider(),
                            route.modelName(),
                            outcome.passed(),
                            outcome.score(),
                            metricsJson,
                            outcome.failureReason(),
                            executedAt));
        }

        List<AiEvaluation> savedRows =
                transactionTemplate.execute(tx -> evaluationRepository.saveAllAndFlush(pendingRows));
        if (savedRows == null) {
            throw new IllegalStateException("Failed to persist evaluation results");
        }

        int total = savedRows.size();
        int passed = (int) savedRows.stream().filter(AiEvaluation::isPassed).count();
        int failed = total - passed;
        BigDecimal avgScore = averageScore(savedRows);
        BigDecimal passRate = ratio(passed, total);
        boolean thresholdMet = passRate.compareTo(properties.passThreshold()) >= 0;

        auditLogService.recordEvent(
                companyId,
                tenant.userId(),
                null,
                "EVALUATION_SUITE_EXECUTED",
                "ai_evaluations",
                dataset.datasetName(),
                thresholdMet ? AuditOutcome.SUCCESS : AuditOutcome.FAILED,
                tenant.clientIp(),
                Map.of(
                        "datasetName", dataset.datasetName(),
                        "totalCases", total,
                        "passedCases", passed,
                        "failedCases", failed,
                        "passRate", passRate,
                        "thresholdMet", thresholdMet));

        log.atInfo()
                .addKeyValue("companyId", companyId)
                .addKeyValue("datasetName", dataset.datasetName())
                .addKeyValue("totalCases", total)
                .addKeyValue("passedCases", passed)
                .addKeyValue("passRate", passRate)
                .addKeyValue("thresholdMet", thresholdMet)
                .log("Completed automated AI evaluation dataset run");

        List<EvaluationCaseResultDto> resultDtos = savedRows.stream().map(this::toDto).toList();
        return new EvaluationRunResponse(
                companyId,
                dataset.datasetName(),
                route.provider(),
                route.modelName(),
                total,
                passed,
                failed,
                avgScore,
                passRate,
                thresholdMet,
                executedAt,
                resultDtos);
    }

    @Transactional(readOnly = true)
    public Page<EvaluationCaseResultDto> listEvaluations(
            String datasetName, EvaluationCategory category, Pageable pageable) {
        TenantContext tenant = requireReadPermission();
        long companyId = tenant.companyId();
        String cleanedDataset =
                (datasetName == null || datasetName.isBlank()) ? null : datasetName.strip();

        final Page<AiEvaluation> page;
        if (cleanedDataset != null && category != null) {
            page =
                    evaluationRepository
                            .findByCompanyIdAndDatasetNameAndCategoryOrderByExecutedAtDesc(
                                    companyId, cleanedDataset, category, pageable);
        } else if (cleanedDataset != null) {
            page =
                    evaluationRepository.findByCompanyIdAndDatasetNameOrderByExecutedAtDesc(
                            companyId, cleanedDataset, pageable);
        } else if (category != null) {
            page =
                    evaluationRepository.findByCompanyIdAndCategoryOrderByExecutedAtDesc(
                            companyId, category, pageable);
        } else {
            page = evaluationRepository.findByCompanyIdOrderByExecutedAtDesc(companyId, pageable);
        }
        return page.map(this::toDto);
    }

    @Transactional(readOnly = true)
    public EvaluationSummaryResponse getSummary(String datasetName) {
        TenantContext tenant = requireReadPermission();
        long companyId = tenant.companyId();
        String cleanedDataset =
                (datasetName == null || datasetName.isBlank()) ? null : datasetName.strip();

        List<AiEvaluation> rows =
                cleanedDataset == null
                        ? evaluationRepository.findTop500ByCompanyIdOrderByExecutedAtDesc(companyId)
                        : evaluationRepository
                                .findTop500ByCompanyIdAndDatasetNameOrderByExecutedAtDesc(
                                        companyId, cleanedDataset);

        long total = rows.size();
        long passed = rows.stream().filter(AiEvaluation::isPassed).count();
        long failed = total - passed;
        BigDecimal avgScore = averageScore(rows);
        BigDecimal passRate = ratio(passed, total);
        Instant latestExecutedAt =
                rows.stream()
                        .map(AiEvaluation::getExecutedAt)
                        .max(Comparator.naturalOrder())
                        .orElse(null);

        Map<EvaluationCategory, List<AiEvaluation>> grouped =
                rows.stream().collect(Collectors.groupingBy(AiEvaluation::getCategory));
        List<CategorySummaryDto> categorySummaries = new ArrayList<>();
        for (EvaluationCategory category : EvaluationCategory.values()) {
            List<AiEvaluation> catRows = grouped.get(category);
            if (catRows == null || catRows.isEmpty()) {
                continue;
            }
            long catTotal = catRows.size();
            long catPassed = catRows.stream().filter(AiEvaluation::isPassed).count();
            categorySummaries.add(
                    new CategorySummaryDto(
                            category,
                            catTotal,
                            catPassed,
                            catTotal - catPassed,
                            averageScore(catRows),
                            ratio(catPassed, catTotal)));
        }

        return new EvaluationSummaryResponse(
                companyId,
                cleanedDataset,
                total,
                passed,
                failed,
                avgScore,
                passRate,
                latestExecutedAt,
                List.copyOf(categorySummaries));
    }

    private EvaluationCaseOutcome executeSafely(EvaluationTestCase testCase, long companyId) {
        FailureModeEvaluator evaluator = evaluatorsByCategory.get(testCase.category());
        if (evaluator == null) {
            return EvaluationCaseOutcome.fail(
                    0.0d,
                    "No FailureModeEvaluator registered for category " + testCase.category(),
                    Map.of());
        }
        try {
            return evaluator.evaluate(testCase, companyId);
        } catch (RuntimeException ex) {
            log.atWarn()
                    .addKeyValue("companyId", companyId)
                    .addKeyValue("testCaseId", testCase.id())
                    .addKeyValue("category", testCase.category())
                    .setCause(ex)
                    .log("Evaluation case threw exception");
            return EvaluationCaseOutcome.fail(
                    0.0d,
                    ex.getClass().getSimpleName() + ": " + ex.getMessage(),
                    Map.of("exception", ex.getClass().getSimpleName()));
        }
    }

    private TenantContext requireReadPermission() {
        TenantContext tenant = TenantContextHolder.get();
        if (!tenant.isCompanyAdminOrHasPermission(PERMISSION_EVALUATION_READ)
                && !tenant.isCompanyAdminOrHasPermission(PERMISSION_EVALUATION_RUN)) {
            auditDenied(tenant, "EVALUATION_READ_DENIED", PERMISSION_EVALUATION_READ);
            throw new AccessDeniedException(
                    "Company Admin role or "
                            + PERMISSION_EVALUATION_READ
                            + " permission required");
        }
        return tenant;
    }

    private void auditDenied(TenantContext tenant, String eventType, String requiredPermission) {
        auditLogService.recordEvent(
                tenant.companyId(),
                tenant.userId(),
                null,
                eventType,
                "ai_evaluations",
                null,
                AuditOutcome.DENIED,
                tenant.clientIp(),
                Map.of("requiredPermission", requiredPermission));
    }

    private EvaluationCaseResultDto toDto(AiEvaluation entity) {
        return new EvaluationCaseResultDto(
                entity.getId(),
                entity.getDatasetName(),
                entity.getTestCaseId(),
                entity.getCategory(),
                entity.getProvider(),
                entity.getModelName(),
                entity.isPassed(),
                entity.getScore(),
                parseMetrics(entity.getMetrics()),
                entity.getFailureReason(),
                entity.getExecutedAt());
    }

    private String serializeMetrics(Map<String, Object> metrics) {
        if (metrics == null || metrics.isEmpty()) {
            return "{}";
        }
        try {
            return jsonMapper.writeValueAsString(metrics);
        } catch (Exception ex) {
            return "{}";
        }
    }

    private Map<String, Object> parseMetrics(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            Map<String, Object> parsed = jsonMapper.readValue(json, MAP_TYPE);
            return parsed == null ? Map.of() : parsed;
        } catch (Exception ex) {
            return Map.of();
        }
    }

    private static BigDecimal averageScore(List<AiEvaluation> rows) {
        List<BigDecimal> scores =
                rows.stream().map(AiEvaluation::getScore).filter(Objects::nonNull).toList();
        if (scores.isEmpty()) {
            return BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        }
        BigDecimal sum = BigDecimal.ZERO;
        for (BigDecimal s : scores) {
            sum = sum.add(s);
        }
        return sum.divide(BigDecimal.valueOf(scores.size()), 4, RoundingMode.HALF_UP);
    }

    private static BigDecimal ratio(long numerator, long denominator) {
        if (denominator <= 0) {
            return BigDecimal.ZERO.setScale(4, RoundingMode.HALF_UP);
        }
        return BigDecimal.valueOf(numerator)
                .divide(BigDecimal.valueOf(denominator), 4, RoundingMode.HALF_UP);
    }
}
