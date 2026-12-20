package cl.planhub.core.user.repository;

import cl.planhub.core.user.entity.Account;
import cl.planhub.core.user.entity.UserRole;
import java.util.List;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.repository.query.Param;

public interface AccountRepository extends JpaRepository<Account, UUID> {
    Optional<Account> findByUsername(String username);
    Optional<Account> findByEmailIgnoreCase(String email);
    boolean existsByUsername(String username);
    boolean existsByEmailIgnoreCase(String email);

    @Query("""
        select a from Account a where
        (lower(a.username) like :search escape '!' or lower(a.email) like :search escape '!')
        and (:role is null or (a.administrator = true and :role = :adminRole)
             or (a.administrator = false and a.userRole = :role))
        order by a.username
        """)
    List<Account> whatsappCandidates(@Param("search") String search, @Param("role") UserRole role,
        @Param("adminRole") UserRole adminRole);

    @Query("""
        select a from Account a where
        (lower(a.username) like :search escape '!' or lower(a.email) like :search escape '!') and
        (:administrator is null or a.administrator = :administrator) and
        (:active is null or a.active = :active)
        """)
    Page<Account> search(@Param("search") String search, @Param("administrator") Boolean administrator,
                         @Param("active") Boolean active, Pageable pageable);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from Account a where a.username = :username")
    Optional<Account> findForUpdate(@Param("username") String username);

    @Query("""
        select case when count(a) > 0 then true else false end from Account a
        where a.id = :id and (
            exists (select 1 from ProjectMember m where m.profile.id = a.id) or
            exists (select 1 from PlanRevision r where r.author.id = a.id) or
            exists (select 1 from DocumentComment c where c.author.id = a.id) or
            exists (select 1 from SavedDocument f where f.profile.id = a.id)
        )
        """)
    boolean hasReferences(@Param("id") UUID id);
}
