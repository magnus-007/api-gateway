package com.example.gateway.security;

import com.example.gateway.config.GatewayProperties;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;

/** Test helper: exposes JwtConfig's package-private beans without starting Spring. */
public class JwtConfigAccess {

    private final JwtConfig config;

    public JwtConfigAccess(GatewayProperties properties) {
        this.config = new JwtConfig(properties);
    }

    public JwtEncoder encoder() { return config.jwtEncoder(); }
    public ReactiveJwtDecoder decoder() { return config.jwtDecoder(); }
}
