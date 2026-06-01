package com.banking.tests.util;

import com.banking.testframework.container.GenericInfraComponent;
import org.testcontainers.containers.wait.strategy.Wait;

import java.util.Map;

/**
 * Pre-configured Postgres component for banking platform integration tests.
 * Exposes SPRING_DATASOURCE_* env vars so Spring Boot services auto-configure
 * without any extra env mapping in the suite.
 */
public final class PostgresComponent {
    private PostgresComponent() {}

    public static final String ALIAS    = "postgres";
    public static final String DB_NAME  = "banking_test";
    public static final String DB_USER  = "testuser";
    public static final String DB_PASS  = "testpass";

    public static GenericInfraComponent create() {
        return GenericInfraComponent.builder(ALIAS, "postgres:15-alpine")
                .port(5432)
                .componentType("postgres")
                .env("POSTGRES_DB",       DB_NAME)
                .env("POSTGRES_USER",     DB_USER)
                .env("POSTGRES_PASSWORD", DB_PASS)
                .waitStrategy(Wait.forLogMessage(
                        ".*database system is ready to accept connections.*", 2))
                // Expose JDBC URL so dependent Spring Boot services pick it up automatically
                .exposeEnv("SPRING_DATASOURCE_URL",
                        c -> "jdbc:postgresql://" + ALIAS + ":5432/" + DB_NAME)
                .exposeEnv("SPRING_DATASOURCE_USERNAME", c -> DB_USER)
                .exposeEnv("SPRING_DATASOURCE_PASSWORD", c -> DB_PASS)
                .exposeEnv("SPRING_JPA_HIBERNATE_DDL_AUTO", c -> "create-drop")
                // Also expose raw DB_* vars for services that read those
                .exposeEnv("DB_HOST", c -> ALIAS)
                .exposeEnv("DB_PORT", c -> "5432")
                .exposeEnv("DB_NAME", c -> DB_NAME)
                .exposeEnv("DB_USER", c -> DB_USER)
                .exposeEnv("DB_PASS", c -> DB_PASS)
                .build();
    }
}
