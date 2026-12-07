package ru.bridge360;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Base64;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("local")
class Bridge360Test {
    private static final String RECRUITER = "recruiter:recruiter-local";
    private static final String CLIENT_A = "client-a:client-a-local";
    private static final String CLIENT_B = "client-b:client-b-local";
    private static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    private int port;

    @Autowired
    private JdbcClient jdbc;

    private final HttpClient http = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        POSTGRES.start();
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
    }

    @BeforeEach
    void resetBusinessData() {
        jdbc.sql("TRUNCATE relocation_items, application_history, applications, vacancies, candidates RESTART IDENTITY")
                .update();
    }

    @Test
    void isolatesVacanciesCandidatesAndAnalyticsByCompany() throws Exception {
        get("/companies", null, 401);
        get("/companies", "client-a:wrong", 401);
        assertThat(get("/companies", CLIENT_A, 200).size()).isEqualTo(1);

        long vacancyA = createVacancy(CLIENT_A);
        long vacancyB = createVacancy(CLIENT_B);
        long nominated = createCandidate("A", "Java Backend", 48, 180_000);
        createCandidate("B", "Java Backend", 48, 180_000);

        get("/vacancies/" + vacancyB, CLIENT_A, 404);
        get("/vacancies/" + vacancyA + "/applications", CLIENT_B, 404);
        get("/vacancies/" + vacancyA + "/matches", CLIENT_A, 403);
        assertThat(get("/vacancies", CLIENT_A, 200).size()).isEqualTo(1);
        assertThat(get("/candidates", CLIENT_A, 200).isEmpty()).isTrue();
        get("/candidates/" + nominated, CLIENT_A, 404);
        long id = submit(vacancyA, nominated);
        assertThat(get("/candidates", CLIENT_A, 200).get(0).get("id").asLong()).isEqualTo(nominated);
        get("/candidates/" + nominated, CLIENT_A, 200);
        get("/candidates/" + nominated, CLIENT_B, 404);
        get("/applications/" + id + "/history", CLIENT_B, 404);
        get("/applications/" + id + "/relocation-items", CLIENT_B, 404);
        decide(id, CLIENT_B, "APPROVE", 404);

        JsonNode clientAnalytics = get("/analytics", CLIENT_B, 200);
        assertThat(clientAnalytics.at("/vacanciesByStatus/OPEN").asLong()).isEqualTo(1);
        assertThat(clientAnalytics.at("/applicationsByStatus/SUBMITTED").asLong()).isZero();
        assertThat(clientAnalytics.at("/byVacancy/0/vacancyId").asLong()).isEqualTo(vacancyB);
        assertThat(get("/analytics", RECRUITER, 200).at("/vacanciesByStatus/OPEN").asLong()).isEqualTo(2);
    }

    @Test
    void validatesCatalogInputBeforeWriting() throws Exception {
        String valid = candidateBody("Человек", "Java", 0, 100_000);
        post("/candidates", CLIENT_A, valid, 403);
        post("/candidates", RECRUITER, "{\"fullName\":\"A\",\"specialization\":\"Java\",\"salaryExpectationRub\":1}", 400);
        post("/candidates", RECRUITER, valid.replace("\"Java\"", "\"" + "a".repeat(121) + "\""), 400);
        post("/candidates", RECRUITER, valid.replace("100000", "100000.5"), 400);
        post("/candidates", RECRUITER, valid.replace("100000", "\"100000\""), 400);
        post("/candidates", RECRUITER, valid.replace("\"Java\"", "\"   \""), 400);
        post("/vacancies", RECRUITER, vacancyBody(999, 100_000, 180_000), 404);
        post("/vacancies", RECRUITER, vacancyBody(companyId(CLIENT_A), 230_000, 200_000), 400);
        assertThat(get("/vacancies", RECRUITER, 200).isEmpty()).isTrue();
        assertThat(get("/candidates", RECRUITER, 200).isEmpty()).isTrue();
        HttpRequest form = request("/candidates", RECRUITER).header("Content-Type", "text/plain")
                .POST(HttpRequest.BodyPublishers.ofString(valid)).build();
        assertThat(http.send(form, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(415);
    }

    @Test
    void ranksWithStableTiesAndExplainsCriteria() throws Exception {
        long vacancyId = createVacancy(CLIENT_A);
        long first = createCandidate("Первый", " java  BACKEND ", 24, 200_000);
        long second = createCandidate("Второй", "Java Backend", 24, 100_000);
        long third = createCandidate("Третий", "Java Backend", 23, 205_000);
        long fourth = createCandidate("Четвёртый", "Java QA", 24, 201_000);

        JsonNode result = get("/vacancies/" + vacancyId + "/matches", RECRUITER, 200);
        assertThat(result.size()).isEqualTo(4);
        assertThat(result.valueStream().map(n -> n.get("candidateId").asLong()).toList())
                .containsExactly(first, second, third, fourth);
        assertThat(result.valueStream().map(n -> n.get("score").asInt()).toList()).containsExactly(100, 100, 50, 30);
        assertThat(result.at("/2/criteria/1/awardedPoints").asInt()).isZero();
        assertThat(result.at("/2/criteria/1/target").asString()).isEqualTo("24 мес.");
        assertThat(result.at("/2/criteria/2/matched").asBoolean()).isFalse();
        assertThat(result.at("/2/criteria/2/detail").asString()).isNotBlank();
    }

    @Test
    void recordsHiringFromSubmissionToClosingAndCancelsRemainingApplications() throws Exception {
        long vacancy = createVacancy(CLIENT_A);
        long candidate = createCandidate("Основной кандидат", "Java Backend", 40, 170_000);
        long id = submit(vacancy, candidate);
        long alternate = submit(vacancy, createCandidate("Другой кандидат", "Java Backend", 42, 170_000));
        String applications = "/vacancies/" + vacancy + "/applications";
        String close = "/vacancies/" + vacancy + "/close";
        String checklist = "/applications/" + id + "/relocation-items";
        post(applications, RECRUITER, "{\"candidateId\":" + candidate + "}", 409);
        post(close, RECRUITER, "{}", 409);
        decide(id, RECRUITER, "APPROVE", 403);
        decide(id, RECRUITER, "SEND_OFFER", 409);
        assertThat(get(checklist, CLIENT_A, 200).isEmpty()).isTrue();

        JsonNode approved = post("/applications/" + id + "/decisions", CLIENT_A,
                "{\"action\":\"APPROVE\",\"comment\":\"Согласовано\"}", 200);
        assertThat(approved.get("status").asString()).isEqualTo("APPROVED");
        decide(id, RECRUITER, "SEND_OFFER", 200);
        decide(id, RECRUITER, "CONFIRM_OFFER", 200);
        decide(id, RECRUITER, "CONFIRM_OFFER", 409);

        String today = LocalDate.now(ZoneId.of("Europe/Moscow")).toString();
        String start = "{\"action\":\"START_WORK\",\"workStartedOn\":\"" + today + "\"}";
        post("/applications/" + id + "/decisions", RECRUITER, start, 409);
        JsonNode items = get(checklist, CLIENT_A, 200);
        assertThat(items.size()).isEqualTo(4);
        String firstItem = checklist + "/" + items.get(0).get("code").asString();
        send("PUT", firstItem, CLIENT_A, "{\"completed\":true}", 403);
        send("PUT", checklist + "/UNKNOWN", RECRUITER, "{\"completed\":true}", 404);

        JsonNode firstCompletion = send("PUT", firstItem, RECRUITER, "{\"completed\":true}", 200);
        assertThat(firstCompletion.get("completedBy").asString()).isEqualTo("recruiter");
        assertThat(send("PUT", firstItem, RECRUITER, "{\"completed\":true}", 200))
                .isEqualTo(firstCompletion);
        send("PUT", firstItem, RECRUITER, "{\"completed\":false}", 200);
        assertThat(get(checklist, CLIENT_A, 200).at("/0/completedAt").isNull()).isTrue();
        for (JsonNode item : items) {
            send("PUT", checklist + "/" + item.get("code").asString(), RECRUITER, "{\"completed\":true}", 200);
        }
        JsonNode hired = post("/applications/" + id + "/decisions", RECRUITER, start, 200);
        assertThat(hired.get("status").asString()).isEqualTo("WORK_STARTED");
        assertThat(hired.get("workStartedOn").asString()).isEqualTo(today);
        assertThat(get("/vacancies/" + vacancy, CLIENT_A, 200).get("status").asString()).isEqualTo("FILLED");
        send("PUT", firstItem, RECRUITER, "{\"completed\":false}", 409);
        post(close, CLIENT_A, "{}", 403);
        send("POST", close, RECRUITER, null, 415);
        post(close, RECRUITER, "{}", 204);
        post(close, RECRUITER, "{}", 204);
        assertThat(get("/applications/" + alternate, CLIENT_A, 200).get("status").asString())
                .isEqualTo("VACANCY_CLOSED");
        post(applications, RECRUITER, "{\"candidateId\":" + candidate + "}", 409);

        JsonNode history = get("/applications/" + id + "/history", CLIENT_A, 200);
        assertThat(history.valueStream().map(node -> node.get("action").asString()).toList())
                .containsExactly("SUBMIT", "APPROVE", "SEND_OFFER", "CONFIRM_OFFER", "START_WORK");
        assertThat(history.at("/1/actor").asString()).isEqualTo("client-a");
        assertThat(history.at("/1/comment").asString()).isEqualTo("Согласовано");
        JsonNode alternateHistory = get("/applications/" + alternate + "/history", CLIENT_A, 200);
        assertThat(alternateHistory.at("/1/action").asString()).isEqualTo("CLOSE_VACANCY");
        assertThat(alternateHistory.at("/1/fromStatus").asString()).isEqualTo("SUBMITTED");

        JsonNode analytics = get("/analytics", CLIENT_A, 200);
        assertThat(analytics.at("/vacanciesByStatus/CLOSED").asLong()).isEqualTo(1);
        assertThat(analytics.at("/applicationsByStatus/WORK_STARTED").asLong()).isEqualTo(1);
        assertThat(analytics.at("/applicationsByStatus/VACANCY_CLOSED").asLong()).isEqualTo(1);
        assertThat(analytics.at("/byVacancy/0/applicationsByStatus/SUBMITTED").asLong()).isZero();
    }

    @Test
    void endsRejectedApplicationsAndValidatesWorkDate() throws Exception {
        long vacancy = createVacancy(CLIENT_A);
        long rejected = submit(vacancy, createCandidate("Отказ", "Java", 24, 180_000));
        assertThat(decide(rejected, CLIENT_A, "REJECT", 200).get("status").asString()).isEqualTo("REJECTED");
        decide(rejected, CLIENT_A, "APPROVE", 409);
        decide(rejected, RECRUITER, "WITHDRAW", 409);

        long id = sendOffer(vacancy, "Оффер");
        post("/applications/" + id + "/decisions", RECRUITER,
                "{\"action\":\"CONFIRM_OFFER\",\"workStartedOn\":\"2025-01-01\"}", 400);
        decide(id, RECRUITER, "CONFIRM_OFFER", 200);
        decide(id, RECRUITER, "START_WORK", 400);
        post("/applications/" + id + "/decisions", RECRUITER, "{\"action\":4}", 400);
        String tomorrow = LocalDate.now(ZoneId.of("Europe/Moscow")).plusDays(1).toString();
        post("/applications/" + id + "/decisions", RECRUITER,
                "{\"action\":\"START_WORK\",\"workStartedOn\":\"" + tomorrow + "\"}", 400);
        assertThat(get("/applications/" + id + "/history", CLIENT_A, 200).size()).isEqualTo(4);
    }

    @Test
    void serializesCompetingOffersAndAllowsReplacementAfterWithdrawal() throws Exception {
        long vacancy = createVacancy(CLIENT_A);
        long first = sendOffer(vacancy, "Оффер 1");
        long second = sendOffer(vacancy, "Оффер 2");
        CompletableFuture<HttpResponse<String>> firstResponse = confirmAsync(first);
        CompletableFuture<HttpResponse<String>> secondResponse = confirmAsync(second);
        int firstStatus = firstResponse.get(15, TimeUnit.SECONDS).statusCode();
        int secondStatus = secondResponse.get(15, TimeUnit.SECONDS).statusCode();
        assertThat(new int[]{firstStatus, secondStatus}).containsExactlyInAnyOrder(200, 409);

        long winner = firstStatus == 200 ? first : second;
        long other = firstStatus == 200 ? second : first;
        assertThat(get("/applications/" + winner + "/relocation-items", CLIENT_A, 200).size()).isEqualTo(4);
        assertThat(get("/applications/" + other + "/relocation-items", CLIENT_A, 200).isEmpty()).isTrue();
        assertThat(get("/applications/" + other + "/history", CLIENT_A, 200).size()).isEqualTo(3);
        decide(winner, RECRUITER, "WITHDRAW", 200);
        decide(other, RECRUITER, "CONFIRM_OFFER", 200);
    }

    private CompletableFuture<HttpResponse<String>> confirmAsync(long id) {
        HttpRequest request = request("/applications/" + id + "/decisions", RECRUITER)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("{\"action\":\"CONFIRM_OFFER\"}")).build();
        return http.sendAsync(request, HttpResponse.BodyHandlers.ofString());
    }

    private long createVacancy(String client) throws Exception {
        return post("/vacancies", RECRUITER, vacancyBody(companyId(client), 150_000, 200_000), 201)
                .get("id").asLong();
    }

    private static String vacancyBody(long companyId, int salaryMin, int salaryMax) {
        return """
                {"companyId":%d,"title":"Разработчик","specialization":"Java Backend","minExperienceMonths":24,
                 "salaryMinRub":%d,"salaryMaxRub":%d}
                """.formatted(companyId, salaryMin, salaryMax);
    }

    private long companyId(String client) throws Exception {
        return get("/companies", client, 200).get(0).get("id").asLong();
    }

    private long createCandidate(String name, String specialization, int experience, int salary) throws Exception {
        return post("/candidates", RECRUITER, candidateBody(name, specialization, experience, salary), 201)
                .get("id").asLong();
    }

    private static String candidateBody(String name, String specialization, int experience, int salary) {
        return """
                {"fullName":"%s","specialization":"%s","experienceMonths":%d,"salaryExpectationRub":%d}
                """.formatted(name, specialization, experience, salary);
    }

    private long submit(long vacancy, long candidate) throws Exception {
        return post("/vacancies/" + vacancy + "/applications", RECRUITER, "{\"candidateId\":" + candidate + "}", 201)
                .get("id").asLong();
    }

    private JsonNode decide(long id, String credentials, String action, int status) throws Exception {
        return post("/applications/" + id + "/decisions", credentials, "{\"action\":\"" + action + "\"}", status);
    }

    private long sendOffer(long vacancy, String name) throws Exception {
        long id = submit(vacancy, createCandidate(name, "Java Backend", 24, 180_000));
        decide(id, CLIENT_A, "APPROVE", 200);
        decide(id, RECRUITER, "SEND_OFFER", 200);
        return id;
    }

    private JsonNode get(String path, String credentials, int status) throws Exception {
        return send("GET", path, credentials, null, status);
    }

    private JsonNode post(String path, String credentials, String body, int status) throws Exception {
        return send("POST", path, credentials, body, status);
    }

    private JsonNode send(String method, String path, String credentials, String body, int status) throws Exception {
        HttpRequest.Builder request = request(path, credentials);
        if (body != null) {
            request.header("Content-Type", "application/json");
        }
        HttpResponse<String> response = http.send(request.method(method, body == null
                ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(body)).build(),
                HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).as("%s %s => %s", method, path, response.body()).isEqualTo(status);
        return response.body().isEmpty() ? null : JSON.readTree(response.body());
    }

    private HttpRequest.Builder request(String path, String credentials) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api" + path))
                .timeout(Duration.ofSeconds(10)).header("Accept", "application/json");
        if (credentials != null) {
            request.header("Authorization", "Basic " + Base64.getEncoder()
                    .encodeToString(credentials.getBytes(StandardCharsets.UTF_8)));
        }
        return request;
    }
}
