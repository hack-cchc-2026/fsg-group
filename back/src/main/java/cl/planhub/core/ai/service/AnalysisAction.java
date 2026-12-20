package cl.planhub.core.ai.service;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/** Historial inmutable. Una revisión humana nunca cambia la extracción original. */
@Entity
@Table(name = "plan_analysis_actions")
public class AnalysisAction {
    @Id @GeneratedValue(strategy = GenerationType.UUID) public UUID id;
    @Column(nullable = false) public UUID versionId;
    @Column(nullable = false) public int page;
    @Column(nullable = false) public String actor;
    @Column(nullable = false) public String kind;
    @Column(nullable = false) public Instant createdAt;
    @Column(columnDefinition = "text", nullable = false) public String payload;

    protected AnalysisAction() {}
    AnalysisAction(UUID version, int page, String actor, String kind, String payload) {
        this.versionId = version;
        this.page = page;
        this.actor = actor;
        this.kind = kind;
        this.payload = payload;
        this.createdAt = Instant.now();
    }
}
