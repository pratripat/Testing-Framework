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
 * End-to-end integration suite testing the full platform stack via the Channel Service.
 *
 * <p>Full component graph:</p>
 * <pre>
 *   Test
 *    └─HTTP→ channel-service (8080)
 *                 ├─HTTP→ account-service (8081) ──JDBC→ postgres
 *                 ├─HTTP→ funds-transfer-service (8082) ──JDBC→ postgres
 *                 │             └─HTTP→ cbs-mock (WireMock)
 *                 │             └─HTTP→ transaction-history-service (8083)
 *                 └─HTTP→ transaction-history-service (8083) ──JDBC→ postgres
 * </pre>
 *
 * <p>This is the most realistic test configuration — all four services run as
 * real Docker containers connected over a private bridge network, with only
 * the external CBS replaced by WireMock.</p>
 */
public class EndToEndSuite extends AbstractTestSuiteDefinition {

    // Component aliases
    public static final String POSTGRES          = PostgresComponent.ALIAS;
    public static final String CBS_MOCK          = "cbs-mock";
    public static final String HISTORY_SERVICE   = "transaction-history-service";
    public static final String ACCOUNT_SERVICE   = "account-service";
    public static final String TRANSFER_SERVICE  = "funds-transfer-service";
    public static final String CHANNEL_SERVICE   = "channel-service";

    // Test data
    private static final String DEBIT_ACCOUNT   = "E2E-ACC-DEBIT";
    private static final String CREDIT_ACCOUNT  = "E2E-ACC-CREDIT";
    private static final String CUSTOMER_ID     = "E2E-CUSTOMER-001";

    public EndToEndSuite() {

        // ── 1. Infrastructure ────────────────────────────────────────────────
        addComponent(PostgresComponent.create());

        // ── 2. CBS Mock (no real core banking needed) ────────────────────────
        MockDownstreamComponent cbsMock = BankingMockBuilder.forCBS(CBS_MOCK)
                .withGlobalLatency(25, TimeUnit.MILLISECONDS)
                .build();
        addComponent(cbsMock);

        // ── 3. Transaction History Service ───────────────────────────────────
        addComponent(TomcatServiceComponent.builder(HISTORY_SERVICE,
                        ServiceImages.TRANSACTION_HISTORY_SVC)
                .port(8083)
                .healthCheckPath("/actuator/health")
                .dependsOn(POSTGRES)
                .build());

        // ── 4. Account Service ───────────────────────────────────────────────
        addComponent(TomcatServiceComponent.builder(ACCOUNT_SERVICE,
                        ServiceImages.ACCOUNT_SERVICE)
                .port(8081)
                .healthCheckPath("/actuator/health")
                .dependsOn(POSTGRES)
                .build());

        // ── 5. Funds Transfer Service ────────────────────────────────────────
        // Needs CBS mock URL and history service URL — both resolved via Docker
        // network aliases after they are started
        addComponent(TomcatServiceComponent.builder(TRANSFER_SERVICE,
                        ServiceImages.FUNDS_TRANSFER_SERVICE)
                .port(8082)
                .healthCheckPath("/actuator/health")
                .dependsOn(POSTGRES, CBS_MOCK, HISTORY_SERVICE)
                // Docker alias-based URLs — resolved within the Docker network
                .env("CBS_BASE_URL",
                        "http://" + CBS_MOCK + ":8080/cbs/operations")
                .env("HISTORY_SERVICE_URL",
                        "http://" + HISTORY_SERVICE + ":8083")
                .build());

        // ── 6. Channel Service ───────────────────────────────────────────────
        addComponent(TomcatServiceComponent.builder(CHANNEL_SERVICE,
                        ServiceImages.CHANNEL_SERVICE)
                .port(8080)
                .healthCheckPath("/actuator/health")
                .dependsOn(ACCOUNT_SERVICE, TRANSFER_SERVICE, HISTORY_SERVICE)
                .env("ACCOUNT_SERVICE_URL",
                        "http://" + ACCOUNT_SERVICE + ":8081")
                .env("FUNDS_TRANSFER_SERVICE_URL",
                        "http://" + TRANSFER_SERVICE + ":8082")
                .env("TRANSACTION_HISTORY_SERVICE_URL",
                        "http://" + HISTORY_SERVICE + ":8083")
                .build());

        // ── Tests ────────────────────────────────────────────────────────────
        addTest(TestCaseDefinition.builder()
                .id("E2E-001").name("Create debit and credit accounts via account-service")
                .tags(List.of("smoke", "setup"))
                .abortOnFailure(true)   // All other tests depend on these accounts existing
                .testCase(this::testCreateAccounts)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("E2E-002").name("Account inquiry via channel-service returns account details")
                .tags(List.of("smoke", "account-inquiry"))
                .dependsOn(List.of("E2E-001"))
                .testCase(this::testAccountInquiryViaChannel)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("E2E-003").name("Balance check via channel-service returns correct balance")
                .tags(List.of("smoke", "balance"))
                .dependsOn(List.of("E2E-001"))
                .testCase(this::testBalanceCheckViaChannel)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("E2E-004").name("Successful funds transfer via channel → transfer → CBS")
                .tags(List.of("smoke", "funds-transfer", "happy-path"))
                .dependsOn(List.of("E2E-001"))
                .testCase(this::testSuccessfulFundsTransferViaChannel)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("E2E-005").name("Transaction appears in mini-statement after transfer")
                .tags(List.of("regression", "mini-statement", "end-to-end"))
                .dependsOn(List.of("E2E-004"))
                .testCase(this::testMiniStatementAfterTransfer)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("E2E-006").name("Funds transfer with insufficient funds returns 422")
                .tags(List.of("regression", "error-handling"))
                .dependsOn(List.of("E2E-001"))
                .testCase(this::testInsufficientFundsViaChannel)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("E2E-007").name("Repeated transfer with same idempotency key returns same txnRef")
                .tags(List.of("regression", "idempotency"))
                .dependsOn(List.of("E2E-004"))
                .testCase(this::testIdempotencyViaChannel)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("E2E-008").name("Get all accounts for customer via channel-service")
                .tags(List.of("regression", "customer"))
                .dependsOn(List.of("E2E-001"))
                .testCase(this::testGetCustomerAccounts)
                .build());
    }

    @Override
    public String getSuiteName() { return "end-to-end-suite"; }

    @Override
    public void beforeAll(TestContext ctx) throws Exception {
        ctx.getLogger().info("All services deployed. Channel service at: {}",
                ctx.getServiceUrl(CHANNEL_SERVICE));
    }

    @Override
    public void beforeEach(TestContext ctx, TestCaseDefinition def) {
        // Reset CBS stubs between tests
        ctx.getMockServer(CBS_MOCK).resetAll();
    }

    // ── Tests ─────────────────────────────────────────────────────────────────

    private TestResult testCreateAccounts(TestContext ctx) throws Exception {
        String accountBase = ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts";

        // Create debit account
        var debitResp = ctx.getHttpClient().post(accountBase,
                TestPayloads.createAccountRequest(DEBIT_ACCOUNT, "E2E Debit Customer",
                        "SAVINGS", "INR", new BigDecimal("100000.00"), "BR001", CUSTOMER_ID));
        assertThat(debitResp.code()).isEqualTo(201);

        // Create credit account
        var creditResp = ctx.getHttpClient().post(accountBase,
                TestPayloads.createAccountRequest(CREDIT_ACCOUNT, "E2E Credit Customer",
                        "SAVINGS", "INR", new BigDecimal("0.00"), "BR001", CUSTOMER_ID));
        assertThat(creditResp.code()).isEqualTo(201);

        ctx.recordMetadata("debitAccount", DEBIT_ACCOUNT);
        ctx.recordMetadata("creditAccount", CREDIT_ACCOUNT);
        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testAccountInquiryViaChannel(TestContext ctx) throws Exception {
        var response = ctx.getHttpClient().get(
                ctx.getServiceUrl(CHANNEL_SERVICE) + "/api/v1/accounts/" + DEBIT_ACCOUNT);

        assertThat(response.code()).isEqualTo(200);
        JsonNode body = response.bodyAsJson();
        assertThat(body.path("accountNumber").asText()).isEqualTo(DEBIT_ACCOUNT);
        assertThat(body.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(body.path("availableBalance").asDouble()).isEqualTo(100000.00);
        assertThat(body.path("currency").asText()).isEqualTo("INR");

        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testBalanceCheckViaChannel(TestContext ctx) throws Exception {
        var response = ctx.getHttpClient().get(
                ctx.getServiceUrl(CHANNEL_SERVICE)
                        + "/api/v1/accounts/" + DEBIT_ACCOUNT + "/balance");

        assertThat(response.code()).isEqualTo(200);
        JsonNode body = response.bodyAsJson();
        assertThat(body.path("accountNumber").asText()).isEqualTo(DEBIT_ACCOUNT);
        assertThat(body.path("availableBalance").asDouble()).isPositive();
        assertThat(body.path("asOfDateTime").asText()).isNotBlank();

        ctx.recordMetadata("balance", body.path("availableBalance").asText());
        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testSuccessfulFundsTransferViaChannel(TestContext ctx) throws Exception {
        String txnRef = "CBS-E2E-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();

        ctx.getMockServer(CBS_MOCK).stubFor(
                post(urlEqualTo("/cbs/operations/funds-transfer"))
                        .willReturn(okJson(CbsStubs.fundsTransferSuccess(txnRef))));

        String idempotencyKey = TestPayloads.randomKey();
        var response = ctx.getHttpClient().post(
                ctx.getServiceUrl(CHANNEL_SERVICE) + "/api/v1/funds-transfer",
                TestPayloads.fundsTransferRequest(
                        DEBIT_ACCOUNT, CREDIT_ACCOUNT,
                        new BigDecimal("25000.00"), "INR", idempotencyKey));

        assertThat(response.code()).isIn(200, 201);
        JsonNode body = response.bodyAsJson();
        assertThat(body.path("status").asText()).isEqualTo("SUCCESS");
        assertThat(body.path("txnReferenceNumber").asText()).isNotBlank();

        // Verify CBS was invoked
        ctx.getMockServer(CBS_MOCK).verify(1,
                postRequestedFor(urlEqualTo("/cbs/operations/funds-transfer")));

        ctx.recordMetadata("transferTxnRef", body.path("txnReferenceNumber").asText());
        ctx.recordMetadata("idempotencyKey", idempotencyKey);
        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testMiniStatementAfterTransfer(TestContext ctx) throws Exception {
        // Give a brief moment for history service to record the transaction
        Thread.sleep(500);

        var response = ctx.getHttpClient().get(
                ctx.getServiceUrl(CHANNEL_SERVICE)
                        + "/api/v1/accounts/" + DEBIT_ACCOUNT + "/mini-statement");

        assertThat(response.code()).isEqualTo(200);
        JsonNode body = response.bodyAsJson();
        assertThat(body.path("accountNumber").asText()).isEqualTo(DEBIT_ACCOUNT);
        assertThat(body.path("transactions").isArray()).isTrue();
        assertThat(body.path("transactions").size())
                .as("At least 1 transaction should appear in the mini statement after the transfer")
                .isGreaterThanOrEqualTo(1);

        ctx.recordMetadata("miniStatementTxnCount",
                String.valueOf(body.path("transactions").size()));
        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testInsufficientFundsViaChannel(TestContext ctx) throws Exception {
        ctx.getMockServer(CBS_MOCK).stubFor(
                post(urlEqualTo("/cbs/operations/funds-transfer"))
                        .willReturn(okJson(CbsStubs.fundsTransferInsufficientFunds())));

        var response = ctx.getHttpClient().post(
                ctx.getServiceUrl(CHANNEL_SERVICE) + "/api/v1/funds-transfer",
                TestPayloads.fundsTransferRequest(
                        DEBIT_ACCOUNT, CREDIT_ACCOUNT,
                        new BigDecimal("9999999.00"), "INR", TestPayloads.randomKey()));

        // Channel proxies the 422 from funds-transfer-service
        assertThat(response.code()).isEqualTo(422);

        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testIdempotencyViaChannel(TestContext ctx) throws Exception {
        // Reuse the idempotency key from E2E-004
        String idempotencyKey = ctx.getTestMetadata()
                .getOrDefault("idempotencyKey", TestPayloads.randomKey());

        String txnRef = "CBS-IDEM2-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        ctx.getMockServer(CBS_MOCK).stubFor(
                post(urlEqualTo("/cbs/operations/funds-transfer"))
                        .willReturn(okJson(CbsStubs.fundsTransferSuccess(txnRef))));

        var first = ctx.getHttpClient().post(
                ctx.getServiceUrl(CHANNEL_SERVICE) + "/api/v1/funds-transfer",
                TestPayloads.fundsTransferRequest(DEBIT_ACCOUNT, CREDIT_ACCOUNT,
                        new BigDecimal("5000.00"), "INR", idempotencyKey));

        var second = ctx.getHttpClient().post(
                ctx.getServiceUrl(CHANNEL_SERVICE) + "/api/v1/funds-transfer",
                TestPayloads.fundsTransferRequest(DEBIT_ACCOUNT, CREDIT_ACCOUNT,
                        new BigDecimal("5000.00"), "INR", idempotencyKey));

        String firstRef  = first.bodyAsJson().path("txnReferenceNumber").asText();
        String secondRef = second.bodyAsJson().path("txnReferenceNumber").asText();
        assertThat(secondRef)
                .as("Second call with same idempotency key must return same txnReferenceNumber")
                .isEqualTo(firstRef);

        // CBS should have been called only once across both requests
        ctx.getMockServer(CBS_MOCK).verify(1,
                postRequestedFor(urlEqualTo("/cbs/operations/funds-transfer")));

        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testGetCustomerAccounts(TestContext ctx) throws Exception {
        var response = ctx.getHttpClient().get(
                ctx.getServiceUrl(CHANNEL_SERVICE)
                        + "/api/v1/accounts/customer/" + CUSTOMER_ID);

        assertThat(response.code()).isEqualTo(200);
        JsonNode body = response.bodyAsJson();
        assertThat(body.isArray()).isTrue();
        assertThat(body.size())
                .as("Customer should have at least 2 accounts (debit + credit)")
                .isGreaterThanOrEqualTo(2);

        ctx.recordMetadata("customerAccountCount", String.valueOf(body.size()));
        return TestResult.builder().status(TestStatus.PASSED).build();
    }
}
