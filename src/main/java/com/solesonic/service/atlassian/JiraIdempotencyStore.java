package com.solesonic.service.atlassian;

import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.atlassian.jira.operation.JiraToolResults.WriteResult;

import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Runs a Jira write at most once per caller and idempotency key. The agents use the interrupt id of the approval
 * as the key, so a repeated resume, or a retry after a timeout, returns the first result instead of writing again.
 * <p>
 * A key is claimed before the write runs. A second call while the first is still running is refused rather than
 * waited on; a failed write releases its key, so it can be tried again.
 */
public abstract class JiraIdempotencyStore {

    static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.:-]{8,128}");

    /**
     * Claims the key; false when it is already claimed or finished.
     */
    protected abstract boolean claim(String storeKey);

    protected abstract Optional<WriteResult> finished(String storeKey);

    protected abstract void finish(String storeKey, WriteResult result);

    protected abstract void release(String storeKey);

    public WriteResult once(CallerIdentity callerIdentity, String idempotencyKey, Supplier<WriteResult> write) {
        if (idempotencyKey == null || !KEY.matcher(idempotencyKey).matches()) {
            throw new McpToolFailureException("idempotencyKey is required: 8 to 128 letters, digits, '_', '.', ':' or '-'");
        }

        String storeKey = "mcp:jira:idem:" + callerIdentity.userId() + ":" + idempotencyKey;

        if (!claim(storeKey)) {
            return finished(storeKey)
                    .map(WriteResult::asReplayed)
                    .orElseThrow(() -> new McpToolFailureException(
                            "A write with this idempotencyKey is still running; wait for it instead of retrying"));
        }

        try {
            WriteResult result = write.get();
            finish(storeKey, result);
            return result;
        } catch (RuntimeException failure) {
            release(storeKey);
            throw failure;
        }
    }
}
