package cl.planhub.core.auth.dto;

import cl.planhub.core.user.dto.AccountProfile;

public record SessionResponse(String tokenType, String accessToken, String refreshToken, AccountProfile profile) {}
