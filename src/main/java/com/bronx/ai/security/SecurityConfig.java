package com.bronx.ai.security;

import com.bronx.ai.audit.AuditLogService;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

/**
 * Fail-closed security configuration enforcing RS256/RS512 JWT authentication,
 * token_version revocation checks, and RFC 7807 ProblemDetail security errors.
 */
@Configuration
@EnableConfigurationProperties(JwtProperties.class)
public class SecurityConfig {

    private final JwtProperties jwtProperties;
    private final TokenRevocationService tokenRevocationService;
    private final AuditLogService auditLogService;
    private final ProblemSecurityHandler problemSecurityHandler;

    public SecurityConfig(
            JwtProperties jwtProperties,
            TokenRevocationService tokenRevocationService,
            AuditLogService auditLogService,
            ProblemSecurityHandler problemSecurityHandler) {
        this.jwtProperties = jwtProperties;
        this.tokenRevocationService = tokenRevocationService;
        this.auditLogService = auditLogService;
        this.problemSecurityHandler = problemSecurityHandler;
    }

    @Bean
    public BronxJwtAuthFilter bronxJwtAuthFilter() {
        return new BronxJwtAuthFilter(jwtProperties, tokenRevocationService, auditLogService);
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(problemSecurityHandler)
                        .accessDeniedHandler(problemSecurityHandler))
                .addFilterBefore(
                        bronxJwtAuthFilter(),
                        UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info")
                        .permitAll()
                        .anyRequest().authenticated()
                )
                .build();
    }
}
