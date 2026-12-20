package cl.planhub.core.collaboration.entity;

import cl.planhub.core.user.entity.Account;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "comments")
public class DocumentComment {
    @Id @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Column(name = "document_id", nullable = false)
    private UUID documentId;
    @Column(name = "revision_id")
    private UUID revisionId;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "author_id", nullable = false)
    private Account author;
    @Column(nullable = false, length = 2000)
    private String message;
    @Column(nullable = false)
    private Instant createdAt;

    protected DocumentComment() {}
    public DocumentComment(UUID documentId, UUID revisionId, Account author, String message) {
        this.documentId = documentId;
        this.revisionId = revisionId;
        this.author = author;
        this.message = message;
        this.createdAt = Instant.now();
    }
    public UUID getId() { return id; }
    public UUID getRevisionId() { return revisionId; }
    public String getAuthor() { return author.getUsername(); }
    public String getMessage() { return message; }
    public Instant getCreatedAt() { return createdAt; }
}
