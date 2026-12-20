package cl.planhub.core.user.dto;

import cl.planhub.core.user.entity.Account;
import cl.planhub.core.user.entity.UserRole;
import java.util.UUID;

public record AccountProfile(UUID id, String username, String email, boolean administrator, boolean active, UserRole role, String phone) {
    public static AccountProfile from(Account account) {
        return new AccountProfile(account.getId(), account.getUsername(), account.getEmail(),
            account.isAdministrator(), account.isActive(), account.isAdministrator() ? UserRole.ADMIN : account.getUserRole(), account.getPhone());
    }
}
