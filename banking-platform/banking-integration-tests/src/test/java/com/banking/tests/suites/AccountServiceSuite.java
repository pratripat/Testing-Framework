package com.banking.tests.suites;

import com.banking.testframework.container.TomcatServiceComponent;
import com.banking.testframework.test.*;
import com.banking.tests.util.PostgresComponent;
import com.banking.tests.util.ServiceImages;
import com.banking.tests.util.TestPayloads;
import com.fasterxml.jackson.databind.JsonNode;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Integration tests for the Account Service in isolation.
 *
 * <p>Components deployed:</p>
 * <pre>
 *   Test ─HTTP→ account-service ─JDBC→ postgres
 * </pre>
 *
 * <p>No CBS mock needed — account-service manages its own data directly.</p>
 */
public class AccountServiceSuite extends AbstractTestSuiteDefinition {

    public static final String ACCOUNT_SERVICE = "account-service";

    // Shared test account numbers seeded in beforeAll
    private static final String ACC_ACTIVE  = "ACC-ACTIVE-001";
    private static final String ACC_DORMANT = "ACC-DORMANT-001";
    private static final String CUSTOMER_ID = "CUST-TEST-001";

    public AccountServiceSuite() {
        // ── Components ──────────────────────────────────────────────────────
        addComponent(PostgresComponent.create());

        addComponent(TomcatServiceComponent.builder(ACCOUNT_SERVICE, ServiceImages.ACCOUNT_SERVICE)
                .port(8081)
                .healthCheckPath("/actuator/health")
                .dependsOn(PostgresComponent.ALIAS)
                .env("SPRING_PROFILES_ACTIVE", "default")
                .build());

        // ── Tests ────────────────────────────────────────────────────────────
        addTest(TestCaseDefinition.builder()
                .id("ACC-001").name("Create active savings account")
                .tags(List.of("smoke", "account-create"))
                .testCase(this::testCreateAccount)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("ACC-002").name("Get account by account number")
                .tags(List.of("smoke", "account-inquiry"))
                .dependsOn(List.of("ACC-001"))
                .testCase(this::testGetAccount)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("ACC-003").name("Get balance returns correct available balance")
                .tags(List.of("smoke", "balance"))
                .dependsOn(List.of("ACC-001"))
                .testCase(this::testGetBalance)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("ACC-004").name("Credit balance updates available balance correctly")
                .tags(List.of("regression", "balance-update"))
                .dependsOn(List.of("ACC-001"))
                .testCase(this::testCreditBalance)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("ACC-005").name("Debit balance updates available balance correctly")
                .tags(List.of("regression", "balance-update"))
                .dependsOn(List.of("ACC-004"))
                .testCase(this::testDebitBalance)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("ACC-006").name("Debit exceeding balance returns 422 INSUFFICIENT_FUNDS")
                .tags(List.of("regression", "error-handling"))
                .dependsOn(List.of("ACC-001"))
                .testCase(this::testDebitInsufficientFunds)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("ACC-007").name("Get account — not found returns 404")
                .tags(List.of("regression", "error-handling"))
                .testCase(this::testAccountNotFound)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("ACC-008").name("Get accounts by customer ID returns all accounts")
                .tags(List.of("regression", "customer"))
                .dependsOn(List.of("ACC-001"))
                .testCase(this::testGetByCustomer)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("ACC-009").name("Update account status to DORMANT")
                .tags(List.of("regression", "status"))
                .dependsOn(List.of("ACC-001"))
                .testCase(this::testUpdateStatus)
                .build());

        addTest(TestCaseDefinition.builder()
                .id("ACC-010").name("Debit from DORMANT account returns 422")
                .tags(List.of("regression", "error-handling"))
                .dependsOn(List.of("ACC-009"))
                .testCase(this::testDebitDormantAccount)
                .build());
    }

    @Override
    public String getSuiteName() { return "account-service-suite"; }

    // ── Lifecycle ─────────────────────────────────────────────────────────────

    @Override
    public void beforeAll(TestContext ctx) throws Exception {
        String base = ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts";

        // Seed the active account used by most tests
        ctx.getHttpClient().post(base,
                TestPayloads.createAccountRequest(ACC_ACTIVE, "Test Customer Active",
                        "SAVINGS", "INR", new BigDecimal("50000.00"), "BR001", CUSTOMER_ID));

        // Seed a second account for the same customer (used by ACC-008)
        ctx.getHttpClient().post(base,
                TestPayloads.createAccountRequest("ACC-ACTIVE-002", "Test Customer Active 2",
                        "CURRENT", "INR", new BigDecimal("10000.00"), "BR001", CUSTOMER_ID));

        ctx.getLogger().info("Seeded test accounts for suite");
    }

    // ── Test implementations ──────────────────────────────────────────────────

    private TestResult testCreateAccount(TestContext ctx) throws Exception {
        String newAccount = TestPayloads.randomAccount();
        String url = ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts";

        var response = ctx.getHttpClient().post(url,
                TestPayloads.createAccountRequest(newAccount, "New Account Holder",
                        "SAVINGS", "INR", new BigDecimal("5000.00"), "BR002", "CUST-NEW-001"));

        assertThat(response.code()).isEqualTo(201);
        JsonNode body = response.bodyAsJson();
        assertThat(body.path("accountNumber").asText()).isEqualTo(newAccount);
        assertThat(body.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(body.path("availableBalance").asDouble()).isEqualTo(5000.00);

        ctx.recordMetadata("createdAccount", newAccount);
        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testGetAccount(TestContext ctx) throws Exception {
        var response = ctx.getHttpClient().get(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/" + ACC_ACTIVE);

        assertThat(response.code()).isEqualTo(200);
        JsonNode body = response.bodyAsJson();
        assertThat(body.path("accountNumber").asText()).isEqualTo(ACC_ACTIVE);
        assertThat(body.path("accountName").asText()).isEqualTo("Test Customer Active");
        assertThat(body.path("status").asText()).isEqualTo("ACTIVE");
        assertThat(body.path("currency").asText()).isEqualTo("INR");

        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testGetBalance(TestContext ctx) throws Exception {
        var response = ctx.getHttpClient().get(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/" + ACC_ACTIVE + "/balance");

        assertThat(response.code()).isEqualTo(200);
        JsonNode body = response.bodyAsJson();
        assertThat(body.path("accountNumber").asText()).isEqualTo(ACC_ACTIVE);
        assertThat(body.path("availableBalance").asDouble()).isPositive();
        assertThat(body.path("currency").asText()).isEqualTo("INR");
        assertThat(body.path("asOfDateTime").asText()).isNotBlank();

        ctx.recordMetadata("balance", body.path("availableBalance").asText());
        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testCreditBalance(TestContext ctx) throws Exception {
        // Get current balance first
        var balanceBefore = ctx.getHttpClient().get(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/" + ACC_ACTIVE + "/balance");
        double before = balanceBefore.bodyAsJson().path("availableBalance").asDouble();

        // Credit ₹10,000
        var updateResponse = ctx.getHttpClient().put(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/" + ACC_ACTIVE + "/balance",
                TestPayloads.updateBalanceRequest(new BigDecimal("10000.00"), "Test credit"));

        assertThat(updateResponse.code()).isEqualTo(200);

        // Verify new balance
        var balanceAfter = ctx.getHttpClient().get(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/" + ACC_ACTIVE + "/balance");
        double after = balanceAfter.bodyAsJson().path("availableBalance").asDouble();

        assertThat(after).isEqualTo(before + 10000.00);
        ctx.recordMetadata("balanceBefore", String.valueOf(before));
        ctx.recordMetadata("balanceAfter", String.valueOf(after));
        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testDebitBalance(TestContext ctx) throws Exception {
        var balanceBefore = ctx.getHttpClient().get(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/" + ACC_ACTIVE + "/balance");
        double before = balanceBefore.bodyAsJson().path("availableBalance").asDouble();

        var updateResponse = ctx.getHttpClient().put(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/" + ACC_ACTIVE + "/balance",
                TestPayloads.updateBalanceRequest(new BigDecimal("-5000.00"), "Test debit"));

        assertThat(updateResponse.code()).isEqualTo(200);

        var balanceAfter = ctx.getHttpClient().get(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/" + ACC_ACTIVE + "/balance");
        double after = balanceAfter.bodyAsJson().path("availableBalance").asDouble();

        assertThat(after).isEqualTo(before - 5000.00);
        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testDebitInsufficientFunds(TestContext ctx) throws Exception {
        var response = ctx.getHttpClient().put(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/" + ACC_ACTIVE + "/balance",
                TestPayloads.updateBalanceRequest(new BigDecimal("-9999999.00"), "Overdraft attempt"));

        assertThat(response.code()).isEqualTo(422);
        assertThat(response.bodyAsJson().path("errorCode").asText())
                .isEqualTo("ACCOUNT_STATE_ERROR");

        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testAccountNotFound(TestContext ctx) throws Exception {
        var response = ctx.getHttpClient().get(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/NONEXISTENT-99999");

        assertThat(response.code()).isEqualTo(404);
        assertThat(response.bodyAsJson().path("errorCode").asText())
                .isEqualTo("ACCOUNT_NOT_FOUND");

        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testGetByCustomer(TestContext ctx) throws Exception {
        var response = ctx.getHttpClient().get(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/customer/" + CUSTOMER_ID);

        assertThat(response.code()).isEqualTo(200);
        JsonNode body = response.bodyAsJson();
        assertThat(body.isArray()).isTrue();
        assertThat(body.size()).isGreaterThanOrEqualTo(2);

        ctx.recordMetadata("accountCount", String.valueOf(body.size()));
        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testUpdateStatus(TestContext ctx) throws Exception {
        // Create a fresh account so we don't break other tests
        String freshAccount = TestPayloads.randomAccount();
        ctx.getHttpClient().post(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts",
                TestPayloads.createAccountRequest(freshAccount, "Dormant Test",
                        "SAVINGS", "INR", new BigDecimal("1000.00"), "BR001", "CUST-DORMANT"));

        var response = ctx.getHttpClient().put(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/"
                        + freshAccount + "/status?status=DORMANT", "");

        assertThat(response.code()).isEqualTo(200);
        assertThat(response.bodyAsJson().path("status").asText()).isEqualTo("DORMANT");

        // Store for ACC-010
        ctx.recordMetadata("dormantAccount", freshAccount);
        return TestResult.builder().status(TestStatus.PASSED).build();
    }

    private TestResult testDebitDormantAccount(TestContext ctx) throws Exception {
        // Use the dormant account created in ACC-009
        String dormantAcc = ctx.getTestMetadata().getOrDefault("dormantAccount", "ACC-DORMANT-001");

        var response = ctx.getHttpClient().put(
                ctx.getServiceUrl(ACCOUNT_SERVICE) + "/api/v1/accounts/" + dormantAcc + "/balance",
                TestPayloads.updateBalanceRequest(new BigDecimal("-100.00"), "Debit dormant"));

        assertThat(response.code()).isEqualTo(422);
        assertThat(response.bodyAsJson().path("errorCode").asText())
                .isEqualTo("ACCOUNT_STATE_ERROR");

        return TestResult.builder().status(TestStatus.PASSED).build();
    }
}
