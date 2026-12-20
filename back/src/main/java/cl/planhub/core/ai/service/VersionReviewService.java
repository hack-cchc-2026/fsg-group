package cl.planhub.core.ai.service;

import cl.planhub.core.collaboration.service.CollaborationService;
import cl.planhub.core.plan.dto.PlanDownload;
import cl.planhub.core.plan.dto.RevisionView;
import cl.planhub.core.plan.service.PlanService;
import cl.planhub.core.project.service.ProjectService;
import java.io.IOException;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Revisión previa de una versión. El PDF propuesto se lee y se compara con la versión vigente.
 * Recién al confirmar se registra la versión, con su lectura y la observación de los cambios.
 */
@Service
public class VersionReviewService {
    private static final Logger log = LoggerFactory.getLogger(VersionReviewService.class);
    private static final Set<String> ACTIVE = Set.of("queued", "running", "archiving");
    private final PlanService plans;
    private final ProjectService projects;
    private final CollaborationService comments;
    private final AgentClient agent;
    private final BatchProgress batches;
    private final AnalysisRepository jobs;
    private final ReviewRepository reviews;
    private final ObjectMapper json;
    private final long maxBytes;

    @Autowired
    public VersionReviewService(PlanService plans, ProjectService projects, CollaborationService comments,
                                AgentClient agent, AnalysisRepository jobs, ReviewRepository reviews,
                                ObjectMapper json, @Value("${planhub.ai.max-bytes}") long maxBytes) {
        this(plans, projects, comments, agent, jobs, reviews, json, maxBytes, Clock.systemUTC());
    }

    VersionReviewService(PlanService plans, ProjectService projects, CollaborationService comments,
                         AgentClient agent, AnalysisRepository jobs, ReviewRepository reviews,
                         ObjectMapper json, long maxBytes, Clock clock) {
        this.plans = plans;
        this.projects = projects;
        this.comments = comments;
        this.agent = agent;
        this.batches = new BatchProgress(agent, clock);
        this.jobs = jobs;
        this.reviews = reviews;
        this.json = json;
        this.maxBytes = maxBytes;
    }

    public record View(UUID id, UUID baseVersionId, UUID versionId, String state, String filename, long sizeBytes,
                       String message, String actor, Instant createdAt, JsonNode progress, JsonNode comparison,
                       String warning) {}

    private View view(VersionReview review) {
        return new View(review.id, review.baseVersionId, review.versionId, review.state, review.filename,
            review.sizeBytes, review.message, review.actor, review.createdAt,
            review.progressJson == null ? null : json.readTree(review.progressJson),
            review.comparisonJson == null ? null : json.readTree(review.comparisonJson), review.warning);
    }

    private RevisionView latest(UUID plan, String user) {
        return plans.history(plan, user).stream().max(Comparator.comparingInt(RevisionView::number))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, "El plano aún no tiene versiones."));
    }

    private VersionReview pending(UUID plan, UUID id, String user) {
        projects.requireEdit(plans.get(plan, user).projectId(), user);
        return reviews.findById(id).filter(review -> plan.equals(review.documentId) && review.versionId == null)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    /** Guarda el PDF propuesto y lo envía al agente. La lectura consume API igual que un análisis. */
    public View start(UUID plan, String user, MultipartFile file, String message) {
        projects.requireEdit(plans.get(plan, user).projectId(), user);
        agent.requireConfigured();
        if (file.getSize() > maxBytes)
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "El PDF supera el límite del agente.");
        if (reviews.findFirstByDocumentIdAndVersionIdIsNullOrderByCreatedAtDesc(plan).isPresent())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Ya hay una versión en revisión. Confírmala o descártala.");
        var base = latest(plan, user);
        if (jobs.findById(base.id()).filter(job -> job.documentJson != null).isEmpty())
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Analiza primero la versión vigente para poder comparar.");
        var staged = plans.stage(plan, user, file);
        VersionReview review;
        try {
            review = reviews.saveAndFlush(new VersionReview(plan, base.id(), user, staged.filename(), staged.key(),
                staged.size(), message.strip()));
        } catch (RuntimeException failure) {
            plans.unstage(staged.key());
            throw failure;
        }
        try (var content = file.getInputStream()) {
            JsonNode receipt = agent.upload(new PlanDownload(staged.filename(), staged.size(), "application/pdf", content));
            String batch = receipt.path("batch_id").asString("");
            String doc = receipt.path("document_ids").path(0).asString("");
            if (batch.isBlank() || doc.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Recibo inválido");
            review.batchId = batch;
            review.agentDocumentId = doc;
            review.state = "queued";
            return view(reviews.saveAndFlush(review));
        } catch (IOException | RuntimeException failure) {
            // Sin recibo no hay lectura que esperar. La subida sin revisión sigue disponible.
            reviews.deleteById(review.id);
            plans.unstage(staged.key());
            if (failure instanceof ResponseStatusException status) throw status;
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "No se pudo enviar la versión al agente.");
        }
    }

    public Optional<View> open(UUID plan, String user) {
        plans.get(plan, user);
        return reviews.findFirstByDocumentIdAndVersionIdIsNullOrderByCreatedAtDesc(plan).map(this::view);
    }

    /** Comparación guardada de una versión que se confirmó con revisión previa. */
    public Optional<JsonNode> changes(UUID plan, UUID version, String user) {
        plans.revision(plan, version, user);
        return reviews.findFirstByVersionIdOrderByCreatedAtDesc(version)
            .filter(review -> review.comparisonJson != null).map(review -> json.readTree(review.comparisonJson));
    }

    // Igual que AnalysisMonitor, no mantiene una transacción mientras espera a FastAPI.
    @Scheduled(fixedDelayString = "${planhub.ai.poll-ms:3000}")
    public void poll() {
        if (!agent.configured()) return;
        for (var review : reviews.findByStateIn(ACTIVE)) {
            try {
                if (!refresh(review)) continue;
            } catch (ResponseStatusException failure) {
                if (failure.getStatusCode().value() == 410) review.state = "lost";
                review.warning = failure.getReason();
            } catch (RuntimeException failure) {
                log.warn("Respuesta inválida para la revisión {} ({})", review.id, failure.getClass().getSimpleName());
                review.warning = "No se pudo comprobar la lectura. Se repetirá la consulta.";
            }
            try {
                reviews.saveAndFlush(review);
            } catch (RuntimeException failure) {
                log.warn("No se guardó el avance de la revisión {} ({})", review.id, failure.getClass().getSimpleName());
            }
        }
    }

    private boolean refresh(VersionReview review) {
        if (review.documentJson == null) {
            var result = batches.status(review.batchId, review.progressJson, review.createdAt);
            if (result.isEmpty()) return false;
            var progress = result.get();
            String state = progress.path("status").asString("");
            review.warning = null;
            review.progressJson = progress.toString();
            if (state.equals("failed")) {
                review.state = "failed";
                review.warning = "El agente no pudo leer el PDF.";
                return true;
            }
            if (!state.equals("completed") && !state.equals("partial")) {
                review.state = state;
                return true;
            }
            review.state = "archiving";
            JsonNode doc = agent.document(review.agentDocumentId);
            if (!review.agentDocumentId.equals(doc.path("id").asString("")) || !doc.path("pages").isArray())
                throw new IllegalStateException("Documento inesperado");
            review.previewJson = agent.preview(review.agentDocumentId).toString();
            boolean findings = false;
            for (var page : doc.path("pages")) {
                if (page.path("result").path("findings").size() != 0) findings = true;
            }
            review.bcf = findings ? agent.bcf(review.agentDocumentId) : null;
            // Se asigna al final. Si algo falla antes, la próxima consulta repite el archivo completo.
            review.documentJson = doc.toString();
        }
        compare(review);
        review.state = "ready";
        return true;
    }

    private void compare(VersionReview review) {
        var base = jobs.findById(review.baseVersionId).filter(job -> job.documentJson != null);
        if (base.isEmpty()) {
            review.warning = "La versión vigente ya no tiene lectura para comparar.";
            return;
        }
        try {
            var output = agent.compare(Map.of("previous", sheets(base.get().documentJson),
                "current", sheets(review.documentJson)));
            if (!output.hasNonNull("observation")) throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Comparación inválida");
            review.comparisonJson = output.toString();
            review.warning = null;
        } catch (ResponseStatusException failure) {
            // La lectura ya está guardada. Sin comparación igual se puede confirmar la subida.
            review.warning = "El agente no pudo comparar las versiones.";
        }
    }

    private List<JsonNode> sheets(String document) {
        var pages = new ArrayList<JsonNode>();
        for (JsonNode row : json.readTree(document).path("pages")) {
            pages.add(row.path("result").isObject() ? row.get("result")
                : json.createObjectNode().put("page", row.path("page").asInt()));
        }
        return pages;
    }

    /** Registra la versión con el PDF ya guardado, su lectura y la observación. No vuelve a consumir API. */
    @Transactional
    public RevisionView confirm(UUID plan, UUID id, String user, String observation) {
        var review = pending(plan, id, user);
        if (ACTIVE.contains(review.state) || review.state.equals("submitting"))
            throw new ResponseStatusException(HttpStatus.CONFLICT, "La revisión sigue en curso.");
        var base = latest(plan, user);
        if (!base.id().equals(review.baseVersionId))
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "El plano ya tiene una versión más reciente. Descarta esta revisión y vuelve a subir el PDF.");
        var revision = plans.publish(plan, user,
            new PlanService.Staged(review.filename, review.storageKey, review.sizeBytes), review.message);
        if (review.documentJson != null) {
            var job = new Analysis(plan, revision.id(), review.actor);
            job.batchId = review.batchId;
            job.agentDocumentId = review.agentDocumentId;
            job.progressJson = review.progressJson;
            job.documentJson = review.documentJson;
            job.previewJson = review.previewJson;
            job.bcf = review.bcf;
            job.state = json.readTree(review.progressJson).path("status").asString("completed");
            jobs.save(job);
        }
        if (observation != null && !observation.isBlank()) {
            // La primera línea distingue en la interfaz la observación que nació de la comparación.
            String head = review.comparisonJson == null ? ""
                : "Hestia · versión " + revision.number() + " comparada con la versión " + base.number() + "\n";
            comments.comment(plan, revision.id(), user, head + observation.strip());
        }
        review.versionId = revision.id();
        review.state = "confirmed";
        review.documentJson = null;
        review.previewJson = null;
        review.bcf = null;
        reviews.save(review);
        return revision;
    }

    public void discard(UUID plan, UUID id, String user) {
        var review = pending(plan, id, user);
        reviews.deleteById(review.id);
        plans.unstage(review.storageKey);
    }
}
