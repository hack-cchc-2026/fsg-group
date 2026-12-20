package cl.planhub.core.ai.service;

import java.io.IOException;
import java.nio.file.*;
import java.util.Set;
import java.util.zip.ZipFile;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

/** Recuperación local de copias verificadas por respaldar.py. No envía PDF ni consume API. */
@Component
@Profile("local")
public class LocalRecovery implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(LocalRecovery.class);
    private final ObjectMapper json;
    private final AnalysisRepository jobs;
    private final Path root;

    public LocalRecovery(AnalysisRepository jobs, ObjectMapper json,
            @Value("${planhub.recovery-dir:./data/recuperacion}") String directory) {
        this.jobs = jobs;
        this.json = json;
        root = Path.of(directory);
    }

    @Override
    public void run(ApplicationArguments args) throws IOException {
        if (!Files.isDirectory(root)) return;
        for (var job : jobs.findByStateIn(Set.of("queued", "running", "archiving", "lost"))) {
            if (job.batchId == null || !job.batchId.matches("[0-9a-f]{32}")) continue;
            Path dir = root.resolve(job.batchId);
            if (!Files.isRegularFile(dir.resolve("listo.txt"))) continue;
            var doc = Files.readString(dir.resolve("documento.json"));
            var status = Files.readString(dir.resolve("estado.json"));
            var preview = Files.readString(dir.resolve("bim.json"));
            var document = json.readTree(doc);
            var progress = json.readTree(status);
            String state = progress.path("status").asString("");
            if (!Set.of("completed", "partial").contains(state)
                    || !job.batchId.equals(progress.path("batch_id").asString(""))
                    || !job.batchId.equals(document.path("batch_id").asString(""))
                    || !job.agentDocumentId.equals(document.path("id").asString(""))
                    || !job.agentDocumentId.equals(json.readTree(preview).path("document_id").asString(""))
                    || !job.agentDocumentId.equals(Files.readString(dir.resolve("listo.txt")).strip())
                    || !document.path("pages").isArray() || document.path("pages").isEmpty()) {
                throw new IOException("El respaldo no coincide con la versión " + job.versionId);
            }
            var bcf = dir.resolve("hallazgos.bcfzip");
            try (var zip = new ZipFile(bcf.toFile())) {
                if (zip.getEntry("bcf.version") == null) throw new IOException("BCF incompleto");
            }
            job.bcf = Files.readAllBytes(bcf);
            job.documentJson = doc;
            job.progressJson = status;
            job.previewJson = preview;
            job.warning = null;
            job.state = state;
            jobs.saveAndFlush(job);
            log.info("Respaldo recuperado para versión {} ({} bytes BCF)", job.versionId, job.bcf.length);
        }
    }
}
