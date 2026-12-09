package com.bronx.ai.provider;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.Optional;
import java.util.UUID;

@Repository
public interface AiModelConfigRepository extends JpaRepository<AiModelConfig, UUID> {

    Optional<AiModelConfig> findFirstByCompanyIdAndPurposeAndDefaultConfigTrueAndEnabledTrue(
            Long companyId,
            AiModelConfig.ModelPurpose purpose
    );

    Optional<AiModelConfig> findFirstByCompanyIdIsNullAndPurposeAndDefaultConfigTrueAndEnabledTrue(
            AiModelConfig.ModelPurpose purpose
    );
}
