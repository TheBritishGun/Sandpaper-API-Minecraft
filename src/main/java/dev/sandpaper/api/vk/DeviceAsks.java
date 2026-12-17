package dev.sandpaper.api.vk;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

// The one device-creation ask list. Any thread; no Vulkan call.
public final class DeviceAsks {

    public static final int MAX_MOD_ID_LENGTH = 64;

    public static final int MAX_ASK_NAME_LENGTH = 128;

    public static final int MAX_ASKS_PER_MOD = 32;

    public static final int MAX_ASKS_TOTAL = 128;

    // What the physical card lists. No game type appears.
    public interface DeviceSupport {

        int apiVersion();

        boolean hasExtension(String name);

        boolean supports(AskKind kind, String name);

        int graphicsFamily();

        int computeFamily();

        int computeQueueCount();

        int computeQueueCapacity();
    }

    // The merged request a create hook applies in one pass.
    public record Merged(
            List<String> extensions,
            List<FeatureAsk> features,
            boolean extraQueueGranted,
            int extraQueueFamily,
            int extraQueueIndex,
            List<String> leftOut) {

        public Merged {
            extensions = List.copyOf(extensions);
            features = List.copyOf(features);
            leftOut = List.copyOf(leftOut);
        }
    }

    private static final Object LOCK = new Object();

    private static final Map<String, Set<FeatureAsk>> ASKS = new LinkedHashMap<>();

    private static int askCount;

    private DeviceAsks() {
    }

    // Stores one ask for a mod, under the lock.
    public static BridgeStatus request(String modId, FeatureAsk ask) {
        Objects.requireNonNull(modId, "modId");
        Objects.requireNonNull(ask, "ask");
        Objects.requireNonNull(ask.kind(), "ask.kind()");
        if (!legal(modId, MAX_MOD_ID_LENGTH) || !legal(ask.name(), MAX_ASK_NAME_LENGTH)) {
            return BridgeStatus.BAD_ARGUMENT;
        }
        synchronized (LOCK) {
            Set<FeatureAsk> mine = ASKS.get(modId);
            if (mine == null) {
                if (askCount >= MAX_ASKS_TOTAL) {
                    return BridgeStatus.REJECTED_LIMIT;
                }
                mine = new LinkedHashSet<>();
                ASKS.put(modId, mine);
            }
            if (mine.contains(ask)) {
                return BridgeStatus.OK;
            }
            if (mine.size() >= MAX_ASKS_PER_MOD || askCount >= MAX_ASKS_TOTAL) {
                return BridgeStatus.REJECTED_LIMIT;
            }
            mine.add(ask);
            askCount++;
            return BridgeStatus.OK;
        }
    }

    // Keeps the v1.3 link; no queue is granted.
    @Deprecated
    public static BridgeStatus requestExtraQueue(String modId) {
        Objects.requireNonNull(modId, "modId");
        if (!legal(modId, MAX_MOD_ID_LENGTH)) {
            return BridgeStatus.BAD_ARGUMENT;
        }
        return BridgeStatus.NOT_GRANTED;
    }

    // True when that mod asked for that exact ask.
    public static boolean requested(String modId, FeatureAsk ask) {
        Objects.requireNonNull(modId, "modId");
        Objects.requireNonNull(ask, "ask");
        synchronized (LOCK) {
            Set<FeatureAsk> mine = ASKS.get(modId);
            return mine != null && mine.contains(ask);
        }
    }

    // A device teardown restarts the list; clients ask again.
    public static void clear() {
        synchronized (LOCK) {
            ASKS.clear();
            askCount = 0;
        }
    }

    // Snapshot the asks, release the lock, then merge.
    public static Merged merge(DeviceSupport card) {
        Objects.requireNonNull(card, "card");
        List<FeatureAsk> snapshot = new ArrayList<>();
        synchronized (LOCK) {
            for (Set<FeatureAsk> mine : ASKS.values()) {
                snapshot.addAll(mine);
            }
        }
        snapshot.sort(Comparator.comparing(FeatureAsk::name)
                .thenComparing(ask -> ask.kind().ordinal()));
        List<String> extensions = new ArrayList<>();
        List<FeatureAsk> features = new ArrayList<>();
        List<String> leftOut = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (FeatureAsk ask : snapshot) {
            if (!seen.add(ask.name())) {
                continue;
            }
            if (ask.kind() == AskKind.DEVICE_EXTENSION) {
                if (card.hasExtension(ask.name())) {
                    extensions.add(ask.name());
                } else {
                    leftOut.add(ask.name() + " (this card does not list it)");
                }
            } else if (ask.kind() == AskKind.VULKAN_13_FEATURE && !atLeast(card.apiVersion(), 3)) {
                leftOut.add(ask.name() + " (needs Vulkan 1.3)");
            } else if (card.supports(ask.kind(), ask.name())) {
                features.add(ask);
            } else {
                leftOut.add(ask.name() + " (this card does not support it)");
            }
        }
        return new Merged(extensions, features, false, -1, -1, leftOut);
    }

    // True at Vulkan 1.minor or above.
    static boolean atLeast(int apiVersion, int minor) {
        int major = (apiVersion >> 22) & 0x7F;
        int found = (apiVersion >> 12) & 0x3FF;
        return major > 1 || (major == 1 && found >= minor);
    }

    private static boolean legal(String text, int limit) {
        if (text.isEmpty() || text.length() > limit) {
            return false;
        }
        for (int at = 0; at < text.length(); at++) {
            if (Character.isISOControl(text.charAt(at))) {
                return false;
            }
        }
        return true;
    }
}
