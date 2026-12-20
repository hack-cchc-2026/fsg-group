package cl.planhub.core.user.service;

import cl.planhub.core.auth.provider.IdentityProvider;
import cl.planhub.core.user.dto.AccountProfile;
import cl.planhub.core.user.dto.AccountPage;
import cl.planhub.core.user.entity.Account;
import cl.planhub.core.user.entity.UserRole;
import cl.planhub.core.user.repository.AccountRepository;
import jakarta.persistence.EntityManager;
import java.util.List;
import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AccountService {
    private static final Logger log = LoggerFactory.getLogger(AccountService.class);
    private final EntityManager entityManager;
    private final AccountRepository accounts;
    private final IdentityProvider identity;

    public AccountService(EntityManager entityManager, AccountRepository accounts, IdentityProvider identity) {
        this.entityManager = entityManager;
        this.accounts = accounts;
        this.identity = identity;
    }

    public Account require(String username) {
        return accounts.findByUsername(username)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Usuario inexistente"));
    }

    public AccountProfile profile(String username) { return AccountProfile.from(require(username)); }

    public boolean isAdmin(String username) { return require(username).isAdministrator(); }

    public void requireAdmin(String username) {
        if (!isAdmin(username)) throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    public List<AccountProfile> list(String username) {
        requireAdmin(username);
        return accounts.findAll().stream().map(AccountProfile::from).toList();
    }

    public AccountPage search(String actor, String query, Boolean administrator, Boolean active, int page, int size) {
        requireAdmin(actor);
        if (page < 0 || size < 1 || size > 100 || (long) page * size > Integer.MAX_VALUE || query.length() > 254) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Parámetros de búsqueda inválidos");
        }
        String pattern = "%" + query.trim().toLowerCase(Locale.ROOT)
            .replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        var result = accounts.search(pattern, administrator, active,
            PageRequest.of(page, size, Sort.by("username").ascending().and(Sort.by("id"))));
        return new AccountPage(result.getContent().stream().map(AccountProfile::from).toList(),
            result.getNumber(), result.getSize(), result.getTotalElements(), result.getTotalPages());
    }

    public AccountProfile get(String actor, String username) {
        requireAdmin(actor);
        return profile(username);
    }

    @Transactional
    public AccountProfile create(String actor, String username, String email, String password) {
        requireAdmin(actor);
        return insert(username, email, password, null, null);
    }

    @Transactional
    public AccountProfile create(String actor, String username, String email, String password, UserRole role) {
        requireAdmin(actor);
        return insert(username, email, password, role, null);
    }

    @Transactional
    public AccountProfile create(String actor, String username, String email, String password, UserRole role, String phone) {
        requireAdmin(actor);
        return insert(username, email, password, role, phone);
    }

    @Transactional
    public AccountProfile update(String actor, String username, Boolean active, String password,
                                 String newUsername, String newEmail) {
        return update(actor, username, active, password, newUsername, newEmail, null);
    }

    @Transactional
    public AccountProfile update(String actor, String username, Boolean active, String password,
                                 String newUsername, String newEmail, String phone) {
        requireAdmin(actor);
        Account account = accounts.findForUpdate(username)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "Usuario inexistente"));
        if (account.isAdministrator() && Boolean.FALSE.equals(active)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No se puede desactivar una cuenta administradora");
        }

        String oldEmail = account.getEmail();
        String email = newEmail == null ? oldEmail : newEmail.trim().toLowerCase(Locale.ROOT);
        if (email.isBlank()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Ingresa un correo válido.");
        boolean emailChanged = !oldEmail.equals(email);
        if ((newUsername != null && !username.equals(newUsername) && accounts.existsByUsername(newUsername))
                || (emailChanged && accounts.existsByEmailIgnoreCase(email))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Usuario o correo existente");
        }

        if (newUsername != null) account.setUsername(newUsername);
        if (emailChanged) account.setEmail(email);
        if (active != null) account.setActive(active);
        if (phone != null) account.setPhone(phone.isBlank() ? null : phone);
        // Validate local constraints before modifying credentials in the external identity provider.
        try {
            entityManager.flush();
        } catch (DataIntegrityViolationException | jakarta.persistence.PersistenceException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Usuario o correo existente", ex);
        }
        if (emailChanged || password != null) {
            if (emailChanged) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int status) {
                        if (status == STATUS_ROLLED_BACK) {
                            try { identity.updateIdentity(account, oldEmail, null); }
                            catch (RuntimeException ex) { log.warn("No se pudo restaurar el correo de la identidad {}", account.getId(), ex); }
                        }
                    }
                });
            }
            account.setPasswordHash(identity.updateIdentity(account, emailChanged ? email : null, password));
        }
        return AccountProfile.from(account);
    }

    @Transactional
    public void delete(String actor, String username) {
        requireAdmin(actor);
        Account account = require(username);
        if (account.isAdministrator()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "No se puede eliminar una cuenta administradora");
        }
        if (accounts.hasReferences(account.getId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                "El usuario tiene datos asociados. Puedes desactivarlo para conservar su historial.");
        }
        if (identity.deletesProfileWithIdentity()) {
            // Supabase deletes auth.users and its profile in the same database transaction.
            identity.deleteIdentity(account.getId());
        } else {
            try {
                accounts.delete(account);
                accounts.flush();
            } catch (DataIntegrityViolationException | jakarta.persistence.PersistenceException ex) {
                throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "El usuario tiene datos asociados. Puedes desactivarlo para conservar su historial.", ex);
            }
        }
    }

    @Transactional
    public void bootstrap(String username, String email, String password) {
        if (!accounts.existsByUsername(username)) {
            insert(username, email, password, UserRole.ADMIN, null);
        } else {
            Account account = require(username);
            if (!account.isAdministrator() || !account.getEmail().equalsIgnoreCase(email)) {
                throw new IllegalStateException("La cuenta inicial existente no corresponde al administrador configurado");
            }
        }
    }

    private AccountProfile insert(String username, String email, String password, UserRole role, String phone) {
        String normalizedEmail = email.trim().toLowerCase(Locale.ROOT);
        if (accounts.existsByUsername(username) || accounts.existsByEmailIgnoreCase(normalizedEmail)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Usuario o correo existente");
        }

        IdentityProvider.Identity created = identity.create(normalizedEmail, password);
        // Compensate only the identity created by this operation if its profile cannot commit.
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    try { identity.deleteIdentity(created.id()); }
                    catch (RuntimeException ex) { log.warn("No se pudo compensar la creación de identidad {}", created.id(), ex); }
                }
            }
        });

        Account account = new Account(created.id(), username, normalizedEmail, created.localPasswordHash(), role == UserRole.ADMIN);
        account.setUserRole(role);
        account.setPhone(phone == null || phone.isBlank() ? null : phone);
        try {
            entityManager.persist(account);
            entityManager.flush();
        } catch (DataIntegrityViolationException | jakarta.persistence.PersistenceException ex) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "No se pudo crear el perfil", ex);
        }
        return AccountProfile.from(account);
    }
}
