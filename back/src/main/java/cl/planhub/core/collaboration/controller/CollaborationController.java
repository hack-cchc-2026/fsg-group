package cl.planhub.core.collaboration.controller;

import cl.planhub.core.collaboration.service.CollaborationService;
import cl.planhub.core.collaboration.service.PresenceService;
import cl.planhub.core.collaboration.dto.PresenceView;
import cl.planhub.core.collaboration.service.WhatsappService;
import cl.planhub.core.collaboration.dto.CommentView;
import cl.planhub.core.collaboration.dto.CommentRequest;
import cl.planhub.core.plan.dto.PlanView;
import cl.planhub.core.collaboration.dto.WhatsappRecipient;
import cl.planhub.core.user.entity.UserRole;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;

import jakarta.validation.Valid;
import java.security.Principal;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api")
public class CollaborationController {
    private final CollaborationService collaboration;
    private final WhatsappService whatsapp;
    private final PresenceService presence;

    public CollaborationController(CollaborationService collaboration, WhatsappService whatsapp, PresenceService presence) {
        this.collaboration = collaboration;
        this.whatsapp = whatsapp;
        this.presence = presence;
    }

    @PutMapping("/documents/{id}/presence")
    public List<PresenceView> signal(@PathVariable UUID id, Principal user) {
        return presence.signal(id, user.getName());
    }

    @DeleteMapping("/documents/{id}/presence")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void leave(@PathVariable UUID id, Principal user) {
        presence.leave(id, user.getName());
    }

    @GetMapping("/whatsapp/status")
    public Map<String, Boolean> whatsappStatus() { return Map.of("configured", whatsapp.isConfigured()); }

    @PostMapping("/documents/{id}/whatsapp/{recipientId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void sendWhatsapp(@PathVariable UUID id, @PathVariable UUID recipientId, Principal user) {
        whatsapp.send(id, recipientId, user.getName());
    }

    @GetMapping("/documents/{id}/whatsapp-recipients")
    public ResponseEntity<List<WhatsappRecipient>> whatsappRecipients(@PathVariable UUID id, Principal user,
            @RequestParam(required = false) UserRole role, @RequestParam(defaultValue = "") String query) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
            .body(collaboration.whatsappRecipients(id, user.getName(), role, query));
    }

    @GetMapping("/documents/{id}/comments")
    public List<CommentView> comments(@PathVariable UUID id, Principal user) {
        return collaboration.comments(id, user.getName());
    }

    @PostMapping("/documents/{id}/comments")
    @ResponseStatus(HttpStatus.CREATED)
    public CommentView comment(@PathVariable UUID id, Principal user, @Valid @RequestBody CommentRequest input) {
        return collaboration.comment(id, input.revisionId(), user.getName(), input.message());
    }

    @GetMapping("/users/me/favorites")
    public List<PlanView> favorites(Principal user) { return collaboration.favorites(user.getName()); }

    @PutMapping("/users/me/favorites/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void favorite(@PathVariable UUID id, Principal user) { collaboration.save(id, user.getName()); }

    @DeleteMapping("/users/me/favorites/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void unfavorite(@PathVariable UUID id, Principal user) { collaboration.remove(id, user.getName()); }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> collaborationError(ResponseStatusException error) {
        if (error.getReason() == null) return ResponseEntity.status(error.getStatusCode()).build();
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", error.getReason()));
    }
}
