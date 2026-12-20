package cl.planhub.core.project.controller;

import cl.planhub.core.project.service.ProjectService;
import cl.planhub.core.project.dto.ProjectView;
import cl.planhub.core.project.dto.MemberView;
import cl.planhub.core.project.dto.ProjectRequest;
import cl.planhub.core.project.dto.MembershipRequest;

import jakarta.validation.Valid;
import java.security.Principal;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/projects")
public class ProjectController {
    private final ProjectService projects;
    public ProjectController(ProjectService projects) { this.projects = projects; }

    @GetMapping
    public List<ProjectView> list(Principal user) { return projects.list(user.getName()); }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public ProjectView create(Principal user, @Valid @RequestBody ProjectRequest input) {
        return projects.create(user.getName(), null, input.name(), input.description());
    }

    @PostMapping("/{id}/subprojects")
    @ResponseStatus(HttpStatus.CREATED)
    public ProjectView subproject(@PathVariable UUID id, Principal user, @Valid @RequestBody ProjectRequest input) {
        return projects.create(user.getName(), id, input.name(), input.description());
    }

    @PatchMapping("/{id}")
    public ProjectView update(@PathVariable UUID id, Principal user, @Valid @RequestBody ProjectRequest input) {
        return projects.update(id, user.getName(), input.name(), input.description());
    }

    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable UUID id, Principal user) { projects.delete(id, user.getName()); }

    @GetMapping("/{id}/members")
    public List<MemberView> members(@PathVariable UUID id, Principal user) {
        return projects.members(id, user.getName());
    }

    @PutMapping("/{id}/members/{username}")
    public MemberView assign(@PathVariable UUID id, @PathVariable String username,
        Principal user, @Valid @RequestBody MembershipRequest input) {
        return projects.assign(id, user.getName(), username, input.role());
    }

    @DeleteMapping("/{id}/members/{username}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void remove(@PathVariable UUID id, @PathVariable String username, Principal user) {
        projects.remove(id, user.getName(), username);
    }
}
