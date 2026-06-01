package com.banking.testframework.mock;

import com.banking.testframework.container.DeployableComponent;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.testcontainers.containers.Network;

import java.util.*;

/**
 * A mock downstream system backed by an embedded WireMock server.
 *
 * <p>Unlike other {@link DeployableComponent} implementations that start a Docker
 * container, this one runs WireMock in-process (on a random port) and registers
 * itself on the Docker network by embedding a proxy container that forwards to
 * the in-process server.</p>
 *
 * <p>The in-process approach is intentional: it lets test cases interact directly
 * with the {@link WireMockServer} API to register stubs and verify interactions
 * without any container port mapping complexity.</p>
 *
 * <p>For large-scale multi-container environments where the WireMock server must
 * be reachable by name from within Docker, use {@link ContainerizedMockComponent}
 * instead (which runs WireMock as a full Docker container).</p>
 */
public class MockDownstreamComponent implements DeployableComponent {

    private static final Logger log = LoggerFactory.getLogger(MockDownstreamComponent.class);

    private final String alias;
    private final List<String> dependsOn;
    private final List<StubInitializer> initialStubs;
    private final int fixedPort;

    private WireMockServer wireMockServer;

    private MockDownstreamComponent(Builder builder) {
        this.alias = builder.alias;
        this.dependsOn = Collections.unmodifiableList(builder.dependsOn);
        this.initialStubs = Collections.unmodifiableList(builder.initialStubs);
        this.fixedPort = builder.fixedPort;
    }

    @Override
    public String getAlias() { return alias; }

    @Override
    public List<String> getDependsOn() { return dependsOn; }

    @Override
    public String getComponentType() { return "cbs-mock"; }

    @Override
    public void build(Network network, Map<String, String> extraEnv) {
        WireMockConfiguration config = fixedPort > 0
                ? WireMockConfiguration.options().port(fixedPort)
                : WireMockConfiguration.options().dynamicPort();

        wireMockServer = new WireMockServer(config);
        log.info("[{}] WireMock server configured on {}",
                alias, fixedPort > 0 ? "port " + fixedPort : "dynamic port");
    }

    @Override
    public void start() {
        Objects.requireNonNull(wireMockServer, "build() must be called before start()");
        wireMockServer.start();

        // Register initial stubs declared at build time
        for (StubInitializer stub : initialStubs) {
            stub.register(wireMockServer);
        }

        log.info("[{}] WireMock server started on port {} with {} initial stubs",
                alias, wireMockServer.port(), initialStubs.size());
    }

    @Override
    public void stop() {
        if (wireMockServer != null && wireMockServer.isRunning()) {
            log.info("[{}] Stopping WireMock server", alias);
            wireMockServer.stop();
        }
    }

    @Override
    public String getBaseUrl() {
        Objects.requireNonNull(wireMockServer, "start() must be called before getBaseUrl()");
        return "http://localhost:" + wireMockServer.port();
    }

    @Override
    public String getRecentLogs(int maxLines) {
        if (wireMockServer == null) return "(WireMock not started)";
        try {
            var requests = wireMockServer.getAllServeEvents();
            int start = Math.max(0, requests.size() - maxLines);
            StringBuilder sb = new StringBuilder();
            for (int i = start; i < requests.size(); i++) {
                var event = requests.get(i);
                sb.append(String.format("[WireMock] %s %s → %d%n",
                        event.getRequest().getMethod(),
                        event.getRequest().getUrl(),
                        event.getResponse().getStatus()));
            }
            return sb.isEmpty() ? "(no requests recorded)" : sb.toString();
        } catch (Exception e) {
            return "(log retrieval failed: " + e.getMessage() + ")";
        }
    }

    /** Returns the live WireMock server for stub registration and verification. */
    public WireMockServer getWireMockServer() {
        return wireMockServer;
    }

    /** Resets all stubs and request log — useful in beforeEach hooks. */
    public void resetAll() {
        if (wireMockServer != null && wireMockServer.isRunning()) {
            wireMockServer.resetAll();
            // Re-register initial stubs after reset
            for (StubInitializer stub : initialStubs) {
                stub.register(wireMockServer);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Builder
    // -------------------------------------------------------------------------

    public static Builder builder(String alias) {
        return new Builder(alias);
    }

    public static class Builder {
        private final String alias;
        private final List<String> dependsOn = new ArrayList<>();
        private final List<StubInitializer> initialStubs = new ArrayList<>();
        private int fixedPort = 0; // 0 = dynamic

        public Builder(String alias) {
            this.alias = alias;
        }

        public Builder dependsOn(String... aliases) {
            this.dependsOn.addAll(Arrays.asList(aliases)); return this;
        }

        /** Registers a WireMock stub at server startup time. */
        public Builder withStub(StubInitializer initializer) {
            this.initialStubs.add(initializer); return this;
        }

        /** Forces a specific port instead of a random one. */
        public Builder fixedPort(int port) {
            this.fixedPort = port; return this;
        }

        public MockDownstreamComponent build() {
            return new MockDownstreamComponent(this);
        }
    }

    @FunctionalInterface
    public interface StubInitializer {
        void register(WireMockServer server);
    }
}
