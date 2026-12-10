package com.bronx.ai.agent.orchestrator;

import com.bronx.ai.common.exception.ConcurrentCoordinationException;
import com.bronx.ai.reliability.guard.LoopGuardException;
import com.bronx.ai.tools.audit.ApprovalExecutionHook.ApprovalRequiredException;
import org.springframework.ai.tool.execution.DefaultToolExecutionExceptionProcessor;
import org.springframework.ai.tool.execution.ToolExecutionExceptionProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

/**
 * Configures Spring AI's {@link ToolExecutionExceptionProcessor} so control-flow
 * escalation, coordination lock conflict, and loop-guard aborts immediately exit
 * the ReAct tool loop instead of being fed back to the LLM as string error messages.
 */
@Configuration
public class AgentToolExecutionConfiguration {

    @Bean
    public ToolExecutionExceptionProcessor toolExecutionExceptionProcessor() {
        return DefaultToolExecutionExceptionProcessor.builder()
                .rethrowExceptions(List.of(
                        ApprovalRequiredException.class,
                        LoopGuardException.class,
                        ConcurrentCoordinationException.class))
                .build();
    }
}
