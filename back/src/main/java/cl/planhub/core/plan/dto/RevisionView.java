package cl.planhub.core.plan.dto;

import cl.planhub.core.plan.entity.PlanRevision;

import java.time.Instant;
import java.util.UUID;

public record RevisionView(UUID id, int number, String filename, String message, String author, Instant createdAt, long sizeBytes) {
    public static RevisionView from(PlanRevision revision) {
        return new RevisionView(revision.getId(), revision.getNumber(), revision.getFilename(), revision.getMessage(),
            revision.getAuthor(), revision.getCreatedAt(), revision.getSizeBytes());
    }
}