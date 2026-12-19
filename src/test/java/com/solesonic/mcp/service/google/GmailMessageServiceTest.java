package com.solesonic.mcp.service.google;

import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.google.gmail.GmailMessageSummary;
import com.solesonic.service.google.GmailMessageService;
import com.solesonic.testsupport.RecordingExchangeFunction;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static com.solesonic.testsupport.RecordingExchangeFunction.callerIdentityOf;
import static org.assertj.core.api.Assertions.assertThat;

class GmailMessageServiceTest {

    private static final CallerIdentity CALLER = new CallerIdentity(UUID.fromString("7d0f7a0e-4a8f-4b83-9a55-0f2f7c3c2b11"));

    private static final String ONE_MESSAGE_LIST = """
            {"messages": [{"id": "m1", "threadId": "t1"}]}
            """;

    private static final String METADATA = """
            {"id": "m1", "payload": {"headers": [
              {"name": "Subject", "value": "Your AER order"},
              {"name": "From", "value": "orders@aersf.com"},
              {"name": "Date", "value": "Mon, 18 Aug 2025"}]}}
            """;

    private RecordingExchangeFunction backend;
    private GmailMessageService service;

    @BeforeEach
    void setUp() {
        backend = new RecordingExchangeFunction();
        service = new GmailMessageService(backend.webClient());
    }

    @Test
    void searchMessages_sendsTheQueryWithoutALabel_andSummarizesEachMatch() {
        backend.respondWithJson(ONE_MESSAGE_LIST).respondWithJson(METADATA);

        List<GmailMessageSummary> result = service.searchMessages(CALLER, "from:aersf.com receipt", 5);

        assertThat(result).containsExactly(
                new GmailMessageSummary("m1", "Your AER order", "orders@aersf.com", "Mon, 18 Aug 2025"));

        String listQuery = backend.requests().getFirst().url().getRawQuery();
        assertThat(listQuery).doesNotContain("labelIds");
        assertThat(listQuery).contains("maxResults=5");
        assertThat(decodedQueryParameter(listQuery)).isEqualTo("from:aersf.com receipt");
        assertThat(callerIdentityOf(backend.requests().getFirst())).contains(CALLER);
    }

    @Test
    void searchMessages_sendsGmailBraceAndPlusSyntaxIntact() {
        backend.respondWithJson("{}");

        List<GmailMessageSummary> result = service.searchMessages(CALLER, "{from:a.com from:b.com} +receipt", 10);

        assertThat(result).isEmpty();
        assertThat(decodedQueryParameter(backend.onlyRequest().url().getRawQuery()))
                .isEqualTo("{from:a.com from:b.com} +receipt");
    }

    @Test
    void listInboxMessages_stillFiltersByTheInboxLabel_withNoQuery() {
        backend.respondWithJson("{}");

        service.listInboxMessages(CALLER, 3);

        String rawQuery = backend.onlyRequest().url().getRawQuery();
        assertThat(rawQuery).contains("labelIds=INBOX");
        assertThat(rawQuery).doesNotContain("q=");
    }

    private static String decodedQueryParameter(String rawQuery) {
        for (String pair : rawQuery.split("&")) {
            if (pair.startsWith("q=")) {
                return URLDecoder.decode(pair.substring(2), StandardCharsets.UTF_8);
            }
        }

        throw new AssertionError("No q parameter in " + rawQuery);
    }
}
