package cl.planhub.core.project.dto;

import java.util.UUID;

public record ProjectView(UUID id, UUID parentId, String name, String description, String role,
                          boolean canManage, boolean canEditDocuments) {}