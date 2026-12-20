package cl.planhub.core.auth.provider;

import cl.planhub.core.user.entity.Account;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
@Profile("!supabase")
public class LocalIdentityProvider implements IdentityProvider {
    private final PasswordEncoder encoder;

    public LocalIdentityProvider(PasswordEncoder encoder) {
        this.encoder = encoder;
    }

    @Override
    public Identity create(String email, String password) {
        return new Identity(UUID.randomUUID(), encoder.encode(password));
    }

    @Override
    public Tokens login(Account account, String password) {
        if (account.getPasswordHash() == null || !encoder.matches(password, account.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
        String credentials = account.getUsername() + ":" + password;
        String token = Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        return new Tokens(account.getId(), "Basic", token, null);
    }

    @Override
    public Tokens refresh(String refreshToken) {
        throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }

    @Override
    public String updateIdentity(Account account, String email, String password) {
        return password == null ? account.getPasswordHash() : encoder.encode(password);
    }

    @Override public void deleteIdentity(UUID id) {}
    @Override public void logout(String authorization) {}
}
