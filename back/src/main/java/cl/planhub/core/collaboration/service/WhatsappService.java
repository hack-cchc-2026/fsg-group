package cl.planhub.core.collaboration.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import cl.planhub.core.plan.dto.PlanView;
import cl.planhub.core.plan.dto.PlanDownload;
import cl.planhub.core.plan.dto.RevisionView;
import cl.planhub.core.plan.service.PlanService;
import cl.planhub.core.project.service.ProjectService;
import cl.planhub.core.user.repository.AccountRepository;
import java.io.IOException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.InputStreamResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;

@Service
public class WhatsappService {
    private static final Logger log = LoggerFactory.getLogger(WhatsappService.class);
    private static final long MAX_DOCUMENT_SIZE = 100_000_000L;
    private final PlanService plans;
    private final ProjectService projects;
    private final AccountRepository accounts;
    private final RestClient client;
    private final String endpoint;
    private final String template;
    private final String language;
    private final boolean configured;

    public WhatsappService(PlanService plans, ProjectService projects, AccountRepository accounts,
            @Value("${planhub.whatsapp.token}") String token,
            @Value("${planhub.whatsapp.phone-number-id}") String phoneId,
            @Value("${planhub.whatsapp.api-version}") String apiVersion,
            @Value("${planhub.whatsapp.template}") String template,
            @Value("${planhub.whatsapp.language}") String language) {
        this.plans = plans;
        this.projects = projects;
        this.accounts = accounts;
        this.template = template;
        this.language = language;
        this.configured = !token.isBlank() && phoneId.matches("[0-9]+")
            && apiVersion.matches("v[0-9]+\\.[0-9]+");
        this.endpoint = "https://graph.facebook.com/" + apiVersion + "/" + phoneId;
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build());
        factory.setReadTimeout(Duration.ofMinutes(5));
        var builder = RestClient.builder().requestFactory(factory);
        if (!token.isBlank()) builder.defaultHeader("Authorization", "Bearer " + token);
        this.client = builder.build();
    }

    public boolean isConfigured() { return configured; }

    public void send(UUID planId, UUID recipientId, String actor) {
        PlanView plan = plans.get(planId, actor);
        projects.requireManage(plan.projectId(), actor);
        if (!configured) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "WhatsApp Business no está configurado.");

        var recipient = accounts.findById(recipientId).filter(a -> a.isActive() && a.getPhone() != null
            && a.getPhone().matches("\\+[1-9][0-9]{7,14}"))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "El usuario necesita un teléfono válido y una cuenta activa."));
        RevisionView latest = plans.history(planId, actor).stream()
            .max(java.util.Comparator.comparingInt(RevisionView::number))
            .orElseThrow(() -> new ResponseStatusException(HttpStatus.BAD_REQUEST, "El plano todavía no tiene un archivo."));
        if (!latest.filename().toLowerCase(java.util.Locale.ROOT).endsWith(".pdf")) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La última versión debe ser un PDF.");
        }
        if (latest.sizeBytes() > MAX_DOCUMENT_SIZE) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "El PDF supera el límite de 100 MB de WhatsApp.");
        }
        String phone = recipient.getPhone().substring(1);
        try {
            PlanDownload download = plans.download(planId, actor, latest.id());
            String mediaId = uploadPdf(download);
            Map<String, String> document = Map.of("id", mediaId, "filename", download.filename());
            Map<String, Object> body;
            if (template.isBlank()) {
                body = Map.of("messaging_product", "whatsapp", "to", phone, "type", "document",
                    "document", Map.of("id", mediaId, "filename", download.filename(),
                        "caption", "PlanHub: te comparto el plano " + plan.name() + "."));
            } else {
                var header = Map.of("type", "header", "parameters", List.of(Map.of("type", "document", "document", document)));
                var text = Map.of("type", "body", "parameters", List.of(Map.of("type", "text", "text", plan.name().replaceAll("\\s+", " "))));
                body = Map.of("messaging_product", "whatsapp", "to", phone, "type", "template",
                    "template", Map.of("name", template, "language", Map.of("code", language), "components", List.of(header, text)));
            }
            client.post().uri(endpoint + "/messages").contentType(MediaType.APPLICATION_JSON).body(body).retrieve().toBodilessEntity();
        } catch (RestClientResponseException ex) {
            throw metaFailure(ex, "envío del mensaje");
        } catch (RestClientException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY,
                "No se pudo confirmar la solicitud con WhatsApp. Comprueba el estado antes de reenviar.");
        }
    }

    private String uploadPdf(PlanDownload download) {
        try (var content = download.content()) {
            var resource = new InputStreamResource(content) {
                @Override public String getFilename() { return download.filename(); }
                @Override public long contentLength() { return download.sizeBytes(); }
            };
            var parts = new LinkedMultiValueMap<String, Object>();
            parts.add("messaging_product", "whatsapp");
            parts.add("type", "application/pdf");
            var fileHeaders = new HttpHeaders();
            fileHeaders.setContentType(MediaType.APPLICATION_PDF);
            parts.add("file", new HttpEntity<>(resource, fileHeaders));
            MediaUpload uploaded = client.post().uri(endpoint + "/media").contentType(MediaType.MULTIPART_FORM_DATA)
                .body(parts).retrieve().body(MediaUpload.class);
            if (uploaded == null || uploaded.id() == null || uploaded.id().isBlank()) {
                throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Meta no devolvió el identificador del PDF.");
            }
            return uploaded.id();
        } catch (RestClientResponseException ex) {
            throw metaFailure(ex, "carga del PDF");
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "No se pudo leer el PDF para enviarlo.");
        }
    }

    private ResponseStatusException metaFailure(RestClientResponseException response, String operation) {
        MetaError error = null;
        try {
            MetaErrorResponse body = response.getResponseBodyAs(MetaErrorResponse.class);
            if (body != null) error = body.error();
        } catch (RuntimeException ignored) {
            // Meta occasionally returns a response without a JSON error body.
        }
        int status = response.getStatusCode().value();
        Integer code = error == null ? null : error.code();
        Integer subcode = error == null ? null : error.error_subcode();
        log.warn("Meta rechazó {}: HTTP {}, código {}, subcódigo {}", operation, status, code, subcode);
        String detail = code == null ? "Revisa la configuración y el estado de la cuenta en Meta." : switch (code) {
            case 190 -> "El token es inválido o expiró. Genera uno nuevo en Meta.";
            case 131030 -> "El número del destinatario no está autorizado en la cuenta de prueba.";
            case 131031 -> "Meta restringió la cuenta. Revisa la verificación del negocio.";
            case 131047 -> "La conversación de 24 horas está cerrada. Usa una plantilla aprobada o pide al destinatario que responda.";
            case 132001 -> "La plantilla aún no está aprobada o su nombre e idioma no coinciden.";
            case 132000, 132012 -> "Los parámetros del documento no coinciden con la plantilla de Meta.";
            case 131053 -> "Meta no pudo cargar el PDF. Revisa el formato y tamaño del archivo.";
            default -> "Consulta el código en la documentación de errores de WhatsApp Business.";
        };
        String reference = code == null ? "HTTP " + status : "código " + code + (subcode == null ? "" : "/" + subcode);
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY,
            "Meta rechazó " + operation + " (" + reference + "). " + detail);
    }

    private record MediaUpload(String id) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record MetaErrorResponse(MetaError error) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record MetaError(Integer code, Integer error_subcode) {}
}
