package cl.planhub.core.plan.repository;

import cl.planhub.core.plan.entity.Plan;

import jakarta.persistence.LockModeType;
import java.util.*;
import org.springframework.data.jpa.repository.*;

public interface PlanRepository extends JpaRepository<Plan, UUID> {
    List<Plan> findByProjectIdAndDeletedAtIsNullOrderByName(UUID projectId);
    Optional<Plan> findByIdAndDeletedAtIsNull(UUID id);
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Plan p where p.id = :id and p.deletedAt is null")
    Optional<Plan> lock(UUID id);
}
