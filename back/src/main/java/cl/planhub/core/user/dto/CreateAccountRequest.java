package cl.planhub.core.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import cl.planhub.core.user.entity.UserRole;

public record CreateAccountRequest(
    @NotBlank(message = "Ingresa un nombre de usuario.")
    @Pattern(regexp = "[a-zA-Z0-9._-]{3,40}", message = "El usuario debe tener entre 3 y 40 caracteres: letras, números, puntos, guiones o guiones bajos.") String username,
    @NotBlank(message = "Ingresa un correo electrónico.") @Email(message = "Ingresa un correo válido.")
    @Size(max = 254, message = "El correo supera el límite de 254 caracteres.") String email,
    @NotBlank(message = "Ingresa una contraseña.")
    @Size(min = 8, max = 64, message = "La contraseña debe tener entre 8 y 64 caracteres.") String password,
    UserRole role,
    @NotBlank(message = "Ingresa un número de teléfono.")
    @Pattern(regexp = "\\+[1-9][0-9]{7,14}", message = "Ingresa el número con código de país, por ejemplo +56912345678.") String phone
) {}
