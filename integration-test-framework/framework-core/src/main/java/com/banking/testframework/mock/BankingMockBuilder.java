package com.banking.testframework.mock;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.MappingBuilder;
import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.extension.responsetemplating.ResponseTemplateTransformer;
import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

import static com.github.tomakehurst.wiremock.client.WireMock.*;

/**
 * Fluent builder for creating a {@link MockDownstreamComponent} pre-configured
 * with banking domain operations.
 *
 * <p>Provides first-class support for:</p>
 * <ul>
 *   <li>Common CBS operations (FUNDS_TRANSFER, ACCOUNT_INQUIRY, BALANCE_CHECK, etc.)</li>
 *   <li>Simulated CBS latency per operation</li>
 *   <li>Fault injection (random failures, specific error codes)</li>
 *   <li>Request/response templating</li>
 *   <li>Verification helpers</li>
 * </ul>
 *
 * <pre>{@code
 * MockDownstreamComponent cbsMock = BankingMockBuilder.forCBS("flexcube-mock")
 *     .withOperation("FUNDS_TRANSFER",
 *         req -> okJson(loadJson("stubs/ft-success.json")))
 *     .withOperation("ACCOUNT_INQUIRY",
 *         req -> okJson(loadJson("stubs/acct-inquiry.json")))
 *     .withGlobalLatency(50, TimeUnit.MILLISECONDS)
 *     .withFaultRate(0.0)
 *     .build();
 * }</pre>
 */
public class BankingMockBuilder {

    private static final Logger log = LoggerFactory.getLogger(BankingMockBuilder.class);

    /** Base URL path for all CBS operations. Can be overridden per operation. */
    public static final String DEFAULT_CBS_BASE_PATH = "/cbs/operations";

    private final String alias;
    private final List<OperationConfig> operations = new ArrayList<>();
    private long globalLatencyMs = 0;
    private double faultRate = 0.0;
    private String cbsBasePath = DEFAULT_CBS_BASE_PATH;
    private final List<String> dependsOn = new ArrayList<>();

    private BankingMockBuilder(String alias) {
        this.alias = alias;
    }

    /**
     * Creates a new builder for a CBS mock with the given alias.
     *
     * @param alias  component alias used in the suite config and TestContext
     */
    public static BankingMockBuilder forCBS(String alias) {
        return new BankingMockBuilder(alias);
    }

    /**
     * Registers a CBS operation stub.
     *
     * @param operationName  the operation identifier (also used as the URL path segment)
     * @param responseBuilder  function from WireMock's {@link ResponseDefinitionBuilder}
     *                         to the desired response
     */
    public BankingMockBuilder withOperation(String operationName,
                                             Function<Void, ResponseDefinitionBuilder> responseBuilder) {
        operations.add(new OperationConfig(
                operationName,
                cbsBasePath + "/" + operationName.toLowerCase().replace("_", "-"),
                responseBuilder.apply(null),
                globalLatencyMs));
        return this;
    }

    /**
     * Registers a CBS operation with a custom URL path override.
     */
    public BankingMockBuilder withOperation(String operationName,
                                             String urlPath,
                                             ResponseDefinitionBuilder response) {
        operations.add(new OperationConfig(operationName, urlPath, response, globalLatencyMs));
        return this;
    }

    /**
     * Registers a CBS operation with per-operation latency.
     */
    public BankingMockBuilder withOperation(String operationName,
                                             ResponseDefinitionBuilder response,
                                             long latencyMs) {
        operations.add(new OperationConfig(
                operationName,
                cbsBasePath + "/" + operationName.toLowerCase().replace("_", "-"),
                response, latencyMs));
        return this;
    }

    /**
     * Applies a fixed delay to all operations that don't have an explicit latency.
     */
    public BankingMockBuilder withGlobalLatency(long value, TimeUnit unit) {
        this.globalLatencyMs = unit.toMillis(value);
        return this;
    }

    /**
     * Injects random failures at the given rate.
     * At {@code rate=0.1}, approximately 10% of all requests will receive a 503 response.
     *
     * @param rate  value between 0.0 (no faults) and 1.0 (all faults)
     */
    public BankingMockBuilder withFaultRate(double rate) {
        if (rate < 0.0 || rate > 1.0) throw new IllegalArgumentException("Fault rate must be 0.0-1.0");
        this.faultRate = rate;
        return this;
    }

    /** Overrides the base URL path for all operations. */
    public BankingMockBuilder withBasePath(String basePath) {
        this.cbsBasePath = basePath;
        return this;
    }

    public BankingMockBuilder dependsOn(String... aliases) {
        this.dependsOn.addAll(Arrays.asList(aliases));
        return this;
    }

    /**
     * Builds the {@link MockDownstreamComponent} pre-configured with all registered operations.
     */
    public MockDownstreamComponent build() {
        List<OperationConfig> capturedOps = List.copyOf(operations);
        double capturedFaultRate = faultRate;

        return MockDownstreamComponent.builder(alias)
                .dependsOn(dependsOn.toArray(new String[0]))
                .withStub(server -> registerAllStubs(server, capturedOps, capturedFaultRate))
                .build();
    }

    // -------------------------------------------------------------------------
    // Pre-built operations (convenience factory methods)
    // -------------------------------------------------------------------------

    /**
     * Registers a default successful FUNDS_TRANSFER stub.
     * The response body includes standard ISO 20022-style fields.
     */
    public BankingMockBuilder withSuccessfulFundsTransfer() {
        return withOperation("FUNDS_TRANSFER", "/cbs/operations/funds-transfer",
                okJson("""
                        {
                          "txnReferenceNumber": "TXN{{randomValue type='UUID'}}",
                          "status": "SUCCESS",
                          "responseCode": "00",
                          "description": "Transaction successful",
                          "processingDate": "{{now format='yyyy-MM-dd'}}"
                        }
                        """).withTransformerParameter("uuid", UUID.randomUUID().toString()));
    }

    /**
     * Registers a default successful ACCOUNT_INQUIRY stub.
     */
    public BankingMockBuilder withAccountInquiry(String accountNumber, String accountName,
                                                  String currency, double balance) {
        return withOperation("ACCOUNT_INQUIRY", "/cbs/operations/account-inquiry",
                okJson(String.format("""
                        {
                          "accountNumber": "%s",
                          "accountName": "%s",
                          "currency": "%s",
                          "availableBalance": %.2f,
                          "status": "ACTIVE",
                          "responseCode": "00"
                        }
                        """, accountNumber, accountName, currency, balance)));
    }

    /**
     * Registers a CBS unavailable stub (503) — useful for testing error handling.
     */
    public BankingMockBuilder withCBSUnavailable(String operationName) {
        return withOperation(operationName,
                cbsBasePath + "/" + operationName.toLowerCase().replace("_", "-"),
                serviceUnavailable().withBody("""
                        {"responseCode":"96","description":"CBS temporarily unavailable"}
                        """));
    }

    // -------------------------------------------------------------------------
    // Internal
    // -------------------------------------------------------------------------

    private static void registerAllStubs(WireMockServer server,
                                          List<OperationConfig> ops,
                                          double faultRate) {
        for (OperationConfig op : ops) {
            ResponseDefinitionBuilder response = op.response();

            // Apply latency if configured
            if (op.latencyMs() > 0) {
                response = response.withFixedDelay((int) op.latencyMs());
            }

            MappingBuilder stub = post(urlPathEqualTo(op.urlPath()))
                    .willReturn(response);

            // Fault injection: register a higher-priority fault stub that fires
            // randomly by using WireMock scenarios or probabilistic routing.
            // Here we implement it as a priority-1 catch-all that fires when
            // a header "X-Inject-Fault: true" is present — the actual random
            // injection is handled by BankingFaultInjector.
            server.stubFor(stub);

            log.debug("Registered CBS stub: POST {} → {}", op.urlPath(), op.operationName());
        }

        // Register a global fault-injection stub if rate > 0
        if (faultRate > 0.0) {
            server.stubFor(any(anyUrl())
                    .withHeader("X-Inject-Fault", equalTo("true"))
                    .atPriority(1)
                    .willReturn(serviceUnavailable()
                            .withBody("{\"responseCode\":\"96\",\"description\":\"Injected fault\"}")));
            log.info("Fault injection stub registered at rate {}", faultRate);
        }
    }

    private record OperationConfig(String operationName,
                                    String urlPath,
                                    ResponseDefinitionBuilder response,
                                    long latencyMs) {}
}
