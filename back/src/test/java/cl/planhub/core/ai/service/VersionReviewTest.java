package cl.planhub.core.ai.service;

import cl.planhub.core.collaboration.service.CollaborationService;
import cl.planhub.core.plan.dto.PlanView;
import cl.planhub.core.plan.dto.RevisionView;
import cl.planhub.core.plan.service.PlanService;
import cl.planhub.core.project.service.ProjectService;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

class VersionReviewTest {
    private final UUID plan = UUID.randomUUID(), project = UUID.randomUUID(), base = UUID.randomUUID(), created = UUID.randomUUID();
    private final PlanService plans = mock(PlanService.class);
    private final ProjectService projects = mock(ProjectService.class);
    private final CollaborationService comments = mock(CollaborationService.class);
    private final AgentClient agent = mock(AgentClient.class);
    private final AnalysisRepository jobs = mock(AnalysisRepository.class);
    private final ReviewRepository reviews = mock(ReviewRepository.class);
    private final JsonMapper json = JsonMapper.builder().build();
    private final VersionReviewService service =
        new VersionReviewService(plans, projects, comments, agent, jobs, reviews, json, 100);
    private final AtomicReference<VersionReview> stored = new AtomicReference<>();
    private final MockMultipartFile pdf = new MockMultipartFile("file", "plano_C-1.pdf", "application/pdf",
        "%PDF-1.7".getBytes(StandardCharsets.US_ASCII));

    @BeforeEach void wiring() {
        when(plans.get(plan, "editor")).thenReturn(new PlanView(plan, project, "P", "", 1, "PDF"));
        when(plans.history(plan, "editor")).thenReturn(List.of(new RevisionView(base, 1, "plano_B-1.pdf", "", "editor", Instant.EPOCH, 8)));
        when(plans.stage(plan, "editor", pdf)).thenReturn(new PlanService.Staged("plano_C-1.pdf", "clave.pdf", 8));
        var analysis = new Analysis(plan, base, "editor");
        analysis.documentJson = "{\"id\":\"antes\",\"pages\":[{\"page\":1,\"result\":{\"page\":1,\"source_sha256\":\"aaa\"}}]}";
        when(jobs.findById(base)).thenReturn(Optional.of(analysis));
        when(reviews.saveAndFlush(any(VersionReview.class))).thenAnswer(call -> {
            stored.set(call.getArgument(0));
            return stored.get();
        });
        when(reviews.findById(any())).thenAnswer(call -> Optional.ofNullable(stored.get()));
        when(reviews.findByStateIn(any())).thenAnswer(call -> List.of(stored.get()));
        when(agent.configured()).thenReturn(true);
        when(agent.upload(any())).thenReturn(json.readTree("{\"batch_id\":\"b\",\"document_ids\":[\"d\"]}"));
        when(agent.status("b")).thenReturn(json.readTree("{\"status\":\"completed\",\"batch_id\":\"b\"}"));
        when(agent.document("d")).thenReturn(json.readTree("""
            {"id":"d","pages":[{"page":1,"result":{"page":1,"source_sha256":"bbb","findings":[{"id":"h"}]}},
            {"page":2,"result":null}]}
            """));
        when(agent.preview("d")).thenReturn(json.readTree("{\"pages\":[]}"));
        when(agent.bcf("d")).thenReturn(new byte[] {1, 2});
    }

    @Test void comparesBeforeTheVersionExistsAndConfirmsWithoutSecondReading() {
        assertEquals("queued", service.start(plan, "editor", pdf, " Cambio de válvulas ").state());
        assertEquals("Cambio de válvulas", stored.get().message);
        verify(plans, never()).publish(any(), any(), any(), any());

        var payload = ArgumentCaptor.forClass(Object.class);
        when(agent.compare(payload.capture())).thenReturn(json.readTree(
            "{\"status\":\"changed\",\"observation\":\"Cambios\",\"changes\":[]}"));
        service.poll();
        assertEquals("ready", stored.get().state);
        String sent = json.writeValueAsString(payload.getValue());
        assertTrue(sent.contains("\"previous\":[{\"page\":1,\"source_sha256\":\"aaa\"}]"), sent);
        // La hoja sin lectura viaja solo con su número para que el agente la informe.
        assertTrue(sent.contains("\"source_sha256\":\"bbb\"") && sent.contains("{\"page\":2}"), sent);
        when(reviews.findFirstByDocumentIdAndVersionIdIsNullOrderByCreatedAtDesc(plan)).thenReturn(Optional.of(stored.get()));
        assertEquals("Cambios", service.open(plan, "editor").orElseThrow().comparison().path("observation").asString());

        when(plans.publish(any(), any(), any(), any())).thenReturn(
            new RevisionView(created, 2, "plano_C-1.pdf", "Cambio de válvulas", "editor", Instant.EPOCH, 8));
        assertEquals(created, service.confirm(plan, stored.get().id, "editor", " Observación de Hestia ").id());
        verify(plans).publish(plan, "editor", new PlanService.Staged("plano_C-1.pdf", "clave.pdf", 8), "Cambio de válvulas");
        var job = ArgumentCaptor.forClass(Analysis.class);
        verify(jobs).save(job.capture());
        assertEquals(created, job.getValue().versionId);
        assertEquals("completed", job.getValue().state);
        assertTrue(job.getValue().documentJson.contains("bbb"));
        assertArrayEquals(new byte[] {1, 2}, job.getValue().bcf);
        verify(comments).comment(plan, created, "editor",
            "Hestia · versión 2 comparada con la versión 1\nObservación de Hestia");
        assertEquals("confirmed", stored.get().state);
        assertEquals(created, stored.get().versionId);
        assertNull(stored.get().documentJson);
        assertNotNull(stored.get().comparisonJson);
        verify(agent, times(1)).upload(any());
        verify(plans, never()).unstage(any());
    }

    @Test void permissionAndBaselineBeforeCharging() {
        when(plans.get(plan, "reader")).thenReturn(new PlanView(plan, project, "P", "", 1, "PDF"));
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(projects).requireEdit(project, "reader");
        assertThrows(ResponseStatusException.class, () -> service.start(plan, "reader", pdf, "Cambio"));
        when(jobs.findById(base)).thenReturn(Optional.of(new Analysis(plan, base, "editor")));
        var missing = assertThrows(ResponseStatusException.class, () -> service.start(plan, "editor", pdf, "Cambio"));
        assertEquals(HttpStatus.CONFLICT, missing.getStatusCode());
        verify(plans, never()).stage(any(), any(), any());
        verify(agent, never()).upload(any());
    }

    @Test void rejectedSubmissionLeavesNoFileBehind() {
        when(agent.upload(any())).thenThrow(new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Sin clave"));
        assertThrows(ResponseStatusException.class, () -> service.start(plan, "editor", pdf, "Cambio"));
        verify(reviews).deleteById(stored.get().id);
        verify(plans).unstage("clave.pdf");
    }

    @Test void failedComparisonStillAllowsTheUpload() {
        service.start(plan, "editor", pdf, "Cambio");
        when(agent.compare(any())).thenThrow(new ResponseStatusException(HttpStatus.GONE, "Sin operación"));
        service.poll();
        assertEquals("ready", stored.get().state);
        assertNull(stored.get().comparisonJson);
        assertEquals("El agente no pudo comparar las versiones.", stored.get().warning);
        assertNotNull(stored.get().documentJson);
    }

    @Test void runningOrStaleReviewIsNotConfirmedAndDiscardCleansUp() {
        service.start(plan, "editor", pdf, "Cambio");
        UUID id = stored.get().id;
        var running = assertThrows(ResponseStatusException.class, () -> service.confirm(plan, id, "editor", null));
        assertEquals(HttpStatus.CONFLICT, running.getStatusCode());
        stored.get().state = "ready";
        when(plans.history(plan, "editor")).thenReturn(List.of(
            new RevisionView(UUID.randomUUID(), 2, "otro.pdf", "", "otra", Instant.EPOCH, 8),
            new RevisionView(base, 1, "plano_B-1.pdf", "", "editor", Instant.EPOCH, 8)));
        var stale = assertThrows(ResponseStatusException.class, () -> service.confirm(plan, id, "editor", null));
        assertEquals(HttpStatus.CONFLICT, stale.getStatusCode());
        verify(plans, never()).publish(any(), any(), any(), any());
        service.discard(plan, id, "editor");
        verify(reviews).deleteById(id);
        verify(plans).unstage("clave.pdf");
    }

    @Test void withoutReadingThePersonsNoteIsAPlainComment() {
        service.start(plan, "editor", pdf, "Cambio");
        stored.get().state = "failed";
        when(plans.publish(any(), any(), any(), any())).thenReturn(
            new RevisionView(created, 2, "plano_C-1.pdf", "Cambio", "editor", Instant.EPOCH, 8));
        assertEquals(created, service.confirm(plan, stored.get().id, "editor", "Subida sin lectura").id());
        verify(comments).comment(plan, created, "editor", "Subida sin lectura");
        verify(jobs, never()).save(any());
        assertEquals("confirmed", stored.get().state);
    }
}
