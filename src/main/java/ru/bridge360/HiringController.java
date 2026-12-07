package ru.bridge360;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.LocalDate;
import java.util.List;

import static ru.bridge360.HiringService.*;

@RestController
@RequestMapping("/api")
class HiringController {
    private final HiringService hiring;

    HiringController(HiringService hiring) {
        this.hiring = hiring;
    }

    @GetMapping("/vacancies/{vacancyId}/applications")
    List<Application> applications(@PathVariable long vacancyId, @AuthenticationPrincipal Actor actor) {
        return hiring.applications(vacancyId, actor);
    }

    @PostMapping(value = "/vacancies/{vacancyId}/applications", consumes = MediaType.APPLICATION_JSON_VALUE)
    ResponseEntity<Application> submit(@PathVariable long vacancyId, @Valid @RequestBody Submission input,
                                       @AuthenticationPrincipal Actor actor) {
        Application application = hiring.submit(vacancyId, input, actor);
        return ResponseEntity.created(URI.create("/api/applications/" + application.id())).body(application);
    }

    @GetMapping("/applications/{id}")
    Application application(@PathVariable long id, @AuthenticationPrincipal Actor actor) {
        return hiring.application(id, actor);
    }

    @PostMapping(value = "/applications/{id}/decisions", consumes = MediaType.APPLICATION_JSON_VALUE)
    Application decide(@PathVariable long id, @Valid @RequestBody Decision input,
                       @AuthenticationPrincipal Actor actor) {
        return hiring.decide(id, input, actor);
    }

    @GetMapping("/applications/{id}/history")
    List<HistoryEntry> history(@PathVariable long id, @AuthenticationPrincipal Actor actor) {
        return hiring.history(id, actor);
    }

    @GetMapping("/applications/{id}/relocation-items")
    List<RelocationItem> relocationItems(@PathVariable long id, @AuthenticationPrincipal Actor actor) {
        return hiring.relocationItems(id, actor);
    }

    @PutMapping(value = "/applications/{id}/relocation-items/{code}", consumes = MediaType.APPLICATION_JSON_VALUE)
    RelocationItem completeItem(@PathVariable long id, @PathVariable String code,
                                @Valid @RequestBody Completion input, @AuthenticationPrincipal Actor actor) {
        return hiring.completeItem(id, code, input.completed(), actor);
    }

    @PostMapping(value = "/vacancies/{id}/close", consumes = MediaType.APPLICATION_JSON_VALUE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void close(@PathVariable long id, @AuthenticationPrincipal Actor actor) {
        hiring.close(id, actor);
    }

    record Submission(@NotNull @Positive Long candidateId, @Size(max = 1000) @Pattern(regexp = "[^\\x00]*") String comment) {}

    record Decision(@NotNull DecisionAction action, @Size(max = 1000) @Pattern(regexp = "[^\\x00]*") String comment, LocalDate workStartedOn) {}

    record Completion(@NotNull Boolean completed) {}
}
