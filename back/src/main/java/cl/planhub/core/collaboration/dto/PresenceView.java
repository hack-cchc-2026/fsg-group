package cl.planhub.core.collaboration.dto;

import java.time.Instant;

public record PresenceView(String username, boolean self, Instant since) {}
