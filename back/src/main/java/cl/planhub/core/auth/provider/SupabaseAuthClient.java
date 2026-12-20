package cl.planhub.core.auth.provider;

import cl.planhub.core.user.entity.Account;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.HashMap;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

@Component
@Profile("supabase")
public class SupabaseAuthClient implements IdentityProvider {
    private static final Logger log = LoggerFactory.getLogger(SupabaseAuthClient.class);
    private final RestClient publicClient;
    private final RestClient adminClient;

    public SupabaseAuthClient(@Value("${planhub.supabase.url}") String url,
            @Value("${planhub.supabase.publishable-key}") String publicKey,
            @Value("${planhub.supabase.secret-key}") String secretKey) {
        if (url.isBlank() || publicKey.isBlank() || secretKey.isBlank()) {
            throw new IllegalArgumentException("Configura SUPABASE_URL, SUPABASE_PUBLISHABLE_KEY y SUPABASE_SECRET_KEY");
        }
        URI uri = URI.create(url);
        if (!"https".equalsIgnoreCase(uri.getScheme()) && !("http".equalsIgnoreCase(uri.getScheme())
                && ("localhost".equals(uri.getHost()) || "127.0.0.1".equals(uri.getHost())))) {
            throw new IllegalArgumentException("SUPABASE_URL requiere HTTPS");
        }

        String base = url.replaceAll("/+$", "") + "/auth/v1";
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofSeconds(20));
        publicClient = RestClient.builder().baseUrl(base).requestFactory(factory)
            .defaultHeader("apikey", publicKey).build();
        var adminBuilder = RestClient.builder().baseUrl(base).requestFactory(factory)
            .defaultHeader("apikey", secretKey);
        // Legacy service-role JWTs use Authorization; modern secret keys are API keys.
        if (!secretKey.startsWith("sb_secret_")) {
            adminBuilder.defaultHeader("Authorization", "Bearer " + secretKey);
        }
        adminClient = adminBuilder.build();
    }

    @Override
    public Identity create(String email, String password) {
        try {
            UserResponse user = adminClient.post().uri("/admin/users")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("email", email, "password", password, "email_confirm", true))
                .retrieve().body(UserResponse.class);
            return new Identity(requireUser(user), null);
        } catch (RestClientException ex) {
            throw adminFailure(ex);
        }
    }

    @Override
    public Tokens login(Account account, String password) {
        return tokens("password", Map.of("email", account.getEmail(), "password", password));
    }

    @Override
    public Tokens refresh(String refreshToken) {
        return tokens("refresh_token", Map.of("refresh_token", refreshToken));
    }

    private Tokens tokens(String grant, Map<String, String> body) {
        try {
            TokenResponse response = publicClient.post().uri("/token?grant_type={grant}", grant)
                .contentType(MediaType.APPLICATION_JSON).body(body)
                .retrieve().body(TokenResponse.class);
            if (response == null || response.access_token() == null || response.refresh_token() == null) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Respuesta de autenticación inválida");
            }
            return new Tokens(requireUser(response.user()), "Bearer", response.access_token(), response.refresh_token());
        } catch (RestClientException ex) {
            if (ex instanceof RestClientResponseException response) {
                log.warn("Supabase Auth rechazo grant {}: HTTP {}", grant, response.getStatusCode().value());
            } else {
                log.warn("Supabase Auth no disponible durante grant {}", grant);
            }
            throw authenticationFailure(ex);
        }
    }

    public UUID verify(String accessToken) {
        try {
            UserResponse user = publicClient.get().uri("/user")
                .header("Authorization", "Bearer " + accessToken)
                .retrieve().body(UserResponse.class);
            return requireUser(user);
        } catch (RestClientException ex) {
            throw authenticationFailure(ex);
        }
    }

    @Override
    public String updateIdentity(Account account, String email, String password) {
        Map<String, Object> changes = new HashMap<>();
        if (email != null) {
            changes.put("email", email);
            changes.put("email_confirm", true);
        }
        if (password != null) changes.put("password", password);
        try {
            adminClient.put().uri("/admin/users/{id}", account.getId())
                .contentType(MediaType.APPLICATION_JSON).body(changes)
                .retrieve().toBodilessEntity();
            return null;
        } catch (RestClientException ex) {
            throw adminFailure(ex);
        }
    }

    @Override
    public void deleteIdentity(UUID id) {
        try {
            adminClient.delete().uri("/admin/users/{id}", id).retrieve().toBodilessEntity();
        } catch (RestClientException ex) {
            throw adminFailure(ex);
        }
    }

    @Override
    public boolean deletesProfileWithIdentity() { return true; }

    @Override
    public void logout(String authorization) {
        if (authorization == null || !authorization.startsWith("Bearer ")) return;
        try {
            publicClient.post().uri("/logout?scope=local").header("Authorization", authorization)
                .retrieve().toBodilessEntity();
        } catch (RestClientResponseException ex) {
            int status = ex.getStatusCode().value();
            if (status == 401 || status == 403 || status == 404) return;
            throw upstreamUnavailable();
        } catch (RestClientException ex) {
            throw upstreamUnavailable();
        }
    }

    private UUID requireUser(UserResponse user) {
        if (user == null || user.id() == null) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Respuesta de identidad inválida");
        }
        return user.id();
    }

    private ResponseStatusException authenticationFailure(RestClientException ex) {
        if (ex instanceof RestClientResponseException response) {
            int status = response.getStatusCode().value();
            if (status == 400 || status == 401 || status == 403) {
                return new ResponseStatusException(HttpStatus.UNAUTHORIZED);
            }
            if (status == 429) return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        }
        return upstreamUnavailable();
    }

    private ResponseStatusException adminFailure(RestClientException ex) {
        if (ex instanceof RestClientResponseException response) {
            int status = response.getStatusCode().value();
            String code = authErrorCode(response);
            log.warn("Supabase Auth rechazo una operacion administrativa: HTTP {}, codigo {}", status, code);
            if (status == 409 || "email_exists".equals(code) || "user_already_exists".equals(code)) {
                return new ResponseStatusException(HttpStatus.CONFLICT, "Ya existe una cuenta con ese correo.");
            }
            if ("weak_password".equals(code)) {
                return new ResponseStatusException(HttpStatus.BAD_REQUEST, "La contraseña no cumple los requisitos de seguridad.");
            }
            if ("email_address_invalid".equals(code)) {
                return new ResponseStatusException(HttpStatus.BAD_REQUEST, "El correo no es válido. Utiliza una dirección de correo real.");
            }
            if (status == 400 || status == 422) return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Supabase rechazó los datos de identidad");
            if (status == 429) return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        }
        return upstreamUnavailable();
    }

    private String authErrorCode(RestClientResponseException response) {
        try {
            AuthErrorResponse body = response.getResponseBodyAs(AuthErrorResponse.class);
            if (body != null) {
                String code = body.error_code() != null ? body.error_code() : body.code();
                if (code != null && code.matches("[a-z0-9_]{1,80}")) return code;
            }
        } catch (RuntimeException ignored) {
            // An unrecognized error body still permits handling by HTTP status.
        }
        return "unknown";
    }

    private ResponseStatusException upstreamUnavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Supabase Auth no disponible");
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record UserResponse(UUID id) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record AuthErrorResponse(String error_code, String code) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record TokenResponse(String access_token, String refresh_token, UserResponse user) {}
}
