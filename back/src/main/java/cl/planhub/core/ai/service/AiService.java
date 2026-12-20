package cl.planhub.core.ai.service;

import cl.planhub.core.ai.dto.ChatRequest;
import cl.planhub.core.ai.dto.AnalysisRequest.*;
import cl.planhub.core.plan.dto.RevisionView;
import cl.planhub.core.plan.service.PlanService;
import cl.planhub.core.project.service.ProjectService;
import java.io.IOException;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class AiService {
    private final PlanService plans;
    private final ProjectService projects;
    private final AgentClient agent;
    private final AnalysisRepository jobs;
    private final ActionRepository actions;
    private final ObjectMapper json;
    private final long maxBytes;

    public AiService(PlanService plans, ProjectService projects, AgentClient agent, AnalysisRepository jobs,
                     ActionRepository actions, ObjectMapper json, @Value("${planhub.ai.max-bytes}") long maxBytes) {
        this.plans = plans;
        this.projects = projects;
        this.agent = agent;
        this.jobs = jobs;
        this.actions = actions;
        this.json = json;
        this.maxBytes = maxBytes;
    }

    public boolean isConfigured() { return agent.configured(); }

    public record Status(UUID versionId, String state, JsonNode progress, String warning) {}
    public record Result(JsonNode document, JsonNode preview, List<AnalysisAction> decisions) {}

    private Status view(Analysis job) {
        return new Status(job.versionId, job.state,
            job.progressJson == null ? null : json.readTree(job.progressJson), job.warning);
    }

    private void edit(UUID plan, String user) {
        projects.requireEdit(plans.get(plan, user).projectId(), user);
    }

    public Status status(UUID plan, UUID version, String user) {
        plans.revision(plan, version, user);
        return jobs.findById(version).map(this::view).orElse(new Status(version, "not_started", null, null));
    }

    public Status start(UUID plan, UUID version, String user) {
        edit(plan, user);
        var revision = plans.revision(plan, version, user);
        agent.requireConfigured();
        if (!revision.filename().toLowerCase(Locale.ROOT).endsWith(".pdf"))
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "El agente solo acepta PDF");
        if (revision.sizeBytes() > maxBytes)
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "El PDF supera el límite del agente");
        var existing = jobs.findById(version);
        if (existing.isPresent()) return view(existing.get());

        // La PK por versión reserva el envío antes de abrir el PDF. Nunca repetir un POST por timeout.
        Analysis job;
        try {
            job = jobs.saveAndFlush(new Analysis(plan, version, user));
        } catch (DataIntegrityViolationException duplicate) {
            return view(jobs.findById(version).orElseThrow(() -> duplicate));
        }
        try {
            var file = plans.download(plan, user, version);
            try (var content = file.content()) {
                JsonNode receipt = agent.upload(file);
                String batch = receipt.path("batch_id").asString("");
                String doc = receipt.path("document_ids").path(0).asString("");
                if (batch.isBlank() || doc.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Recibo inválido");
                job.batchId = batch;
                job.agentDocumentId = doc;
                job.state = "queued";
                return view(jobs.saveAndFlush(job));
            }
        } catch (IOException | RuntimeException failure) {
            if (job.batchId == null) {
                job.state = "submission_error";
                job.warning = "Envío sin recibo. Comprueba el agente antes de repetir el proceso.";
                jobs.saveAndFlush(job);
            }
            if (failure instanceof ResponseStatusException status) throw status;
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Error al enviar la versión al agente");
        }
    }

    private Analysis load(UUID plan, UUID version, String user) {
        plans.revision(plan, version, user);
        return jobs.findById(version).filter(job -> plan.equals(job.documentId))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "Analiza esta versión primero"));
    }

    public Status retry(UUID plan, UUID version, String user, int page) {
        edit(plan, user);
        Analysis job = load(plan, version, user);
        if (Set.of("failed", "partial").contains(job.state) && job.progressJson != null) {
            for (JsonNode row : json.readTree(job.progressJson).path("pages")) {
                if (row.path("number").asInt() == page && "failed".equals(row.path("status").asString(""))) {
                    job.state = "retrying";
                    job = jobs.saveAndFlush(job);
                    try {
                        agent.retry(row.path("page_id").asString());
                    } finally {
                        job.state = "queued";
                        job.warning = null;
                        jobs.saveAndFlush(job);
                    }
                    return view(job);
                }
            }
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT, "La hoja no está en estado fallido");
    }

    public Result result(UUID plan, UUID version, String user) {
        Analysis job = load(plan, version, user);
        if (job.documentJson == null) throw pending();
        return new Result(json.readTree(job.documentJson),
            job.previewJson == null ? null : json.readTree(job.previewJson),
            actions.findByVersionIdAndKindOrderByCreatedAtAsc(version, "review"));
    }

    public byte[] issues(UUID plan, UUID version, String user) {
        byte[] bcf = load(plan, version, user).bcf;
        if (bcf == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Sin BCF disponible");
        return bcf;
    }

    private ResponseStatusException pending() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "La hoja aún no tiene una extracción disponible");
    }

    private JsonNode extraction(Analysis job, int number) {
        if (job.documentJson == null) throw pending();
        for (JsonNode row : json.readTree(job.documentJson).path("pages")) {
            if (row.path("page").asInt() == number && row.path("result").isObject()) return row.get("result");
        }
        throw pending();
    }

    private List<ChatRequest.Turn> chatHistory(List<ChatRequest.Turn> turns) {
        if (turns == null) return List.of();
        int length = 0;
        for (int i = 0; i < turns.size(); i++) {
            var turn = turns.get(i);
            String expected = i % 2 == 0 ? "user" : "assistant";
            if (turns.size() % 2 != 0 || !expected.equals(turn.role()))
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Historial de conversación inválido");
            length += turn.text().length();
        }
        int start = 0;
        while (length > 6000) {
            length -= turns.get(start).text().length() + turns.get(start + 1).text().length();
            start += 2;
        }
        return turns.subList(start, turns.size());
    }

    private JsonNode chatEvidence(JsonNode sheet) {
        var cited = new HashSet<String>();
        for (JsonNode finding : sheet.path("findings")) {
            for (JsonNode id : finding.path("evidence_ids")) cited.add(id.asString());
        }
        var evidence = json.createArrayNode();
        for (JsonNode source : sheet.path("evidence")) {
            if (!cited.contains(source.path("id").asString(""))) continue;
            var item = evidence.addObject();
            item.set("id", source.get("id"));
            if (source.has("region")) item.set("region", source.get("region"));
            var line = source.path("raw_value").asString("").lines().findFirst().orElse("");
            int length = Math.min(80, line.codePointCount(0, line.length()));
            item.put("raw_value", line.substring(0, line.offsetByCodePoints(0, length)));
            var tag = source.path("fields").path("tag");
            if (tag.isString()) item.putObject("fields").set("tag", tag);
        }
        return evidence;
    }

    public JsonNode chat(String user, ChatRequest question) {
        var history = chatHistory(question.history());
        UUID plan = question.planId();
        UUID version = question.versionId();
        if (version == null) {
            version = plans.history(plan, user).stream().max(Comparator.comparingInt(RevisionView::number))
                .orElseThrow(this::pending).id();
        }
        int page = question.page() == null ? 1 : question.page();
        var sheet = extraction(load(plan, version, user), page);
        Map<String,Object> payload = new HashMap<>();
        payload.put("question", question.message());
        payload.put("history", history);
        // Solo las propiedades de Sheet. No reenviar OCR, imágenes ni datos de cuenta.
        var context = json.createObjectNode();
        for (String field : List.of("page_id","page","source_sha256","tables","occurrences","findings",
                                    "incomplete_regions","title","document_type","counts")) {
            if (sheet.has(field)) context.set(field, sheet.get(field));
        }
        if (sheet.path("evidence").isArray()) context.set("evidence", chatEvidence(sheet));
        if (sheet.path("review").isObject()) {
            var review = json.createObjectNode();
            var repairs = json.createArrayNode();
            for (JsonNode repair : sheet.path("review").path("repairs")) {
                var item = json.createObjectNode();
                for (String field : List.of("evidence_id","region","kind","value","changed","note","requires_confirmation")) {
                    if (repair.has(field)) item.set(field, repair.get(field));
                }
                repairs.add(item);
            }
            review.set("repairs", repairs);
            context.set("review", review);
        }
        payload.put("extraction", context);
        if (question.focusTag() != null) payload.put("focus_tag", question.focusTag());
        var answer = agent.chat(payload);
        if (!answer.hasNonNull("answer") || !sheet.path("page_id").equals(answer.path("page_id")))
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Respuesta sin referencia a esta hoja");
        save(version, page, user, "chat", Map.of("question", question.message(), "response", answer));
        return answer;
    }

    public AnalysisAction review(UUID plan, UUID version, String user, Decision request) {
        edit(plan, user);
        var sheet = extraction(load(plan, version, user), request.page());
        if (request.action() == Action.CORRECT && (request.note() == null || request.note().isBlank()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Indica la corrección");
        for (JsonNode item : sheet.path("evidence")) {
            if (request.evidenceId().equals(item.path("id").asString("")))
                return save(version, request.page(), user, "review", request);
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Evidencia ajena a la hoja");
    }

    public JsonNode export(UUID plan, UUID version, String user, Export request) {
        edit(plan, user);
        var sheet = extraction(load(plan, version, user), request.page());
        Map<String, Action> decisions = new HashMap<>();
        for (var audit : actions.findByVersionIdAndKindOrderByCreatedAtAsc(version, "review")) {
            if (audit.page == request.page()) {
                var decision = json.readValue(audit.payload, Decision.class);
                decisions.put(decision.evidenceId(), decision.action());
            }
        }
        var confirmations = new ArrayList<Map<String, Object>>();
        for (var item : request.confirmations()) {
            if (!item.confirmSymbolAndIdentity() || decisions.getOrDefault(item.evidenceId(), Action.APPROVE) != Action.APPROVE)
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Evidencia pendiente de aprobación");
            confirmations.add(Map.of("asset_id", item.assetId(), "evidence_id", item.evidenceId(),
                "reviewer", user, "confirm_symbol_and_identity", true));
        }
        var output = agent.convert(Map.of("extraction", sheet, "confirmations", confirmations));
        if (!output.hasNonNull("ifc")) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "IFC ausente");
        save(version, request.page(), user, "ifc", Map.of("confirmations", confirmations, "output", output));
        return output;
    }

    private AnalysisAction save(UUID version, int page, String actor, String kind, Object value) {
        return actions.save(new AnalysisAction(version, page, actor, kind, json.writeValueAsString(value)));
    }
}
