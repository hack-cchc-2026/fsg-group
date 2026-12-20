package cl.planhub.core.config;

import cl.planhub.core.auth.filter.SupabaseBearerFilter;
import cl.planhub.core.auth.provider.SupabaseAuthClient;
import cl.planhub.core.user.repository.AccountRepository;
import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;

@Configuration
@Profile("supabase")
public class SupabaseSecurityConfig {
    @Bean
    SecurityFilterChain supabaseSecurity(HttpSecurity http, SupabaseAuthClient auth, AccountRepository accounts) throws Exception {
        return http.csrf(csrf -> csrf.disable())
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(rules -> rules
                .dispatcherTypeMatchers(DispatcherType.ERROR, DispatcherType.ASYNC).permitAll()
                .requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/refresh", "/api/auth/logout").permitAll()
                .anyRequest().authenticated())
            .exceptionHandling(errors -> errors.authenticationEntryPoint((request, response, exception) -> response.sendError(401)))
            .addFilterBefore(new SupabaseBearerFilter(auth, accounts), UsernamePasswordAuthenticationFilter.class)
            .build();
    }
}
