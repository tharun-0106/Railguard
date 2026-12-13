package io.railguard.loadtest;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * The service under test, when the load test runs it itself: a fresh {@value #SCHEMA} schema in the
 * compose Postgres (the {@code public} schema, used by the dev service, is never touched), the built
 * service jar with a fixed seed, and a shutdown hook so a crashed run leaves no service behind.
 *
 * <p>Ports and database follow the variables the service and compose already use:
 * {@code RAILGUARD_PORT}, {@code RAILGUARD_DB_URL} (else {@code RAILGUARD_DB_PORT}),
 * {@code RAILGUARD_DB_USER}, {@code RAILGUARD_DB_PASSWORD}.
 */
final class ManagedService implements AutoCloseable {

    static final String SCHEMA = "loadtest";
    static final List<String> JVM_ARGS = List.of("-Xms1g", "-Xmx1g");

    /** Where the service runs and which database it uses. */
    record Target(int port, String dbUrl, String dbUser, String dbPassword) {

        static Target fromEnvironment() {
            int port = Integer.parseInt(env("RAILGUARD_PORT", "8080"));
            String url = env("RAILGUARD_DB_URL",
                    "jdbc:postgresql://localhost:" + env("RAILGUARD_DB_PORT", "5432") + "/railguard");
            return new Target(port, url, env("RAILGUARD_DB_USER", "railguard"),
                    env("RAILGUARD_DB_PASSWORD", "railguard"));
        }

        String baseUrl() {
            return "http://localhost:" + port;
        }

        /** The database URL with the load-test schema as the connection's search path. */
        String schemaUrl() {
            return dbUrl + (dbUrl.contains("?") ? "&" : "?") + "currentSchema=" + SCHEMA;
        }

        /** {@code SHOW server_version}, or a note why it is unknown. */
        String postgresVersion() {
            try (Connection c = DriverManager.getConnection(dbUrl, dbUser, dbPassword);
                    Statement s = c.createStatement();
                    ResultSet rs = s.executeQuery("SHOW server_version")) {
                return rs.next() ? rs.getString(1) : "unknown";
            } catch (SQLException e) {
                return "unknown (" + e.getMessage() + ")";
            }
        }

        private static String env(String name, String fallback) {
            String v = System.getenv(name);
            return v == null || v.isBlank() ? fallback : v;
        }
    }

    private final Target target;
    private final Path jar;
    private final Path log;
    private final long seed;
    private Process process;
    private Thread hook;

    ManagedService(Target target, Path jar, Path log, long seed) {
        this.target = target;
        this.jar = jar;
        this.log = log;
        this.seed = seed;
    }

    /** Resets the schema, starts the jar and waits until it is ready. */
    void start(Duration timeout) {
        if (!Files.isRegularFile(jar)) {
            throw new IllegalStateException("service jar not found: " + jar + " (build it with mvnw.cmd -q install "
                    + "-DskipTests)");
        }
        requirePortFree(target.port());
        resetSchema();
        List<String> command = new ArrayList<>();
        command.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
        command.addAll(JVM_ARGS);
        command.addAll(List.of("-jar", jar.toString(),
                "--server.port=" + target.port(),
                "--spring.datasource.url=" + target.schemaUrl(),
                "--spring.datasource.username=" + target.dbUser(),
                "--spring.datasource.password=" + target.dbPassword(),
                "--spring.flyway.schemas=" + SCHEMA,
                "--spring.flyway.default-schema=" + SCHEMA,
                "--railguard.seed=" + seed));
        try {
            Files.createDirectories(log.toAbsolutePath().getParent());
            process = new ProcessBuilder(command).redirectErrorStream(true).redirectOutput(log.toFile()).start();
        } catch (IOException e) {
            throw new UncheckedIOException("cannot start the service", e);
        }
        hook = new Thread(this::stop, "loadtest-service-stop");
        Runtime.getRuntime().addShutdownHook(hook);
        awaitReady(timeout);
    }

    /** Stops the service (gracefully, then forcibly after 30 s). Safe to call twice. */
    synchronized void stop() {
        if (process == null) {
            return;
        }
        Process p = process;
        process = null;
        p.destroy();
        try {
            if (!p.waitFor(30, TimeUnit.SECONDS)) {
                p.destroyForcibly().waitFor(10, TimeUnit.SECONDS);
            }
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        stop();
        if (hook != null) {
            try {
                Runtime.getRuntime().removeShutdownHook(hook);
            } catch (IllegalStateException e) {
                // already shutting down
            }
            hook = null;
        }
    }

    private void resetSchema() {
        try (Connection c = DriverManager.getConnection(target.dbUrl(), target.dbUser(), target.dbPassword());
                Statement s = c.createStatement()) {
            s.execute("DROP SCHEMA IF EXISTS " + SCHEMA + " CASCADE");
        } catch (SQLException e) {
            throw new IllegalStateException("cannot reach Postgres at " + target.dbUrl()
                    + " (docker compose up -d --wait postgres; on another port set RAILGUARD_DB_PORT or "
                    + "RAILGUARD_DB_URL)", e);
        }
    }

    private static void requirePortFree(int port) {
        try (ServerSocket socket = new ServerSocket()) {
            socket.bind(new InetSocketAddress(port));
        } catch (IOException e) {
            throw new IllegalStateException("port " + port + " is in use; stop what is listening there or set "
                    + "RAILGUARD_PORT", e);
        }
    }

    private void awaitReady(Duration timeout) {
        HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
        URI ready = URI.create(target.baseUrl() + "/actuator/health/readiness");
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (process == null || !process.isAlive()) {
                throw new IllegalStateException("the service exited during startup; log " + log + ":\n" + tail());
            }
            try {
                HttpResponse<String> r = http.send(HttpRequest.newBuilder(ready).timeout(Duration.ofSeconds(2)).build(),
                        HttpResponse.BodyHandlers.ofString());
                if (r.statusCode() == 200 && r.body().contains("\"UP\"")) {
                    return;
                }
            } catch (IOException e) {
                // not listening yet
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for the service", e);
            }
            try {
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("interrupted while waiting for the service", e);
            }
        }
        stop();
        throw new IllegalStateException("the service was not ready within " + timeout + "; log " + log + ":\n" + tail());
    }

    private String tail() {
        try {
            List<String> lines = Files.readAllLines(log, StandardCharsets.UTF_8);
            return String.join("\n", lines.subList(Math.max(0, lines.size() - 30), lines.size()));
        } catch (IOException e) {
            return "(no log)";
        }
    }
}
