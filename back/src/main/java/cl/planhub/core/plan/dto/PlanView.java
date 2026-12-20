package cl.planhub.core.plan.dto;

import cl.planhub.core.plan.entity.Plan;

import java.util.UUID;

public record PlanView(UUID id, UUID projectId, String name, String description, int revisionCount, String fileType) {
    public static PlanView from(Plan plan) {
        return new PlanView(plan.getId(), plan.getProjectId(), plan.getName(), plan.getDescription(), plan.getRevisionCount(), plan.getFileType());
    }
}
