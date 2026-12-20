package cl.planhub.core.ai.controller;

import cl.planhub.core.ai.service.VersionReviewService;
import cl.planhub.core.ai.service.VersionReviewService.View;
import cl.planhub.core.plan.dto.RevisionView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/documents/{plan}")
public class VersionReviewController {
    private final VersionReviewService reviews;

    public VersionReviewController(VersionReviewService reviews) { this.reviews = reviews; }

    // El comentario admite 2000 caracteres y el servicio le antepone una línea.
    public record Confirmation(@Size(max = 1900) String observation) {}

    @PostMapping(value = "/version-reviews", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public View start(@PathVariable UUID plan, Principal user, @RequestParam MultipartFile file,
                      @RequestParam @NotBlank @Size(max = 250) String message) {
        return reviews.start(plan, user.getName(), file, message);
    }

    @GetMapping("/version-reviews")
    public ResponseEntity<View> open(@PathVariable UUID plan, Principal user) {
        return reviews.open(plan, user.getName())
            .map(view -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view))
            .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @PostMapping("/version-reviews/{id}/confirm")
    @ResponseStatus(HttpStatus.CREATED)
    public RevisionView confirm(@PathVariable UUID plan, @PathVariable UUID id, Principal user,
                                @Valid @RequestBody Confirmation input) {
        return reviews.confirm(plan, id, user.getName(), input.observation());
    }

    @DeleteMapping("/version-reviews/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void discard(@PathVariable UUID plan, @PathVariable UUID id, Principal user) {
        reviews.discard(plan, id, user.getName());
    }

    @GetMapping("/versions/{version}/changes")
    public ResponseEntity<JsonNode> changes(@PathVariable UUID plan, @PathVariable UUID version, Principal user) {
        return reviews.changes(plan, version, user.getName())
            .map(body -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(body))
            .orElseGet(() -> ResponseEntity.noContent().build());
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> reviewError(ResponseStatusException error) {
        if (error.getReason() == null) return ResponseEntity.status(error.getStatusCode()).build();
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", error.getReason()));
    }
}
