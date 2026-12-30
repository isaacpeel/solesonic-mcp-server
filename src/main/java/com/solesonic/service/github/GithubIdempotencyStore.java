package com.solesonic.service.github;

import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.exception.github.GithubFailureException;
import com.solesonic.mcp.exception.github.GithubFailureException.Outcome;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.github.GithubToolResults.GithubWriteResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Runs a GitHub write at most once per caller and idempotency key, like {@code JiraIdempotencyStore}. The difference:
 * when the outcome is unknown the key stays claimed until the claim expires, so a repeat can't write twice.
 */
public abstract class GithubIdempotencyStore {
    private static final Logger log = LoggerFactory.getLogger(GithubIdempotencyStore.class);

    static final Pattern KEY = Pattern.compile("[A-Za-z0-9_.:-]{8,128}");

    /** Claims the key; false when it is already claimed or finished. */
    protected abstract boolean claim(String storeKey);

    protected abstract Optional<GithubWriteResult> finished(String storeKey);

    protected abstract void finish(String storeKey, GithubWriteResult result);

    protected abstract void release(String storeKey);

    public GithubWriteResult once(CallerIdentity callerIdentity, String idempotencyKey, Supplier<GithubWriteResult> write) {
        if (idempotencyKey == null || !KEY.matcher(idempotencyKey).matches()) {
            throw new McpToolFailureException("idempotencyKey is required: 8 to 128 letters, digits, '_', '.', ':' or '-'");
        }

        String storeKey = "mcp:github:idem:" + callerIdentity.userId() + ":" + idempotencyKey;

        if (!claim(storeKey)) {
            return finished(storeKey)
                    .map(GithubWriteResult::asReplayed)
                    .orElseThrow(() -> new McpToolFailureException("A write with this idempotencyKey is still running, "
                            + "or GitHub never confirmed it. Check GitHub first."));
        }

        GithubWriteResult result;

        try {
            result = write.get();
        } catch (RuntimeException failure) {
            if (!(failure instanceof GithubFailureException github && github.outcome() == Outcome.UNKNOWN)) {
                release(storeKey);
            }

            throw failure;
        }

        try {
            finish(storeKey, result);
        } catch (RuntimeException notStored) {
            //GitHub did it, so the user is told so. The claim still refuses a repeat until it expires.
            log.warn("Could not store the result of a finished GitHub write", notStored);
        }

        return result;
    }
}
