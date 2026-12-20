package cl.planhub.core.collaboration.repository;

import cl.planhub.core.collaboration.entity.DocumentComment;

import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;

public interface CommentRepository extends JpaRepository<DocumentComment, UUID> {
    List<DocumentComment> findByDocumentIdOrderByCreatedAtAsc(UUID documentId);
}