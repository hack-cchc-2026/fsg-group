package cl.planhub.core.ai.service;

import java.nio.file.*;
import java.util.*;
import java.util.zip.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
    "spring.datasource.url=jdbc:h2:mem:bcfcheck;DB_CLOSE_DELAY=-1", "spring.datasource.username=sa",
    "spring.datasource.password=", "planhub.ai.base-url=", "planhub.ai.token=",
    "planhub.storage.provider=local", "planhub.recovery-dir=./target/empty-recovery",
    "planhub.admin.username=", "planhub.admin.email=", "planhub.admin.password="
})
@ActiveProfiles("local")
class AnalysisStorageTest {
    @Autowired AnalysisRepository jobs;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate db;

    @Test void storesLargeArchiveAndRecoversOnlyOnce(@TempDir Path root) throws Exception {
        var job = new Analysis(UUID.randomUUID(), UUID.randomUUID(), "editor");
        job.batchId = "a".repeat(32);
        job.agentDocumentId = "d";
        job.state = "running";
        jobs.saveAndFlush(job);
        Path dir = Files.createDirectory(root.resolve(job.batchId));
        Files.writeString(dir.resolve("listo.txt"), "d");
        Files.writeString(dir.resolve("estado.json"),
            "{\"batch_id\":\"" + job.batchId + "\",\"status\":\"completed\"}");
        Files.writeString(dir.resolve("documento.json"),
            "{\"batch_id\":\"" + job.batchId + "\",\"id\":\"d\",\"pages\":[{}]}");
        Files.writeString(dir.resolve("bim.json"), "{\"document_id\":\"d\"}");
        Path file = dir.resolve("hallazgos.bcfzip");
        try (var zip = new ZipOutputStream(Files.newOutputStream(file))) {
            zip.putNextEntry(new ZipEntry("bcf.version"));
            zip.write("2.1".getBytes());
            zip.putNextEntry(new ZipEntry("snapshot.png"));
            byte[] image = new byte[800000];
            new Random(7).nextBytes(image);
            zip.write(image);
        }
        assertTrue(Files.size(file) > 736209);
        var recovery = new LocalRecovery(jobs, json, root.toString());
        recovery.run(null);
        var stored = jobs.findById(job.versionId).orElseThrow();
        assertEquals("completed", stored.state);
        assertArrayEquals(Files.readAllBytes(file), stored.bcf);
        recovery.run(null);
        assertEquals(stored.lockVersion, jobs.findById(job.versionId).orElseThrow().lockVersion);
    }

    @Test void migrationExpandsLegacyColumn() throws Exception {
        db.execute("CREATE TABLE previous_analyses (bcf VARBINARY(255))");
        try (var input = getClass().getResourceAsStream("/fix-bcf-h2.sql")) {
            db.execute(new String(input.readAllBytes()).replace("plan_analyses", "previous_analyses"));
        }
        db.update("INSERT INTO previous_analyses (bcf) VALUES (?)", new byte[736209]);
        assertEquals(736209, db.queryForObject("SELECT OCTET_LENGTH(bcf) FROM previous_analyses", Integer.class));
    }
}
