package com.bronx.ai.tools.client;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

/**
 * Validated search payload aligned with Bronx CRM {@code SearchRequest}.
 */
public record CrmSearchQuery(
        @Size(max = 200) String searchTerm,
        @Min(0) int page,
        @Min(1) @Max(50) int size
) {
    public static CrmSearchQuery of(String searchTerm, Integer page, Integer size) {
        return new CrmSearchQuery(
                searchTerm == null ? "" : searchTerm.strip(),
                page == null ? 0 : page,
                size == null ? 10 : size
        );
    }
}
