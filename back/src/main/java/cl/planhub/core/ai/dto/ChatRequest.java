package cl.planhub.core.ai.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.UUID;

public record ChatRequest(@NotNull UUID planId, @NotBlank @Size(min = 3, max = 500) String message,
                          UUID versionId, @jakarta.validation.constraints.Positive Integer page,
                          @Size(max = 64) String focusTag) {}