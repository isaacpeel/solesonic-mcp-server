package com.solesonic.mcp.service.github;

import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.exception.github.GithubFailureException;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.github.GithubToolResults.GithubWriteResult;
import com.solesonic.service.github.GithubIdempotencyStore;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GithubIdempotencyStoreTest {

    private static final CallerIdentity CALLER = new CallerIdentity(UUID.randomUUID());
    private static final CallerIdentity OTHER = new CallerIdentity(UUID.randomUUID());
    private static final String KEY = "int_7f3c0001";
    private static final GithubWriteResult MERGED =
            new GithubWriteResult("github_merge_pull_request", "octo/app", "Merged", "abc", null, null, false);

    private static final class InMemoryStore extends GithubIdempotencyStore {
        final Map<String, Optional<GithubWriteResult>> entries = new HashMap<>();
        boolean finishFails;

        @Override
        protected boolean claim(String storeKey) {
            return entries.putIfAbsent(storeKey, Optional.empty()) == null;
        }

        @Override
        protected Optional<GithubWriteResult> finished(String storeKey) {
            return entries.getOrDefault(storeKey, Optional.empty());
        }

        @Override
        protected void finish(String storeKey, GithubWriteResult result) {
            if (finishFails) {
                throw new IllegalStateException("Redis is down");
            }
            entries.put(storeKey, Optional.of(result));
        }

        @Override
        protected void release(String storeKey) {
            entries.remove(storeKey);
        }
    }

    private final InMemoryStore store = new InMemoryStore();
    private final AtomicInteger writes = new AtomicInteger();

    private GithubWriteResult write() {
        writes.incrementAndGet();
        return MERGED;
    }

    @Test
    void aRepeatedKey_returnsTheFirstResult_andWritesOnce() {
        assertFalse(store.once(CALLER, KEY, this::write).replayed());

        GithubWriteResult second = store.once(CALLER, KEY, this::write);

        assertTrue(second.replayed());
        assertEquals("abc", second.sha());
        assertEquals(1, writes.get());
        assertTrue(store.entries.containsKey("mcp:github:idem:" + CALLER.userId() + ":" + KEY));
    }

    @Test
    void keysAreScopedToTheCaller() {
        store.once(CALLER, KEY, this::write);
        store.once(OTHER, KEY, this::write);

        assertEquals(2, writes.get());
    }

    @Test
    void aKeyStillRunning_isRefused() {
        store.entries.put("mcp:github:idem:" + CALLER.userId() + ":" + KEY, Optional.empty());

        assertThrows(McpToolFailureException.class, () -> store.once(CALLER, KEY, this::write));
        assertEquals(0, writes.get());
    }

    @Test
    void aDefiniteFailure_releasesTheKey() {
        assertThrows(GithubFailureException.class, () -> store.once(CALLER, KEY, () -> {
            throw GithubFailureException.refused();
        }));

        store.once(CALLER, KEY, this::write);
        assertEquals(1, writes.get());
    }

    @Test
    void anUnknownOutcome_keepsTheKey_andARepeatIsToldToCheckGithub() {
        assertThrows(GithubFailureException.class, () -> store.once(CALLER, KEY, () -> {
            throw GithubFailureException.outcomeUnknown();
        }));

        McpToolFailureException refused =
                assertThrows(McpToolFailureException.class, () -> store.once(CALLER, KEY, this::write));

        assertTrue(refused.getMessage().contains("Check GitHub first"));
        assertEquals(0, writes.get());
    }

    @Test
    void aWriteWhoseResultCannotBeStored_stillSucceeds_andCannotRunTwice() {
        store.finishFails = true;

        assertSame(MERGED, store.once(CALLER, KEY, this::write));
        assertThrows(McpToolFailureException.class, () -> store.once(CALLER, KEY, this::write));
        assertEquals(1, writes.get());
    }

    @Test
    void aMissingOrMalformedKey_isRefused() {
        for (String key : new String[]{null, "short", "has spaces in it", "x".repeat(129)}) {
            assertThrows(McpToolFailureException.class, () -> store.once(CALLER, key, this::write));
        }
        assertEquals(0, writes.get());
    }
}
