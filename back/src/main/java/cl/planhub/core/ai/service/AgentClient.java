package cl.planhub.core.ai.service;

import cl.planhub.core.plan.dto.PlanDownload;
import java.net.URI;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Set;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.*;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.*;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;

/** Único cliente de FastAPI. Nunca sigue las URLs devueltas en los recibos. */
@Component
public class AgentClient {
    private final RestClient client;
    private final boolean configured;

    public AgentClient(@Value("${planhub.ai.base-url}") String endpoint,
                       @Value("${planhub.ai.token}") String token) {
        String url = endpoint.strip().replaceAll("/+$", "");
        configured = !url.isEmpty() && !token.isBlank();
        if (configured) {
            URI uri = URI.create(url);
            boolean local = "http".equals(uri.getScheme()) && Set.of("localhost", "127.0.0.1", "[::1]").contains(uri.getHost());
            if ((!local && !"https".equals(uri.getScheme())) || uri.getHost() == null ||
                uri.getUserInfo() != null || uri.getQuery() != null || uri.getFragment() != null ||
                !(uri.getPath().isEmpty() || uri.getPath().equals("/api/v1"))) {
                throw new IllegalArgumentException("PLANOS_API_URL debe ser el origen HTTPS o la base /api/v1");
            }
            if (uri.getPath().isEmpty()) url += "/api/v1";
        }
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .followRedirects(HttpClient.Redirect.NEVER).connectTimeout(Duration.ofSeconds(8)).build());
        factory.setReadTimeout(Duration.ofSeconds(120));
        client = RestClient.builder().baseUrl(url).requestFactory(factory)
            .defaultHeader("X-API-Key", token.strip()).defaultHeader("ngrok-skip-browser-warning", "1").build();
    }

    public boolean configured() { return configured; }

    public void requireConfigured() {
        if (!configured) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Agente sin configurar");
    }

    private <T> T request(Supplier<T> call) {
        requireConfigured();
        try {
            T result = call.get();
            if (result != null) return result;
        } catch (RestClientResponseException ex) {
            switch (ex.getStatusCode().value()) {
                case 404 -> throw new ResponseStatusException(HttpStatus.GONE, "El lote ya no está en el agente");
                case 401, 403 -> throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Verifica PLANOS_API_KEY");
                case 409, 413, 422, 429, 503 -> throw new ResponseStatusException(ex.getStatusCode(),
                    "El agente rechazó la operación (" + ex.getStatusCode().value() + ")");
            }
        } catch (RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "No se pudo comunicar con el agente");
        }
        throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Respuesta inválida del agente");
    }

    public JsonNode upload(PlanDownload file) {
        var parts = new LinkedMultiValueMap<String, Object>();
        var headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_PDF);
        // Conservar el nombre original para la comprobación de revisión de FastAPI.
        headers.setContentDispositionFormData("files", file.filename());
        parts.add("files", new HttpEntity<>(new InputStreamResource(file.content()), headers));
        return request(() -> client.post().uri("/batches").contentType(MediaType.MULTIPART_FORM_DATA)
            .body(parts).retrieve().body(JsonNode.class));
    }

    public JsonNode status(String batch) { return get("/batches/{id}", batch); }
    public JsonNode document(String document) { return get("/documents/{id}", document); }
    public JsonNode preview(String document) { return get("/documents/{id}/bim-preview", document); }
    public byte[] bcf(String document) {
        return request(() -> client.get().uri("/documents/{id}/issues.bcfzip", document).retrieve().body(byte[].class));
    }
    public JsonNode retry(String page) {
        return request(() -> client.post().uri("/pages/{id}/retry", page).retrieve().body(JsonNode.class));
    }
    private JsonNode get(String path, String id) {
        return request(() -> client.get().uri(path, id).retrieve().body(JsonNode.class));
    }
    public JsonNode chat(Object question) { return post("/chat", question); }
    public JsonNode convert(Object conversion) { return post("/ifc", conversion); }
    public JsonNode compare(Object versions) { return post("/compare", versions); }
    private JsonNode post(String path, Object body) {
        return request(() -> client.post().uri(path).contentType(MediaType.APPLICATION_JSON)
            .body(body).retrieve().body(JsonNode.class));
    }
}
