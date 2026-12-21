package ru.bridge360;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

public final class Matching {
    private Matching() {}

    public static List<Match> rank(Catalog.Vacancy vacancy, List<Catalog.Candidate> candidates) {
        List<Match> matches = new ArrayList<>();
        for (Catalog.Candidate candidate : candidates) {
            boolean specializationMatches = Catalog.stripEdges(candidate.specialization())
                    .equalsIgnoreCase(Catalog.stripEdges(vacancy.specialization()));
            boolean experienceMatches = candidate.experienceYears() >= vacancy.minExperienceYears();
            boolean salaryMatches = candidate.salaryExpectation() <= vacancy.salaryBudgetMax();

            List<Criterion> criteria = List.of(
                    new Criterion("specialization", candidate.specialization(), vacancy.specialization(),
                            specializationMatches, point(specializationMatches),
                            specializationMatches ? "Специализация совпадает" : "Специализация не совпадает"),
                    new Criterion("experience", Integer.toString(candidate.experienceYears()),
                            "≥ " + vacancy.minExperienceYears(), experienceMatches, point(experienceMatches),
                            experienceMatches ? "Опыт соответствует минимальному требованию"
                                    : "Опыт меньше минимального требования"),
                    new Criterion("salary", Integer.toString(candidate.salaryExpectation()),
                            "≤ " + vacancy.salaryBudgetMax(), salaryMatches, point(salaryMatches),
                            salaryMatches ? "Ожидания укладываются в бюджет" : "Ожидания выше бюджета"));

            int score = criteria.stream().mapToInt(Criterion::points).sum();
            matches.add(new Match(candidate.candidateId(), candidate.name(), score, criteria));
        }
        matches.sort(Comparator.comparingInt(Match::score).reversed()
                .thenComparingLong(Match::candidateId));
        return List.copyOf(matches);
    }

    private static int point(boolean matched) {
        return matched ? 1 : 0;
    }

    public record Criterion(String criterion, String actual, String required,
                            boolean matched, int points, String explanation) {}

    public record Match(long candidateId, String name, int score, List<Criterion> criteria) {}
}
