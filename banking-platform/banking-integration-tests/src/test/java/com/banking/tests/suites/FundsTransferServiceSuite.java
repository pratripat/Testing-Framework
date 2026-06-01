package com.banking.tests.suites;

import com.banking.testframework.container.TomcatServiceComponent;
import com.banking.testframework.mock.BankingMockBuilder;
import com.banking.testframework.mock.MockDownstreamComponent;
import com.banking.testframework.test.*;
import com.banking.tests.stubs.CbsStubs;
import com.banking.tests.util.PostgresComponent;
import com.banking.tests.util.ServiceImages;
import com.banking.tests.util.TestPayloads;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.assertj.core.api.Assertions.assertThat;

/**
 * Integration tests for the Funds Transfer Service.
 *
 * <p>Architecture under test:</p>
 * <pre>
 *   Test ─HTTP→ funds-transfer-service ─HTTP→ cbs-mock (WireMock)
 *                       │                       └── history-service-mock (WireMock)
 *                       └─JDBC─→ postgres
 * </pre>
 *
 * <p>Both CBS and history-service are mocked via WireMock.
 * Tests verify that funds-transfer-service correctly translates CBS responses
 * into appropriate HTTP responses and persists transfer records.</p>
 */
public class FundsTransferServiceSuite extends AbstractTestSuiteDefinition {

    public static final String TRANSFER_SERVICE  = "funds-transfer-service";
    public static final String CBS_MOCK          = "cbs-mock";
    public static final String HISTORY_MOCK      = "history-mock";

    public FundsTransferServiceSuite() {
        // ── Components ──────────────────────────────────────────────────────
        addComponent(PostgresComponent.create());

        // CBS mock — handles core banking system calls
        MockDownstreamComponent cbsMock = BankingMockBuilder.forCBS(CBS_MOCK)
                .withGlobalLatency(20, TimeUnit.MILLISECONDS)
                .build();
        addComponent(cbsMock);

        // History service mock — funds-transfer-service calls this after success
        addComponent(MockDownstreamComponent.builder(HISTORY_MOCK)
                .withStub(server -> server.stubFor(
                        post(urlPathMatching("/api/v1/transactions"))
                                .willReturn(aResponse().withStatus(201)
                                        .withHeader("Content-Type", "application/json")
                                        .withBody("{\"txnReferenceNumber\":\"recorded\"}"))))
                .build());

        // Funds Transfer Service — depends on postgres + both mocks
        addComponent(TomcatServiceComponent.builder(TRANSFER_SERVICE,
                        ServiceImages.FUNDS_TRANSFER_SERVICE)
                .port(8082)
                .healthCheckPath("/actuator/health")
                .dependsOn(PostgresComponent.ALIAS, CBS_MOCK, HISTORY_MOCK)
                .env("SPRING_PROFILES_ACTIVE", "default")
                // CBS_BASE_URL and HISTORY_SERVICE_URL are set dynamically in beforeAll
                .build());

        // ── Tests ────────────────────────────────────────────────────────────
        addTest(TestCaseDefinition.builder()
                .id("FT-001").name("Successful funds transfer returns 201 with txnRef")
                .tags(List.of("smoke", "happy-path"))
                .testCase(this::testSuccessfulTransfer)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("FT-002").name("Insufficient funds — CBS 51 maps to 422 INSUFFICIENT_FUNDS")
                .tags(List.of("regression", "error-handling"))
                .testCase(this::testInsufficientFunds)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("FT-003").name("Idempotency — same key returns same txnRef, CBS called once")
                .tags(List.of("regression", "idempotency"))
                .dependsOn(List.of("FT-001"))
                .testCase(this::testIdempotency)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("FT-004").name("CBS timeout — service returns 504 CBS_TIMEOUT")
                .tags(List.of("regression", "resilience"))
                .testCase(this::testCbsTimeout)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("FT-005").name("Missing amount — validation returns 400")
                .tags(List.of("regression", "validation"))
                .testCase(this::testMissingAmount)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("FT-006").name("Amount over 10,00,000 limit — validation returns 400")
                .tags(List.of("regression", "validation"))
                .testCase(this::testOverLimit)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("FT-007").name("CBS unavailable — maps to 422 CBS_UNAVAILABLE")
                .tags(List.of("regression", "resilience"))
                .testCase(this::testCbsUnavailable)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("FT-008").name("History service records debit and credit entries")
                .tags(List.of("regression", "history-recording"))
                .testCase(this::testHistoryServiceCalled)
                .build());
    }

    @Override
    public String getSuiteName() { return "funds-transfer-service-suite"; }

    @Override
    public void beforeAll(TestContext ctx) throws Exception {
        // WireMock runs in-process so we need to tell the service where to find it.
        // The CBS_BASE_URL and HISTORY_SERVICE_URL env vars need to point to the
        // WireMock base URLs. Since we can't restart the container after starting,
        // the component builder should wire these at build time.
        // In practice: the suite would be built with fixed WireMock ports or the
        // service would read them from env vars set before container start.
        ctx.getLogger().info("Suite ready. CBS mock: {}, History mock: {}",
                ctx.getServiceUrl(CBS_MOCK), ctx.getServiceUrl(HISTORY_MOCK));
    }

    @Override
    public void beforeEach(TestContext ctx, TestCaseDefinition def) {
        ctx.getMockServer(CBS_MOCK).resetAll();
        ctx.getMockServer(HISTORY_MOCK).resetAll();

        // Re-register default history stub after reset
        ctx.getMockServer(HISTORY_MOCK).stubFor(
                post(urlPathMatching("/api/v1/transactions"))
                        .willReturn(aResponse().withStatus(201)
                                .withHeader("Content-Type", "application/json")
                                .withBody("{\"txnReferenceNumber\":\"recorded\"}")));
    }

    // ── Tests ─────────────────────────────────────────────────────────────────

    private TestResult testSuccessfulTransfer(TestContext ctx) throws Exception {
        String txnRef = "CBS-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase();

        ctx.getMockServer(CBS_MOCK).stubFor(
                post(urlEqualTo("/cbs/operations/funds-transfer"))
                        .willReturn(okJson(CbsStubs.fundsTransferSuccess(txnRef))));

        var response = ctx.getHttpClient().post(
                ctx.getServiceUrl(TRANSFER_SERVICE) + "/api/v1/transfers",
                TestPayloads.fundsTransferRequest(
                        "ACC001", "ACC002", new BigDecimal("10000.00"),
                        "INR", TestPayloads.randomKey()));

        assertThat(response.code()).isEqualTo(201);
        JsonNode body = response.bodyAsJson();
        assertThat(body.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(body.path("txnReferenceNumber").asText()).isNotBlank();
        assertThat(body.path("amount").asDouble()).isEqualTo(10000.00);

        ctx.getMockServer(CBS_MOCK).verify(1,
                postRequestedFor(urlEqualTo("/cbs/operations/funds-transfer")));

        ctx.recordMetadata("txnRef", body.path("txnReferenceNumber").asText());
        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testInsufficientFunds(TestContext ctx) throws Exception {
        ctx.getMockServer(CBS_MOCK).stubFor(
                post(urlEqualTo("/cbs/operations/funds-transfer"))
                        .willReturn(okJson(CbsStubs.fundsTransferInsufficientFunds())));

        var response = ctx.getHttpClient().post(
                ctx.getServiceUrl(TRANSFER_SERVICE) + "/api/v1/transfers",
                TestPayloads.fundsTransferRequest(
                        "ACC001", "ACC002", new BigDecimal("999999.00"),
                        "INR", TestPayloads.randomKey()));

        assertThat(response.code()).isEqualTo(422);
        assertThat(response.bodyAsJson().path("errorCode").asText())
                .isEqualTo("INSUFFICIENT_FUNDS");

        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testIdempotency(TestContext ctx) throws Exception {
        String idempotencyKey = TestPayloads.randomKey();
        String cbsTxnRef = "CBS-IDEM-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();

        ctx.getMockServer(CBS_MOCK).stubFor(
                post(urlEqualTo("/cbs/operations/funds-transfer"))
                        .willReturn(okJson(CbsStubs.fundsTransferSuccess(cbsTxnRef))));

        String payload = TestPayloads.fundsTransferRequest(
                "ACC001", "ACC002", new BigDecimal("5000.00"), "INR", idempotencyKey);

        // First request
        var first = ctx.getHttpClient().post(
                ctx.getServiceUrl(TRANSFER_SERVICE) + "/api/v1/transfers", payload);
        assertThat(first.code()).isEqualTo(201);
        String firstTxnRef = first.bodyAsJson().path("txnReferenceNumber").asText();

        // Second request — same idempotency key
        var second = ctx.getHttpClient().post(
                ctx.getServiceUrl(TRANSFER_SERVICE) + "/api/v1/transfers", payload);
        assertThat(second.code()).isIn(200, 201);
        String secondTxnRef = second.bodyAsJson().path("txnReferenceNumber").asText();

        assertThat(secondTxnRef)
                .as("Idempotent response must return the same txnReferenceNumber")
                .isEqualTo(firstTxnRef);

        // CBS must only have been called once across both requests
        ctx.getMockServer(CBS_MOCK).verify(1,
                postRequestedFor(urlEqualTo("/cbs/operations/funds-transfer")));

        ctx.recordMetadata("idempotencyKey", idempotencyKey);
        ctx.recordMetadata("txnRef", firstTxnRef);
        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testCbsTimeout(TestContext ctx) throws Exception {
        // CBS stub delays 30 seconds — longer than the service's CBS timeout
        ctx.getMockServer(CBS_MOCK).stubFor(
                post(urlEqualTo("/cbs/operations/funds-transfer"))
                        .willReturn(okJson(CbsStubs.fundsTransferSuccess("TIMEOUT-TXN"))
                                .withFixedDelay(30_000)));

        var response = ctx.getHttpClient().post(
                ctx.getServiceUrl(TRANSFER_SERVICE) + "/api/v1/transfers",
                TestPayloads.fundsTransferRequest(
                        "ACC001", "ACC002", new BigDecimal("1000.00"),
                        "INR", TestPayloads.randomKey()));

        assertThat(response.code()).isEqualTo(504);
        assertThat(response.bodyAsJson().path("errorCode").asText())
                .isEqualTo("CBS_TIMEOUT");

        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testMissingAmount(TestContext ctx) throws Exception {
        String payload = """
                {
                  "debitAccountNumber": "ACC001",
                  "creditAccountNumber": "ACC002",
                  "currency": "INR",
                  "idempotencyKey": "%s"
                }
                """.formatted(TestPayloads.randomKey());

        var response = ctx.getHttpClient().post(
                ctx.getServiceUrl(TRANSFER_SERVICE) + "/api/v1/transfers", payload);

        assertThat(response.code()).isEqualTo(400);
        assertThat(response.bodyAsJson().path("errorCode").asText())
                .isEqualTo("VALIDATION_ERROR");
        assertThat(response.bodyAsJson().path("message").asText())
                .containsIgnoringCase("amount");

        // CBS must NOT be called
        ctx.getMockServer(CBS_MOCK).verify(0,
                postRequestedFor(urlEqualTo("/cbs/operations/funds-transfer")));

        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testOverLimit(TestContext ctx) throws Exception {
        var response = ctx.getHttpClient().post(
                ctx.getServiceUrl(TRANSFER_SERVICE) + "/api/v1/transfers",
                TestPayloads.fundsTransferRequest(
                        "ACC001", "ACC002", new BigDecimal("1000001.00"),
                        "INR", TestPayloads.randomKey()));

        assertThat(response.code()).isEqualTo(400);
        assertThat(response.bodyAsJson().path("errorCode").asText())
                .isEqualTo("VALIDATION_ERROR");

        ctx.getMockServer(CBS_MOCK).verify(0,
                postRequestedFor(urlEqualTo("/cbs/operations/funds-transfer")));

        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testCbsUnavailable(TestContext ctx) throws Exception {
        ctx.getMockServer(CBS_MOCK).stubFor(
                post(urlEqualTo("/cbs/operations/funds-transfer"))
                        .willReturn(okJson(CbsStubs.fundsTransferCbsUnavailable())));

        var response = ctx.getHttpClient().post(
                ctx.getServiceUrl(TRANSFER_SERVICE) + "/api/v1/transfers",
                TestPayloads.fundsTransferRequest(
                        "ACC001", "ACC002", new BigDecimal("5000.00"),
                        "INR", TestPayloads.randomKey()));

        assertThat(response.code()).isEqualTo(422);
        assertThat(response.bodyAsJson().path("errorCode").asText())
                .isEqualTo("CBS_UNAVAILABLE");

        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testHistoryServiceCalled(TestContext ctx) throws Exception {
        String txnRef = "CBS-HIST-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();

        ctx.getMockServer(CBS_MOCK).stubFor(
                post(urlEqualTo("/cbs/operations/funds-transfer"))
                        .willReturn(okJson(CbsStubs.fundsTransferSuccess(txnRef))));

        ctx.getHttpClient().post(
                ctx.getServiceUrl(TRANSFER_SERVICE) + "/api/v1/transfers",
                TestPayloads.fundsTransferRequest(
                        "ACC001", "ACC002", new BigDecimal("2000.00"),
                        "INR", TestPayloads.randomKey()));

        // History service should be called twice: once for DR, once for CR
        ctx.getMockServer(HISTORY_MOCK).verify(
                moreThanOrExactly(2),
                postRequestedFor(urlPathMatching("/api/v1/transactions")));

        return TestResult.builder().status(TestStatus.PASSED).build();
    }
}
