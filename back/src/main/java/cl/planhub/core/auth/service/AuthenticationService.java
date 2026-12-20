package cl.planhub.core.auth.service;

import cl.planhub.core.auth.dto.SessionResponse;
import cl.planhub.core.auth.provider.IdentityProvider;
import cl.planhub.core.user.dto.AccountProfile;
import cl.planhub.core.user.entity.Account;
import cl.planhub.core.user.repository.AccountRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AuthenticationService {
    private static final Logger log = LoggerFactory.getLogger(AuthenticationService.class);
    private final AccountRepository accounts;
    private final IdentityProvider identity;

    public AuthenticationService(AccountRepository accounts, IdentityProvider identity) {
        this.accounts = accounts;
        this.identity = identity;
    }

    public SessionResponse login(String identifier, String password) {
        String login = identifier.trim();
        Account account = (login.contains("@") ? accounts.findByEmailIgnoreCase(login) : accounts.findByUsername(login))
            .orElseThrow(() -> {
                log.warn("Login rechazado: perfil inexistente");
                return unauthorized();
            });
        if (!account.isActive()) {
            log.warn("Login rechazado: perfil inactivo");
            throw unauthorized();
        }
        var tokens = identity.login(account, password);
        if (!account.getId().equals(tokens.profileId())) {
            log.warn("Login rechazado: UUID del perfil no coincide con la identidad");
            throw unauthorized();
        }
        return session(tokens, account);
    }

    public SessionResponse refresh(String refreshToken) {
        var tokens = identity.refresh(refreshToken);
        Account account = accounts.findById(tokens.profileId()).filter(Account::isActive)
            .orElseThrow(this::unauthorized);
        return session(tokens, account);
    }

    public void logout(String authorization) { identity.logout(authorization); }

    private SessionResponse session(IdentityProvider.Tokens tokens, Account account) {
        return new SessionResponse(tokens.tokenType(), tokens.accessToken(), tokens.refreshToken(), AccountProfile.from(account));
    }

    private ResponseStatusException unauthorized() { return new ResponseStatusException(HttpStatus.UNAUTHORIZED); }
}
