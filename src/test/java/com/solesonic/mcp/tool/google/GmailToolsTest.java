package com.solesonic.mcp.tool.google;

import com.solesonic.mcp.exception.google.GmailLabelNotFoundException;
import com.solesonic.mcp.exception.google.GmailMessageNotFoundException;
import com.solesonic.mcp.exception.google.GoogleReconnectRequiredException;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.google.gmail.GmailMessageBody;
import com.solesonic.model.google.gmail.GmailMessageBodyResponse;
import com.solesonic.model.google.gmail.GmailMessageListResponse;
import com.solesonic.model.google.gmail.GmailMessageSummary;
import com.solesonic.service.google.GmailMessageService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.solesonic.mcp.tool.google.GmailTools.DEFAULT_MAX_CHARACTERS;
import static com.solesonic.mcp.tool.google.GmailTools.DEFAULT_MAX_RESULTS;
import static com.solesonic.mcp.tool.google.GmailTools.MAXIMUM_MAX_CHARACTERS;
import static com.solesonic.mcp.tool.google.GmailTools.MAXIMUM_MAX_RESULTS;
import static com.solesonic.mcp.tool.google.GmailTools.MINIMUM_MAX_CHARACTERS;
import static com.solesonic.mcp.tool.google.GmailTools.MINIMUM_MAX_RESULTS;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class GmailToolsTest {

    @Mock
    private GmailMessageService gmailMessageService;

    @Mock
    private McpSyncRequestContext mcpSyncRequestContext;

    private static final CallerIdentity CALLER = new CallerIdentity(UUID.fromString("7d0f7a0e-4a8f-4b83-9a55-0f2f7c3c2b11"));

    @BeforeEach
    void authenticateCaller() {
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject(CALLER.userId().toString())
                .issuedAt(Instant.now())
                .build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void clamp_appliesTheDefaultAndTheBounds() {
        assertEquals(DEFAULT_MAX_RESULTS, GmailTools.clamp(null));
        assertEquals(MINIMUM_MAX_RESULTS, GmailTools.clamp(0));
        assertEquals(MINIMUM_MAX_RESULTS, GmailTools.clamp(-5));
        assertEquals(MAXIMUM_MAX_RESULTS, GmailTools.clamp(500));
        assertEquals(7, GmailTools.clamp(7));
    }

    @Test
    void listGmailMessages_passesTheClampedCountToTheService() {
        when(gmailMessageService.listInboxMessages(eq(CALLER), anyInt())).thenReturn(List.of());

        new GmailTools(gmailMessageService).listGmailMessages(mcpSyncRequestContext, 500);

        verify(gmailMessageService).listInboxMessages(CALLER, MAXIMUM_MAX_RESULTS);
    }

    @Test
    void listGmailMessages_returnsTheFullSummaryPerMessage_withNoNote() {
        List<GmailMessageSummary> summaries = List.of(
                new GmailMessageSummary("m1", "Standup notes", "Ada <ada@example.com>", "Mon, 18 Aug 2026"),
                new GmailMessageSummary("m2", "Invoice 42", "billing@example.com", ""));

        when(gmailMessageService.listInboxMessages(CALLER, DEFAULT_MAX_RESULTS)).thenReturn(summaries);

        GmailMessageListResponse result = new GmailTools(gmailMessageService)
                .listGmailMessages(mcpSyncRequestContext, null);

        assertNull(result.note());
        assertEquals(summaries, result.messages());
    }

    @Test
    void listGmailMessages_reportsAnEmptyInbox_asANoteWithNoMessages() {
        when(gmailMessageService.listInboxMessages(CALLER, DEFAULT_MAX_RESULTS)).thenReturn(List.of());

        GmailMessageListResponse result = new GmailTools(gmailMessageService)
                .listGmailMessages(mcpSyncRequestContext, null);

        assertEquals("There are no messages in the inbox.", result.note());
        assertEquals(List.of(), result.messages());
    }

    @Test
    void listGmailMessages_asksTheUserToConnectGoogle_ratherThanFailing() {
        when(gmailMessageService.listInboxMessages(CALLER, DEFAULT_MAX_RESULTS))
                .thenThrow(new GoogleReconnectRequiredException("No Google grant"));

        GmailMessageListResponse result = new GmailTools(gmailMessageService)
                .listGmailMessages(mcpSyncRequestContext, null);

        assertTrue(result.note().contains("Connect Google in Solesonic settings"), result.note());
        assertEquals(List.of(), result.messages());
    }

    @Test
    void searchGmailMessages_passesTheTrimmedQueryAndClampedCountToTheService() {
        when(gmailMessageService.searchMessages(eq(CALLER), eq("from:aersf.com receipt"), anyInt())).thenReturn(List.of());

        new GmailTools(gmailMessageService).searchGmailMessages(mcpSyncRequestContext, "  from:aersf.com receipt ", 500);

        verify(gmailMessageService).searchMessages(CALLER, "from:aersf.com receipt", MAXIMUM_MAX_RESULTS);
    }

    @Test
    void searchGmailMessages_returnsTheMatches_withNoNote() {
        List<GmailMessageSummary> summaries = List.of(
                new GmailMessageSummary("m1", "Your AER order", "orders@aersf.com", "Mon, 18 Aug 2025"));

        when(gmailMessageService.searchMessages(CALLER, "from:aersf.com", DEFAULT_MAX_RESULTS)).thenReturn(summaries);

        GmailMessageListResponse result = new GmailTools(gmailMessageService)
                .searchGmailMessages(mcpSyncRequestContext, "from:aersf.com", null);

        assertNull(result.note());
        assertEquals(summaries, result.messages());
    }

    @Test
    void searchGmailMessages_reportsNoMatches_asANoteNamingTheQuery() {
        when(gmailMessageService.searchMessages(CALLER, "from:nobody.example", DEFAULT_MAX_RESULTS)).thenReturn(List.of());

        GmailMessageListResponse result = new GmailTools(gmailMessageService)
                .searchGmailMessages(mcpSyncRequestContext, "from:nobody.example", null);

        assertEquals("No Gmail messages match the query 'from:nobody.example'.", result.note());
        assertEquals(List.of(), result.messages());
    }

    @Test
    void searchGmailMessages_answersABlankQuery_withoutCallingGmail() {
        GmailMessageListResponse result = new GmailTools(gmailMessageService)
                .searchGmailMessages(mcpSyncRequestContext, "   ", null);

        assertTrue(result.note().contains("search query is empty"), result.note());
        assertEquals(List.of(), result.messages());
        verifyNoInteractions(gmailMessageService);
    }

    @Test
    void searchGmailMessages_asksTheUserToConnectGoogle_ratherThanFailing() {
        when(gmailMessageService.searchMessages(CALLER, "receipt", DEFAULT_MAX_RESULTS))
                .thenThrow(new GoogleReconnectRequiredException("No Google grant"));

        GmailMessageListResponse result = new GmailTools(gmailMessageService)
                .searchGmailMessages(mcpSyncRequestContext, "receipt", null);

        assertTrue(result.note().contains("Connect Google in Solesonic settings"), result.note());
        assertEquals(List.of(), result.messages());
    }

    @Test
    void listGmailMessagesByLabel_passesTheClampedCountAndLabelToTheService() {
        when(gmailMessageService.listMessagesByLabel(eq(CALLER), eq("Receipts"), anyInt())).thenReturn(List.of());

        new GmailTools(gmailMessageService).listGmailMessagesByLabel(mcpSyncRequestContext, "Receipts", 500);

        verify(gmailMessageService).listMessagesByLabel(CALLER, "Receipts", MAXIMUM_MAX_RESULTS);
    }

    @Test
    void listGmailMessagesByLabel_returnsTheFullSummaryPerMessage_withNoNote() {
        List<GmailMessageSummary> summaries = List.of(
                new GmailMessageSummary("m1", "Your receipt", "billing@example.com", "Mon, 18 Aug 2026"));

        when(gmailMessageService.listMessagesByLabel(CALLER, "Receipts", DEFAULT_MAX_RESULTS)).thenReturn(summaries);

        GmailMessageListResponse result = new GmailTools(gmailMessageService)
                .listGmailMessagesByLabel(mcpSyncRequestContext, "Receipts", null);

        assertNull(result.note());
        assertEquals(summaries, result.messages());
    }

    @Test
    void listGmailMessagesByLabel_reportsAnEmptyLabel_asANoteWithNoMessages() {
        when(gmailMessageService.listMessagesByLabel(CALLER, "Receipts", DEFAULT_MAX_RESULTS)).thenReturn(List.of());

        GmailMessageListResponse result = new GmailTools(gmailMessageService)
                .listGmailMessagesByLabel(mcpSyncRequestContext, "Receipts", null);

        assertEquals("There are no messages under the label 'Receipts'.", result.note());
        assertEquals(List.of(), result.messages());
    }

    @Test
    void listGmailMessagesByLabel_asksTheUserToConnectGoogle_ratherThanFailing() {
        when(gmailMessageService.listMessagesByLabel(CALLER, "Receipts", DEFAULT_MAX_RESULTS))
                .thenThrow(new GoogleReconnectRequiredException("No Google grant"));

        GmailMessageListResponse result = new GmailTools(gmailMessageService)
                .listGmailMessagesByLabel(mcpSyncRequestContext, "Receipts", null);

        assertTrue(result.note().contains("Connect Google in Solesonic settings"), result.note());
    }

    @Test
    void listGmailMessagesByLabel_reportsAnUnrecognizedLabel_ratherThanFailing() {
        when(gmailMessageService.listMessagesByLabel(CALLER, "Nonexistent", DEFAULT_MAX_RESULTS))
                .thenThrow(new GmailLabelNotFoundException("No Gmail label named 'Nonexistent' was found"));

        GmailMessageListResponse result = new GmailTools(gmailMessageService)
                .listGmailMessagesByLabel(mcpSyncRequestContext, "Nonexistent", null);

        assertEquals("No Gmail label named 'Nonexistent' was found.", result.note());
    }

    // --- get_gmail_message_body -------------------------------------------------------------

    private GmailMessageBody messageBody(String body) {
        return new GmailMessageBody("m1", "Budget review", "ada@example.com",
                "Mon, 18 Aug 2026 09:00:00 -0500", "text/plain", body);
    }

    @Test
    void clampCharacters_appliesTheDefaultAndTheBounds() {
        assertEquals(DEFAULT_MAX_CHARACTERS, GmailTools.clampCharacters(null));
        assertEquals(MINIMUM_MAX_CHARACTERS, GmailTools.clampCharacters(0));
        assertEquals(MINIMUM_MAX_CHARACTERS, GmailTools.clampCharacters(-5));
        assertEquals(MAXIMUM_MAX_CHARACTERS, GmailTools.clampCharacters(500_000));
        assertEquals(5_000, GmailTools.clampCharacters(5_000));
    }

    @Test
    void getGmailMessageBody_passesTheMessageIdToTheService() {
        when(gmailMessageService.getMessageBody(CALLER, "m1")).thenReturn(messageBody("Short body"));

        new GmailTools(gmailMessageService).getGmailMessageBody(mcpSyncRequestContext, "m1", null);

        verify(gmailMessageService).getMessageBody(CALLER, "m1");
    }

    @Test
    void getGmailMessageBody_returnsTheBodyAndItsMimeType_withNoNote() {
        GmailMessageBody expected = messageBody("The quarterly numbers are attached.");

        when(gmailMessageService.getMessageBody(CALLER, "m1")).thenReturn(expected);

        GmailMessageBodyResponse result = new GmailTools(gmailMessageService)
                .getGmailMessageBody(mcpSyncRequestContext, "m1", null);

        assertNull(result.note());
        assertEquals(expected, result.message());
        assertEquals("text/plain", result.message().mimeType());
    }

    @Test
    void getGmailMessageBody_returnsHtmlMarkupVerbatim_withItsMimeType() {
        String markup = "<html><body><p>Quarterly&nbsp;update</p></body></html>";

        GmailMessageBody htmlBody = new GmailMessageBody("m1", "Budget review", "ada@example.com",
                "Mon, 18 Aug 2026 09:00:00 -0500", "text/html", markup);

        when(gmailMessageService.getMessageBody(CALLER, "m1")).thenReturn(htmlBody);

        GmailMessageBodyResponse result = new GmailTools(gmailMessageService)
                .getGmailMessageBody(mcpSyncRequestContext, "m1", null);

        assertNull(result.note());
        assertEquals("text/html", result.message().mimeType());
        assertEquals(markup, result.message().body());
    }

    @Test
    void getGmailMessageBody_truncatesALongBody_andSaysSoInTheNote() {
        when(gmailMessageService.getMessageBody(CALLER, "m1")).thenReturn(messageBody("x".repeat(2_500)));

        GmailMessageBodyResponse result = new GmailTools(gmailMessageService)
                .getGmailMessageBody(mcpSyncRequestContext, "m1", 1_000);

        assertEquals(1_000, result.message().body().length());
        assertNotNull(result.note());
        assertTrue(result.note().contains("truncated"), result.note());
    }

    @Test
    void getGmailMessageBody_leavesABodyShorterThanTheLimitAlone() {
        when(gmailMessageService.getMessageBody(CALLER, "m1")).thenReturn(messageBody("x".repeat(1_200)));

        GmailMessageBodyResponse result = new GmailTools(gmailMessageService)
                .getGmailMessageBody(mcpSyncRequestContext, "m1", null);

        assertNull(result.note());
        assertEquals(1_200, result.message().body().length());
    }

    @Test
    void getGmailMessageBody_reportsAMessageWithNoTextPart_asANote() {
        GmailMessageBody withoutText = new GmailMessageBody("m1", "Budget review", "ada@example.com",
                "Mon, 18 Aug 2026 09:00:00 -0500", null, null);

        when(gmailMessageService.getMessageBody(CALLER, "m1")).thenReturn(withoutText);

        GmailMessageBodyResponse result = new GmailTools(gmailMessageService)
                .getGmailMessageBody(mcpSyncRequestContext, "m1", null);

        assertEquals("Message 'm1' has no readable text body.", result.note());
        assertNull(result.message());
    }

    @Test
    void getGmailMessageBody_reportsAMissingMessage_ratherThanFailing() {
        when(gmailMessageService.getMessageBody(CALLER, "nope"))
                .thenThrow(new GmailMessageNotFoundException("No Gmail message found with id 'nope'"));

        GmailMessageBodyResponse result = new GmailTools(gmailMessageService)
                .getGmailMessageBody(mcpSyncRequestContext, "nope", null);

        assertEquals("No Gmail message found with id 'nope'.", result.note());
        assertNull(result.message());
    }

    @Test
    void getGmailMessageBody_asksTheUserToConnectGoogle_ratherThanFailing() {
        when(gmailMessageService.getMessageBody(CALLER, "m1"))
                .thenThrow(new GoogleReconnectRequiredException("No Google grant"));

        GmailMessageBodyResponse result = new GmailTools(gmailMessageService)
                .getGmailMessageBody(mcpSyncRequestContext, "m1", null);

        assertTrue(result.note().contains("Connect Google in Solesonic settings"), result.note());
        assertNull(result.message());
    }

    /**
     * An emoji straddling the character limit must not be cut in half — an unpaired surrogate is
     * mangled or rejected by a strict JSON encoder.
     */
    @Test
    void getGmailMessageBody_doesNotSplitASurrogatePair_whenTruncating() {
        String bodyWithEmojiOnTheBoundary = "x".repeat(999) + "\uD83C\uDF89" + "x".repeat(500);

        when(gmailMessageService.getMessageBody(CALLER, "m1")).thenReturn(messageBody(bodyWithEmojiOnTheBoundary));

        GmailMessageBodyResponse result = new GmailTools(gmailMessageService)
                .getGmailMessageBody(mcpSyncRequestContext, "m1", 1_000);

        String truncated = result.message().body();

        assertEquals("x".repeat(999), truncated);
        assertFalse(Character.isHighSurrogate(truncated.charAt(truncated.length() - 1)));
    }

    private String listedDate(String header, Object zone) {
        when(mcpSyncRequestContext.requestMeta()).thenReturn(zone == null ? Map.of() : Map.of("solesonic/timeZone", zone));
        when(gmailMessageService.listInboxMessages(CALLER, DEFAULT_MAX_RESULTS))
                .thenReturn(List.of(new GmailMessageSummary("m1", "Hi", "ada@example.com", header)));

        return new GmailTools(gmailMessageService).listGmailMessages(mcpSyncRequestContext, null).messages().getFirst().date();
    }

    @Test
    void aMessagesDateIsInTheCallersZone() {
        assertEquals("2026-12-24T20:15:00-07:00", listedDate("Fri, 25 Dec 2026 03:15:00 +0000", "America/Denver"));
        assertEquals("2026-07-01T06:00:00-06:00", listedDate("Wed, 1 Jul 2026 14:00:00 +0200 (CEST)", "America/Denver"));
        assertEquals("2026-12-24T20:15:00-07:00", listedDate("Fri, 25 Dec 2026 03:15:00 GMT", "America/Denver"));
    }

    @Test
    void labelledAndSearchedMessagesAreInTheCallersZoneToo() {
        List<GmailMessageSummary> summaries = List.of(
                new GmailMessageSummary("m1", "Hi", "ada@example.com", "Fri, 25 Dec 2026 03:15:00 +0000"));
        when(mcpSyncRequestContext.requestMeta()).thenReturn(Map.of("solesonic/timeZone", "Asia/Tokyo"));
        when(gmailMessageService.listMessagesByLabel(CALLER, "STARRED", DEFAULT_MAX_RESULTS)).thenReturn(summaries);
        when(gmailMessageService.searchMessages(CALLER, "from:ada", DEFAULT_MAX_RESULTS)).thenReturn(summaries);
        GmailTools gmailTools = new GmailTools(gmailMessageService);

        assertEquals("2026-12-25T12:15:00+09:00",
                gmailTools.listGmailMessagesByLabel(mcpSyncRequestContext, "STARRED", null).messages().getFirst().date());
        assertEquals("2026-12-25T12:15:00+09:00",
                gmailTools.searchGmailMessages(mcpSyncRequestContext, "from:ada", null).messages().getFirst().date());
    }

    @Test
    void aDateIsEasternWithoutAKnownZoneAndLeftAsItIsWhenItCantBeParsed() {
        String header = "Fri, 25 Dec 2026 03:15:00 +0000";

        assertEquals("2026-12-24T22:15:00-05:00", listedDate(header, null));
        assertEquals("2026-12-24T22:15:00-05:00", listedDate(header, "Mars/Olympus"));
        assertEquals("sometime in May", listedDate("sometime in May", "America/Denver"));
        assertEquals("", listedDate("", "America/Denver"));
    }

    @Test
    void aStrangersPaddedDateIsReadQuickly() {
        String header = "a" + " ".repeat(200_000) + "a";

        assertTimeoutPreemptively(Duration.ofSeconds(2), () -> assertEquals(header, GmailTools.inZone(header, ZoneId.of("Asia/Tokyo"))));
    }

    @Test
    void aMessageBodysDateIsInTheCallersZone_truncatedOrNot() {
        when(mcpSyncRequestContext.requestMeta()).thenReturn(Map.of("solesonic/timeZone", "Asia/Tokyo"));
        when(gmailMessageService.getMessageBody(CALLER, "m1")).thenReturn(new GmailMessageBody("m1", "Hi", "ada@example.com",
                "Fri, 25 Dec 2026 03:15:00 +0000", "text/plain", "x".repeat(MINIMUM_MAX_CHARACTERS + 1)));
        GmailTools gmailTools = new GmailTools(gmailMessageService);

        assertEquals("2026-12-25T12:15:00+09:00",
                gmailTools.getGmailMessageBody(mcpSyncRequestContext, "m1", null).message().date());
        assertEquals("2026-12-25T12:15:00+09:00",
                gmailTools.getGmailMessageBody(mcpSyncRequestContext, "m1", MINIMUM_MAX_CHARACTERS).message().date());
    }
}
