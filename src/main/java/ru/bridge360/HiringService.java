package ru.bridge360;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

import static ru.bridge360.HiringService.ApplicationStatus.*;

@Service
class HiringService {
    private static final String APPLICATION_COLUMNS =
            "id, vacancy_id, candidate_id, status, work_started_on, created_at";
    private static final List<ChecklistTemplateItem> CHECKLIST = List.of(
            new ChecklistTemplateItem("DOCUMENTS", "Проверить комплект документов"),
            new ChecklistTemplateItem("WORK_AUTHORIZATION", "Подтвердить готовность к трудоустройству"),
            new ChecklistTemplateItem("TRAVEL_AND_HOUSING", "Согласовать переезд и проживание"),
            new ChecklistTemplateItem("START_DATE", "Согласовать дату выхода на работу")
    );

    private final JdbcClient jdbc;

    HiringService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    List<Application> applications(long vacancyId, Actor actor) {
        vacancy(vacancyId, actor, false);
        return jdbc.sql("SELECT " + APPLICATION_COLUMNS + " FROM applications WHERE vacancy_id = :id ORDER BY id")
                .param("id", vacancyId).query(Application.class).list();
    }

    Application application(long id, Actor actor) {
        return jdbc.sql("""
                SELECT a.*
                FROM applications a JOIN vacancies v ON v.id = a.vacancy_id
                WHERE a.id = :id AND (:recruiter OR v.company_id = :companyId)
                """)
                .param("id", id).param("recruiter", actor.isRecruiter()).param("companyId", actor.companyId())
                .query(Application.class).optional().orElseThrow(() -> notFound("Кандидатура не найдена"));
    }

    @Transactional
    public Application submit(long vacancyId, HiringController.Submission input, Actor actor) {
        actor.requireRecruiter();
        requireOpen(vacancy(vacancyId, actor, true));
        boolean candidateExists = jdbc.sql("SELECT EXISTS (SELECT 1 FROM candidates WHERE id = :id)")
                .param("id", input.candidateId()).query(Boolean.class).single();
        if (!candidateExists) {
            throw notFound("Кандидат не найден");
        }

        Application application = jdbc.sql("""
                INSERT INTO applications (vacancy_id, candidate_id) VALUES (:vacancyId, :candidateId)
                ON CONFLICT (vacancy_id, candidate_id) DO NOTHING
                RETURNING
                """ + APPLICATION_COLUMNS)
                .param("vacancyId", vacancyId).param("candidateId", input.candidateId())
                .query(Application.class).optional().orElseThrow(() -> conflict("Кандидат уже представлен на вакансию"));
        saveHistory(application.id(), "SUBMIT", null, SUBMITTED, actor, input.comment());
        return application;
    }

    @Transactional
    public Application decide(long id, HiringController.Decision input, Actor actor) {
        DecisionAction action = input.action();
        action.requireRole(actor);
        Application application = application(id, actor);
        requireOpen(vacancy(application.vacancyId(), actor, true));
        application = application(id, actor);
        if (!action.allowedFrom.contains(application.status())) {
            throw conflict("Действие " + action + " недоступно в статусе " + application.status());
        }

        LocalDate workStartedOn = input.workStartedOn();
        validateStartDate(action, workStartedOn);
        switch (action) {
            case CONFIRM_OFFER -> {
                boolean hasConfirmedOffer = jdbc.sql("""
                        SELECT EXISTS (
                            SELECT 1 FROM applications
                            WHERE vacancy_id = :vacancyId AND status IN ('OFFER_CONFIRMED', 'WORK_STARTED')
                        )
                        """).param("vacancyId", application.vacancyId()).query(Boolean.class).single();
                if (hasConfirmedOffer) {
                    throw conflict("На этой вакансии уже есть подтверждённый оффер");
                }
                createChecklist(id);
            }
            case START_WORK -> {
                boolean ready = jdbc.sql("""
                        SELECT count(*) > 0 AND count(*) FILTER (WHERE completed_at IS NULL) = 0
                        FROM relocation_items WHERE application_id = :id
                        """).param("id", id).query(Boolean.class).single();
                if (!ready) {
                    throw conflict("Завершите чек-лист релокации перед фиксацией выхода");
                }
                jdbc.sql("UPDATE vacancies SET status = 'FILLED' WHERE id = :id")
                        .param("id", application.vacancyId()).update();
            }
            default -> { }
        }
        Application updated = jdbc.sql("""
                UPDATE applications SET status = :status, work_started_on = :workStartedOn
                WHERE id = :id RETURNING
                """ + APPLICATION_COLUMNS)
                .param("id", id).param("status", action.next.name()).param("workStartedOn", workStartedOn)
                .query(Application.class).single();
        saveHistory(id, action.name(), application.status(), updated.status(), actor, input.comment());
        return updated;
    }

    List<HistoryEntry> history(long id, Actor actor) {
        application(id, actor);
        return jdbc.sql("""
                SELECT h.id, h.action, h.from_status, h.to_status, u.username AS actor,
                       h.comment, h.decided_at
                FROM application_history h JOIN accounts u ON u.id = h.actor_id
                WHERE h.application_id = :id ORDER BY h.id
                """).param("id", id).query(HistoryEntry.class).list();
    }

    List<RelocationItem> relocationItems(long id, Actor actor) {
        application(id, actor);
        return jdbc.sql("""
                SELECT r.code, r.label, r.position, r.completed_at, u.username AS completed_by
                FROM relocation_items r LEFT JOIN accounts u ON u.id = r.completed_by
                WHERE r.application_id = :id ORDER BY r.position
                """).param("id", id).query(RelocationItem.class).list();
    }

    @Transactional
    public RelocationItem completeItem(long id, String code, boolean completed, Actor actor) {
        actor.requireRecruiter();
        Application application = application(id, actor);
        requireOpen(vacancy(application.vacancyId(), actor, true));
        if (application(id, actor).status() != OFFER_CONFIRMED) {
            throw conflict("Чек-лист можно менять после подтверждения оффера и до выхода на работу");
        }

        jdbc.sql("""
                UPDATE relocation_items
                SET completed_at = CASE WHEN :completed THEN now() END,
                    completed_by = CASE WHEN :completed THEN :actorId END
                WHERE application_id = :id AND code = :code
                  AND (completed_at IS NOT NULL) <> :completed
                """)
                .param("completed", completed).param("actorId", actor.id()).param("id", id).param("code", code)
                .update();
        return jdbc.sql("""
                SELECT r.code, r.label, r.position, r.completed_at, u.username AS completed_by
                FROM relocation_items r LEFT JOIN accounts u ON u.id = r.completed_by
                WHERE r.application_id = :id AND r.code = :code
                """).param("id", id).param("code", code).query(RelocationItem.class).optional()
                .orElseThrow(() -> notFound("Пункт чек-листа не найден"));
    }

    @Transactional
    public void close(long id, Actor actor) {
        actor.requireRecruiter();
        VacancyStatus status = vacancy(id, actor, true);
        if (status == VacancyStatus.CLOSED) {
            return;
        }
        if (status != VacancyStatus.FILLED) {
            throw conflict("Закрыть вакансию можно после выхода сотрудника");
        }

        List<Application> remaining = jdbc.sql("""
                SELECT id, vacancy_id, candidate_id, status, work_started_on, created_at
                FROM applications
                WHERE vacancy_id = :id AND status IN ('SUBMITTED', 'APPROVED', 'OFFER_SENT')
                ORDER BY id
                """).param("id", id).query(Application.class).list();
        for (Application application : remaining) {
            jdbc.sql("UPDATE applications SET status = 'VACANCY_CLOSED' WHERE id = :id")
                    .param("id", application.id()).update();
            saveHistory(application.id(), "CLOSE_VACANCY", application.status(), VACANCY_CLOSED, actor, null);
        }
        jdbc.sql("UPDATE vacancies SET status = 'CLOSED', closed_at = now() WHERE id = :id")
                .param("id", id).update();
    }

    private VacancyStatus vacancy(long id, Actor actor, boolean lock) {
        // Every workflow write locks the vacancy before reading the current application state.
        String sql = "SELECT status FROM vacancies WHERE id = :id AND (:recruiter OR company_id = :companyId)";
        return jdbc.sql(lock ? sql + " FOR UPDATE" : sql)
                .param("id", id).param("recruiter", actor.isRecruiter()).param("companyId", actor.companyId())
                .query(String.class).optional().map(VacancyStatus::valueOf)
                .orElseThrow(() -> notFound("Вакансия не найдена"));
    }

    private void saveHistory(long id, String action, ApplicationStatus from, ApplicationStatus to,
                             Actor actor, String comment) {
        jdbc.sql("""
                INSERT INTO application_history (application_id, action, from_status, to_status, actor_id, comment)
                VALUES (:id, :action, :fromStatus, :toStatus, :actorId, :comment)
                """)
                .param("id", id).param("action", action).param("fromStatus", from == null ? null : from.name())
                .param("toStatus", to.name()).param("actorId", actor.id())
                .param("comment", comment == null || comment.isBlank() ? null : comment.strip())
                .update();
    }

    private void createChecklist(long id) {
        int position = 1;
        for (ChecklistTemplateItem item : CHECKLIST) {
            jdbc.sql("""
                    INSERT INTO relocation_items (application_id, code, label, position)
                    VALUES (:id, :code, :label, :position)
                    """)
                    .param("id", id).param("code", item.code()).param("label", item.label())
                    .param("position", position++).update();
        }
    }

    private static void validateStartDate(DecisionAction action, LocalDate date) {
        if (action == DecisionAction.START_WORK) {
            if (date == null || date.isAfter(LocalDate.now(ZoneId.of("Europe/Moscow"))) || date.getYear() < 1) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Укажите прошедшую или текущую дату выхода");
            }
        } else if (date != null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Дата выхода допустима для START_WORK");
        }
    }

    private static void requireOpen(VacancyStatus status) {
        if (status != VacancyStatus.OPEN) {
            throw conflict("Вакансия больше не открыта для подбора");
        }
    }

    private static ResponseStatusException conflict(String detail) {
        return new ResponseStatusException(HttpStatus.CONFLICT, detail);
    }

    private static ResponseStatusException notFound(String detail) {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, detail);
    }

    enum VacancyStatus { OPEN, FILLED, CLOSED }

    enum ApplicationStatus {
        SUBMITTED, APPROVED, REJECTED, OFFER_SENT, OFFER_CONFIRMED, WORK_STARTED, WITHDRAWN, VACANCY_CLOSED
    }

    enum DecisionAction {
        APPROVE(false, APPROVED, SUBMITTED),
        REJECT(false, REJECTED, SUBMITTED),
        SEND_OFFER(true, OFFER_SENT, APPROVED),
        CONFIRM_OFFER(true, OFFER_CONFIRMED, OFFER_SENT),
        START_WORK(true, WORK_STARTED, OFFER_CONFIRMED),
        WITHDRAW(true, WITHDRAWN, SUBMITTED, APPROVED, OFFER_SENT, OFFER_CONFIRMED);

        private final boolean recruiter;
        private final ApplicationStatus next;
        private final List<ApplicationStatus> allowedFrom;

        DecisionAction(boolean recruiter, ApplicationStatus next, ApplicationStatus... allowedFrom) {
            this.recruiter = recruiter;
            this.next = next;
            this.allowedFrom = List.of(allowedFrom);
        }

        void requireRole(Actor actor) {
            if (recruiter) {
                actor.requireRecruiter();
            } else if (actor.isRecruiter()) {
                throw new ResponseStatusException(HttpStatus.FORBIDDEN, "Решение принимает компания-клиент");
            }
        }
    }

    record Application(long id, long vacancyId, long candidateId, ApplicationStatus status,
                       LocalDate workStartedOn, OffsetDateTime createdAt) {}

    record HistoryEntry(long id, String action, ApplicationStatus fromStatus, ApplicationStatus toStatus,
                        String actor, String comment, OffsetDateTime decidedAt) {}

    record RelocationItem(String code, String label, int position, OffsetDateTime completedAt, String completedBy) {}

    private record ChecklistTemplateItem(String code, String label) {}
}
