package cl.planhub.core.collaboration.service;

import cl.planhub.core.plan.service.PlanService;
import cl.planhub.core.plan.dto.PlanView;
import cl.planhub.core.collaboration.dto.CommentView;
import cl.planhub.core.collaboration.entity.DocumentComment;
import cl.planhub.core.collaboration.entity.SavedDocument;
import cl.planhub.core.collaboration.repository.CommentRepository;
import cl.planhub.core.collaboration.repository.FavoriteRepository;
import cl.planhub.core.user.service.AccountService;
import cl.planhub.core.user.repository.AccountRepository;
import cl.planhub.core.user.entity.UserRole;
import cl.planhub.core.project.service.ProjectService;
import cl.planhub.core.collaboration.dto.WhatsappRecipient;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Transactional(readOnly = true)
public class CollaborationService {
    private final PlanService plans;
    private final CommentRepository comments;
    private final FavoriteRepository favorites;
    private final AccountService accounts;
    private final AccountRepository accountRepository;
    private final ProjectService projects;

    public CollaborationService(PlanService plans, CommentRepository comments, FavoriteRepository favorites, AccountService accounts,
                                AccountRepository accountRepository, ProjectService projects) {
        this.plans = plans;
        this.comments = comments;
        this.favorites = favorites;
        this.accounts = accounts;
        this.accountRepository = accountRepository;
        this.projects = projects;
    }

    public List<WhatsappRecipient> whatsappRecipients(UUID id, String user, UserRole role, String query) {
        PlanView plan = plans.get(id, user);
        projects.requireManage(plan.projectId(), user);
        String term = query.trim();
        if (term.length() > 254 || (role == null && term.length() < 2)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Busca un usuario o selecciona un rol.");
        }
        String pattern = "%" + term.toLowerCase(Locale.ROOT).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
        return accountRepository.whatsappCandidates(pattern, role, UserRole.ADMIN).stream()
            .map(WhatsappRecipient::from).toList();
    }

    public List<CommentView> comments(UUID id, String user) {
        plans.get(id, user);
        return comments.findByDocumentIdOrderByCreatedAtAsc(id).stream().map(CommentView::from).toList();
    }

    @Transactional
    public CommentView comment(UUID id, UUID revisionId, String user, String message) {
        plans.lockForCollaboration(id, user);
        if (revisionId != null) plans.revision(id, revisionId, user);
        return CommentView.from(comments.save(new DocumentComment(id, revisionId, accounts.require(user), message)));
    }

    public List<PlanView> favorites(String user) {
        return favorites.findByProfileUsername(user).stream()
            .map(favorite -> plans.findAccessible(favorite.getDocumentId(), user))
            .flatMap(Optional::stream).toList();
    }

    @Transactional
    public void save(UUID id, String user) {
        plans.lockForCollaboration(id, user);
        if (favorites.findByProfileUsernameAndDocumentId(user, id).isEmpty()) {
            favorites.save(new SavedDocument(accounts.require(user), id));
        }
    }

    @Transactional
    public void remove(UUID id, String user) {
        favorites.findByProfileUsernameAndDocumentId(user, id).ifPresent(favorites::delete);
    }
}
