package com.example.gateway.auth;

import java.time.Clock;
import java.time.Instant;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

import com.example.gateway.auth.AuthDtos.TokenResponse;
import com.example.gateway.error.ApiException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

@Service
public class AuthService {

    private final UserStore users;
    private final PasswordEncoder passwords;
    private final TokenService tokens;
    private final Clock clock;
    /** Compared against when the email is unknown, so that case takes as long as a wrong password. */
    private final String dummyHash;

    public AuthService(UserStore users, PasswordEncoder passwords, TokenService tokens, Clock clock) {
        this.users = users;
        this.passwords = passwords;
        this.tokens = tokens;
        this.clock = clock;
        this.dummyHash = passwords.encode("timing-equalizer-not-a-real-password");
    }

    public Mono<User> register(String rawEmail, String password) {
        String email = normalize(rawEmail);
        return users.existsByEmail(email)
                .flatMap(exists -> {
                    if (exists) {
                        return Mono.error(emailTaken());
                    }
                    // BCrypt is deliberately slow CPU work. Run it off the event loop so it can't
                    // stall other requests sharing that thread.
                    return Mono.fromCallable(() -> passwords.encode(password))
                            .subscribeOn(Schedulers.boundedElastic())
                            .flatMap(hash -> users.insert(new User(UUID.randomUUID(), email, hash, Instant.now(clock))));
                })
                // Two registrations racing for the same email: the unique index decides.
                .onErrorMap(DataIntegrityViolationException.class, e -> emailTaken());
    }

    /**
     * Same answer for "no such email" and "wrong password", so the login form can't be used
     * to find out who has an account.
     */
    public Mono<TokenResponse> login(String rawEmail, String password) {
        String email = normalize(rawEmail);
        return users.findByEmail(email)
                .map(Optional::of)
                .defaultIfEmpty(Optional.empty())
                .flatMap(user -> checkPassword(password, user.map(User::passwordHash).orElse(dummyHash))
                        .flatMap(matches -> matches && user.isPresent()
                                ? Mono.just(tokens.issue(user.get()))
                                : Mono.error(new ApiException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS",
                                        "Email or password is incorrect"))));
    }

    /** BCrypt is deliberately slow CPU work: run it off the event loop so other requests aren't stalled. */
    private Mono<Boolean> checkPassword(String raw, String hash) {
        return Mono.fromCallable(() -> passwords.matches(raw, hash)).subscribeOn(Schedulers.boundedElastic());
    }

    private static String normalize(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static ApiException emailTaken() {
        return new ApiException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "An account with this email already exists");
    }
}
