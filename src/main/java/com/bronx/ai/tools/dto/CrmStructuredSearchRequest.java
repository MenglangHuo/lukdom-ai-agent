package com.bronx.ai.tools.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;

/**
 * Structured search payload matching Bronx CRM's {@code SearchRequest} schema ({@code search},
 * {@code filterGroup}, {@code sort}, {@code page}, {@code size}).
 */
public record CrmStructuredSearchRequest(
        @Size(max = 200) String search,
        @Valid FilterGroup filterGroup,
        @Valid List<SortSpec> sort,
        @Min(0) int page,
        @Min(1) @Max(50) int size
) {
    public record FilterCriterion(
            @NotBlank String field,
            @NotBlank String operator,
            Object value
    ) {}

    public record FilterGroup(
            @NotBlank String logicalOperator,
            @Valid List<FilterCriterion> criteria
    ) {}

    public record SortSpec(
            @NotBlank String field,
            @NotBlank String direction
    ) {}

    public static CrmStructuredSearchRequest ofSearch(String search, Integer page, Integer size) {
        return new CrmStructuredSearchRequest(
                normalizeSearch(search),
                null,
                List.of(new SortSpec("createdAt", "DESC")),
                page == null ? 0 : page,
                size == null ? 10 : size);
    }

    public static CrmStructuredSearchRequest withEqualsFilter(
            String search, String field, Object value, Integer page, Integer size) {
        return new CrmStructuredSearchRequest(
                normalizeSearch(search),
                new FilterGroup("AND", List.of(new FilterCriterion(field, "EQUAL", value))),
                List.of(new SortSpec("createdAt", "DESC")),
                page == null ? 0 : page,
                size == null ? 10 : size);
    }

    public static CrmStructuredSearchRequest withEqualsFilters(
            String search, List<FilterCriterion> criteria, Integer page, Integer size) {
        FilterGroup group = (criteria == null || criteria.isEmpty())
                ? null
                : new FilterGroup("AND", List.copyOf(criteria));
        return new CrmStructuredSearchRequest(
                normalizeSearch(search),
                group,
                List.of(new SortSpec("createdAt", "DESC")),
                page == null ? 0 : page,
                size == null ? 10 : size);
    }

    private static String normalizeSearch(String search) {
        if (search == null) {
            return null;
        }
        String stripped = search.strip();
        return stripped.isEmpty() ? null : stripped;
    }
}
