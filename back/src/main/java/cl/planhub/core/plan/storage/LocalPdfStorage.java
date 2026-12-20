package cl.planhub.core.plan.storage;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(name = "planhub.storage.provider", havingValue = "local", matchIfMissing = true)
class LocalPdfStorage implements PdfStorage {
    private final Path storage;

    LocalPdfStorage(@Value("${planhub.storage.directory}") String directory) {
        storage = Path.of(directory).toAbsolutePath().normalize();
    }

    private Path path(String key) {
        if (!key.matches("[a-f0-9-]{36}\\.(pdf|dwg)")) throw new IllegalArgumentException("Referencia inválida");
        return storage.resolve(key);
    }

    public void put(String key, InputStream content, long size, String contentType) throws IOException {
        Files.createDirectories(storage);
        if (Files.copy(content, path(key)) != size) throw new IOException("Tamaño de archivo incorrecto");
    }

    public InputStream read(String key) throws IOException { return Files.newInputStream(path(key)); }

    public void delete(String key) throws IOException { Files.deleteIfExists(path(key)); }
}
