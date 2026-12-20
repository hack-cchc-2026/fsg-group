package cl.planhub.core.plan.controller;

import cl.planhub.core.plan.service.PlanService;
import cl.planhub.core.plan.dto.PlanView;
import cl.planhub.core.plan.dto.RevisionView;
import cl.planhub.core.plan.dto.PlanRequest;
import cl.planhub.core.plan.dto.PreviewAccess;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.nio.charset.StandardCharsets;
import java.security.Principal;
import java.util.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
public class PlanController {
    private final PlanService plans;
    public PlanController(PlanService plans) { this.plans = plans; }

    @GetMapping("/projects/{projectId}/documents")
    public List<PlanView> list(@PathVariable UUID projectId, Principal user) {
        return plans.list(projectId, user.getName());
    }

    @PostMapping("/projects/{projectId}/documents")
    @ResponseStatus(HttpStatus.CREATED)
    public PlanView create(@PathVariable UUID projectId, Principal user, @Valid @RequestBody PlanRequest request) {
        return plans.create(projectId, user.getName(), request.name(), request.description());
    }

    @PostMapping(value = "/projects/{projectId}/documents/upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.CREATED)
    public PlanView uploadDocument(@PathVariable UUID projectId, Principal user,
            @RequestParam @NotBlank @Size(max = 100) String name,
            @RequestParam(defaultValue = "") @Size(max = 500) String description,
            @RequestParam MultipartFile file) {
        return plans.createWithFile(projectId, user.getName(), name, description, file);
    }

    @GetMapping("/documents/{id}")
    public PlanView get(@PathVariable UUID id, Principal user) {
        return plans.get(id, user.getName());
    }

    @PatchMapping("/documents/{id}")
    public PlanView update(@PathVariable UUID id, Principal user, @Valid @RequestBody PlanRequest request) {
        return plans.update(id, user.getName(), request.name(), request.description());
    }

    @DeleteMapping("/documents/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id, Principal user) {
        plans.delete(id, user.getName());
    }

    @GetMapping("/documents/{id}/versions")
    public List<RevisionView> history(@PathVariable UUID id, Principal user) {
        return plans.history(id, user.getName());
    }

    @PostMapping("/documents/{id}/versions")
    @ResponseStatus(HttpStatus.CREATED)
    public RevisionView upload(@PathVariable UUID id, Principal user, @RequestParam MultipartFile file,
                               @RequestParam @NotBlank @Size(max = 250) String message) {
        return plans.upload(id, user.getName(), file, message);
    }

    @GetMapping("/documents/{id}/versions/{versionId}/file")
    public ResponseEntity<StreamingResponseBody> download(@PathVariable UUID id, @PathVariable UUID versionId, Principal user) {
        var file = plans.download(id, user.getName(), versionId);
        StreamingResponseBody body = output -> {
            try (var content = file.content()) { content.transferTo(output); }
        };
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(file.contentType())).contentLength(file.sizeBytes()).cacheControl(CacheControl.noStore())
            .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment()
                .filename(file.filename(), StandardCharsets.UTF_8).build().toString())
            .body(body);
    }

    @PostMapping("/documents/{id}/versions/{versionId}/preview")
    public ResponseEntity<PreviewAccess> preview(@PathVariable UUID id, @PathVariable UUID versionId, Principal user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(plans.previewAccess(id, user.getName(), versionId));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> planError(ResponseStatusException error) {
        if (error.getReason() == null) return ResponseEntity.status(error.getStatusCode()).build();
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", error.getReason()));
    }
}
