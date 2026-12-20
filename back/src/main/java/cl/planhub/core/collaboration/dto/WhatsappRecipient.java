package cl.planhub.core.collaboration.dto;

import cl.planhub.core.user.entity.Account;
import cl.planhub.core.user.entity.UserRole;
import java.util.UUID;

public record WhatsappRecipient(UUID id, String username, UserRole role, String phone, Status status) {
    public enum Status { READY, INACTIVE, NO_PHONE }

    public static WhatsappRecipient from(Account account) {
        Status status;
        if (!account.isActive()) status = Status.INACTIVE;
        else if (account.getPhone() == null || account.getPhone().isBlank()) status = Status.NO_PHONE;
        else status = Status.READY;
        return new WhatsappRecipient(account.getId(), account.getUsername(),
            account.isAdministrator() ? UserRole.ADMIN : account.getUserRole(),
            status == Status.READY ? account.getPhone() : null, status);
    }
}
