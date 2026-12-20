package cl.planhub.core.ai.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

public record ChatRequest(@NotNull UUID planId, @NotBlank @Size(min = 3, max = 500) String message,
                          UUID versionId, @jakarta.validation.constraints.Positive Integer page,
                          @Size(max = 64) String focusTag,
                          @Size(max = 12) List<@NotNull @Valid Turn> history) {
    public record Turn(@NotNull @Pattern(regexp = "user|assistant") String role,
                       @NotBlank @Size(max = 4000) String text) {}
}
