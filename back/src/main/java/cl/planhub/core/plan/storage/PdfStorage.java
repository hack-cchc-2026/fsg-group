package cl.planhub.core.plan.storage;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.Optional;

public interface PdfStorage {
    void put(String key, InputStream content, long size, String contentType) throws IOException;
    InputStream read(String key) throws IOException;
    default Optional<URI> signedReadUrl(String key, int expiresIn) throws IOException {
        return Optional.empty();
    }
    void delete(String key) throws IOException;
}
