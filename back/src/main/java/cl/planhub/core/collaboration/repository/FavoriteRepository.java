package cl.planhub.core.collaboration.repository;

import cl.planhub.core.collaboration.entity.SavedDocument;

import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;

public interface FavoriteRepository extends JpaRepository<SavedDocument, UUID> {
    List<SavedDocument> findByProfileUsername(String username);
    Optional<SavedDocument> findByProfileUsernameAndDocumentId(String username, UUID documentId);
}
