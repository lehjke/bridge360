package ru.bridge360;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/** Deterministic, explainable candidate ranking for a vacancy. */
public final class Matching {
    private Matching() {}

    public static List<Match> rank(
            String specialization, int minimumExperienceMonths, int maximumSalaryRub,
            List<Candidate> candidates) {
        List<Match> matches = new ArrayList<>();
        for (Candidate candidate : candidates) {
            boolean specializationMatch = normalize(candidate.specialization())
                    .equals(normalize(specialization));
            boolean experienceMatch = candidate.experienceMonths() >= minimumExperienceMonths;
            boolean salaryMatch = candidate.salaryExpectationRub() <= maximumSalaryRub;
            List<Criterion> criteria = List.of(
                    new Criterion("Специализация", candidate.specialization(), specialization,
                            specializationMatch, specializationMatch ? 50 : 0,
                            specializationMatch ? "Специализация совпадает" : "Специализация не совпадает"),
                    new Criterion("Опыт", candidate.experienceMonths() + " мес.", minimumExperienceMonths + " мес.",
                            experienceMatch, experienceMatch ? 30 : 0,
                            experienceMatch ? "Минимальный опыт подтверждён" : "Опыт ниже требуемого минимума"),
                    new Criterion("Зарплатные ожидания", candidate.salaryExpectationRub() + " ₽", "до " + maximumSalaryRub + " ₽",
                            salaryMatch, salaryMatch ? 20 : 0,
                            salaryMatch ? "Ожидания укладываются в максимальную зарплату" : "Ожидания выше максимальной зарплаты"));
            int score = criteria.stream().mapToInt(Criterion::awardedPoints).sum();
            matches.add(new Match(candidate.id(), candidate.fullName(), score, criteria));
        }
        matches.sort(Comparator.comparingInt(Match::score).reversed()
                .thenComparingLong(Match::candidateId));
        return List.copyOf(matches);
    }

    private static String normalize(String value) {
        return value.trim().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }

    public record Candidate(long id, String fullName, String specialization,
                            int experienceMonths, int salaryExpectationRub) {}

    public record Criterion(String name, String actual, String target,
                            boolean matched, int awardedPoints, String detail) {}

    public record Match(long candidateId, String fullName, int score,
                        List<Criterion> criteria) {}
}
