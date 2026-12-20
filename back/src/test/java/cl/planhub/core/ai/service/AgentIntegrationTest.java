package cl.planhub.core.ai.service;

import cl.planhub.core.ai.dto.ChatRequest;
import cl.planhub.core.plan.dto.*;
import cl.planhub.core.plan.service.PlanService;
import cl.planhub.core.project.service.ProjectService;
import com.sun.net.httpserver.HttpServer;
import java.io.ByteArrayInputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AgentIntegrationTest {
    private final UUID plan = UUID.randomUUID(), project = UUID.randomUUID(), version = UUID.randomUUID();
    private final PlanService plans = mock(PlanService.class);
    private final ProjectService projects = mock(ProjectService.class);
    private final AnalysisRepository jobs = mock(AnalysisRepository.class);
    private final ActionRepository actions = mock(ActionRepository.class);
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void multipartAndHeaderOnActualHttpTransport() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var request = new AtomicReference<String>();
        var key = new AtomicReference<String>();
        server.createContext("/api/v1/batches", exchange -> {
            try (exchange) {
                key.set(exchange.getRequestHeaders().getFirst("X-API-Key"));
                request.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                byte[] reply = "{\"batch_id\":\"batch\",\"document_ids\":[\"doc\"]}".getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(202, reply.length);
                exchange.getResponseBody().write(reply);
            }
        });
        server.start();
        try {
            var client = new AgentClient("http://127.0.0.1:" + server.getAddress().getPort() + "/api/v1/", "test-key");
            assertEquals("batch", client.upload(pdf()).path("batch_id").asString());
            assertEquals("test-key", key.get());
            assertTrue(request.get().contains("name=\"files\""));
            assertTrue(request.get().contains("filename=\"test.pdf\""));
            assertTrue(request.get().contains("%PDF-1.7"));
        } finally {
            server.stop(0);
        }
    }

    private PlanDownload pdf() {
        return new PlanDownload("test.pdf", 8, "application/pdf",
            new ByteArrayInputStream("%PDF-1.7".getBytes(StandardCharsets.US_ASCII)));
    }

    @Test void permissionsBeforeCharging() {
        var client = mock(AgentClient.class);
        var service = new AiService(plans, projects, client, jobs, actions, json, 100);
        when(plans.get(plan,"reader")).thenReturn(new PlanView(plan,project,"P","",1,"PDF"));
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(projects).requireEdit(project,"reader");
        assertThrows(ResponseStatusException.class, () -> service.start(plan,version,"reader"));
        verifyNoInteractions(client, jobs, actions);
    }

    @Test void duplicateStartArchiveAndChatFromStoredVersion() {
        var client = mock(AgentClient.class);
        var service = new AiService(plans, projects, client, jobs, actions, json, 100);
        var stored = new AtomicReference<Analysis>();
        when(plans.get(plan,"editor")).thenReturn(new PlanView(plan,project,"P","",1,"PDF"));
        when(plans.revision(plan,version,"editor")).thenReturn(
            new RevisionView(version,1,"test.pdf","", "editor", Instant.EPOCH,8));
        when(plans.download(plan,"editor",version)).thenReturn(pdf());
        when(jobs.findById(version)).thenAnswer(i -> Optional.ofNullable(stored.get()));
        when(jobs.saveAndFlush(any(Analysis.class))).thenAnswer(i -> {
            stored.set(i.getArgument(0));
            return stored.get();
        });
        when(client.upload(any())).thenReturn(json.readTree("{\"batch_id\":\"b\",\"document_ids\":[\"d\"]}"));
        service.start(plan,version,"editor");
        assertEquals("queued", service.start(plan,version,"editor").state());
        verify(client,times(1)).upload(any());
        when(client.configured()).thenReturn(true);
        when(jobs.findByStateIn(any())).thenReturn(List.of(stored.get()));
        when(client.status("b")).thenReturn(json.readTree("{\"status\":\"completed\",\"batch_id\":\"b\"}"));
        when(client.document("d")).thenReturn(json.readTree("""
            {"id":"d","pages":[{"page":1,"result":{"page":1,"source_sha256":"abc","page_id":"p",
            "tables":{},"occurrences":{},"ocr":["privado"],
            "findings":[{"reason":"Revisar etiqueta","evidence_ids":["a","b"]}],
            "evidence":[{"id":"a","region":"graphics","raw_value":"XV-01\\r\\nprivado",
            "fields":{"tag":"XV-DN50-002","text":"privado"},"ocr_sources":["privado"],"crop":"privado","bbox":[1]},
            {"id":"e","region":"title","raw_value":"privado"},
            {"id":"b","region":"ocr_candidate","raw_value":"%sprivado","fields":{"tag":12}}],
            "title":{"drawing_number":"PL-01"},"document_type":"PID","counts":[],
            "review":{"pending":1,"repairs":[{"evidence_id":"e","region":"title","kind":"corrected",
            "value":"PL-01","changed":["01"],"note":"Corregido","requires_confirmation":true,
            "ocr":["privado"],"extra":"privado"}]}}}]}
            """.formatted("1".repeat(80))));
        when(client.preview("d")).thenReturn(json.readTree("{\"pages\":[]}"));
        new AnalysisMonitor(jobs, client).poll();
        assertEquals("completed", service.status(plan,version,"editor").state());
        when(client.chat(any())).thenAnswer(i -> {
            String payload = json.writeValueAsString(i.getArgument(0, Object.class));
            var body = json.readTree(payload);
            var sheet = body.path("extraction");
            assertEquals("PL-01", sheet.path("title").path("drawing_number").asString());
            assertEquals("PID", sheet.path("document_type").asString());
            assertTrue(sheet.path("counts").isArray());
            assertEquals(json.readTree("""
                [{"id":"a","region":"graphics","raw_value":"XV-01","fields":{"tag":"XV-DN50-002"}},
                 {"id":"b","region":"ocr_candidate","raw_value":"%s"}]
                """.formatted("1".repeat(80))), sheet.path("evidence"));
            assertFalse(payload.contains("ocr_sources"));
            assertEquals(json.readTree("""
                {"repairs":[{"evidence_id":"e","region":"title","kind":"corrected","value":"PL-01",
                "changed":["01"],"note":"Corregido","requires_confirmation":true}]}
                """), sheet.path("review"));
            assertEquals(json.readTree("""
                [{"role":"user","text":"Explícame el plano"},{"role":"assistant","text":"Es un P&ID."}]
                """), body.path("history"));
            assertFalse(payload.contains("\"ocr\""));
            assertFalse(payload.contains("privado"));
            assertFalse(payload.contains("editor"));
            return json.readTree("{\"answer\":\"listo\",\"page_id\":\"p\"}");
        });
        var history = List.of(new ChatRequest.Turn("user", "a".repeat(3000)),
            new ChatRequest.Turn("assistant", "b".repeat(3000)),
            new ChatRequest.Turn("user", "Explícame el plano"), new ChatRequest.Turn("assistant", "Es un P&ID."));
        assertEquals("listo", service.chat("editor", new ChatRequest(plan,"¿Qué válvulas hay?",version,1,null,history))
            .path("answer").asString());
        verify(client, times(1)).document("d");
        assertThrows(ResponseStatusException.class,
            () -> service.chat("editor", new ChatRequest(plan,"¿Qué válvulas hay?",version,2,null,null)));
        var error = assertThrows(ResponseStatusException.class, () -> service.chat("editor",
            new ChatRequest(plan,"¿Qué válvulas hay?",version,1,null,history.subList(1, 3))));
        assertEquals(HttpStatus.BAD_REQUEST, error.getStatusCode());
        verify(client, times(1)).chat(any());
    }
}
