package cl.planhub.core.plan.repository;

import cl.planhub.core.plan.entity.PlanRevision;

import java.util.*;
import org.springframework.data.jpa.repository.JpaRepository;

public interface RevisionRepository extends JpaRepository<PlanRevision, UUID> {
    List<PlanRevision> findByPlanIdOrderByNumberDesc(UUID planId);
    Optional<PlanRevision> findByPlanIdAndId(UUID planId, UUID id);
}