package ru.bridge360;

import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static ru.bridge360.HiringService.ApplicationStatus;
import static ru.bridge360.HiringService.VacancyStatus;

@RestController
class AnalyticsController {
    private final JdbcClient jdbc;

    AnalyticsController(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @GetMapping("/api/analytics")
    Analytics analytics(@AuthenticationPrincipal Actor actor) {
        List<StatusCount> counts = jdbc.sql("""
                SELECT v.id, v.title, v.status AS vacancy_status,
                       a.status AS application_status, count(a.id) AS total
                FROM vacancies v LEFT JOIN applications a ON a.vacancy_id = v.id
                WHERE :recruiter OR v.company_id = :companyId
                GROUP BY v.id, a.status ORDER BY v.id
                """)
                .param("recruiter", actor.isRecruiter()).param("companyId", actor.companyId())
                .query(StatusCount.class).list();

        Map<Long, VacancyBreakdown> byVacancy = new LinkedHashMap<>();
        Map<VacancyStatus, Long> vacancyTotals = zeroCounts(VacancyStatus.class);
        Map<ApplicationStatus, Long> applicationTotals = zeroCounts(ApplicationStatus.class);
        for (StatusCount count : counts) {
            VacancyBreakdown breakdown = byVacancy.computeIfAbsent(count.id(), id -> {
                vacancyTotals.merge(count.vacancyStatus(), 1L, Long::sum);
                return new VacancyBreakdown(id, count.title(), count.vacancyStatus(),
                        zeroCounts(ApplicationStatus.class));
            });
            if (count.applicationStatus() != null) {
                breakdown.applicationsByStatus().put(count.applicationStatus(), count.total());
                applicationTotals.merge(count.applicationStatus(), count.total(), Long::sum);
            }
        }
        return new Analytics(vacancyTotals, applicationTotals, new ArrayList<>(byVacancy.values()));
    }

    private static <S extends Enum<S>> Map<S, Long> zeroCounts(Class<S> statusType) {
        Map<S, Long> counts = new EnumMap<>(statusType);
        for (S status : statusType.getEnumConstants()) {
            counts.put(status, 0L);
        }
        return counts;
    }

    record Analytics(Map<VacancyStatus, Long> vacanciesByStatus, Map<ApplicationStatus, Long> applicationsByStatus,
                     List<VacancyBreakdown> byVacancy) {}

    record VacancyBreakdown(long vacancyId, String title, VacancyStatus status,
                            Map<ApplicationStatus, Long> applicationsByStatus) {}

    private record StatusCount(long id, String title, VacancyStatus vacancyStatus, ApplicationStatus applicationStatus,
                               long total) {}
}
