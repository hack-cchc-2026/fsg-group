package cl.planhub.core.project.dto;

import cl.planhub.core.project.entity.ProjectMember;
import cl.planhub.core.project.entity.ProjectRole;

public record MemberView(String username, ProjectRole role) {
    public static MemberView from(ProjectMember member) {
        return new MemberView(member.getUsername(), member.getRole());
    }
}