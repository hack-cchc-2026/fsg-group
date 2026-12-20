package cl.planhub.core.project.service;

import cl.planhub.core.project.entity.Project;
import cl.planhub.core.project.entity.ProjectMember;
import cl.planhub.core.project.entity.ProjectRole;
import cl.planhub.core.project.repository.ProjectRepository;
import cl.planhub.core.project.repository.MemberRepository;
import cl.planhub.core.project.dto.ProjectView;
import cl.planhub.core.project.dto.MemberView;

import cl.planhub.core.user.service.AccountService;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class ProjectService {
    private final ProjectRepository projects;
    private final MemberRepository members;
    private final AccountService accounts;

    public ProjectService(ProjectRepository projects, MemberRepository members, AccountService accounts) {
        this.projects = projects;
        this.members = members;
        this.accounts = accounts;
    }

    private Project find(UUID id) {
        return projects.findById(id).filter(this::visible).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    private boolean visible(Project project) {
        return !project.isDeleted() && (project.getParent() == null || !project.getParent().isDeleted());
    }

    private ProjectRole directRole(UUID id, String user) {
        return members.findByProjectIdAndProfileUsername(id, user).map(ProjectMember::getRole).orElse(null);
    }

    // The parent responsible manages its direct subprojects. Other roles are explicit.
    private Access access(Project project, String user, boolean admin) {
        if (!visible(project)) return null;
        if (admin) return new Access("ADMIN", true, true);
        ProjectRole role = directRole(project.getId(), user);
        if (project.getParent() != null && directRole(project.getParent().getId(), user) == ProjectRole.RESPONSIBLE) {
            role = ProjectRole.RESPONSIBLE;
        }
        if (role == null) return null;
        return new Access(role.name(), role.canManage(), role.canEditDocuments());
    }

    private Access require(UUID id, String user) {
        Access result = access(find(id), user, accounts.isAdmin(user));
        if (result == null) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        return result;
    }

    public void requireRead(UUID id, String user) { require(id, user); }

    public boolean canRead(UUID id, String user) {
        return projects.findById(id).map(p -> access(p, user, accounts.isAdmin(user)) != null).orElse(false);
    }

    public void requireEdit(UUID id, String user) {
        if (!require(id, user).canEditDocuments()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    public void requireManage(UUID id, String user) {
        if (!require(id, user).canManage()) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    public void requireSubproject(UUID id) {
        if (find(id).getParent() == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Selecciona un subproyecto");
    }

    public List<ProjectView> list(String user) {
        boolean admin = accounts.isAdmin(user);
        return projects.findAllByDeletedAtIsNullOrderByNameAsc().stream()
            .map(p -> view(p, access(p, user, admin)))
            .filter(Objects::nonNull).toList();
    }

    public ProjectView get(UUID id, String user) {
        return view(find(id), require(id, user));
    }

    @Transactional
    public ProjectView create(String user, UUID parentId, String name, String description) {
        Project parent = null;
        if (parentId == null) {
            accounts.requireAdmin(user);
        } else {
            requireManage(parentId, user);
            parent = projects.lock(parentId).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            requireManage(parentId, user);
            if (parent.getParent() != null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Solo se admiten dos niveles");
        }
        Project project = projects.save(new Project(name, description, parent));
        if (!accounts.isAdmin(user)) members.save(new ProjectMember(project, accounts.require(user), ProjectRole.RESPONSIBLE));
        return view(project, access(project, user, accounts.isAdmin(user)));
    }

    @Transactional
    public ProjectView update(UUID id, String user, String name, String description) {
        Project project = projects.lock(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        requireManage(id, user);
        if (project.getParent() == null) accounts.requireAdmin(user);
        project.update(name, description);
        return view(project, require(id, user));
    }

    @Transactional
    public void delete(UUID id, String user) {
        Project project = projects.lock(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        requireManage(id, user);
        if (project.getParent() == null) accounts.requireAdmin(user);
        project.delete();
    }

    public List<MemberView> members(UUID id, String user) {
        requireManage(id, user);
        return members.findByProjectIdOrderByProfileUsernameAsc(id).stream().map(MemberView::from).toList();
    }

    @Transactional
    public MemberView assign(UUID id, String actor, String username, ProjectRole role) {
        Project project = projects.lock(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        requireManage(id, actor);
        var profile = accounts.require(username);
        ProjectMember member = members.findByProjectIdAndProfileUsername(id, username)
            .orElseGet(() -> new ProjectMember(project, profile, role));
        member.changeRole(role);
        return MemberView.from(members.save(member));
    }

    @Transactional
    public void remove(UUID id, String actor, String username) {
        projects.lock(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        requireManage(id, actor);
        members.findByProjectIdAndProfileUsername(id, username).ifPresent(members::delete);
    }

    private ProjectView view(Project project, Access access) {
        if (access == null) return null;
        return new ProjectView(project.getId(), project.getParent() == null ? null : project.getParent().getId(), project.getName(),
            project.getDescription(), access.role(), access.canManage(), access.canEditDocuments());
    }

    private record Access(String role, boolean canManage, boolean canEditDocuments) {}
}
