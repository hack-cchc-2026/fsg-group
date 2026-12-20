package cl.planhub.core.user.dto;

import java.util.List;

public record AccountPage(List<AccountProfile> content, int page, int size, long totalElements, int totalPages) {}
