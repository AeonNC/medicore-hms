package com.medicore.hms.scheduling;

import com.medicore.hms.platform.ApiException;
import com.medicore.hms.platform.FacilityScope;
import com.medicore.hms.workforce.StaffDirectory;
import io.swagger.v3.oas.annotations.Hidden;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Tells open queue screens that a doctor's queue changed. The message says nothing else: the screen then asks for the
 * queue with its own permissions. In memory, so it covers one application instance; screens also poll once a minute.
 */
@Component
class QueueStream {

    /** A doctor's queue changed in the transaction that published this. */
    record QueueChanged(UUID doctorId) {}

    private final Map<UUID, List<SseEmitter>> listening = new ConcurrentHashMap<>();

    SseEmitter listen(UUID doctorId) {
        // Short-lived, so a screen comes back with a current token and its permissions are checked again.
        SseEmitter emitter = new SseEmitter(Duration.ofMinutes(5).toMillis());
        List<SseEmitter> screens = listening.computeIfAbsent(doctorId, id -> new CopyOnWriteArrayList<>());
        screens.add(emitter);
        Runnable gone = () -> screens.remove(emitter);
        emitter.onCompletion(gone);
        emitter.onTimeout(gone);
        emitter.onError(e -> gone.run());
        send(screens, emitter, "ready");
        return emitter;
    }

    /** After commit, so the screen's next read sees the change; off the request thread, so a slow screen delays nobody. */
    @TransactionalEventListener(fallbackExecution = true)
    void changed(QueueChanged event) {
        List<SseEmitter> screens = listening.getOrDefault(event.doctorId(), List.of());
        screens.forEach(emitter -> Thread.startVirtualThread(() -> send(screens, emitter, "changed")));
    }

    private static void send(List<SseEmitter> screens, SseEmitter emitter, String message) {
        try {
            emitter.send(SseEmitter.event().data(message));
        } catch (IOException | IllegalStateException e) {
            screens.remove(emitter);
        }
    }
}

@RestController
class QueueStreamController {

    private final QueueStream stream;
    private final StaffDirectory staff;

    QueueStreamController(QueueStream stream, StaffDirectory staff) {
        this.stream = stream;
        this.staff = staff;
    }

    @Hidden // an event stream, not part of the typed API
    @GetMapping(value = "/api/v1/doctors/{doctorId}/queue/stream", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    @PreAuthorize("hasAuthority('queue.read')")
    SseEmitter listen(@PathVariable UUID doctorId) {
        var doctor = staff.find(doctorId).orElseThrow(() -> ApiException.notFound("Doctor"));
        FacilityScope.require(doctor.facilityId(), "queue.read");
        return stream.listen(doctorId);
    }
}
