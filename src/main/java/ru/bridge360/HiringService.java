package ru.bridge360;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.List;

import static ru.bridge360.Database.execute;
import static ru.bridge360.Database.one;
import static ru.bridge360.Database.query;

final class HiringService {
    private static final List<String> CHECKLIST = List.of(
            "Разрешение на работу", "Виза", "Жильё", "Первичное обустройство"
    );
    private static final String APPLICATION_SELECT = """
            SELECT a.id, a.vacancy_id, a.candidate_id, a.status,
                   c.name, c.specialization, c.experience_years, c.salary_expectation
            FROM applications a JOIN candidates c ON c.id = a.candidate_id
            """;

    private final Database database;

    HiringService(Database database) {
        this.database = database;
    }

    List<Application> applications(long vacancyId, Actor actor) {
        return database.read(connection -> {
            Catalog.findVacancy(connection, vacancyId, actor, false);
            return query(connection, APPLICATION_SELECT + "WHERE a.vacancy_id = ? ORDER BY a.id",
                    HiringService::mapApplication, vacancyId);
        });
    }

    Application application(long id, Actor actor) {
        return database.read(connection -> visibleApplication(connection, id, actor));
    }

    Application propose(long vacancyId, Actor actor, Proposal input) {
        actor.requireRecruiter();
        if (input.candidateId() == null || input.candidateId() <= 0) {
            throw ApiException.badRequest("Укажите положительный candidate_id");
        }
        return database.transaction(connection -> {
            requireOpen(Catalog.findVacancy(connection, vacancyId, actor, true));
            Catalog.Candidate candidate = Catalog.findCandidate(connection, input.candidateId());
            long id = one(connection, """
                    INSERT INTO applications(vacancy_id, candidate_id) VALUES (?, ?)
                    ON CONFLICT (vacancy_id, candidate_id) DO NOTHING RETURNING id
                    """, row -> row.getLong("id"), vacancyId, candidate.candidateId())
                    .orElseThrow(() -> ApiException.conflict("Кандидат уже предложен на эту вакансию"));
            recordEvent(connection, id, null, "proposed", actor, null);
            return new Application(id, vacancyId, candidate.candidateId(), "proposed", candidate);
        });
    }

    Application decide(long id, Actor actor, Decision input) {
        Action action = Action.parse(input.action());
        if (action == Action.START) {
            actor.requireRecruiter();
        } else {
            actor.requireCompany();
        }
        String reason = rejectionReason(action, input.reason());
        return database.transaction(connection -> {
            long vacancyId = one(connection, "SELECT vacancy_id FROM applications WHERE id = ?",
                    row -> row.getLong("vacancy_id"), id)
                    .orElseThrow(() -> ApiException.notFound("Кандидатура не найдена"));
            // Lock the vacancy before reading the status so close and decisions serialize.
            requireOpen(Catalog.findVacancy(connection, vacancyId, actor, true));
            Application current = findApplication(connection, id);
            if (!action.from.equals(current.status())) {
                throw ApiException.conflict("Действие " + input.action() + " недоступно из " + current.status());
            }

            execute(connection, "UPDATE applications SET status = ? WHERE id = ?", action.to, id);
            if (action == Action.CONFIRM_OFFER) {
                for (String item : CHECKLIST) {
                    execute(connection, "INSERT INTO relocation_items(application_id, item_name) VALUES (?, ?)", id, item);
                }
            }
            recordEvent(connection, id, current.status(), action.to, actor, reason);
            return new Application(id, current.vacancyId(), current.candidateId(), action.to, current.candidate());
        });
    }

    List<HistoryEntry> history(long id, Actor actor) {
        return database.read(connection -> {
            visibleApplication(connection, id, actor);
            return query(connection, """
                    SELECT from_status, to_status, role, occurred_at, reason
                    FROM application_history WHERE application_id = ? ORDER BY id
                    """, row -> new HistoryEntry(row.getString("from_status"), row.getString("to_status"),
                    row.getString("role"), row.getObject("occurred_at", OffsetDateTime.class).toInstant().toString(),
                    row.getString("reason")), id);
        });
    }

    List<RelocationItem> relocationItems(long id, Actor actor) {
        actor.requireRecruiter();
        return database.read(connection -> {
            findApplication(connection, id);
            return query(connection, """
                    SELECT id, application_id, item_name, completed
                    FROM relocation_items WHERE application_id = ? ORDER BY id
                    """, HiringService::mapRelocationItem, id);
        });
    }

    RelocationItem completeItem(long id, long itemId, Actor actor, Completion input) {
        actor.requireRecruiter();
        if (!Boolean.TRUE.equals(input.completed())) {
            throw ApiException.badRequest("Для отметки пункта передайте completed: true");
        }
        return database.transaction(connection -> {
            execute(connection, """
                    UPDATE relocation_items SET completed = TRUE
                    WHERE application_id = ? AND id = ? AND NOT completed
                    """, id, itemId);
            return one(connection, """
                    SELECT id, application_id, item_name, completed
                    FROM relocation_items WHERE application_id = ? AND id = ?
                    """, HiringService::mapRelocationItem, id, itemId)
                    .orElseThrow(() -> ApiException.notFound("Пункт чек-листа не найден"));
        });
    }

    Catalog.Vacancy close(long id, Actor actor) {
        actor.requireRecruiter();
        return database.transaction(connection -> {
            requireOpen(Catalog.findVacancy(connection, id, actor, true));
            boolean hasStarted = one(connection, """
                    SELECT EXISTS(SELECT 1 FROM applications WHERE vacancy_id = ? AND status = 'started')
                    """, row -> row.getBoolean(1), id).orElseThrow();
            if (!hasStarted) {
                throw ApiException.conflict("Для закрытия нужен хотя бы один выход на работу");
            }
            execute(connection, "UPDATE vacancies SET status = 'closed' WHERE id = ?", id);
            return Catalog.findVacancy(connection, id, actor, false);
        });
    }

    private static Application visibleApplication(Connection connection, long id, Actor actor) throws SQLException {
        Application application = findApplication(connection, id);
        Catalog.findVacancy(connection, application.vacancyId(), actor, false);
        return application;
    }

    private static Application findApplication(Connection connection, long id) throws SQLException {
        return one(connection, APPLICATION_SELECT + "WHERE a.id = ?", HiringService::mapApplication, id)
                .orElseThrow(() -> ApiException.notFound("Кандидатура не найдена"));
    }

    private static Application mapApplication(ResultSet row) throws SQLException {
        long candidateId = row.getLong("candidate_id");
        Catalog.Candidate candidate = new Catalog.Candidate(candidateId, row.getString("name"),
                row.getString("specialization"), row.getInt("experience_years"), row.getInt("salary_expectation"));
        return new Application(row.getLong("id"), row.getLong("vacancy_id"), candidateId,
                row.getString("status"), candidate);
    }

    private static RelocationItem mapRelocationItem(ResultSet row) throws SQLException {
        return new RelocationItem(row.getLong("id"), row.getLong("application_id"), row.getString("item_name"),
                row.getBoolean("completed"));
    }

    private static void requireOpen(Catalog.Vacancy vacancy) {
        if (!"open".equals(vacancy.status())) {
            throw ApiException.conflict("Вакансия закрыта");
        }
    }

    private static String rejectionReason(Action action, String reason) {
        if (action != Action.REJECT) {
            if (reason != null) {
                throw ApiException.badRequest("Причина указывается только при отклонении");
            }
            return null;
        }
        if (reason == null) {
            throw ApiException.badRequest("Укажите причину отклонения кандидатуры");
        }
        String normalized = Catalog.stripEdges(reason);
        if (normalized.isEmpty() || normalized.codePointCount(0, normalized.length()) > 1000 || normalized.indexOf(0) >= 0) {
            throw ApiException.badRequest("Причина отклонения должна содержать от 1 до 1000 символов");
        }
        return normalized;
    }

    private static void recordEvent(Connection connection, long id, String from, String to, Actor actor,
                                    String reason) throws SQLException {
        execute(connection, """
                INSERT INTO application_history(application_id, from_status, to_status, role, reason)
                VALUES (?, ?, ?, ?, ?)
                """, id, from, to, actor.role().value(), reason);
    }

    private enum Action {
        ACCEPT("proposed", "accepted"),
        REJECT("proposed", "rejected"),
        CONFIRM_OFFER("accepted", "offer_confirmed"),
        START("offer_confirmed", "started");

        private final String from;
        private final String to;

        Action(String from, String to) {
            this.from = from;
            this.to = to;
        }

        static Action parse(String value) {
            if (value == null) {
                throw ApiException.badRequest("Укажите action");
            }
            return switch (value) {
                case "accept" -> ACCEPT;
                case "reject" -> REJECT;
                case "confirm_offer" -> CONFIRM_OFFER;
                case "start" -> START;
                default -> throw ApiException.badRequest("Неизвестное действие");
            };
        }
    }

    record Proposal(Long candidateId) {}
    record Decision(String action, String reason) {}
    record Completion(Boolean completed) {}

    record Application(long applicationId, long vacancyId, long candidateId, String status, Catalog.Candidate candidate) {}
    record HistoryEntry(String fromStatus, String toStatus, String role, String occurredAt, String reason) {}
    record RelocationItem(long itemId, long applicationId, String itemName, boolean completed) {}
}
