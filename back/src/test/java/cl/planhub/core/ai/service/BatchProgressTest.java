package cl.planhub.core.ai.service;

import cl.planhub.core.collaboration.service.CollaborationService;
import cl.planhub.core.plan.service.PlanService;
import cl.planhub.core.project.service.ProjectService;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BatchProgressTest {
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-20T12:00:00Z"), ZoneOffset.UTC);
    private final JsonMapper json = JsonMapper.builder().build();
    private final AgentClient agent = mock(AgentClient.class);
    private final AnalysisRepository jobs = mock(AnalysisRepository.class);
    private final ReviewRepository reviews = mock(ReviewRepository.class);
    private final AnalysisMonitor monitor = new AnalysisMonitor(jobs, agent, clock);
    private final VersionReviewService service = new VersionReviewService(mock(PlanService.class),
        mock(ProjectService.class), mock(CollaborationService.class), agent, jobs, reviews, json, 100, clock);
    private final Analysis job = new Analysis(UUID.randomUUID(), UUID.randomUUID(), "editor");
    private final VersionReview review = new VersionReview(UUID.randomUUID(), UUID.randomUUID(), "editor",
        "plano.pdf", "clave.pdf", 8, "Cambio");

    @BeforeEach void wiring() {
        job.createdAt = review.createdAt = clock.instant().minusSeconds(600);
        job.state = review.state = "running";
        job.batchId = review.batchId = "b";
        job.agentDocumentId = review.agentDocumentId = "d";
        job.warning = review.warning = "Aviso anterior";
        when(agent.configured()).thenReturn(true);
        when(jobs.findByStateIn(any())).thenReturn(List.of(job));
        when(reviews.findByStateIn(any())).thenReturn(List.of(review));
    }

    private void pollUnknownBatch() {
        when(agent.status("b")).thenThrow(new ResponseStatusException(HttpStatus.GONE, "Lote desconocido"));
        monitor.poll();
        service.poll();
        verify(agent, times(2)).status("b");
    }

    private void assertUnchanged() {
        assertEquals("running", job.state);
        assertEquals("running", review.state);
        assertEquals("Aviso anterior", job.warning);
        assertEquals("Aviso anterior", review.warning);
        verify(jobs, never()).saveAndFlush(any());
        verify(reviews, never()).saveAndFlush(any());
    }

    private void assertLost(String warning) {
        assertEquals("lost", job.state);
        assertEquals("lost", review.state);
        assertEquals(warning, job.warning);
        assertEquals(warning, review.warning);
        verify(jobs).saveAndFlush(job);
        verify(reviews).saveAndFlush(review);
    }

    @Test void recentCheckProtectsBothRows() {
        String progress = "{\"checked_at\":\"2026-12-20T11:59:01Z\"}";
        job.progressJson = review.progressJson = progress;
        pollUnknownBatch();
        assertUnchanged();
        assertEquals(progress, job.progressJson);
        assertEquals(progress, review.progressJson);
    }

    @Test void checkExpiresAtSixtySeconds() {
        job.progressJson = review.progressJson = "{\"checked_at\":\"2026-12-20T11:59:00Z\"}";
        pollUnknownBatch();
        assertLost("Lote desconocido");
    }

    @Test void recentCreationProtectsRowsWithoutProgress() {
        job.createdAt = review.createdAt = clock.instant().minusSeconds(5);
        pollUnknownBatch();
        assertUnchanged();
    }

    @Test void oldRowsWithoutProgressAreLost() {
        pollUnknownBatch();
        assertLost("Lote desconocido");
    }

    @Test void missingOrInvalidCheckFallsBackToCreation() {
        job.createdAt = review.createdAt = clock.instant().minusSeconds(5);
        job.progressJson = "{\"status\":\"running\"}";
        review.progressJson = "{\"checked_at\":\"fecha inválida\"}";
        pollUnknownBatch();
        assertUnchanged();
    }

    @Test void successfulStatusAddsCheckAndPreservesAgentFields() {
        String progress = """
            {"batch_id":"b","status":"running","progress":50,"pending_reviews":1,
             "total_pages":2,"pages":[{"number":1,"status":"completed"}]}
            """;
        when(agent.status("b")).thenAnswer(call -> json.readTree(progress));
        monitor.poll();
        service.poll();
        var expected = (ObjectNode) json.readTree(progress);
        expected.put("checked_at", clock.instant().toString());
        assertEquals(expected, json.readTree(job.progressJson));
        assertEquals(expected, json.readTree(review.progressJson));
        assertNull(job.warning);
        assertNull(review.warning);
        verify(jobs).saveAndFlush(job);
        verify(reviews).saveAndFlush(review);
    }

    @Test void successfulCheckDoesNotHideMissingDocument() {
        when(agent.status("b")).thenReturn(json.readTree("{\"batch_id\":\"b\",\"status\":\"completed\"}"));
        when(agent.document("d")).thenThrow(new ResponseStatusException(HttpStatus.GONE, "Documento ausente"));
        monitor.poll();
        service.poll();
        assertLost("Documento ausente");
    }
}
