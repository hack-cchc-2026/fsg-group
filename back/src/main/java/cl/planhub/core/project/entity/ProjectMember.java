package cl.planhub.core.project.entity;

import cl.planhub.core.user.entity.Account;
import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "project_members", uniqueConstraints = @UniqueConstraint(columnNames = {"project_id", "profile_id"}))
public class ProjectMember {
    @Id @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "project_id")
    private Project project;
    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "profile_id", nullable = false)
    private Account profile;
    @Enumerated(EnumType.STRING) @Column(nullable = false, length = 32)
    private ProjectRole role;

    protected ProjectMember() {}
    public ProjectMember(Project project, Account profile, ProjectRole role) {
        this.project = project;
        this.profile = profile;
        this.role = role;
    }
    public String getUsername() { return profile.getUsername(); }
    public ProjectRole getRole() { return role; }
    public void changeRole(ProjectRole role) { this.role = role; }
}
