package cl.planhub.core.plan.storage;

import java.io.IOException;

public class StorageLimitException extends IOException {
    public StorageLimitException() { super("El almacenamiento rechazó el tamaño del archivo"); }
}
