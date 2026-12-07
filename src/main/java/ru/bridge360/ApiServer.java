package ru.bridge360;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ApiServer implements AutoCloseable {
    private static final System.Logger LOG = System.getLogger(ApiServer.class.getName());
    private static final String ID_PATH = "/([^/]+)";
    private static final int MAX_BODY_BYTES = 32_768;
    private static final ObjectMapper JSON = JsonMapper.builder()
            .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
            .disable(MapperFeature.ALLOW_COERCION_OF_SCALARS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .build();

    private final Database database;
    private final InetSocketAddress address;
    private final List<Route> routes;
    private HttpServer server;
    private ExecutorService executor;

    ApiServer(Database database, String host, int port) {
        this.database = database;
        this.address = new InetSocketAddress(host, port);
        Catalog catalog = new Catalog(database);
        HiringService hiring = new HiringService(database);
        Analytics analytics = new Analytics(database);
        String vacancy = "/vacancies" + ID_PATH;
        String candidate = "/candidates" + ID_PATH;
        String application = "/applications" + ID_PATH;
        String checklist = application + "/relocation-items";
        this.routes = List.of(
                route("GET", "/companies", 200, (request, actor, match) -> catalog.companies(actor)),
                route("GET", "/vacancies", 200, (request, actor, match) -> catalog.vacancies(actor)),
                route("POST", "/vacancies", 201, (request, actor, match) ->
                        catalog.createVacancy(actor, body(request, Catalog.CreateVacancy.class))),
                route("GET", vacancy, 200, (request, actor, match) -> catalog.vacancy(id(match, 1), actor)),
                route("GET", vacancy + "/matches", 200, (request, actor, match) -> catalog.matches(id(match, 1), actor)),
                route("GET", "/candidates", 200, (request, actor, match) -> catalog.candidates(actor)),
                route("POST", "/candidates", 201, (request, actor, match) ->
                        catalog.createCandidate(actor, body(request, Catalog.CreateCandidate.class))),
                route("GET", candidate, 200, (request, actor, match) -> catalog.candidate(id(match, 1), actor)),
                route("GET", vacancy + "/applications", 200,
                        (request, actor, match) -> hiring.applications(id(match, 1), actor)),
                route("POST", vacancy + "/applications", 201, (request, actor, match) ->
                        hiring.propose(id(match, 1), actor, body(request, HiringService.Proposal.class))),
                route("GET", application, 200, (request, actor, match) -> hiring.application(id(match, 1), actor)),
                route("POST", application + "/decisions", 200, (request, actor, match) ->
                        hiring.decide(id(match, 1), actor, body(request, HiringService.Decision.class))),
                route("GET", application + "/history", 200, (request, actor, match) -> hiring.history(id(match, 1), actor)),
                route("GET", checklist, 200, (request, actor, match) -> hiring.relocationItems(id(match, 1), actor)),
                route("PUT", checklist + ID_PATH, 200, (request, actor, match) ->
                        hiring.completeItem(id(match, 1), id(match, 2), actor, body(request, HiringService.Completion.class))),
                route("POST", vacancy + "/close", 200, (request, actor, match) -> {
                    requireEmptyBody(request);
                    return hiring.close(id(match, 1), actor);
                }),
                route("GET", "/analytics", 200, (request, actor, match) -> analytics.summary(actor))
        );
    }

    void start() throws IOException {
        database.initialize();
        server = HttpServer.create(address, 32);
        executor = Executors.newFixedThreadPool(8);
        server.setExecutor(executor);
        server.createContext("/", this::handle);
        server.start();
    }

    int port() {
        return server.getAddress().getPort();
    }

    @Override
    public void close() {
        if (server != null) {
            server.stop(0);
            executor.shutdownNow();
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            Response response;
            try {
                response = dispatch(exchange);
            } catch (ApiException e) {
                response = new Response(e.status(), new ErrorBody(e.getMessage()));
            } catch (RuntimeException e) {
                LOG.log(System.Logger.Level.ERROR, "Ошибка обработки запроса", e);
                response = new Response(500, new ErrorBody("Внутренняя ошибка сервиса"));
            }

            byte[] body = JSON.writeValueAsBytes(response.body());
            exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
            exchange.getResponseHeaders().set("Cache-Control", "no-store");
            exchange.sendResponseHeaders(response.status(), "HEAD".equals(exchange.getRequestMethod()) ? -1 : body.length);
            if (!"HEAD".equals(exchange.getRequestMethod())) {
                exchange.getResponseBody().write(body);
            }
        }
    }

    private Response dispatch(HttpExchange request) {
        String path = request.getRequestURI().getPath();
        List<String> methods = new ArrayList<>();
        for (Route route : routes) {
            Matcher match = route.path().matcher(path);
            if (match.matches()) {
                if (route.method().equals(request.getRequestMethod())) {
                    Object result = route.handler().handle(request, actor(request), match);
                    return new Response(route.status(), result);
                }
                methods.add(route.method());
            }
        }
        if (!methods.isEmpty()) {
            request.getResponseHeaders().set("Allow", String.join(", ", methods));
            throw new ApiException(405, "Метод не поддерживается");
        }
        throw ApiException.notFound("Маршрут не найден");
    }

    private Actor actor(HttpExchange request) {
        String role = request.getRequestHeaders().getFirst("X-Role");
        if ("recruiter".equals(role)) {
            return new Actor(Actor.Role.RECRUITER, null);
        }
        if (!"company".equals(role)) {
            throw ApiException.forbidden("Укажите X-Role: recruiter или company");
        }

        long companyId = positiveId(request.getRequestHeaders().getFirst("X-Company-Id"), "X-Company-Id");
        boolean companyExists = database.read(connection -> Database.one(connection,
                "SELECT id FROM companies WHERE id = ?", row -> row.getLong(1), companyId).isPresent());
        if (!companyExists) {
            throw ApiException.notFound("Компания не найдена");
        }
        return new Actor(Actor.Role.COMPANY, companyId);
    }

    private static void requireEmptyBody(HttpExchange request) {
        try {
            if (request.getRequestBody().read() != -1) {
                throw ApiException.badRequest("Для закрытия вакансии тело запроса должно быть пустым");
            }
        } catch (IOException e) {
            throw ApiException.badRequest("Не удалось прочитать тело запроса");
        }
    }

    private static <T> T body(HttpExchange request, Class<T> target) {
        String contentType = request.getRequestHeaders().getFirst("Content-Type");
        if (contentType == null || !contentType.split(";", 2)[0].strip().equalsIgnoreCase("application/json")) {
            throw ApiException.badRequest("Укажите Content-Type: application/json");
        }
        try {
            byte[] bytes = request.getRequestBody().readNBytes(MAX_BODY_BYTES + 1);
            if (bytes.length > MAX_BODY_BYTES) {
                throw ApiException.badRequest("Слишком большой запрос");
            }
            T input = JSON.readValue(bytes, target);
            if (input == null) {
                throw ApiException.badRequest("Ожидается объект JSON");
            }
            return input;
        } catch (IOException e) {
            throw ApiException.badRequest("Некорректный JSON или тип поля");
        }
    }

    private static long id(MatchResult match, int group) {
        return positiveId(match.group(group), "ID в пути");
    }

    private static long positiveId(String value, String field) {
        if (value != null && value.matches("[0-9]+")) {
            try {
                long id = Long.parseLong(value);
                if (id > 0) {
                    return id;
                }
            } catch (NumberFormatException ignored) {
                // Out-of-range values are invalid IDs.
            }
        }
        throw ApiException.badRequest("Укажите положительный " + field);
    }

    private static Route route(String method, String path, int status, Handler handler) {
        return new Route(method, Pattern.compile("/api" + path), status, handler);
    }

    private record Route(String method, Pattern path, int status, Handler handler) {}
    private record Response(int status, Object body) {}
    private record ErrorBody(String error) {}

    private interface Handler {
        Object handle(HttpExchange request, Actor actor, MatchResult match);
    }
}
