package cl.planhub.core.auth.provider;

import cl.planhub.core.user.entity.Account;
import java.util.UUID;

public interface IdentityProvider {
    Identity create(String email, String password);
    Tokens login(Account account, String password);
    Tokens refresh(String refreshToken);
    String updateIdentity(Account account, String email, String password);
    void deleteIdentity(UUID id);
    default boolean deletesProfileWithIdentity() { return false; }
    void logout(String authorization);

    record Identity(UUID id, String localPasswordHash) {}
    record Tokens(UUID profileId, String tokenType, String accessToken, String refreshToken) {}
}
