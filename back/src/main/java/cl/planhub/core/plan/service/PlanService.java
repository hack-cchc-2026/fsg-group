package cl.planhub.core.plan.service;

import cl.planhub.core.plan.entity.Plan;
import cl.planhub.core.plan.entity.PlanRevision;
import cl.planhub.core.plan.repository.PlanRepository;
import cl.planhub.core.plan.repository.RevisionRepository;
import cl.planhub.core.plan.dto.PlanView;
import cl.planhub.core.plan.dto.RevisionView;
import cl.planhub.core.plan.dto.PlanDownload;
import cl.planhub.core.plan.dto.PreviewAccess;
import cl.planhub.core.plan.storage.PdfStorage;
import cl.planhub.core.plan.storage.StorageLimitException;

import cl.planhub.core.project.service.ProjectService;
import cl.planhub.core.user.service.AccountService;
import java.io.IOException;
import java.io.BufferedInputStream;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@Service
@Transactional(readOnly = true)
public class PlanService {
    private static final Logger log = LoggerFactory.getLogger(PlanService.class);
    private static final long MAX_FILE_SIZE = 10L * 1024 * 1024 * 1024;
    private static final int MAX_VERSIONS = 5;
    private final PlanRepository plans;
    private final RevisionRepository revisions;
    private final ProjectService projects;
    private final PdfStorage storage;
    private final AccountService accounts;
    private final TransactionTemplate writes;

    public PlanService(PlanRepository plans, RevisionRepository revisions, ProjectService projects, PdfStorage storage, AccountService accounts,
                       PlatformTransactionManager transactions) {
        this.plans = plans;
        this.revisions = revisions;
        this.projects = projects;
        this.storage = storage;
        this.accounts = accounts;
        this.writes = new TransactionTemplate(transactions);
    }

    public List<PlanView> list(UUID projectId, String user) {
        projects.requireRead(projectId, user);
        return plans.findByProjectIdAndDeletedAtIsNullOrderByName(projectId).stream().map(PlanView::from).toList();
    }

    @Transactional
    public PlanView create(UUID projectId, String user, String name, String description) {
        projects.requireEdit(projectId, user);
        projects.requireSubproject(projectId);
        return PlanView.from(plans.save(new Plan(projectId, name, description)));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public PlanView createWithFile(UUID projectId, String user, String name, String description, MultipartFile file) {
        projects.requireEdit(projectId, user);
        projects.requireSubproject(projectId);
        StoredFile stored = storeFile(file);
        return commitStored(stored, () -> {
            projects.requireEdit(projectId, user);
            projects.requireSubproject(projectId);
            Plan plan = plans.save(new Plan(projectId, name, description));
            recordVersion(plan, user, stored, "Carga inicial");
            return PlanView.from(plan);
        });
    }

    private Plan find(UUID id) {
        return plans.findByIdAndDeletedAtIsNull(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    public PlanView get(UUID id, String user) {
        Plan plan = find(id);
        projects.requireRead(plan.getProjectId(), user);
        return PlanView.from(plan);
    }

    public Optional<PlanView> findAccessible(UUID id, String user) {
        return plans.findByIdAndDeletedAtIsNull(id)
            .filter(plan -> projects.canRead(plan.getProjectId(), user))
            .map(PlanView::from);
    }

    @Transactional
    public void lockForCollaboration(UUID id, String user) {
        get(id, user);
        plans.lock(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional
    public PlanView update(UUID id, String user, String name, String description) {
        Plan plan = plans.lock(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        projects.requireEdit(plan.getProjectId(), user);
        plan.updateMetadata(name, description);
        return PlanView.from(plan);
    }

    @Transactional
    public void delete(UUID id, String user) {
        Plan plan = plans.lock(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        projects.requireManage(plan.getProjectId(), user);
        plan.delete();
    }

    public List<RevisionView> history(UUID id, String user) {
        get(id, user);
        return revisions.findByPlanIdOrderByNumberDesc(id).stream().map(RevisionView::from).toList();
    }

    public RevisionView revision(UUID id, UUID revisionId, String user) {
        get(id, user);
        return RevisionView.from(findRevision(id, revisionId));
    }

    private PlanRevision findRevision(UUID id, UUID revisionId) {
        return revisions.findByPlanIdAndId(id, revisionId)
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public RevisionView upload(UUID id, String user, MultipartFile file, String message) {
        Plan existing = find(id);
        projects.requireEdit(existing.getProjectId(), user);
        requireVersionCapacity(existing);
        StoredFile stored = storeFile(file);
        return commitStored(stored, () -> {
            Plan plan = plans.lock(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
            projects.requireEdit(plan.getProjectId(), user);
            requireVersionCapacity(plan);
            return recordVersion(plan, user, stored, message);
        });
    }

    public record Staged(String filename, String key, long size) {}

    /** Guarda el PDF de una versión propuesta sin registrarla. Quien llama debe publicarla o descartarla. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public Staged stage(UUID id, String user, MultipartFile file) {
        Plan plan = find(id);
        projects.requireEdit(plan.getProjectId(), user);
        requireVersionCapacity(plan);
        StoredFile stored = storeFile(file);
        return new Staged(stored.filename(), stored.key(), stored.size());
    }

    /** Registra como versión un PDF guardado con stage. Participa en la transacción de quien llama. */
    @Transactional
    public RevisionView publish(UUID id, String user, Staged staged, String message) {
        Plan plan = plans.lock(id).orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND));
        projects.requireEdit(plan.getProjectId(), user);
        requireVersionCapacity(plan);
        return recordVersion(plan, user, new StoredFile(staged.filename(), staged.key(), "PDF", staged.size()), message);
    }

    /** Elimina un PDF guardado con stage que no llegó a ser versión. */
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void unstage(String key) { cleanup(key); }

    private void requireVersionCapacity(Plan plan) {
        if (plan.getRevisionCount() >= MAX_VERSIONS) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "El plano ya tiene el máximo de 5 versiones.");
        }
    }

    private StoredFile storeFile(MultipartFile file) {
        String filename = Optional.ofNullable(file.getOriginalFilename()).orElse("").replace('\\', '/');
        filename = filename.substring(filename.lastIndexOf('/') + 1);
        String lower = filename.toLowerCase(Locale.ROOT);
        if (file.isEmpty() || filename.length() > 200 || !lower.endsWith(".pdf")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Solo se aceptan archivos PDF válidos");
        }
        long size = file.getSize();
        if (size > MAX_FILE_SIZE) throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE, "El archivo supera 10 GB");
        String key = UUID.randomUUID() + ".pdf";
        try (var content = new BufferedInputStream(file.getInputStream())) {
            content.mark(8);
            String header = new String(content.readNBytes(6), StandardCharsets.US_ASCII);
            if (!header.startsWith("%PDF-")) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La cabecera del archivo no corresponde a un PDF válido");
            content.reset();
            storage.put(key, content, size, "application/pdf");
        } catch (StorageLimitException ex) {
            cleanup(key);
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE,
                "El archivo supera el límite de almacenamiento de Supabase configurado para este proyecto", ex);
        } catch (IOException ex) {
            cleanup(key);
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "No se pudo almacenar el archivo", ex);
        }
        return new StoredFile(filename, key, "PDF", size);
    }

    private <T> T commitStored(StoredFile stored, java.util.function.Supplier<T> save) {
        var registered = new java.util.concurrent.atomic.AtomicBoolean();
        try {
            return writes.execute(status -> {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int result) {
                        if (result == STATUS_ROLLED_BACK) cleanup(stored.key());
                    }
                });
                registered.set(true);
                return save.get();
            });
        } catch (RuntimeException ex) {
            if (!registered.get()) cleanup(stored.key());
            throw ex;
        }
    }

    private RevisionView recordVersion(Plan plan, String user, StoredFile stored, String message) {
        plan.setFileType(stored.type());
        return RevisionView.from(revisions.saveAndFlush(new PlanRevision(plan, stored.filename(), message, accounts.require(user), stored.key(), stored.size())));
    }

    private void cleanup(String key) {
        try { storage.delete(key); }
        catch (IOException ex) { log.warn("No se pudo limpiar el archivo sin revisión {}", key, ex); }
    }

    private record StoredFile(String filename, String key, String type, long size) {}

    public PlanDownload download(UUID id, String user, UUID revisionId) {
        get(id, user);
        PlanRevision revision = findRevision(id, revisionId);
        try { return new PlanDownload(revision.getFilename(), revision.getSizeBytes(), contentType(revision.getFilename()), storage.read(revision.getStorageKey())); }
        catch (IOException ex) { throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "No se pudo recuperar el archivo", ex); }
    }

    public PreviewAccess previewAccess(UUID id, String user, UUID revisionId) {
        get(id, user);
        PlanRevision revision = findRevision(id, revisionId);
        if (!revision.getFilename().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La versión no es un PDF");
        }
        final int expiresIn = 300;
        try {
            return storage.signedReadUrl(revision.getStorageKey(), expiresIn)
                .map(url -> new PreviewAccess(url.toString(), expiresIn))
                .orElseGet(() -> new PreviewAccess(null, 0));
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "No se pudo autorizar la visualización del PDF");
        }
    }

    private String contentType(String filename) {
        return filename.toLowerCase(Locale.ROOT).endsWith(".dwg") ? "image/vnd.dwg" : "application/pdf";
    }
}
