package cl.planhub.core.ai.service;

import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AnalysisRepository extends JpaRepository<Analysis, UUID> {
    List<Analysis> findByStateIn(Collection<String> states);
}
