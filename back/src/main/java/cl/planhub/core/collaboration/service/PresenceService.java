package cl.planhub.core.collaboration.service;

import cl.planhub.core.collaboration.dto.PresenceView;
import cl.planhub.core.plan.service.PlanService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class PresenceService {
    private record Visit(Instant since, Instant lastSeen) {}

    private final Map<UUID, Map<String, Visit>> visits = new HashMap<>();
    private final PlanService plans;
    private final Clock clock;

    @Autowired
    public PresenceService(PlanService plans) {
        this(plans, Clock.systemUTC());
    }

    PresenceService(PlanService plans, Clock clock) {
        this.plans = plans;
        this.clock = clock;
    }

    public List<PresenceView> signal(UUID id, String user) {
        plans.get(id, user);
        synchronized (visits) {
            Instant now = clock.instant();
            expire(now);
            var viewers = visits.computeIfAbsent(id, ignored -> new HashMap<>());
            viewers.compute(user, (name, visit) -> new Visit(visit == null ? now : visit.since(), now));
            return viewers.entrySet().stream()
                .map(entry -> new PresenceView(entry.getKey(), user.equals(entry.getKey()), entry.getValue().since()))
                .sorted(Comparator.comparing(PresenceView::self).reversed()
                    .thenComparing(PresenceView::since).thenComparing(PresenceView::username))
                .toList();
        }
    }

    public void leave(UUID id, String user) {
        plans.get(id, user);
        synchronized (visits) {
            var viewers = visits.get(id);
            if (viewers != null) viewers.remove(user);
            expire(clock.instant());
        }
    }

    private void expire(Instant now) {
        Instant cutoff = now.minusSeconds(30);
        visits.values().removeIf(viewers -> {
            viewers.values().removeIf(visit -> !visit.lastSeen().isAfter(cutoff));
            return viewers.isEmpty();
        });
    }
}
