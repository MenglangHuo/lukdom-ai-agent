package com.bronx.ai.tools.service;

import com.bronx.ai.audit.service.AuditLogService;
import com.bronx.ai.reliability.service.DistributedLockService;
import com.bronx.ai.reliability.service.ExecutionLoopGuard;
import com.bronx.ai.reliability.service.ResourceLockKeyResolver;
import com.bronx.ai.reliability.service.RetryPolicyGuard;
import com.bronx.ai.reliability.service.ScopePolicyGuard;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.security.dto.TenantContext;
import com.bronx.ai.security.service.ToolAuthorizationService;
import com.bronx.ai.tools.dto.ToolDescriptor;
import com.bronx.ai.tools.dto.ToolResult;
import com.bronx.ai.tools.entity.AiToolExecution;
import com.bronx.ai.tools.enums.ToolRiskLevel;
import com.bronx.ai.tools.repository.AiToolExecutionRepository;
import jakarta.validation.Validation;
import jakarta.validation.Validator;
import java.lang.reflect.Field;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionCallback;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ToolExecutionServiceTest {

    @AfterEach
    void clearTenant() {
        TenantContextHolder.clear();
    }

    @Test
    void standaloneExecutionAnchorsViaToolExecutionHookInTwoShortTransactions() throws Exception {
        TenantContextHolder.set(new TenantContext(101L, 1001L, "ops@acme.test", Set.of("CUSTOMER:READ")));

        AiToolExecutionRepository executionRepo = mock(AiToolExecutionRepository.class);
        RetryPolicyGuard retryPolicyGuard = mock(RetryPolicyGuard.class);
        ToolAuthorizationService authService = mock(ToolAuthorizationService.class);
        ScopePolicyGuard scopePolicyGuard = mock(ScopePolicyGuard.class);
        ExecutionLoopGuard loopGuard = mock(ExecutionLoopGuard.class);
        ToolExecutionHook hook = mock(ToolExecutionHook.class);
        TransactionTemplate txTemplate = immediateTxTemplate();

        ToolExecutionService service = new ToolExecutionService(
                executionRepo,
                retryPolicyGuard,
                authService,
                scopePolicyGuard,
                loopGuard,
                Validation.buildDefaultValidatorFactory().getValidator(),
                txTemplate,
                JsonMapper.builder().build(),
                providerOf(hook),
                emptyProvider(),
                emptyProvider(),
                emptyProvider(),
                emptyProvider()
        );

        UUID runId = UUID.randomUUID();
        UUID execId = UUID.randomUUID();
        when(hook.currentBinding()).thenReturn(Optional.empty());
        when(hook.startStandaloneRun(eq(101L), eq(1001L), eq("getCustomerById"), any()))
                .thenReturn(runId);
        when(authService.authorizeTool(any(), eq("getCustomerById"), any(), any(), any(), any()))
                .thenReturn(new ToolAuthorizationService.AuthorizationDecision(true, null));
        when(scopePolicyGuard.checkScope(any(), eq("getCustomerById"), any()))
                .thenReturn(new ScopePolicyGuard.ScopeDecision(true, null));
        when(executionRepo.save(any(AiToolExecution.class))).thenAnswer(inv -> {
            AiToolExecution exec = inv.getArgument(0);
            if (exec.getId() == null) {
                setExecutionId(exec, execId);
            }
            return exec;
        });
        when(executionRepo.findByIdAndCompanyId(execId, 101L)).thenAnswer(inv -> {
            AiToolExecution exec = new AiToolExecution(
                    101L, runId, "getCustomerById", ToolRiskLevel.READ_ONLY,
                    AiToolExecution.ExecutionStatus.PENDING, null, null,
                    AiToolExecution.VerificationStatus.NOT_REQUIRED);
            setExecutionId(exec, execId);
            return Optional.of(exec);
        });
        when(retryPolicyGuard.execute(eq("customer"), eq(ToolRiskLevel.READ_ONLY), any(), any()))
                .thenReturn(new RetryPolicyGuard.AttemptOutcome<>("ok", 0));

        ToolDescriptor descriptor = new ToolDescriptor(
                "getCustomerById", "customer", "Fetch customer", ToolRiskLevel.READ_ONLY,
                Set.of("CUSTOMER:READ"), false);

        ToolResult<String> result = service.execute(descriptor, null, null, () -> "ok");

        assertThat(result).isInstanceOf(ToolResult.Success.class);
        verify(hook).startStandaloneRun(101L, 1001L, "getCustomerById", null);
        verify(hook).finishStandaloneRun(
                runId, 101L, AiToolExecution.ExecutionStatus.SUCCESS, "\"ok\"", null);
        verify(txTemplate, times(1)).execute(any());
        verify(txTemplate, times(1)).executeWithoutResult(any());
    }

    @Test
    void deniedStandaloneExecutionCommitsSingleTerminalTransaction() throws Exception {
        TenantContextHolder.set(new TenantContext(101L, 1001L, "ops@acme.test", Set.of()));

        AiToolExecutionRepository executionRepo = mock(AiToolExecutionRepository.class);
        RetryPolicyGuard retryPolicyGuard = mock(RetryPolicyGuard.class);
        ToolAuthorizationService authService = mock(ToolAuthorizationService.class);
        ScopePolicyGuard scopePolicyGuard = mock(ScopePolicyGuard.class);
        ExecutionLoopGuard loopGuard = mock(ExecutionLoopGuard.class);
        ToolExecutionHook hook = mock(ToolExecutionHook.class);
        TransactionTemplate txTemplate = immediateTxTemplate();

        ToolExecutionService service = new ToolExecutionService(
                executionRepo,
                retryPolicyGuard,
                authService,
                scopePolicyGuard,
                loopGuard,
                Validation.buildDefaultValidatorFactory().getValidator(),
                txTemplate,
                JsonMapper.builder().build(),
                providerOf(hook),
                emptyProvider(),
                emptyProvider(),
                emptyProvider(),
                emptyProvider()
        );

        UUID runId = UUID.randomUUID();
        UUID execId = UUID.randomUUID();
        when(hook.currentBinding()).thenReturn(Optional.empty());
        when(hook.recordTerminalStandaloneRun(eq(101L), eq(1001L), eq("deleteOrder"), any(), eq("Missing ORDER:DELETE")))
                .thenReturn(runId);
        when(authService.authorizeTool(any(), eq("deleteOrder"), any(), any(), any(), any()))
                .thenReturn(new ToolAuthorizationService.AuthorizationDecision(false, "Missing ORDER:DELETE"));
        when(executionRepo.save(any(AiToolExecution.class))).thenAnswer(inv -> {
            AiToolExecution exec = inv.getArgument(0);
            setExecutionId(exec, execId);
            return exec;
        });

        ToolDescriptor descriptor = new ToolDescriptor(
                "deleteOrder", "order", "Delete order", ToolRiskLevel.HIGH_RISK_WRITE,
                Set.of("ORDER:DELETE"), true);

        ToolResult<String> result = service.execute(descriptor, null, "idem-1", () -> "never");

        assertThat(result).isInstanceOf(ToolResult.Unauthorized.class);
        verify(hook).recordTerminalStandaloneRun(
                101L, 1001L, "deleteOrder", null, "Missing ORDER:DELETE");
        verify(hook, never()).startStandaloneRun(anyLong(), anyLong(), anyString(), any());
        verify(hook, never()).finishStandaloneRun(any(), anyLong(), any(), any(), any());
        verify(txTemplate, times(1)).execute(any());
        verify(txTemplate, never()).executeWithoutResult(any());
        verify(executionRepo, never()).findByIdAndCompanyId(any(), anyLong());
    }

    private static void setExecutionId(AiToolExecution exec, UUID id) throws Exception {
        Field idField = AiToolExecution.class.getDeclaredField("id");
        idField.setAccessible(true);
        idField.set(exec, id);
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> providerOf(T instance) {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(instance);
        return provider;
    }

    @SuppressWarnings("unchecked")
    private static <T> ObjectProvider<T> emptyProvider() {
        ObjectProvider<T> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(null);
        return provider;
    }

    @SuppressWarnings("unchecked")
    private static TransactionTemplate immediateTxTemplate() {
        TransactionTemplate tx = mock(TransactionTemplate.class);
        when(tx.execute(any())).thenAnswer(inv -> {
            TransactionCallback<?> cb = inv.getArgument(0);
            return cb.doInTransaction(null);
        });
        doAnswer(inv -> {
            Consumer<TransactionStatus> cb = inv.getArgument(0);
            cb.accept(null);
            return null;
        }).when(tx).executeWithoutResult(any());
        return tx;
    }
}
