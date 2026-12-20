package cl.planhub.core.ai.controller;

import cl.planhub.core.ai.dto.AnalysisRequest.*;
import cl.planhub.core.ai.service.AiService;
import cl.planhub.core.ai.service.AnalysisAction;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.UUID;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/api/documents/{plan}/versions/{version}/analysis")
public class AnalysisController {
    private final AiService ai;

    public AnalysisController(AiService ai) { this.ai = ai; }

    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AiService.Status start(@PathVariable UUID plan, @PathVariable UUID version, Principal user) {
        return ai.start(plan, version, user.getName());
    }

    @GetMapping
    public AiService.Status status(@PathVariable UUID plan, @PathVariable UUID version, Principal user) {
        return ai.status(plan, version, user.getName());
    }

    @PostMapping("/pages/{page}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public AiService.Status retry(@PathVariable UUID plan, @PathVariable UUID version, Principal user,
                                  @PathVariable int page) {
        return ai.retry(plan, version, user.getName(), page);
    }

    @GetMapping("/result")
    public AiService.Result result(@PathVariable UUID plan, @PathVariable UUID version, Principal user) {
        return ai.result(plan, version, user.getName());
    }

    @PostMapping("/reviews")
    @ResponseStatus(HttpStatus.CREATED)
    public AnalysisAction review(@PathVariable UUID plan, @PathVariable UUID version, Principal user,
                                 @Valid @RequestBody Decision decision) {
        return ai.review(plan, version, user.getName(), decision);
    }

    @PostMapping("/ifc")
    public JsonNode export(@PathVariable UUID plan, @PathVariable UUID version, Principal user,
                           @Valid @RequestBody Export request) {
        return ai.export(plan, version, user.getName(), request);
    }

    @GetMapping("/issues.bcfzip")
    public ResponseEntity<byte[]> bcf(@PathVariable UUID plan, @PathVariable UUID version, Principal user) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.APPLICATION_OCTET_STREAM)
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"hallazgos-" + version + ".bcfzip\"")
            .body(ai.issues(plan, version, user.getName()));
    }
}
