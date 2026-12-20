package cl.planhub.core.project.repository;

import cl.planhub.core.project.entity.ProjectMember;

import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MemberRepository extends JpaRepository<ProjectMember, UUID> {
    Optional<ProjectMember> findByProjectIdAndProfileUsername(UUID projectId, String username);
    List<ProjectMember> findByProjectIdOrderByProfileUsernameAsc(UUID projectId);
}
