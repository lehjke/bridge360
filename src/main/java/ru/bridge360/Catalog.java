package ru.bridge360;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.regex.Pattern;

public final class Catalog {
    private static final Pattern EDGE_SPACES = Pattern.compile("(?U)^\\s+|\\s+$");
    private static final String VACANCY_COLUMNS =
            "id, company_id, title, specialization, min_experience_years, salary_budget_max, status";
    private static final String CANDIDATE_COLUMNS =
            "id, name, specialization, experience_years, salary_expectation";

    private final Database database;

    public Catalog(Database database) {
        this.database = database;
    }

    public List<Company> companies(Actor actor) {
        return database.read(connection -> {
            if (actor.isRecruiter()) {
                return Database.query(connection,
                        "SELECT id, name FROM companies ORDER BY id",
                        row -> new Company(row.getLong("id"), row.getString("name")));
            }
            return Database.query(connection,
                    "SELECT id, name FROM companies WHERE id = ? ORDER BY id",
                    row -> new Company(row.getLong("id"), row.getString("name")), actor.companyId());
        });
    }

    public List<Vacancy> vacancies(Actor actor) {
        return database.read(connection -> {
            String sql = "SELECT " + VACANCY_COLUMNS + " FROM vacancies"
                    + (actor.isRecruiter() ? "" : " WHERE company_id = ?") + " ORDER BY id";
            if (actor.isRecruiter()) {
                return Database.query(connection, sql, Catalog::mapVacancy);
            }
            return Database.query(connection, sql, Catalog::mapVacancy, actor.companyId());
        });
    }

    public Vacancy vacancy(long id, Actor actor) {
        return database.read(connection -> findVacancy(connection, id, actor, false));
    }

    public Vacancy createVacancy(Actor actor, CreateVacancy input) {
        actor.requireCompany();
        String title = text(input.title(), "Название вакансии", 150);
        String specialization = text(input.specialization(), "Специализация", 120);
        int experience = nonNegative(input.minExperienceYears(), "Минимальный опыт");
        int salary = positive(input.salaryBudgetMax(), "Бюджет на зарплату");
        long companyId = actor.companyId();

        return database.transaction(connection -> Database.one(connection, """
                INSERT INTO vacancies (company_id, title, specialization, min_experience_years, salary_budget_max)
                VALUES (?, ?, ?, ?, ?) RETURNING
                """ + VACANCY_COLUMNS, Catalog::mapVacancy, companyId, title, specialization, experience, salary)
                .orElseThrow());
    }

    public List<Candidate> candidates(Actor actor) {
        return database.read(connection -> {
            String sql = "SELECT c." + CANDIDATE_COLUMNS.replace(", ", ", c.") + " FROM candidates c";
            if (!actor.isRecruiter()) {
                sql += " WHERE EXISTS (SELECT 1 FROM applications a JOIN vacancies v ON v.id = a.vacancy_id "
                        + "WHERE a.candidate_id = c.id AND v.company_id = ?)";
                return Database.query(connection, sql + " ORDER BY c.id", Catalog::mapCandidate, actor.companyId());
            }
            return Database.query(connection, sql + " ORDER BY c.id", Catalog::mapCandidate);
        });
    }

    public Candidate candidate(long id, Actor actor) {
        return database.read(connection -> {
            Candidate candidate = findCandidate(connection, id);
            if (!actor.isRecruiter()) {
                boolean proposed = Database.one(connection,
                        "SELECT EXISTS (SELECT 1 FROM applications a JOIN vacancies v ON v.id = a.vacancy_id "
                                + "WHERE a.candidate_id = ? AND v.company_id = ?)",
                        row -> row.getBoolean(1), id, actor.companyId()).orElse(false);
                if (!proposed) {
                    throw ApiException.forbidden("Компания не может видеть этого кандидата");
                }
            }
            return candidate;
        });
    }

    public Candidate createCandidate(Actor actor, CreateCandidate input) {
        actor.requireRecruiter();
        String name = text(input.name(), "Имя кандидата", 150);
        String specialization = text(input.specialization(), "Специализация", 120);
        int experience = nonNegative(input.experienceYears(), "Опыт работы");
        int salary = positive(input.salaryExpectation(), "Зарплатные ожидания");
        return database.transaction(connection -> Database.one(connection, """
                INSERT INTO candidates (name, specialization, experience_years, salary_expectation)
                VALUES (?, ?, ?, ?) RETURNING
                """ + CANDIDATE_COLUMNS, Catalog::mapCandidate, name, specialization, experience, salary)
                .orElseThrow());
    }

    public List<Matching.Match> matches(long vacancyId, Actor actor) {
        actor.requireRecruiter();
        return database.read(connection -> {
            Vacancy vacancy = findVacancy(connection, vacancyId, actor, false);
            if (!vacancy.status().equals("open")) {
                throw ApiException.conflict("Подбор доступен только для открытой вакансии");
            }
            List<Candidate> candidates = Database.query(connection,
                    "SELECT " + CANDIDATE_COLUMNS + " FROM candidates ORDER BY id", Catalog::mapCandidate);
            return Matching.rank(vacancy, candidates);
        });
    }

    static Vacancy findVacancy(Connection connection, long id, Actor actor, boolean lock) throws SQLException {
        String sql = "SELECT " + VACANCY_COLUMNS + " FROM vacancies WHERE id = ?" + (lock ? " FOR UPDATE" : "");
        Vacancy vacancy = Database.one(connection, sql, Catalog::mapVacancy, id)
                .orElseThrow(() -> ApiException.notFound("Вакансия не найдена"));
        actor.checkCompany(vacancy.companyId());
        return vacancy;
    }

    static Candidate findCandidate(Connection connection, long id) throws SQLException {
        return Database.one(connection,
                "SELECT " + CANDIDATE_COLUMNS + " FROM candidates WHERE id = ?",
                Catalog::mapCandidate, id).orElseThrow(() -> ApiException.notFound("Кандидат не найден"));
    }

    private static Vacancy mapVacancy(ResultSet row) throws SQLException {
        return new Vacancy(row.getLong("id"), row.getLong("company_id"), row.getString("title"),
                row.getString("specialization"), row.getInt("min_experience_years"),
                row.getInt("salary_budget_max"), row.getString("status"));
    }

    private static Candidate mapCandidate(ResultSet row) throws SQLException {
        return new Candidate(row.getLong("id"), row.getString("name"), row.getString("specialization"),
                row.getInt("experience_years"), row.getInt("salary_expectation"));
    }

    private static String text(String value, String field, int maximumLength) {
        if (value == null) {
            throw ApiException.badRequest("Заполните поле «" + field + "»");
        }
        String normalized = stripEdges(value);
        if (normalized.isEmpty() || normalized.indexOf('\0') >= 0) {
            throw ApiException.badRequest("Поле «" + field + "» содержит недопустимое значение");
        }
        if (normalized.codePointCount(0, normalized.length()) > maximumLength) {
            throw ApiException.badRequest("Поле «" + field + "» должно содержать не более " + maximumLength + " символов");
        }
        return normalized;
    }

    private static int nonNegative(Integer value, String field) {
        if (value == null || value < 0) {
            throw ApiException.badRequest(field + " должно быть целым числом не меньше нуля");
        }
        return value;
    }

    private static int positive(Integer value, String field) {
        if (value == null || value <= 0) {
            throw ApiException.badRequest(field + " должно быть положительным целым числом");
        }
        return value;
    }

    static String stripEdges(String value) {
        return EDGE_SPACES.matcher(value).replaceAll("");
    }

    public record Company(long companyId, String name) {}

    public record Vacancy(long vacancyId, long companyId, String title, String specialization,
                          int minExperienceYears, int salaryBudgetMax, String status) {}

    public record Candidate(long candidateId, String name, String specialization,
                            int experienceYears, int salaryExpectation) {}

    public record CreateVacancy(String title, String specialization,
                                Integer minExperienceYears, Integer salaryBudgetMax) {}

    public record CreateCandidate(String name, String specialization,
                                  Integer experienceYears, Integer salaryExpectation) {}
}
