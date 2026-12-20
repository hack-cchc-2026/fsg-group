package cl.planhub.core.user.controller;

import cl.planhub.core.user.service.AccountService;
import cl.planhub.core.user.dto.AccountProfile;
import cl.planhub.core.user.dto.AccountPage;
import cl.planhub.core.user.dto.CreateAccountRequest;
import cl.planhub.core.user.dto.UpdateAccountRequest;

import jakarta.validation.Valid;
import java.security.Principal;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/users")
public class AccountController {
    private final AccountService accounts;
    public AccountController(AccountService accounts) { this.accounts = accounts; }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AccountProfile create(Principal user, @Valid @RequestBody CreateAccountRequest request) {
        return accounts.create(user.getName(), request.username(), request.email(), request.password(), request.role(), request.phone());
    }

    @GetMapping(params = "!page")
    public List<AccountProfile> list(Principal user) { return accounts.list(user.getName()); }

    @GetMapping(params = "page")
    public AccountPage search(Principal user, @RequestParam(defaultValue = "") String query,
            @RequestParam(required = false) Boolean administrator, @RequestParam(required = false) Boolean active,
            @RequestParam int page, @RequestParam(defaultValue = "25") int size) {
        return accounts.search(user.getName(), query, administrator, active, page, size);
    }

    @GetMapping("/{username}")
    public AccountProfile get(@PathVariable String username, Principal user) {
        return accounts.get(user.getName(), username);
    }

    @PatchMapping("/{username}")
    public AccountProfile update(@PathVariable String username, Principal user, @Valid @RequestBody UpdateAccountRequest request) {
        return accounts.update(user.getName(), username, request.active(), request.password(), request.username(), request.email(), request.phone());
    }

    @DeleteMapping("/{username}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String username, Principal user) {
        accounts.delete(user.getName(), username);
    }

    @GetMapping("/me")
    public AccountProfile me(Principal user) {
        return accounts.profile(user.getName());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, String>> invalidAccount(MethodArgumentNotValidException error) {
        String message = error.getBindingResult().getFieldErrors().stream()
            .map(field -> field.getDefaultMessage())
            .filter(java.util.Objects::nonNull)
            .distinct().collect(Collectors.joining(" "));
        return ResponseEntity.badRequest().body(Map.of("message", message));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, String>> accountError(ResponseStatusException error) {
        String reason = error.getReason();
        if (reason == null) return ResponseEntity.status(error.getStatusCode()).build();
        return ResponseEntity.status(error.getStatusCode()).body(Map.of("message", reason));
    }
}
