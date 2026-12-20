package cl.planhub.core.config;

import cl.planhub.core.user.service.AccountService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

@Configuration
public class AdminBootstrap {
    @Bean
    ApplicationRunner initialAdmin(AccountService accounts, Environment environment,
            @Value("${planhub.admin.username}") String username,
            @Value("${planhub.admin.email}") String email,
            @Value("${planhub.admin.password}") String password) {
        return args -> {
            if (username.isBlank() && email.isBlank() && password.isBlank()) return;
            if (!username.matches("[a-zA-Z0-9._-]{3,40}") || password.length() < 8 || password.length() > 64) {
                throw new IllegalArgumentException("Configura PLANHUB_ADMIN_USERNAME y PLANHUB_ADMIN_PASSWORD válidos");
            }
            boolean supabase = environment.matchesProfiles("supabase");
            String adminEmail = email.isBlank() && !supabase ? username + "@planhub.local" : email;
            if (!adminEmail.contains("@") || adminEmail.length() > 254) {
                throw new IllegalArgumentException("Configura PLANHUB_ADMIN_EMAIL válido");
            }
            accounts.bootstrap(username, adminEmail, password);
        };
    }
}
