package com.bronx.ai.provider.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

/**
 * Tenant- or platform-level model routing configuration in {@code ai_model_configs}.
 */
@Entity
@Table(name = "ai_model_configs")
public class AiModelConfig {

    public enum ProviderType {
        OLLAMA, OPENAI, GEMINI, ANTHROPIC
    }

    public enum ModelPurpose {
        CHAT, EMBEDDING, RERANKING
    }

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "company_id")
    private Long companyId;

    @Enumerated(EnumType.STRING)
    @Column(name = "provider", nullable = false, length = 50)
    private ProviderType provider;

    @Column(name = "model_name", nullable = false, length = 150)
    private String modelName;

    @Enumerated(EnumType.STRING)
    @Column(name = "purpose", nullable = false, length = 30)
    private ModelPurpose purpose;

    @Column(name = "is_default", nullable = false)
    private boolean defaultConfig;

    @Column(name = "enabled", nullable = false)
    private boolean enabled;

    @Column(name = "max_tokens")
    private Integer maxTokens;

    @Column(name = "temperature", precision = 3, scale = 2)
    private BigDecimal temperature;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "settings", nullable = false, columnDefinition = "jsonb")
    private String settings = "{}";

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected AiModelConfig() {}

    public AiModelConfig(
            Long companyId,
            ProviderType provider,
            String modelName,
            ModelPurpose purpose,
            boolean defaultConfig,
            boolean enabled,
            Integer maxTokens,
            BigDecimal temperature,
            String settings
    ) {
        this.companyId = companyId;
        this.provider = provider;
        this.modelName = modelName;
        this.purpose = purpose;
        this.defaultConfig = defaultConfig;
        this.enabled = enabled;
        this.maxTokens = maxTokens;
        this.temperature = temperature;
        this.settings = (settings == null || settings.isBlank()) ? "{}" : settings;
    }

    @PrePersist
    void onPrePersist() {
        Instant now = Instant.now();
        this.createdAt = now;
        this.updatedAt = now;
    }

    @PreUpdate
    void onPreUpdate() {
        this.updatedAt = Instant.now();
    }

    public UUID getId() {
        return id;
    }

    public Long getCompanyId() {
        return companyId;
    }

    public ProviderType getProvider() {
        return provider;
    }

    public String getModelName() {
        return modelName;
    }

    public ModelPurpose getPurpose() {
        return purpose;
    }

    public boolean isDefaultConfig() {
        return defaultConfig;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public Integer getMaxTokens() {
        return maxTokens;
    }

    public BigDecimal getTemperature() {
        return temperature;
    }

    public String getSettings() {
        return settings;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void updateRoute(
            ProviderType provider,
            String modelName,
            Integer maxTokens,
            BigDecimal temperature,
            boolean defaultConfig,
            boolean enabled
    ) {
        this.provider = provider;
        this.modelName = modelName;
        this.maxTokens = maxTokens;
        this.temperature = temperature;
        this.defaultConfig = defaultConfig;
        this.enabled = enabled;
    }

    public void setDefaultConfig(boolean defaultConfig) {
        this.defaultConfig = defaultConfig;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
