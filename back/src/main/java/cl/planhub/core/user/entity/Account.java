package cl.planhub.core.user.entity;

import jakarta.persistence.*;
import java.util.UUID;

@Entity
@Table(name = "profiles")
public class Account {
    @Id
    private UUID id;
    @Column(nullable = false, unique = true, length = 40)
    private String username;
    @Column(nullable = false, unique = true, length = 254)
    private String email;
    @Column(length = 16)
    private String phone;
    // Only local development uses a password hash. Supabase Auth owns cloud credentials.
    private String passwordHash;
    @Column(nullable = false)
    private boolean administrator;
    @Enumerated(EnumType.STRING)
    @Column(name = "user_role", length = 32)
    private UserRole userRole;
    @Column(nullable = false)
    private boolean active = true;

    protected Account() {}

    public Account(UUID id, String username, String email, String passwordHash, boolean administrator) {
        this.id = id;
        this.username = username;
        this.email = email;
        this.passwordHash = passwordHash;
        this.administrator = administrator;
        if (administrator) this.userRole = UserRole.ADMIN;
    }

    public UUID getId() { return id; }
    public String getUsername() { return username; }
    public String getEmail() { return email; }
    public String getPhone() { return phone; }
    public void setPhone(String phone) { this.phone = phone; }
    public String getPasswordHash() { return passwordHash; }
    public boolean isAdministrator() { return administrator; }
    public UserRole getUserRole() { return userRole; }
    public void setUserRole(UserRole role) { this.userRole = role; }
    public boolean isActive() { return active; }
    public void setUsername(String username) { this.username = username; }
    public void setEmail(String email) { this.email = email; }
    public void setActive(boolean active) { this.active = active; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
}
