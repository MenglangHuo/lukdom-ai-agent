package com.bronx.ai.provider.repository;

import com.bronx.ai.provider.entity.AiModelConfig;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

@Repository
public interface AiModelConfigRepository extends JpaRepository<AiModelConfig, UUID> {

    Optional<AiModelConfig> findFirstByCompanyIdAndPurposeAndDefaultConfigTrueAndEnabledTrue(
            Long companyId,
            AiModelConfig.ModelPurpose purpose
    );

    Optional<AiModelConfig> findFirstByCompanyIdIsNullAndPurposeAndDefaultConfigTrueAndEnabledTrue(
            AiModelConfig.ModelPurpose purpose
    );

    List<AiModelConfig> findByCompanyIdOrderByPurposeAscUpdatedAtDesc(Long companyId);

    List<AiModelConfig> findByCompanyIdIsNullOrderByPurposeAscUpdatedAtDesc();

    List<AiModelConfig> findByCompanyIdAndPurposeAndDefaultConfigTrueAndEnabledTrue(
            Long companyId,
            AiModelConfig.ModelPurpose purpose
    );

    List<AiModelConfig> findByCompanyIdIsNullAndPurposeAndDefaultConfigTrueAndEnabledTrue(
            AiModelConfig.ModelPurpose purpose
    );

    Optional<AiModelConfig> findByIdAndCompanyId(UUID id, Long companyId);
}
