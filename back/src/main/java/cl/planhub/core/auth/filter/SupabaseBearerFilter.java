package cl.planhub.core.auth.filter;

import cl.planhub.core.auth.provider.SupabaseAuthClient;
import cl.planhub.core.user.repository.AccountRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.server.ResponseStatusException;

public class SupabaseBearerFilter extends OncePerRequestFilter {
    private final SupabaseAuthClient auth;
    private final AccountRepository accounts;

    public SupabaseBearerFilter(SupabaseAuthClient auth, AccountRepository accounts) {
        this.auth = auth;
        this.accounts = accounts;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return request.getServletPath().startsWith("/api/auth/");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        String header = request.getHeader("Authorization");
        if (header == null || !header.startsWith("Bearer ")) {
            chain.doFilter(request, response);
            return;
        }

        try {
            var account = accounts.findById(auth.verify(header.substring(7)))
                .filter(profile -> profile.isActive());
            if (account.isEmpty()) {
                response.sendError(HttpServletResponse.SC_UNAUTHORIZED);
                return;
            }
            var profile = account.get();
            var authorities = AuthorityUtils.createAuthorityList(profile.isAdministrator() ? "ROLE_ADMIN" : "ROLE_USER");
            var authentication = UsernamePasswordAuthenticationToken.authenticated(profile.getUsername(), null, authorities);
            var context = SecurityContextHolder.createEmptyContext();
            context.setAuthentication(authentication);
            SecurityContextHolder.setContext(context);
        } catch (ResponseStatusException ex) {
            SecurityContextHolder.clearContext();
            response.sendError(ex.getStatusCode().value());
            return;
        }

        chain.doFilter(request, response);
    }
}
