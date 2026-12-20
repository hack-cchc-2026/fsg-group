package cl.planhub.core.plan.storage;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;
import java.util.Optional;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonAlias;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

@Component
@ConditionalOnProperty(name = "planhub.storage.provider", havingValue = "supabase")
class SupabasePdfStorage implements PdfStorage {
    private static final int CHUNK_SIZE = 6 * 1024 * 1024;
    private final RestClient client;
    private final HttpClient http;
    private final String bucket;
    private final String apiKey;
    private final URI apiBase;
    private final URI tusEndpoint;

    SupabasePdfStorage(@Value("${planhub.storage.supabase-url}") String url,
            @Value("${planhub.storage.supabase-key}") String key,
            @Value("${planhub.storage.bucket}") String bucket) {
        if (url.isBlank() || key.isBlank() || !bucket.matches("[a-zA-Z0-9_-]+")) {
            throw new IllegalArgumentException("Configura Supabase Storage");
        }
        this.bucket = bucket;
        this.apiKey = key;
        this.apiBase = URI.create(url.replaceAll("/+$", "") + "/storage/v1/");
        String host = apiBase.getHost();
        String direct = host != null && host.endsWith(".supabase.co") && !host.endsWith(".storage.supabase.co")
            ? "https://" + host.replace(".supabase.co", ".storage.supabase.co") + "/storage/v1/" : apiBase.toString();
        this.tusEndpoint = URI.create(direct + "upload/resumable");
        this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(60));
        var builder = RestClient.builder().baseUrl(url.replaceAll("/+$", "") + "/storage/v1")
            .requestFactory(factory).defaultHeader("apikey", key);
        if (!key.startsWith("sb_secret_")) builder.defaultHeader("Authorization", "Bearer " + key);
        this.client = builder.build();
    }

    public void put(String key, InputStream content, long size, String contentType) throws IOException {
        if (size > CHUNK_SIZE) {
            uploadResumable(key, content, size, contentType);
            return;
        }
        try {
            byte[] bytes = content.readNBytes((int) size);
            if (bytes.length != size) throw new IOException("Tamaño de archivo incorrecto");
            client.post().uri("/object/{bucket}/{key}", bucket, key)
                .contentType(MediaType.parseMediaType(contentType)).header("x-upsert", "false")
                .body(bytes).retrieve().toBodilessEntity();
        } catch (RestClientResponseException ex) {
            if (ex.getStatusCode().value() == 413) throw new StorageLimitException();
            throw new IOException("Error al almacenar archivo", ex);
        } catch (RestClientException ex) { throw new IOException("Error al almacenar archivo", ex); }
    }

    private void uploadResumable(String key, InputStream content, long size, String contentType) throws IOException {
        String token;
        try {
            SignedUpload signed = client.post().uri("/object/upload/sign/{bucket}/{key}", bucket, key)
                .header("x-upsert", "false").retrieve().body(SignedUpload.class);
            token = signed == null ? null : signed.token();
            if (token == null && signed != null && signed.url() != null) {
                String query = URI.create(signed.url()).getQuery();
                if (query != null) for (String part : query.split("&")) {
                    if (part.startsWith("token=")) token = part.substring(6);
                }
            }
            if (token == null || token.isBlank()) throw new IOException("No se obtuvo autorización de carga");
        } catch (RestClientException ex) { throw new IOException("No se pudo autorizar la carga", ex); }

        String metadata = "bucketName " + encode(bucket) + ",objectName " + encode(key)
            + ",contentType " + encode(contentType) + ",cacheControl " + encode("3600");
        var created = send(tusRequest(tusEndpoint, token).header("Upload-Length", Long.toString(size))
            .header("Upload-Metadata", metadata).POST(HttpRequest.BodyPublishers.noBody()).build());
        assertStatus(created, 201);
        URI upload = tusEndpoint.resolve(created.headers().firstValue("Location").orElseThrow(() -> new IOException("Falta URL de carga")));
        if (!sameOrigin(upload, tusEndpoint) && !sameOrigin(upload, apiBase)) throw new IOException("URL de carga inválida");

        long offset = 0;
        while (offset < size) {
            int length = (int) Math.min(CHUNK_SIZE, size - offset);
            byte[] chunk = content.readNBytes(length);
            if (chunk.length != length) throw new IOException("Tamaño de archivo incorrecto");
            sendChunk(upload, token, offset, chunk);
            offset += length;
        }
    }

    private void sendChunk(URI upload, String token, long offset, byte[] chunk) throws IOException {
        long expected = offset + chunk.length;
        IOException failure = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                var response = send(tusRequest(upload, token).header("Upload-Offset", Long.toString(offset))
                    .header("Content-Type", "application/offset+octet-stream")
                    .method("PATCH", HttpRequest.BodyPublishers.ofByteArray(chunk)).build());
                assertStatus(response, 204);
                if (uploadOffset(response) == expected) return;
                throw new IOException("El almacenamiento confirmó un tamaño incorrecto");
            } catch (StorageLimitException ex) { throw ex; }
            catch (IOException ex) {
                failure = ex;
                // Check whether the previous chunk was accepted before retrying it.
                var state = send(tusRequest(upload, token).method("HEAD", HttpRequest.BodyPublishers.noBody()).build());
                if (state.statusCode() != 204) assertStatus(state, 200);
                long confirmed = uploadOffset(state);
                if (confirmed == expected) return;
                if (confirmed != offset) throw new IOException("Posición de carga inesperada", ex);
            }
        }
        throw failure == null ? new IOException("Error al cargar fragmento") : failure;
    }

    private HttpRequest.Builder tusRequest(URI uri, String token) {
        return HttpRequest.newBuilder(uri).timeout(Duration.ofMinutes(5)).header("Tus-Resumable", "1.0.0")
            .header("x-signature", token).header("apikey", apiKey);
    }

    private HttpResponse<Void> send(HttpRequest request) throws IOException {
        try { return http.send(request, HttpResponse.BodyHandlers.discarding()); }
        catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IOException("Carga interrumpida", ex); }
    }

    private void assertStatus(HttpResponse<?> response, int expected) throws IOException {
        if (response.statusCode() == 413) throw new StorageLimitException();
        if (response.statusCode() != expected) throw new IOException("Storage respondió HTTP " + response.statusCode());
    }

    private long uploadOffset(HttpResponse<?> response) throws IOException {
        try { return Long.parseLong(response.headers().firstValue("Upload-Offset").orElse("-1")); }
        catch (NumberFormatException ex) { throw new IOException("Posición de carga inválida", ex); }
    }

    private boolean sameOrigin(URI a, URI b) {
        return java.util.Objects.equals(a.getScheme(), b.getScheme()) && java.util.Objects.equals(a.getAuthority(), b.getAuthority());
    }

    private String encode(String value) { return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8)); }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record SignedUpload(String token, @JsonAlias({"signedURL", "signedUrl"}) String url) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record SignedRead(@JsonAlias({"signedURL", "signedUrl"}) String url) {}

    @Override
    public Optional<URI> signedReadUrl(String key, int expiresIn) throws IOException {
        try {
            SignedRead signed = client.post().uri("/object/sign/{bucket}/{key}", bucket, key)
                .contentType(MediaType.APPLICATION_JSON).body(Map.of("expiresIn", expiresIn))
                .retrieve().body(SignedRead.class);
            if (signed == null || signed.url() == null) throw new IOException("Falta URL de visualización");
            URI url = apiBase.resolve(signed.url().replaceFirst("^/object/", "object/"));
            String expectedPath = apiBase.getPath() + "object/sign/" + bucket + "/" + key;
            if (!sameOrigin(url, apiBase) || !expectedPath.equals(url.getPath()) || url.getQuery() == null) {
                throw new IOException("URL de visualización inválida");
            }
            return Optional.of(url);
        } catch (RestClientException | IllegalArgumentException ex) {
            throw new IOException("No se pudo autorizar la visualización", ex);
        }
    }

    public InputStream read(String key) throws IOException {
        var request = HttpRequest.newBuilder(apiBase.resolve("object/authenticated/" + bucket + "/" + key))
            .timeout(Duration.ofMinutes(2)).header("apikey", apiKey);
        if (!apiKey.startsWith("sb_secret_")) request.header("Authorization", "Bearer " + apiKey);
        try {
            var response = http.send(request.GET().build(), HttpResponse.BodyHandlers.ofInputStream());
            if (response.statusCode() != 200) {
                response.body().close();
                throw new IOException("No se pudo recuperar el archivo: HTTP " + response.statusCode());
            }
            return response.body();
        } catch (InterruptedException ex) { Thread.currentThread().interrupt(); throw new IOException("Descarga interrumpida", ex); }
    }

    public void delete(String key) throws IOException {
        try {
            client.delete().uri("/object/{bucket}/{key}", bucket, key).retrieve().toBodilessEntity();
        } catch (RestClientException ex) { throw new IOException("Error al eliminar archivo", ex); }
    }
}
