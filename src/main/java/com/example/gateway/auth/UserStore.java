package com.example.gateway.auth;

import org.springframework.data.r2dbc.core.R2dbcEntityTemplate;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import static org.springframework.data.relational.core.query.Criteria.where;
import static org.springframework.data.relational.core.query.Query.query;

/**
 * Reads and writes users with R2DBC, the non-blocking Postgres driver. The gateway runs on
 * Netty's event loop, so a blocking JDBC call would stall every request on that thread.
 *
 * <p>Uses {@link R2dbcEntityTemplate#insert} rather than a repository's {@code save}, because
 * {@code save} treats an entity whose id is already set (we generate UUIDs in Java) as an update.
 */
@Component
public class UserStore {

    private final R2dbcEntityTemplate template;

    public UserStore(R2dbcEntityTemplate template) {
        this.template = template;
    }

    public Mono<User> findByEmail(String email) {
        return template.selectOne(query(where("email").is(email)), User.class);
    }

    public Mono<Boolean> existsByEmail(String email) {
        return template.exists(query(where("email").is(email)), User.class);
    }

    public Mono<User> insert(User user) {
        return template.insert(user);
    }
}
