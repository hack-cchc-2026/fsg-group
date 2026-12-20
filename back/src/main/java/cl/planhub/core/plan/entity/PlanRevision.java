package cl.planhub.core.plan.entity;

import cl.planhub.core.user.entity.Account;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "document_versions", uniqueConstraints = @UniqueConstraint(columnNames = {"document_id", "revision_number"}))
public class PlanRevision {
    @Id @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Column(name = "document_id", nullable = false)
    private UUID planId;
    @Column(name = "revision_number", nullable = false)
    private int number;
    @Column(nullable = false, length = 200)
    private String filename;
    @Column(nullable = false, length = 250)
    private String message;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "author_id", nullable = false)
    private Account author;
    @Column(nullable = false)
    private Instant createdAt;
    @Column(nullable = false, unique = true)
    private String storageKey;
    private long sizeBytes;

    protected PlanRevision() {}
    public PlanRevision(Plan plan, String filename, String message, Account author, String storageKey, long sizeBytes) {
        this.planId = plan.getId();
        this.number = plan.nextRevisionNumber();
        this.filename = filename;
        this.message = message;
        this.author = author;
        this.storageKey = storageKey;
        this.sizeBytes = sizeBytes;
        this.createdAt = Instant.now();
    }
    public UUID getId() { return id; }
    public int getNumber() { return number; }
    public String getFilename() { return filename; }
    public String getMessage() { return message; }
    public String getAuthor() { return author.getUsername(); }
    public Instant getCreatedAt() { return createdAt; }
    public String getStorageKey() { return storageKey; }
    public long getSizeBytes() { return sizeBytes; }
}
