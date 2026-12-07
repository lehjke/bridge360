package ru.bridge360;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class Analytics {
    private final Database database;

    Analytics(Database database) {
        this.database = database;
    }

    Summary summary(Actor actor) {
        List<Count> rows = database.read(connection -> {
            String sql = """
                    SELECT v.id, v.status AS vacancy_status, a.status AS application_status, count(a.id) AS total
                    FROM vacancies v LEFT JOIN applications a ON a.vacancy_id = v.id
                    """;
            String group = "GROUP BY v.id, a.status ORDER BY v.id";
            Database.Row<Count> rowMapper = row -> new Count(row.getLong("id"), row.getString("vacancy_status"),
                    row.getString("application_status"), row.getLong("total"));
            return actor.isRecruiter()
                    ? Database.query(connection, sql + group, rowMapper)
                    : Database.query(connection, sql + "WHERE v.company_id = ? " + group, rowMapper, actor.companyId());
        });

        Map<String, Long> vacancies = emptyCounts("open", "closed");
        Map<String, Long> applications = emptyCounts("proposed", "accepted", "rejected", "offer_confirmed", "started");
        Map<Long, Long> byVacancy = new LinkedHashMap<>();
        for (Count row : rows) {
            if (byVacancy.putIfAbsent(row.vacancyId(), 0L) == null) {
                vacancies.merge(row.vacancyStatus(), 1L, Long::sum);
            }
            if (row.applicationStatus() != null) {
                applications.merge(row.applicationStatus(), row.total(), Long::sum);
                byVacancy.merge(row.vacancyId(), row.total(), Long::sum);
            }
        }
        List<VacancyCount> vacancyCounts = byVacancy.entrySet().stream()
                .map(entry -> new VacancyCount(entry.getKey(), entry.getValue())).toList();
        return new Summary(vacancies, applications, vacancyCounts);
    }

    private static Map<String, Long> emptyCounts(String... statuses) {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (String status : statuses) {
            counts.put(status, 0L);
        }
        return counts;
    }

    private record Count(long vacancyId, String vacancyStatus, String applicationStatus, long total) {}
    record Summary(Map<String, Long> vacanciesByStatus, Map<String, Long> applicationsByStatus,
                   List<VacancyCount> byVacancy) {}
    record VacancyCount(long vacancyId, long applicationCount) {}
}
