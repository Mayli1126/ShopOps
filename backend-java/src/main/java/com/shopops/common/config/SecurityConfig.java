package com.shopops.common.config;

import com.shopops.auth.repository.UserRepository;
import com.shopops.common.security.JwtAuthenticationFilter;
import com.shopops.common.security.JwtService;
import com.shopops.common.security.RestAccessDeniedHandler;
import com.shopops.common.security.RestAuthenticationEntryPoint;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.header.writers.StaticHeadersWriter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

import java.util.Arrays;
import java.util.List;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Bean
    public SecurityFilterChain apiSecurityFilterChain(
            HttpSecurity http,
            RestAuthenticationEntryPoint authenticationEntryPoint,
            RestAccessDeniedHandler accessDeniedHandler,
            CorsConfigurationSource corsConfigurationSource,
            JwtService jwtService,
            UserRepository userRepository,
            com.fasterxml.jackson.databind.ObjectMapper objectMapper) throws Exception {
        http
                .csrf(AbstractHttpConfigurer::disable)
                .cors(cors -> cors.configurationSource(corsConfigurationSource))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(AbstractHttpConfigurer::disable)
                .formLogin(AbstractHttpConfigurer::disable)
                .logout(AbstractHttpConfigurer::disable)
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .headers(headers -> headers
                        .contentTypeOptions(Customizer.withDefaults())
                        .frameOptions(frame -> frame.sameOrigin())
                        .referrerPolicy(referrer -> referrer
                                .policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                        .addHeaderWriter(new StaticHeadersWriter(
                                "Permissions-Policy", "camera=(), microphone=(), geolocation=()")))
                .addFilterBefore(new JwtAuthenticationFilter(jwtService, userRepository),
                        UsernamePasswordAuthenticationFilter.class)
                .addFilterAfter(new com.shopops.internal.security.DelegationAuthenticationFilter(
                        jwtService, objectMapper), JwtAuthenticationFilter.class)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.OPTIONS, "/**").permitAll()
                        .requestMatchers(
                                "/actuator/health",
                                "/api/ops/health",
                                "/v3/api-docs/**",
                                "/swagger-ui/**",
                                "/swagger-ui.html",
                                "/error")
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/seed/**").permitAll()
                        .requestMatchers(HttpMethod.GET,
                                "/api/mall/stores",
                                "/api/mall/categories",
                                "/api/mall/products",
                                "/api/mall/products/*",
                                "/api/mall/flash-sales",
                                "/api/mall/coupons")
                        .permitAll()
                        .requestMatchers(
                                "/api/auth/register",
                                "/api/auth/login",
                                "/api/auth/refresh",
                                "/api/auth/jwks")
                        .permitAll()
                        .requestMatchers("/api/internal/authz/check").permitAll()
                        .requestMatchers("/api/internal/eval/**").permitAll()
                        .requestMatchers("/api/internal/auth/delegation").authenticated()
                        .requestMatchers("/api/internal/tools/invoke")
                        .hasAuthority("ROLE_DELEGATION")
                        .requestMatchers(HttpMethod.POST, "/api/internal/approvals/*/cancel")
                        .hasAuthority("ROLE_DELEGATION")
                        .requestMatchers("/api/auth/logout", "/api/auth/me", "/api/stores/**")
                        .authenticated()
                        .requestMatchers(
                                "/api/mall/cart",
                                "/api/mall/cart/**",
                                "/api/mall/addresses",
                                "/api/mall/addresses/**",
                                "/api/mall/checkout/**",
                                "/api/mall/orders",
                                "/api/mall/orders/**",
                                "/api/mall/refunds",
                                "/api/mall/refunds/**",
                                "/api/mall/support",
                                "/api/mall/support/**",
                                "/api/mall/notifications",
                                "/api/mall/notifications/**",
                                "/api/mall/flash-sales/**",
                                "/api/mall/coupons/**",
                                "/api/mall/my-coupons")
                        .authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/callbacks/payments/**").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/callbacks/logistics/**").permitAll()
                        .requestMatchers("/api/ops/simulator/**").hasAuthority("ROLE_PLATFORM_ADMIN")
                        .requestMatchers("/api/ops/**").authenticated()
                        .requestMatchers("/api/internal/**").denyAll()
                        .anyRequest().denyAll());
        return http.build();
    }

    @Bean
    public CorsConfigurationSource corsConfigurationSource(
            @Value("${shopops.cors.allowed-origins:http://localhost,http://127.0.0.1}") String allowedOrigins) {
        CorsConfiguration configuration = new CorsConfiguration();
        List<String> origins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toList();
        if (origins.stream().anyMatch(value -> value.contains("*"))) {
            throw new IllegalStateException("Wildcard CORS origin is not allowed with credentials");
        }
        configuration.setAllowedOrigins(origins);
        configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        configuration.setAllowedHeaders(List.of("*"));
        configuration.setExposedHeaders(List.of("X-Trace-Id", "X-Request-Id", "Retry-After"));
        configuration.setAllowCredentials(true);
        configuration.setMaxAge(3600L);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", configuration);
        return source;
    }
}
