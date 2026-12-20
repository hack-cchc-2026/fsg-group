package cl.planhub.core.ai.service;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Versión propuesta. Hestia la compara con la vigente antes de que alguien confirme la subida. */
@Entity
@Table(name = "plan_version_reviews")
public class VersionReview {
    @Id UUID id;
    @Version Long lockVersion;
    @Column(nullable = false) UUID documentId;
    @Column(nullable = false) UUID baseVersionId;
    // Queda vacío hasta que se confirma la subida.
    UUID versionId;
    @Column(nullable = false) String actor;
    @Column(nullable = false) Instant createdAt;
    @Column(nullable = false) String state;
    @Column(nullable = false) String filename;
    @Column(nullable = false) String storageKey;
    @Column(nullable = false) long sizeBytes;
    @Column(nullable = false, length = 250) String message;
    String batchId;
    String agentDocumentId;
    @Column(columnDefinition = "text") String progressJson;
    @Column(columnDefinition = "text") String documentJson;
    @Column(columnDefinition = "text") String previewJson;
    @Column(columnDefinition = "bytea") byte[] bcf;
    @Column(columnDefinition = "text") String comparisonJson;
    String warning;

    protected VersionReview() {}
    VersionReview(UUID documentId, UUID baseVersionId, String actor, String filename, String storageKey,
                  long sizeBytes, String message) {
        this.id = UUID.randomUUID();
        this.documentId = documentId;
        this.baseVersionId = baseVersionId;
        this.actor = actor;
        this.filename = filename;
        this.storageKey = storageKey;
        this.sizeBytes = sizeBytes;
        this.message = message;
        this.createdAt = Instant.now();
        this.state = "submitting";
    }
}
