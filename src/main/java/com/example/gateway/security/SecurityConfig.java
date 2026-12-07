package com.example.gateway.security;

import com.example.gateway.error.ProblemWriter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;

/**
 * Who may call what.
 *
 * <pre>
 *   POST /auth/register, POST /auth/login     anyone (rate limited per IP)
 *   GET  /{code}  (the redirect)              anyone; that is the product
 *   /actuator/health, Swagger docs            anyone
 *   /api/**, /auth/me                         a valid token is required
 *   anything else                             denied
 * </pre>
 *
 * The API is stateless: no session, no cookies, so no CSRF protection is needed. The client
 * sends {@code Authorization: Bearer <token>} on every call.
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {

    @Bean
    SecurityWebFilterChain securityFilterChain(ServerHttpSecurity http, ProblemWriter problems) {
        ServerAuthenticationEntryPoint unauthorized = (exchange, ex) -> problems.write(exchange,
                HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "A valid Bearer token is required");
        ServerAccessDeniedHandler forbidden = (exchange, ex) -> problems.write(exchange,
                HttpStatus.FORBIDDEN, "FORBIDDEN", "You are not allowed to do this");

        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())   // stateless
                .authorizeExchange(auth -> auth
                        .pathMatchers(HttpMethod.POST, "/auth/register", "/auth/login").permitAll()
                        .pathMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .pathMatchers(HttpMethod.GET, "/swagger-ui.html", "/swagger-ui/**", "/v3/api-docs/**").permitAll()
                        .pathMatchers("/api/**", "/auth/me").authenticated()
                        .pathMatchers(HttpMethod.GET, "/*").permitAll()   // redirects: one path segment
                        .anyExchange().denyAll())                         // default deny: new paths must be opened on purpose
                // Read "Authorization: Bearer ..." and validate it with the ReactiveJwtDecoder from JwtConfig.
                .oauth2ResourceServer(oauth -> oauth
                        .jwt(Customizer.withDefaults())
                        .authenticationEntryPoint(unauthorized)
                        .accessDeniedHandler(forbidden))
                .exceptionHandling(e -> e.authenticationEntryPoint(unauthorized).accessDeniedHandler(forbidden))
                .build();
    }

    /** BCrypt: slow on purpose (about 100 ms per hash) so stolen hashes are expensive to crack. */
    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
