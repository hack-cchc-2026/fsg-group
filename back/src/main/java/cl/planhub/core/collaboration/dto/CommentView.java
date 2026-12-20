package cl.planhub.core.collaboration.dto;

import cl.planhub.core.collaboration.entity.DocumentComment;
import java.time.Instant;
import java.util.UUID;

public record CommentView(UUID id, UUID revisionId, String author, String message, Instant createdAt) {
    public static CommentView from(DocumentComment comment) {
        return new CommentView(comment.getId(), comment.getRevisionId(), comment.getAuthor(),
            comment.getMessage(), comment.getCreatedAt());
    }
}