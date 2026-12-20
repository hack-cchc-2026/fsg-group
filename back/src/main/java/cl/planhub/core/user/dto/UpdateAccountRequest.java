package cl.planhub.core.user.dto;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record UpdateAccountRequest(
    Boolean active,
    @Size(min = 8, max = 64, message = "La contraseña debe tener entre 8 y 64 caracteres.") String password,
    @Pattern(regexp = "[a-zA-Z0-9._-]{3,40}", message = "El nombre de usuario no es válido.") String username,
    @Email(message = "Ingresa un correo válido.")
    @Size(min = 1, max = 254, message = "Ingresa un correo válido.") String email,
    @Pattern(regexp = "(?:\\+[1-9][0-9]{7,14})?", message = "Ingresa el número con código de país, por ejemplo +56912345678.") String phone
) {}
