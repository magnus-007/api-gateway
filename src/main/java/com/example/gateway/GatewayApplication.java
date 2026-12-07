package com.example.gateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * The single public entry point in front of the URL shortener.
 *
 * <p>Every request passes through, in this order:
 * <ol>
 *   <li>Spring Security ({@code security/}): checks the JWT and decides whether the path needs one.</li>
 *   <li>Rate limiting ({@code ratelimit/}): a Redis token bucket per user or per IP.</li>
 *   <li>Either a local controller ({@code auth/}: register, login) or a proxied route
 *       ({@code routing/}) to the shortener, which gets the caller's identity in headers.</li>
 * </ol>
 * Any error along the way is written in one JSON format ({@code error/}).
 */
@SpringBootApplication
@ConfigurationPropertiesScan
public class GatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(GatewayApplication.class, args);
    }
}
