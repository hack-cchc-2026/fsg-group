package cl.planhub.core.collaboration.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record CommentRequest(UUID revisionId, @NotBlank @Size(max = 2000) String message) {}