package com.bronx.ai.tools.dto;

/**
 * Strongly typed result envelope returned by every CRM tool.
 * Prevents throwing raw exceptions into LLM prompts or fabricating tool outcomes.
 */
public sealed interface ToolResult<T>
        permits ToolResult.Success, ToolResult.Error, ToolResult.RetryableError, ToolResult.Unauthorized {

    String status();

    record Success<T>(T data, String executionId) implements ToolResult<T> {
        @Override
        public String status() {
            return "SUCCESS";
        }
    }

    record Error<T>(String code, String message, String executionId) implements ToolResult<T> {
        @Override
        public String status() {
            return "ERROR";
        }
    }

    record RetryableError<T>(String code, String message, boolean circuitOpen, String executionId)
            implements ToolResult<T> {
        @Override
        public String status() {
            return "RETRYABLE_ERROR";
        }
    }

    record Unauthorized<T>(String message, String executionId) implements ToolResult<T> {
        @Override
        public String status() {
            return "UNAUTHORIZED";
        }
    }
}
