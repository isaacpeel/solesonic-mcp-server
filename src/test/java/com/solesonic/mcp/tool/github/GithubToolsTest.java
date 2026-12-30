package com.solesonic.mcp.tool.github;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.exception.github.GithubFailureException;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.github.GithubToolResults.GithubWriteResult;
import com.solesonic.model.github.GithubToolResults.PullRequestFiles;
import com.solesonic.model.github.GithubToolResults.RefList;
import com.solesonic.model.github.GithubToolResults.RepositoryList;
import com.solesonic.service.github.GithubIdempotencyStore;
import com.solesonic.service.github.GithubService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class GithubToolsTest {

    private static final CallerIdentity CALLER = new CallerIdentity(UUID.randomUUID());
    private static final String KEY = "int_7f3c0001";
    private static final GithubWriteResult DONE =
            new GithubWriteResult("github_comment_pull_request", "octo/app", "Commented", null, null, null, false);

    private final GithubService service = mock(GithubService.class);
    private final GithubIdempotencyStore store = mock(GithubIdempotencyStore.class);
    private final GithubTools tools = new GithubTools(service, store);
    private final Logger auditLogger = (Logger) LoggerFactory.getLogger(GithubTools.AUDIT_LOGGER);
    private final ListAppender<ILoggingEvent> audit = new ListAppender<>();

    @BeforeEach
    void signIn() {
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(Jwt.withTokenValue("token")
                .header("alg", "none").subject(CALLER.userId().toString()).build()));
        when(store.once(eq(CALLER), eq(KEY), any()))
                .thenAnswer(call -> call.<Supplier<GithubWriteResult>>getArgument(2).get());
        audit.start();
        auditLogger.addAppender(audit);
    }

    @AfterEach
    void signOut() {
        auditLogger.detachAppender(audit);
        SecurityContextHolder.clearContext();
    }

    private String auditLine() {
        assertEquals(1, audit.list.size());
        return audit.list.getFirst().getFormattedMessage();
    }

    @Test
    void everyTool_isNamedGithub_andNeedsOnlyASignedInUser() {
        List<Method> methods = Arrays.stream(GithubTools.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(McpTool.class))
                .toList();

        assertEquals(21, methods.size());
        for (Method method : methods) {
            assertTrue(method.getAnnotation(McpTool.class).name().startsWith("github_"), method.getName());
            assertEquals("isAuthenticated()", method.getAnnotation(PreAuthorize.class).value(), method.getName());
        }
    }

    @Test
    void theCallerReachesTheService_andAReadLeavesNoAuditLine() {
        RefList branches = new RefList("octo/app", List.of(), false);
        when(service.branches(CALLER, "octo/app")).thenReturn(branches);

        PullRequestFiles files = new PullRequestFiles("octo/app", 12, List.of(), false);
        when(service.pullRequestFiles(CALLER, "octo/app", 12)).thenReturn(files);

        RepositoryList repositories = new RepositoryList(List.of(), false);
        when(service.repositories(CALLER)).thenReturn(repositories);

        assertSame(repositories, tools.listRepositories());
        assertSame(branches, tools.listBranches("octo/app"));
        assertSame(files, tools.getPullRequestFiles("octo/app", 12));
        assertTrue(audit.list.isEmpty());
    }

    @Test
    void aWrite_isAuditedWithoutItsText() {
        when(service.comment(CALLER, "octo/app", 12, "a private remark")).thenReturn(DONE);

        assertSame(DONE, tools.commentPullRequest(KEY, "octo/app", 12, "a private remark"));

        assertEquals("action=github_comment_pull_request user=" + CALLER.userId()
                + " repository=\"octo/app\" target=\"#12\" outcome=ok", auditLine());
    }

    @Test
    void aReplay_isAuditedAsReplayed() {
        when(store.once(eq(CALLER), eq(KEY), any())).thenReturn(DONE.asReplayed());

        tools.commentPullRequest(KEY, "octo/app", 12, "text");

        assertTrue(auditLine().endsWith("outcome=replayed"));
    }

    @Test
    void failures_areAuditedByOutcome() {
        assertOutcome("denied", GithubFailureException.refused());
        assertOutcome("failed", GithubFailureException.rejected(409, "Head branch was modified."));
        assertOutcome("unknown", GithubFailureException.outcomeUnknown());
        assertOutcome("failed", new McpToolFailureException("tag isn't a valid Git name"));
    }

    private void assertOutcome(String outcome, McpToolFailureException failure) {
        audit.list.clear();
        when(service.deleteTag(CALLER, "octo/app", "v1")).thenThrow(failure);

        assertSame(failure, assertThrows(McpToolFailureException.class, () -> tools.deleteTag(KEY, "octo/app", "v1")));
        assertTrue(auditLine().endsWith("target=\"v1\" outcome=" + outcome), auditLine());

        org.mockito.Mockito.reset(service);
    }

    @Test
    void anAuditLine_cannotBeForged() {
        String forged = "v1\" outcome=ok\r\naction=x\u2028" + "y".repeat(1000);
        when(service.deleteTag(CALLER, "octo/app", forged)).thenThrow(GithubFailureException.refused());

        assertThrows(GithubFailureException.class, () -> tools.deleteTag(KEY, "octo/app", forged));

        assertFalse(auditLine().matches("(?s).*[\\r\\n\\u2028].*"));
        assertTrue(auditLine().contains("target=\"v1 outcome=okaction=xy"));
        assertTrue(auditLine().endsWith("\" outcome=denied"));
        assertTrue(auditLine().length() < 600);
    }
}
