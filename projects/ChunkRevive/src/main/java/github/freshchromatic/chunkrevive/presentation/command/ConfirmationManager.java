package github.freshchromatic.chunkrevive.presentation.command;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/**
 * Shared two-step confirmation token store for {@code /cr fullmark}, {@code /cr resetmark} and
 * {@code /cr regenallmark}. A pending confirmation is keyed by sender identity + a command-specific
 * key string (e.g. {@code "fullmark:world"}); it must be confirmed within the configured timeout.
 */
public final class ConfirmationManager {

    private record Pending(String key, long expiresAt, Object payload, boolean unprotectedWarned) {}

    private final Map<Object, Pending> pending = new ConcurrentHashMap<>();
    private final BooleanSupplier        landProtectionMissing;
    private final Supplier<List<String>> disabledLandProviders;

    public ConfirmationManager() {
        this(() -> false, List::of);
    }

    public ConfirmationManager(BooleanSupplier landProtectionMissing, Supplier<List<String>> disabledLandProviders) {
        this.landProtectionMissing = landProtectionMissing;
        this.disabledLandProviders = disabledLandProviders;
    }

    /** True when no land-protection plugin is active, so world-wide operations cannot spare any claim. */
    public boolean landProtectionMissing() {
        return landProtectionMissing.getAsBoolean();
    }

    /** Supported land plugins that are installed but switched off in the configuration. */
    public List<String> disabledLandProviders() {
        return disabledLandProviders.get();
    }

    /** True when some claims, or all of them, would not be spared by a world-wide operation. */
    public boolean landProtectionIncomplete() {
        return landProtectionMissing() || !disabledLandProviders().isEmpty();
    }

    /**
     * Turns the first {@code --confirm} of a world-wide operation into a warning when land protection is missing or
     * incomplete. Returns true when the sender was warned and must confirm once more; the pending payload is kept and
     * its timeout restarted.
     */
    public boolean warnUnprotected(Object senderId, String key, int timeoutSeconds) {
        if (!landProtectionIncomplete()) {
            return false;
        }
        var warned = new AtomicBoolean();
        pending.computeIfPresent(senderId, (id, pendingConfirmation) -> {
            boolean applicable = System.currentTimeMillis() <= pendingConfirmation.expiresAt()
                && pendingConfirmation.key().equals(key) && !pendingConfirmation.unprotectedWarned();
            if (!applicable) {
                return pendingConfirmation;
            }
            warned.set(true);
            return new Pending(key, System.currentTimeMillis() + timeoutSeconds * 1000L, pendingConfirmation.payload(),
                true);
        });
        return warned.get();
    }

    /** Registers a new pending confirmation, replacing any previous one for the same sender. */
    public void request(Object senderId, String key, int timeoutSeconds) {
        request(senderId, key, timeoutSeconds, null);
    }

    /** Registers a confirmation together with the immutable preview/result it applies to. */
    public void request(Object senderId, String key, int timeoutSeconds, Object payload) {
        pending.put(senderId, new Pending(key, System.currentTimeMillis() + timeoutSeconds * 1000L, payload, false));
    }

    /**
     * Returns the matching confirmation payload without consuming the token. This lets a confirmed
     * command execute the exact previewed selection instead of performing an expensive scan again.
     */
    public <T> Optional<T> peekPayload(Object senderId, String key, Class<T> payloadType) {
        Pending pendingConfirmation = validPending(senderId, key);
        if (pendingConfirmation == null || !payloadType.isInstance(pendingConfirmation.payload())) {
            return Optional.empty();
        }
        return Optional.of(payloadType.cast(pendingConfirmation.payload()));
    }

    public <T> Optional<T> consumePayload(Object senderId, String key, Class<T> payloadType) {
        var payload = new AtomicReference<T>();
        pending.compute(senderId, (id, pendingConfirmation) -> {
            if (pendingConfirmation == null) {
                return null;
            }
            if (System.currentTimeMillis() > pendingConfirmation.expiresAt() || !pendingConfirmation.key().equals(
                key)) {
                return null;
            }
            if (!payloadType.isInstance(pendingConfirmation.payload())) {
                return pendingConfirmation;
            }
            payload.set(payloadType.cast(pendingConfirmation.payload()));
            return null;
        });
        return Optional.ofNullable(payload.get());
    }

    /**
     * Attempts to consume a pending confirmation for the given sender + key.
     * Returns false (without side effects beyond cleanup) if there is no matching, non-expired request.
     */
    public boolean confirm(Object senderId, String key) {
        var confirmed = new AtomicBoolean();
        pending.compute(senderId, (id, pendingConfirmation) -> {
            if (pendingConfirmation == null) {
                return null;
            }
            if (System.currentTimeMillis() > pendingConfirmation.expiresAt() || !pendingConfirmation.key().equals(
                key)) {
                return null;
            }
            confirmed.set(true);
            return null;
        });
        return confirmed.get();
    }

    private Pending validPending(Object senderId, String key) {
        Pending p = pending.get(senderId);
        if (p == null) {
            return null;
        }
        if (System.currentTimeMillis() > p.expiresAt() || !p.key().equals(key)) {
            pending.remove(senderId, p);
            return null;
        }
        return p;
    }
}
