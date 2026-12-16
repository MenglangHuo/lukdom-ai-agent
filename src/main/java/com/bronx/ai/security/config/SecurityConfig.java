package com.bronx.ai.security.config;

import com.bronx.ai.audit.service.AuditLogService;
import jakarta.servlet.DispatcherType;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import com.bronx.ai.security.context.TenantContextHolder;
import com.bronx.ai.security.filter.BronxJwtAuthFilter;
import com.bronx.ai.security.handler.ProblemSecurityHandler;
import com.bronx.ai.security.service.TokenRevocationService;

/**
 * Fail-closed security configuration enforcing RS256/RS512 JWT authentication,
 * token_version revocation checks, configurable CORS for dashboard clients, and
 * RFC 7807 ProblemDetail security errors.
 */
@Configuration
@EnableConfigurationProperties({JwtProperties.class, CorsProperties.class})
public class SecurityConfig {

    private final JwtProperties jwtProperties;
    private final CorsProperties corsProperties;
    private final TokenRevocationService tokenRevocationService;
    private final AuditLogService auditLogService;
    private final ProblemSecurityHandler problemSecurityHandler;

    public SecurityConfig(
            JwtProperties jwtProperties,
            CorsProperties corsProperties,
            TokenRevocationService tokenRevocationService,
            AuditLogService auditLogService,
            ProblemSecurityHandler problemSecurityHandler) {
        this.jwtProperties = jwtProperties;
        this.corsProperties = corsProperties;
        this.tokenRevocationService = tokenRevocationService;
        this.auditLogService = auditLogService;
        this.problemSecurityHandler = problemSecurityHandler;
    }

    @Bean
    public BronxJwtAuthFilter bronxJwtAuthFilter() {
        return new BronxJwtAuthFilter(jwtProperties, tokenRevocationService, auditLogService);
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource() {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        if (!corsProperties.enabled() || corsProperties.allowedOrigins().isEmpty()) {
            return source;
        }
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(corsProperties.allowedOrigins());
        config.setAllowedMethods(corsProperties.allowedMethods());
        config.setAllowedHeaders(corsProperties.allowedHeaders());
        config.setExposedHeaders(corsProperties.exposedHeaders());
        config.setAllowCredentials(corsProperties.allowCredentials());
        config.setMaxAge(corsProperties.maxAgeSeconds());
        source.registerCorsConfiguration("/**", config);
        return source;
    }

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .cors(Customizer.withDefaults())
                // Stateless Bearer-JWT API: no server-side HTTP session or CSRF cookie needed.
                .csrf(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .httpBasic(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .sessionManagement(session ->
                        session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(problemSecurityHandler)
                        .accessDeniedHandler(problemSecurityHandler))
                // Verify RS256/RS512 JWT and populate TenantContextHolder before Spring's auth filter.
                .addFilterBefore(
                        bronxJwtAuthFilter(),
                        UsernamePasswordAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        // Required for SseEmitter async dispatches: initial POST/GET is still authenticated,
                        // but Tomcat's ASYNC completion dispatch runs without re-running JWT auth.
                        .dispatcherTypeMatchers(DispatcherType.ASYNC).permitAll()
                        .requestMatchers("/actuator/health", "/actuator/health/**", "/actuator/info")
                        .permitAll()
                        // Fail-closed: every other endpoint requires a valid authenticated JWT.
                        .anyRequest().authenticated()
                )
                .build();
    }
}
