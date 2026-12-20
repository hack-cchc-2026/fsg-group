package cl.planhub.core.ai.service;

import java.time.Clock;
import java.util.Set;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

@Component
@EnableScheduling
public class AnalysisMonitor {
    private static final Logger log = LoggerFactory.getLogger(AnalysisMonitor.class);
    private final AnalysisRepository jobs;
    private final AgentClient agent;
    private final BatchProgress batches;

    @Autowired
    public AnalysisMonitor(AnalysisRepository jobs, AgentClient agent) {
        this(jobs, agent, Clock.systemUTC());
    }

    AnalysisMonitor(AnalysisRepository jobs, AgentClient agent, Clock clock) {
        this.jobs = jobs;
        this.agent = agent;
        this.batches = new BatchProgress(agent, clock);
    }

    // No mantiene una transacción ni una conexión a PostgreSQL mientras espera a FastAPI.
    @Scheduled(fixedDelayString = "${planhub.ai.poll-ms:3000}")
    public void poll() {
        if (!agent.configured()) return;
        for (var job : jobs.findByStateIn(Set.of("queued", "running", "retrying", "archiving"))) {
            try {
                var progress = batches.status(job.batchId, job.progressJson, job.createdAt);
                if (progress.isEmpty()) continue;
                refresh(job, progress.get());
            } catch (ResponseStatusException failure) {
                if (failure.getStatusCode().value() == 410) job.state = "lost";
                job.warning = failure.getReason();
            } catch (RuntimeException failure) {
                log.warn("Respuesta inválida para versión {} ({})", job.versionId, failure.getClass().getSimpleName());
                job.warning = "No se pudo comprobar el lote. Se repetirá la consulta.";
            }
            try {
                jobs.saveAndFlush(job);
            } catch (RuntimeException failure) {
                log.warn("No se guardó el avance {} ({})", job.versionId, failure.getClass().getSimpleName());
            }
        }
    }

    private void refresh(Analysis job, JsonNode progress) {
        String state = progress.path("status").asString("");
        job.warning = null;
        job.progressJson = progress.toString();
        if (!state.equals("completed") && !state.equals("partial")) {
            job.state = state;
            return;
        }
        job.state = "archiving";
        JsonNode doc = agent.document(job.agentDocumentId);
        if (!job.agentDocumentId.equals(doc.path("id").asString("")) || !doc.path("pages").isArray())
            throw new IllegalStateException("Documento inesperado");
        job.documentJson = doc.toString();
        job.previewJson = agent.preview(job.agentDocumentId).toString();
        boolean findings = false;
        for (var page : doc.path("pages")) {
            if (page.path("result").path("findings").size() != 0) findings = true;
        }
        job.bcf = findings ? agent.bcf(job.agentDocumentId) : null;
        job.state = state;
    }
}
