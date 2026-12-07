package com.example.gateway.auth;

import java.time.Clock;
import java.time.Instant;

import com.example.gateway.auth.AuthDtos.TokenResponse;
import com.example.gateway.config.GatewayProperties;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

/**
 * Issues access tokens. A token looks like {@code header.payload.signature}; the payload is:
 *
 * <pre>
 * { "iss": "url-shortener-gateway", "sub": "&lt;user id&gt;", "email": "a@b.com",
 *   "iat": 1765100000, "exp": 1765103600 }
 * </pre>
 *
 * The payload is only base64-encoded, not encrypted: anyone can read it, so it holds nothing
 * secret. The signature stops anyone from changing it.
 */
@Component
public class TokenService {

    public static final String EMAIL_CLAIM = "email";

    private final JwtEncoder encoder;
    private final GatewayProperties.Jwt settings;
    private final Clock clock;

    public TokenService(JwtEncoder encoder, GatewayProperties properties, Clock clock) {
        this.encoder = encoder;
        this.settings = properties.jwt();
        this.clock = clock;
    }

    public TokenResponse issue(User user) {
        Instant now = Instant.now(clock);
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(settings.issuer())
                .subject(user.id().toString())
                .claim(EMAIL_CLAIM, user.email())
                .issuedAt(now)
                .expiresAt(now.plus(settings.ttl()))
                .build();
        String token = encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
        return new TokenResponse(token, "Bearer", settings.ttl().toSeconds());
    }
}
