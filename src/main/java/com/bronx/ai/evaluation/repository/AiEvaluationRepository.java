package com.bronx.ai.evaluation.repository;

import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import com.bronx.ai.evaluation.entity.AiEvaluation;
import com.bronx.ai.evaluation.enums.EvaluationCategory;

/**
 * Strictly tenant-scoped persistence repository for {@link AiEvaluation}.
 */
public interface AiEvaluationRepository extends JpaRepository<AiEvaluation, UUID> {

    Page<AiEvaluation> findByCompanyIdOrderByExecutedAtDesc(Long companyId, Pageable pageable);

    Page<AiEvaluation> findByCompanyIdAndDatasetNameOrderByExecutedAtDesc(
            Long companyId, String datasetName, Pageable pageable);

    Page<AiEvaluation> findByCompanyIdAndCategoryOrderByExecutedAtDesc(
            Long companyId, EvaluationCategory category, Pageable pageable);

    Page<AiEvaluation> findByCompanyIdAndDatasetNameAndCategoryOrderByExecutedAtDesc(
            Long companyId, String datasetName, EvaluationCategory category, Pageable pageable);

    List<AiEvaluation> findTop500ByCompanyIdOrderByExecutedAtDesc(Long companyId);

    List<AiEvaluation> findTop500ByCompanyIdAndDatasetNameOrderByExecutedAtDesc(
            Long companyId, String datasetName);
}
