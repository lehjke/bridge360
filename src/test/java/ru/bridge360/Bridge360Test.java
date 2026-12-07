package ru.bridge360;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.testcontainers.postgresql.PostgreSQLContainer;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

class Bridge360Test {
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    private ApiServer server;
    private String baseUrl;

    @BeforeAll
    static void startPostgres() {
        POSTGRES.start();
    }

    @AfterAll
    static void stopPostgres() {
        POSTGRES.stop();
    }

    @BeforeEach
    void start() throws Exception {
        startServer();
        clear();
    }

    @AfterEach
    void stop() {
        if (server != null) {
            server.close();
        }
    }

    private void startServer() throws Exception {
        Database database = new Database(POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
        server = new ApiServer(database, "127.0.0.1", 0);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.port() + "/api";
    }

    @Test
    void matchesCaseExamples() throws Exception {
        long v1 = vacancy(1, "Java-разработчик", " Java ", 3, 200000);
        long v2 = vacancy(2, "QA-инженер", "QA", 2, 150000);
        long k1 = candidate("Иван", "Java", 4, 180000);
        long k2 = candidate("Анна", "jAvA", 1, 190000);
        long k3 = candidate("Олег", "QA", 1, 230000);
        JsonNode java = get("/vacancies/" + v1 + "/matches", "recruiter", null, 200);
        assertThat(ids(java)).containsExactly(k1, k2, k3);
        assertThat(scores(java)).containsExactly(3, 2, 0);
        explanations(java);
        JsonNode qa = get("/vacancies/" + v2 + "/matches", "recruiter", null, 200);
        assertThat(ids(qa)).containsExactly(k1, k3, k2);
        assertThat(scores(qa)).containsExactly(1, 1, 0);
        explanations(qa);
    }

    @Test
    void isolatesCompaniesAndRestrictsOperations() throws Exception {
        assertThat(get("/companies", "company", 1, 200).size()).isEqualTo(1);
        assertThat(get("/companies", "recruiter", null, 200).size()).isEqualTo(2);
        get("/companies", "company", null, 400);
        get("/companies", "hacker", null, 403);
        get("/companies", "company", 999, 404);
        long v1 = vacancy(1, "Java", "Java", 0, 100000);
        long v2 = vacancy(2, "QA", "QA", 0, 100000);
        long k = candidate("Кандидат", "Java", 1, 90000);
        get("/vacancies/" + v2, "company", 1, 403);
        get("/candidates/" + k, "company", 1, 403);
        get("/vacancies/" + v1 + "/matches", "company", 1, 403);
        long a = propose(v1, k);
        get("/candidates/" + k, "company", 1, 200);
        get("/candidates/" + k, "company", 2, 403);
        get("/vacancies/" + v1 + "/applications", "company", 2, 403);
        get("/applications/" + a + "/history", "company", 2, 403);
        get("/applications/" + a + "/relocation-items", "company", 1, 403);
        decision(a, "recruiter", null, "accept", null, 403);
    }

    @Test
    void rejectsInvalidInputDuplicateProposalAndIllegalTransitionWithoutWrites() throws Exception {
        String validVacancy = """
                {"title":"Java","specialization":"Java","min_experience_years":0,"salary_budget_max":100000}
                """;
        post("/vacancies", "recruiter", null, validVacancy, 403);
        post("/vacancies", "company", 1, validVacancy.replace("{", "{\"company_id\":2,"), 400);
        post("/vacancies", "company", 1, validVacancy.replace("100000", "100000.5"), 400);
        post("/candidates", "recruiter", null, """
                {"name":"Иван","specialization":"Java","salary_expectation":90000}
                """, 400);
        post("/vacancies", "company", 1, "{\"title\":\" \",\"specialization\":\"Java\",\"min_experience_years\":0,\"salary_budget_max\":1}", 400);
        post("/vacancies", "company", 1, "{\"title\":\"Dev\",\"specialization\":\"Java\",\"min_experience_years\":-1,\"salary_budget_max\":1}", 400);
        post("/candidates", "recruiter", null, "{\"name\":\" \",\"specialization\":\"Java\",\"experience_years\":0,\"salary_expectation\":1}", 400);
        post("/candidates", "recruiter", null, "{\"name\":\"Candidate\",\"specialization\":\"Java\",\"experience_years\":0,\"salary_expectation\":0}", 400);
        post("/candidates", "company", 1, "{\"name\":\"Candidate\",\"specialization\":\"Java\",\"experience_years\":0,\"salary_expectation\":1}", 403);

        assertThat(get("/vacancies", "company", 1, 200).isEmpty()).isTrue();
        assertThat(get("/candidates", "recruiter", null, 200).isEmpty()).isTrue();
        long vacancy = vacancy(1, "Dev", "Java", 0, 100000);
        long candidate = candidate("Candidate", "Java", 1, 90000);
        long application = propose(vacancy, candidate);
        post("/vacancies/" + vacancy + "/applications", "recruiter", null, "{\"candidate_id\":99999}", 404);
        post("/vacancies/" + vacancy + "/applications", "recruiter", null, "{\"candidate_id\":" + candidate + "}", 409);
        decision(application, "company", 1, "reject", "　", 400);
        decision(application, "company", 1, "confirm_offer", null, 409);
        JsonNode history = get("/applications/" + application + "/history", "recruiter", null, 200);
        assertThat(history.size()).isEqualTo(1);
        assertThat(history.get(0).get("to_status").asText()).isEqualTo("proposed");
        assertThat(get("/applications/" + application + "/relocation-items", "recruiter", null, 200)).isEmpty();
    }

    @Test
    void completesLifecycleAndKeepsHistoryAfterClose() throws Exception {
        long v = vacancy(1, "Dev", "Java", 0, 100000);
        long k = candidate("Кандидат", "Java", 1, 90000);
        long rejected = propose(v, candidate("Отказ", "Java", 1, 90000));
        decision(rejected, "company", 1, "reject", "Не подходит по опыту", 200);
        JsonNode rejection = get("/applications/" + rejected + "/history", "recruiter", null, 200).get(1);
        assertThat(rejection.get("to_status").asText()).isEqualTo("rejected");
        assertThat(rejection.get("reason").asText()).isEqualTo("Не подходит по опыту");
        decision(rejected, "company", 1, "accept", null, 409);

        long a = propose(v, k);
        decision(a, "company", 1, "accept", null, 200);
        decision(a, "company", 1, "confirm_offer", null, 200);
        JsonNode items = get("/applications/" + a + "/relocation-items", "recruiter", null, 200);
        assertThat(items.size()).isEqualTo(4);
        assertThat(items.findValuesAsText("item_name")).containsExactlyInAnyOrder("Разрешение на работу", "Виза", "Жильё", "Первичное обустройство");
        decision(a, "company", 1, "confirm_offer", null, 409);
        long item = items.get(0).get("item_id").asLong();
        put("/applications/" + a + "/relocation-items/" + item, "recruiter", null, "{\"completed\":true}", 200);
        put("/applications/" + a + "/relocation-items/" + item, "recruiter", null, "{\"completed\":true}", 200);
        put("/applications/" + a + "/relocation-items/" + item, "company", 1, "{\"completed\":true}", 403);
        decision(a, "recruiter", null, "start", null, 200);
        JsonNode history = get("/applications/" + a + "/history", "company", 1, 200);
        assertThat(history.size()).isEqualTo(4);
        JsonNode start = history.get(3);
        assertThat(start.get("role").asText()).isEqualTo("recruiter");
        assertThat(start.get("from_status").asText()).isEqualTo("offer_confirmed");
        assertThat(start.get("to_status").asText()).isEqualTo("started");
        assertThat(Instant.parse(start.get("occurred_at").asText()))
                .isAfterOrEqualTo(Instant.parse(history.get(2).get("occurred_at").asText()));
        post("/vacancies/" + v + "/close", "recruiter", null, "{}", 400);
        post("/vacancies/" + v + "/close", "recruiter", null, null, 200);
        post("/vacancies/" + v + "/close", "recruiter", null, null, 409);
        post("/vacancies/" + v + "/applications", "recruiter", null, "{\"candidate_id\":1}", 409);
        put("/applications/" + a + "/relocation-items/" + item, "recruiter", null, "{\"completed\":true}", 200);
        assertThat(get("/applications/" + a + "/relocation-items", "recruiter", null, 200).size()).isEqualTo(4);
        assertThat(get("/applications/" + rejected + "/history", "company", 1, 200).size()).isEqualTo(2);
    }

    @Test
    void supportsTwoStartsButRequiresOneBeforeClosingAndSummarizesScopedTotals() throws Exception {
        long v1 = vacancy(1, "Dev", "Java", 0, 100000);
        vacancy(2, "QA", "QA", 0, 100000);
        long a1 = prepare(v1, "One");
        long a2 = prepare(v1, "Two");
        post("/vacancies/" + v1 + "/close", "recruiter", null, null, 409);
        decision(a1, "company", 1, "confirm_offer", null, 200);
        decision(a2, "company", 1, "confirm_offer", null, 200);
        decision(a1, "recruiter", null, "start", null, 200);
        decision(a2, "recruiter", null, "start", null, 200);
        JsonNode summary = get("/analytics", "recruiter", null, 200);
        assertThat(summary.at("/vacancies_by_status/open").asLong()).isEqualTo(2);
        assertThat(summary.at("/applications_by_status/started").asLong()).isEqualTo(2);
        assertThat(get("/analytics", "company", 1, 200).get("by_vacancy").size()).isEqualTo(1);
        assertThat(get("/analytics", "company", 2, 200).at("/applications_by_status/started").asLong()).isZero();
        post("/vacancies/" + v1 + "/close", "recruiter", null, null, 200);
    }

    @Test
    void serializesConcurrentConfirmationAndKeepsDataAfterRestart() throws Exception {
        long v = vacancy(1, "Dev", "Java", 0, 100000);
        long a = prepare(v, "Concurrent");
        CompletableFuture<HttpResponse<String>> first = asyncConfirm(a);
        CompletableFuture<HttpResponse<String>> second = asyncConfirm(a);
        assertThat(List.of(first.get(10, TimeUnit.SECONDS).statusCode(), second.get(10, TimeUnit.SECONDS).statusCode()))
                .containsExactlyInAnyOrder(200, 409);
        assertThat(get("/applications/" + a + "/history", "recruiter", null, 200).size()).isEqualTo(3);
        server.close();
        startServer();
        assertThat(get("/applications/" + a, "recruiter", null, 200).get("status").asText()).isEqualTo("offer_confirmed");
        assertThat(get("/applications/" + a + "/relocation-items", "recruiter", null, 200).size()).isEqualTo(4);
    }

    @Test
    void rollsBackOfferStatusAndPartialChecklistOnDatabaseError() throws Exception {
        long vacancy = vacancy(1, "Java", "Java", 0, 100000);
        long application = prepare(vacancy, "Иван");
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("""
                    ALTER TABLE relocation_items ADD CONSTRAINT test_checklist_failure CHECK (item_name <> 'Виза')
                    """);
            try {
                decision(application, "company", 1, "confirm_offer", null, 500);
            } finally {
                statement.execute("ALTER TABLE relocation_items DROP CONSTRAINT test_checklist_failure");
            }
        }
        String path = "/applications/" + application;
        assertThat(get(path, "company", 1, 200).get("status").asText()).isEqualTo("accepted");
        assertThat(get(path + "/history", "company", 1, 200).size()).isEqualTo(2);
        assertThat(get(path + "/relocation-items", "recruiter", null, 200).isEmpty()).isTrue();

        decision(application, "company", 1, "confirm_offer", null, 200);
        assertThat(get(path + "/relocation-items", "recruiter", null, 200).size()).isEqualTo(4);
    }

    private long vacancy(int company, String title, String spec, int years, int budget) throws Exception {
        JsonNode r = post("/vacancies", "company", company, "{\"title\":\"" + title + "\",\"specialization\":\"" + spec + "\",\"min_experience_years\":" + years + ",\"salary_budget_max\":" + budget + "}", 201);
        assertThat(r.get("status").asText()).isEqualTo("open");
        return r.get("vacancy_id").asLong();
    }

    private long candidate(String name, String spec, int years, int salary) throws Exception {
        JsonNode r = post("/candidates", "recruiter", null, "{\"name\":\"" + name + "\",\"specialization\":\"" + spec + "\",\"experience_years\":" + years + ",\"salary_expectation\":" + salary + "}", 201);
        return r.get("candidate_id").asLong();
    }

    private long propose(long v, long c) throws Exception {
        JsonNode r = post("/vacancies/" + v + "/applications", "recruiter", null, "{\"candidate_id\":" + c + "}", 201);
        assertThat(r.get("status").asText()).isEqualTo("proposed");
        return r.get("application_id").asLong();
    }

    private long prepare(long v, String name) throws Exception {
        long a = propose(v, candidate(name, "Java", 1, 90000));
        decision(a, "company", 1, "accept", null, 200);
        return a;
    }

    private void decision(long a, String role, Integer company, String action, String reason, int expected) throws Exception {
        post("/applications/" + a + "/decisions", role, company,
                "{\"action\":\"" + action + "\"" + (reason == null ? "" : ",\"reason\":\"" + reason + "\"") + "}", expected);
    }

    private CompletableFuture<HttpResponse<String>> asyncConfirm(long a) {
        HttpRequest.Builder request = request("/applications/" + a + "/decisions", "company", 1);
        return HTTP.sendAsync(request.header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"confirm_offer\"}"))
                .build(), HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode get(String path, String role, Integer company, int status) throws Exception {
        return send("GET", path, role, company, null, status);
    }

    private JsonNode post(String path, String role, Integer company, String body, int status) throws Exception {
        return send("POST", path, role, company, body, status);
    }

    private JsonNode put(String path, String role, Integer company, String body, int status) throws Exception {
        return send("PUT", path, role, company, body, status);
    }

    private JsonNode send(String method, String path, String role, Integer company, String body, int expected) throws Exception {
        HttpRequest.Builder request = request(path, role, company);
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        HttpRequest.BodyPublisher payload = body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body);
        HttpResponse<String> response = HTTP.send(request.method(method, payload).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s: %s", method, path, response.body()).isEqualTo(expected);
        JsonNode result = JSON.readTree(response.body());
        if (expected >= 400) {
            assertThat(result.get("error").asText()).isNotBlank();
        }
        return result;
    }

    private HttpRequest.Builder request(String path, String role, Integer company) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(10)).header("X-Role", role);
        if (company != null) {
            request.header("X-Company-Id", company.toString());
        }
        return request;
    }

    private static List<Long> ids(JsonNode rows) {
        List<Long> result = new ArrayList<>();
        rows.forEach(row -> result.add(row.get("candidate_id").asLong()));
        return result;
    }

    private static List<Integer> scores(JsonNode rows) {
        List<Integer> result = new ArrayList<>();
        rows.forEach(row -> result.add(row.get("score").asInt()));
        return result;
    }

    private static void explanations(JsonNode rows) {
        for (JsonNode row : rows) {
            assertThat(row.get("criteria").size()).isEqualTo(3);
            for (JsonNode criterion : row.get("criteria")) {
                assertThat(criterion.get("points").asInt()).isBetween(0, 1);
                assertThat(criterion.get("explanation").asText()).isNotBlank();
            }
        }
    }

    private void clear() throws Exception {
        try (Connection connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             Statement statement = connection.createStatement()) {
            statement.execute("TRUNCATE relocation_items, application_history, applications, vacancies, candidates RESTART IDENTITY");
        }
    }
}
