package cl.planhub.core.ai.service;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;

public interface ReviewRepository extends JpaRepository<VersionReview, UUID> {
    List<VersionReview> findByStateIn(Collection<String> states);
    Optional<VersionReview> findFirstByDocumentIdAndVersionIdIsNullOrderByCreatedAtDesc(UUID documentId);
    Optional<VersionReview> findFirstByVersionIdOrderByCreatedAtDesc(UUID versionId);
}
