package cl.planhub.core.project.entity;

public enum ProjectRole {
    RESPONSIBLE, ENGINEER, SUPERVISOR, FIELD, STAKEHOLDER;

    public boolean canManage() { return this == RESPONSIBLE; }
    public boolean canEditDocuments() { return this == RESPONSIBLE || this == ENGINEER; }
}