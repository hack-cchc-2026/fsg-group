package cl.planhub.core.ai.service;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "plan_analyses")
public class Analysis {
    @Id UUID versionId;
    @Version Long lockVersion;
    @Column(nullable = false) UUID documentId;
    @Column(nullable = false) String actor;
    @Column(nullable = false) Instant createdAt;
    @Column(nullable = false) String state;
    String batchId;
    String agentDocumentId;
    @Column(columnDefinition = "text") String progressJson;
    @Column(columnDefinition = "text") String documentJson;
    @Column(columnDefinition = "text") String previewJson;
    // H2 asigna VARBINARY(255) a byte[] por defecto. BYTEA admite el ZIP en H2 y PostgreSQL.
    @Column(columnDefinition = "bytea") byte[] bcf;
    String warning;

    protected Analysis() {}
    Analysis(UUID documentId, UUID versionId, String actor) {
        this.documentId = documentId;
        this.versionId = versionId;
        this.actor = actor;
        this.createdAt = Instant.now();
        this.state = "submitting";
    }
}
