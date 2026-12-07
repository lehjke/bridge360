package ru.bridge360;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.net.URI;
import java.time.OffsetDateTime;
import java.util.List;

@RestController
@RequestMapping("/api")
public class CatalogController {
    private final JdbcClient jdbc;

    public CatalogController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/companies")
    public List<Company> companies(@AuthenticationPrincipal Actor actor) {
        if (actor.isRecruiter()) {
            return jdbc.sql("SELECT id, name FROM companies ORDER BY id")
                    .query(Company.class).list();
        }
        return jdbc.sql("SELECT id, name FROM companies WHERE id = :id")
                .param("id", actor.companyId()).query(Company.class).list();
    }

    @PostMapping(value = "/vacancies", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Vacancy> createVacancy(@AuthenticationPrincipal Actor actor,
                                                  @Valid @RequestBody CreateVacancy request) {
        actor.requireRecruiter();
        if (request.salaryMinRub() > request.salaryMaxRub()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Минимальная зарплата не может превышать максимальную");
        }
        Vacancy vacancy = jdbc.sql("""
                INSERT INTO vacancies (company_id, title, specialization, min_experience_months,
                    salary_min_rub, salary_max_rub)
                SELECT id, :title, :specialization, :experience, :salaryMin, :salaryMax
                FROM companies WHERE id = :companyId
                RETURNING
                """ + VACANCY_COLUMNS)
                .param("companyId", request.companyId())
                .param("title", requiredText(request.title()))
                .param("specialization", requiredText(request.specialization()))
                .param("experience", request.minExperienceMonths())
                .param("salaryMin", request.salaryMinRub())
                .param("salaryMax", request.salaryMaxRub())
                .query(Vacancy.class).optional()
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Компания не найдена"));
        return ResponseEntity.created(URI.create("/api/vacancies/" + vacancy.id())).body(vacancy);
    }

    @GetMapping("/vacancies")
    public List<Vacancy> vacancies(@AuthenticationPrincipal Actor actor) {
        if (actor.isRecruiter()) {
            return jdbc.sql("SELECT " + VACANCY_COLUMNS + " FROM vacancies ORDER BY id")
                    .query(Vacancy.class).list();
        }
        return jdbc.sql("SELECT " + VACANCY_COLUMNS + " FROM vacancies WHERE company_id = :companyId ORDER BY id")
                .param("companyId", actor.companyId()).query(Vacancy.class).list();
    }

    @GetMapping("/vacancies/{id}")
    public Vacancy vacancy(@AuthenticationPrincipal Actor actor, @PathVariable long id) {
        return vacancyById(id, actor.isRecruiter() ? null : actor.companyId());
    }

    @PostMapping(value = "/candidates", consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<CandidateView> createCandidate(@AuthenticationPrincipal Actor actor,
                                                          @Valid @RequestBody CreateCandidate request) {
        actor.requireRecruiter();
        CandidateView candidate = jdbc.sql("""
                INSERT INTO candidates (full_name, specialization, experience_months, salary_expectation_rub)
                VALUES (:name, :specialization, :experience, :salary) RETURNING
                """ + CANDIDATE_COLUMNS)
                .param("name", requiredText(request.fullName()))
                .param("specialization", requiredText(request.specialization()))
                .param("experience", request.experienceMonths())
                .param("salary", request.salaryExpectationRub())
                .query(CandidateView.class).single();
        return ResponseEntity.created(URI.create("/api/candidates/" + candidate.id())).body(candidate);
    }

    @GetMapping("/candidates")
    public List<CandidateView> candidates(@AuthenticationPrincipal Actor actor) {
        if (actor.isRecruiter()) {
            return jdbc.sql("SELECT " + CANDIDATE_COLUMNS + " FROM candidates ORDER BY id")
                    .query(CandidateView.class).list();
        }
        return jdbc.sql("""
                SELECT c.id, c.full_name, c.specialization, c.experience_months,
                       c.salary_expectation_rub, c.created_at
                FROM candidates c
                WHERE EXISTS (SELECT 1 FROM applications a JOIN vacancies v ON v.id = a.vacancy_id
                              WHERE a.candidate_id = c.id AND v.company_id = :companyId)
                ORDER BY c.id
                """).param("companyId", actor.companyId()).query(CandidateView.class).list();
    }

    @GetMapping("/candidates/{id}")
    public CandidateView candidate(@AuthenticationPrincipal Actor actor, @PathVariable long id) {
        return candidateById(id, actor.isRecruiter() ? null : actor.companyId());
    }

    @GetMapping("/vacancies/{id}/matches")
    public List<Matching.Match> matches(@AuthenticationPrincipal Actor actor, @PathVariable long id) {
        actor.requireRecruiter();
        Vacancy vacancy = vacancyById(id, null);
        List<Matching.Candidate> candidates = jdbc.sql("""
                SELECT id, full_name, specialization, experience_months, salary_expectation_rub
                FROM candidates ORDER BY id
                """).query((rs, row) -> new Matching.Candidate(rs.getLong("id"), rs.getString("full_name"),
                rs.getString("specialization"), rs.getInt("experience_months"),
                rs.getInt("salary_expectation_rub"))).list();
        return Matching.rank(vacancy.specialization(), vacancy.minExperienceMonths(),
                vacancy.salaryMaxRub(), candidates);
    }

    private static final String VACANCY_COLUMNS = "id, company_id, title, specialization, min_experience_months, " +
            "salary_min_rub, salary_max_rub, status, created_at, closed_at";
    private static final String CANDIDATE_COLUMNS = "id, full_name, specialization, experience_months, " +
            "salary_expectation_rub, created_at";

    private Vacancy vacancyById(long id, Long companyId) {
        String sql = "SELECT " + VACANCY_COLUMNS + " FROM vacancies WHERE id = :id" +
                (companyId == null ? "" : " AND company_id = :companyId");
        var query = jdbc.sql(sql).param("id", id);
        if (companyId != null) {
            query = query.param("companyId", companyId);
        }
        return query.query(Vacancy.class).optional().orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Вакансия не найдена"));
    }

    private CandidateView candidateById(long id, Long companyId) {
        String sql = "SELECT " + CANDIDATE_COLUMNS + " FROM candidates c WHERE c.id = :id" +
                (companyId == null ? "" : " AND EXISTS (" +
                        "SELECT 1 FROM applications a JOIN vacancies v ON v.id = a.vacancy_id " +
                        "WHERE a.candidate_id = c.id AND v.company_id = :companyId)");
        var query = jdbc.sql(sql).param("id", id);
        if (companyId != null) {
            query = query.param("companyId", companyId);
        }
        return query.query(CandidateView.class).optional().orElseThrow(() ->
                new ResponseStatusException(HttpStatus.NOT_FOUND, "Кандидат не найден"));
    }

    private static String requiredText(String value) {
        String normalized = value.replaceAll("(?U)\\s+", " ").strip();
        if (normalized.isEmpty() || normalized.indexOf(0) >= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Недопустимое текстовое значение");
        }
        return normalized;
    }

    public record Company(long id, String name) {}

    public record Vacancy(long id, long companyId, String title, String specialization,
                          int minExperienceMonths, int salaryMinRub, int salaryMaxRub,
                          String status, OffsetDateTime createdAt, OffsetDateTime closedAt) {}

    public record CandidateView(long id, String fullName, String specialization,
                                int experienceMonths, int salaryExpectationRub,
                                OffsetDateTime createdAt) {}

    public record CreateVacancy(@NotNull @Positive Long companyId,
                                @NotBlank @Size(max = 150) String title,
                                @NotBlank @Size(max = 120) String specialization,
                                @NotNull @PositiveOrZero Integer minExperienceMonths,
                                @NotNull @Positive Integer salaryMinRub,
                                @NotNull @Positive Integer salaryMaxRub) {}

    public record CreateCandidate(@NotBlank @Size(max = 150) String fullName,
                                  @NotBlank @Size(max = 120) String specialization,
                                  @NotNull @PositiveOrZero Integer experienceMonths,
                                  @NotNull @Positive Integer salaryExpectationRub) {}
}
