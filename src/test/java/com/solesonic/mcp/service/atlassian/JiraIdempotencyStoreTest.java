package com.solesonic.mcp.service.atlassian;

import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.atlassian.jira.operation.JiraToolResults.WriteResult;
import com.solesonic.service.atlassian.JiraIdempotencyStore;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class JiraIdempotencyStoreTest {

    private static final CallerIdentity CALLER = new CallerIdentity(UUID.randomUUID());
    private static final CallerIdentity OTHER = new CallerIdentity(UUID.randomUUID());
    private static final WriteResult CREATED = new WriteResult("jira_create_issue", List.of("PROJ-1"), "Created", List.of(), false);

    static final class InMemoryStore extends JiraIdempotencyStore {
        final Map<String, Optional<WriteResult>> entries = new HashMap<>();

        @Override
        protected boolean claim(String storeKey) {
            return entries.putIfAbsent(storeKey, Optional.empty()) == null;
        }

        @Override
        protected Optional<WriteResult> finished(String storeKey) {
            return entries.getOrDefault(storeKey, Optional.empty());
        }

        @Override
        protected void finish(String storeKey, WriteResult result) {
            entries.put(storeKey, Optional.of(result));
        }

        @Override
        protected void release(String storeKey) {
            entries.remove(storeKey);
        }
    }

    private final InMemoryStore store = new InMemoryStore();
    private final AtomicInteger writes = new AtomicInteger();

    private WriteResult write() {
        writes.incrementAndGet();
        return CREATED;
    }

    @Test
    void aRepeatedKey_returnsTheFirstResult_andWritesOnce() {
        WriteResult first = store.once(CALLER, "int_7f3c0001", this::write);
        WriteResult second = store.once(CALLER, "int_7f3c0001", this::write);

        assertEquals(1, writes.get());
        assertFalse(first.replayed());
        assertTrue(second.replayed());
        assertEquals(first.issueKeys(), second.issueKeys());
    }

    @Test
    void keysAreScopedToTheCaller() {
        store.once(CALLER, "int_7f3c0001", this::write);
        store.once(OTHER, "int_7f3c0001", this::write);

        assertEquals(2, writes.get());
    }

    @Test
    void aFailedWrite_releasesTheKey() {
        assertThrows(IllegalStateException.class, () -> store.once(CALLER, "int_7f3c0002", () -> {
            throw new IllegalStateException("Jira said no");
        }));

        store.once(CALLER, "int_7f3c0002", this::write);
        assertEquals(1, writes.get());
    }

    @Test
    void aKeyStillRunning_isRefused() {
        store.claim("mcp:jira:idem:" + CALLER.userId() + ":int_7f3c0003");

        assertThrows(McpToolFailureException.class, () -> store.once(CALLER, "int_7f3c0003", this::write));
        assertEquals(0, writes.get());
    }

    @Test
    void aMissingOrMalformedKey_isRefused() {
        assertThrows(McpToolFailureException.class, () -> store.once(CALLER, null, this::write));
        assertThrows(McpToolFailureException.class, () -> store.once(CALLER, "short", this::write));
        assertThrows(McpToolFailureException.class, () -> store.once(CALLER, "has spaces in it", this::write));
        assertEquals(0, writes.get());
    }
}
