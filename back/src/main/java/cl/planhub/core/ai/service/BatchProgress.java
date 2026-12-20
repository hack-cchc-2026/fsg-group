package cl.planhub.core.ai.service;

import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Optional;
import java.util.Set;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

final class BatchProgress {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Set<String> STATES = Set.of("queued", "running", "completed", "partial", "failed");
    private final AgentClient agent;
    private final Clock clock;

    BatchProgress(AgentClient agent, Clock clock) {
        this.agent = agent;
        this.clock = clock;
    }

    Optional<JsonNode> status(String batchId, String progressJson, Instant createdAt) {
        JsonNode response;
        try {
            response = agent.status(batchId);
        } catch (ResponseStatusException failure) {
            // Otro core puede estar atendiendo el lote con su propio agente.
            if (failure.getStatusCode().value() == 410 &&
                lastCheck(progressJson, createdAt).isAfter(clock.instant().minusSeconds(60)))
                return Optional.empty();
            throw failure;
        }
        if (!(response instanceof ObjectNode progress) || !batchId.equals(progress.path("batch_id").asString("")) ||
            !STATES.contains(progress.path("status").asString("")))
            throw new IllegalStateException("Lote inesperado");
        progress.put("checked_at", clock.instant().toString());
        return Optional.of(progress);
    }

    private Instant lastCheck(String progressJson, Instant createdAt) {
        if (progressJson == null || progressJson.isBlank()) return createdAt;
        try {
            var checked = JSON.readTree(progressJson).path("checked_at");
            return checked.isString() ? Instant.parse(checked.asString()) : createdAt;
        } catch (JacksonException | DateTimeParseException invalid) {
            return createdAt;
        }
    }
}
