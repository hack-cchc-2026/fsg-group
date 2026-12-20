package cl.planhub.core.collaboration.entity;

import cl.planhub.core.user.entity.Account;
import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "saved_documents", uniqueConstraints = @UniqueConstraint(columnNames = {"profile_id", "document_id"}))
public class SavedDocument {
    @Id @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "profile_id", nullable = false)
    private Account profile;
    @Column(name = "document_id", nullable = false)
    private UUID documentId;

    protected SavedDocument() {}
    public SavedDocument(Account profile, UUID documentId) { this.profile = profile; this.documentId = documentId; }
    public UUID getDocumentId() { return documentId; }
}
