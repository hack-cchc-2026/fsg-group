package cl.planhub.core.project.entity;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "projects")
public class Project {
    @Id @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @Column(nullable = false, length = 100)
    private String name;
    @Column(length = 500)
    private String description;
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "parent_id")
    private Project parent;
    private Instant deletedAt;

    protected Project() {}
    public UUID getId() { return id; }
    public String getName() { return name; }
    public String getDescription() { return description; }
    public Project getParent() { return parent; }
    public boolean isDeleted() { return deletedAt != null; }
    public void delete() { deletedAt = Instant.now(); }
    public void update(String name, String description) {
        this.name = name;
        this.description = description;
    }
    public Project(String name, String description, Project parent) {
        this.name = name;
        this.description = description;
        this.parent = parent;
    }
}
