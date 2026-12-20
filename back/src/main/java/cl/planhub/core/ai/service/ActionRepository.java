package cl.planhub.core.ai.service;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ActionRepository extends JpaRepository<AnalysisAction, UUID> {
    List<AnalysisAction> findByVersionIdAndKindOrderByCreatedAtAsc(UUID versionId, String kind);
}
