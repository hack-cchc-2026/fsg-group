package cl.planhub.core.project.dto;

import cl.planhub.core.project.entity.ProjectRole;
import jakarta.validation.constraints.NotNull;

public record MembershipRequest(@NotNull ProjectRole role) {}