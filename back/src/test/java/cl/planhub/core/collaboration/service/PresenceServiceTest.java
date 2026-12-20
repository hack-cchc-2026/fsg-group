package cl.planhub.core.collaboration.service;

import cl.planhub.core.collaboration.dto.PresenceView;
import cl.planhub.core.plan.service.PlanService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class PresenceServiceTest {
    private final UUID plan = UUID.randomUUID();
    private final PlanService plans = mock(PlanService.class);
    private final Clock clock = mock(Clock.class);
    private final PresenceService presence = new PresenceService(plans, clock);
    private final Instant start = Instant.parse("2026-01-01T12:00:00Z");

    private void at(int seconds) {
        when(clock.instant()).thenReturn(start.plusSeconds(seconds));
    }

    @Test
    void renewsWithoutChangingArrivalAndListsCallerFirst() {
        at(0);
        assertEquals(List.of(new PresenceView("zoe", true, start)), presence.signal(plan, "zoe"));
        at(10);
        presence.signal(plan, "ana");
        at(20);
        presence.signal(plan, "zoe");
        at(35);
        assertEquals(List.of(
            new PresenceView("leo", true, start.plusSeconds(35)),
            new PresenceView("zoe", false, start),
            new PresenceView("ana", false, start.plusSeconds(10))
        ), presence.signal(plan, "leo"));
    }

    @Test
    void expiresAtThirtySecondsAndRestartsArrival() {
        at(0);
        presence.signal(plan, "ana");
        at(29);
        assertEquals(2, presence.signal(plan, "leo").size());
        at(30);
        assertEquals(1, presence.signal(plan, "leo").size());
        assertEquals(start.plusSeconds(30), presence.signal(plan, "ana").getFirst().since());
    }

    @Test
    void isolatesPlans() {
        at(0);
        presence.signal(plan, "ana");
        assertEquals(List.of(new PresenceView("leo", true, start)), presence.signal(UUID.randomUUID(), "leo"));
    }

    @Test
    void leavesOnlyTheSpecifiedPlan() {
        UUID other = UUID.randomUUID();
        at(0);
        presence.signal(plan, "ana");
        presence.signal(other, "ana");
        presence.signal(plan, "leo");
        presence.leave(plan, "ana");
        assertEquals(List.of(new PresenceView("leo", true, start)), presence.signal(plan, "leo"));
        assertEquals(List.of(new PresenceView("ana", true, start)), presence.signal(other, "ana"));
    }

    @Test
    void checksAccessForBothOperations() {
        when(plans.get(plan, "ana")).thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND));
        assertThrows(ResponseStatusException.class, () -> presence.signal(plan, "ana"));
        assertThrows(ResponseStatusException.class, () -> presence.leave(plan, "ana"));
    }
}
