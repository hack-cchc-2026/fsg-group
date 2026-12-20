package cl.planhub.core.plan.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "documents")
public class Plan {
    @Id @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Column(nullable = false)
    private UUID projectId;
    @Column(nullable = false, length = 100)
    private String name;
    @Column(length = 500)
    private String description;
    private int revisionCount;
    private Instant deletedAt;
    @Column(length = 3)
    private String fileType;

    protected Plan() {}
    public Plan(UUID projectId, String name, String description) {
        this.projectId = projectId;
        this.name = name;
        this.description = description;
    }
    public UUID getId() { return id; }
    public UUID getProjectId() { return projectId; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public int getRevisionCount() { return revisionCount; }
    public String getFileType() { return fileType; }
    public void setFileType(String type) { this.fileType = type; }
    public void delete() { this.deletedAt = Instant.now(); }

    public void updateMetadata(String name, String description) {
        this.name = name;
        this.description = description;
    }

    int nextRevisionNumber() { return ++revisionCount; }
}
