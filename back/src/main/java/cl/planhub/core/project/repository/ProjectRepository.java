package cl.planhub.core.project.repository;

import cl.planhub.core.project.entity.Project;

import java.util.*;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.*;

public interface ProjectRepository extends JpaRepository<Project, UUID> {
    List<Project> findAllByDeletedAtIsNullOrderByNameAsc();
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Project p where p.id = :id and p.deletedAt is null")
    Optional<Project> lock(UUID id);
}
