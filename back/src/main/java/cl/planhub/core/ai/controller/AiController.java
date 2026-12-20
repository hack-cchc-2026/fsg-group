package cl.planhub.core.ai.controller;

import cl.planhub.core.ai.dto.ChatRequest;
import tools.jackson.databind.JsonNode;
import cl.planhub.core.ai.service.AiService;
import jakarta.validation.Valid;
import java.security.Principal;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/chat")
public class AiController {
    private final AiService ai;

    public AiController(AiService ai) {
        this.ai = ai;
    }

    @PostMapping
    public JsonNode chat(Principal user, @Valid @RequestBody ChatRequest question) {
        return ai.chat(user.getName(), question);
    }

    @GetMapping("/status")
    public Map<String, Boolean> status() {
        return Map.of("configured", ai.isConfigured());
    }
}
