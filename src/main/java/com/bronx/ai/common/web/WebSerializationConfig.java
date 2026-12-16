package com.bronx.ai.common.web;

import org.springframework.context.annotation.Configuration;
import org.springframework.data.web.config.EnableSpringDataWebSupport;

/**
 * Configures stable Spring Data {@code VIA_DTO} page serialization across all paginated API
 * responses (resolves REV-008).
 */
@Configuration
@EnableSpringDataWebSupport(
        pageSerializationMode = EnableSpringDataWebSupport.PageSerializationMode.VIA_DTO)
public class WebSerializationConfig {}
