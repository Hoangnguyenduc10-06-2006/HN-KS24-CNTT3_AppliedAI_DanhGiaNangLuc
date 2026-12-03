package vn.rikkei.libra.ai;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;

@Component
public class RecommendationCache {

    public static final Duration TTL = Duration.ofMinutes(10);
    private static final int CLEANUP_THRESHOLD = 500;

    private final ConcurrentHashMap<CacheKey, CacheEntry> store = new ConcurrentHashMap<>();
    private final Clock clock;

    public RecommendationCache() {
        this(Clock.systemUTC());
    }

    RecommendationCache(Clock clock) {
        this.clock = clock;
    }

    private record CacheKey(String normalizedLowerQuery, int limit) {
    }

    public record CacheEntry(List<RecommendationItem> items, String model, Instant expiresAt) {
    }

    public Optional<CacheEntry> get(String normalizedQuery, int limit) {
        CacheKey key = toKey(normalizedQuery, limit);
        CacheEntry entry = store.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (clock.instant().isAfter(entry.expiresAt())) {
            store.remove(key, entry);
            return Optional.empty();
        }
        return Optional.of(entry);
    }

    public void put(String normalizedQuery, int limit, List<RecommendationItem> items, String model) {
        Instant now = clock.instant();
        if (store.size() >= CLEANUP_THRESHOLD) {
            store.entrySet().removeIf(e -> now.isAfter(e.getValue().expiresAt()));
        }
        CacheKey key = toKey(normalizedQuery, limit);
        store.put(key, new CacheEntry(List.copyOf(items), model, now.plus(TTL)));
    }

    public void clear() {
        store.clear();
    }

    private CacheKey toKey(String normalizedQuery, int limit) {
        return new CacheKey(normalizedQuery.trim().toLowerCase(Locale.ROOT), limit);
    }
}
