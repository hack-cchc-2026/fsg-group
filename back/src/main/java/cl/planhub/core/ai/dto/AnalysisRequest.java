package cl.planhub.core.ai.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

public final class AnalysisRequest {
    private AnalysisRequest() {}

    public record Decision(@Positive int page, @NotBlank @Size(max=64) String evidenceId,
                           @NotNull Action action, @Size(max=2000) String note) {}
    public enum Action { APPROVE, REJECT, CORRECT }

    public record Export(@Positive int page, @NotEmpty @Size(max=5000) List<@NotNull @Valid Confirmation> confirmations) {}
    public record Confirmation(@NotBlank @Size(max=64) String evidenceId,
                               @NotBlank @Size(max=100) String assetId,
                               @AssertTrue boolean confirmSymbolAndIdentity) {}
}
