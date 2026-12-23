package com.solesonic.mcp.service.atlassian;

import com.solesonic.mcp.config.atlassian.AtlassianClientConfig;
import com.solesonic.mcp.config.atlassian.AtlassianErrorResponseFilter;
import com.solesonic.mcp.config.atlassian.ChatAttachmentClientConfig;
import com.solesonic.mcp.exception.McpToolFailureException;
import com.solesonic.mcp.security.atlassian.AtlassianRequestAuthorizationFilter;
import com.solesonic.mcp.security.identity.BrokerIdentity;
import com.solesonic.mcp.security.identity.CallerIdentity;
import com.solesonic.model.atlassian.auth.TokenResponse;
import com.solesonic.model.atlassian.jira.operation.JiraToolResults.WriteResult;
import com.solesonic.service.atlassian.AtlassianTokenBrokerService;
import com.solesonic.service.atlassian.JiraAttachmentService;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.util.unit.DataSize;
import org.springframework.web.reactive.function.client.ClientRequest;
import org.springframework.web.reactive.function.client.WebClient;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Against a real local HTTP server standing in for both llm-api and Jira, with the production clients: a fake
 * exchange function would bypass the multipart encoding and the clients' buffer limits.
 */
class JiraAttachmentServiceTest {

    private static final CallerIdentity CALLER = new CallerIdentity(UUID.fromString("7d0f7a0e-4a8f-4b83-9a55-0f2f7c3c2b11"));
    private static final String FILE_ID = "0b7a4c0e-1111-4222-8333-444455556666";
    private static final String JIRA = "/ex/jira/cloud-id/rest/api/3/";

    private record Received(String method, String path, String query, String contentType, String noCheck,
                            String authorization, byte[] body) {
        String text() {
            return new String(body, StandardCharsets.UTF_8);
        }
    }

    private HttpServer server;
    private final List<Received> chatRequests = new CopyOnWriteArrayList<>();
    private final List<Received> jiraRequests = new CopyOnWriteArrayList<>();

    private int chatStatus = 200;
    private byte[] chatBody = "hello log".getBytes(StandardCharsets.UTF_8);
    private String chatFileName = "trace.log";
    private String chatContentType = "text/plain";
    private int jiraWriteStatus = 200;
    private String attachments = "[]";

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);

        server.createContext("/api/broker/attachments", exchange -> {
            chatRequests.add(received(exchange));
            if (chatStatus == 200 && chatFileName != null) {
                exchange.getResponseHeaders().add("Content-Disposition", org.springframework.http.ContentDisposition.attachment()
                        .filename(chatFileName, StandardCharsets.UTF_8).build().toString());
            }
            respond(exchange, chatStatus, chatStatus == 200 ? chatContentType : "application/json", chatBody);
        });

        server.createContext("/ex/jira", exchange -> {
            Received request = received(exchange);
            jiraRequests.add(request);
            if (request.path().endsWith("/myself")) {
                respond(exchange, 200, "application/json", "{\"accountId\":\"acc-me\",\"displayName\":\"Me\"}");
            } else if (request.method().equals("GET")) {
                respond(exchange, 200, "application/json",
                        "{\"key\":\"PROJ-9\",\"fields\":{\"attachment\":" + attachments + "}}");
            } else {
                respond(exchange, jiraWriteStatus, "application/json", jiraWriteStatus < 300 ? "[]" : "{\"errorMessages\":[\"no\"]}");
            }
        });

        server.start();
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    // --- add -----------------------------------------------------------------------------------------------------

    @Test
    void add_fetchesTheFileAsTheUser_andUploadsItAsOneMultipartFile() {
        WriteResult result = service("20MB").add(CALLER, "proj-9", FILE_ID);

        assertEquals("/api/broker/attachments/" + FILE_ID, chatRequests.getFirst().path());
        assertEquals("Bearer delegated-" + CALLER.userId(), chatRequests.getFirst().authorization());

        assertEquals(1, jiraRequests.size());
        Received upload = jiraRequests.getFirst();
        assertEquals("POST", upload.method());
        assertEquals(JIRA + "issue/PROJ-9/attachments", upload.path());
        assertTrue(upload.contentType().startsWith("multipart/form-data"), upload.contentType());
        assertTrue(upload.contentType().contains("boundary="), upload.contentType());
        assertEquals("no-check", upload.noCheck());
        assertEquals("Bearer atlassian-token", upload.authorization());
        assertTrue(upload.text().contains("name=\"file\"; filename=\"trace.log\""), upload.text());
        assertTrue(upload.text().contains("Content-Type: text/plain"), upload.text());
        assertTrue(upload.text().contains("hello log"));

        assertEquals(List.of("PROJ-9"), result.issueKeys());
        assertEquals("Attached trace.log to PROJ-9", result.message());
        assertEquals(List.of("https://jira.example/browse/PROJ-9"), result.urls());
    }

    @Test
    void add_keepsANameOutsideAscii_andCannotBreakOutOfTheMultipartHeader() {
        chatFileName = "résumé 日本.log";
        assertEquals("Attached résumé 日本.log to PROJ-9", service("20MB").add(CALLER, "PROJ-9", FILE_ID).message());
        assertTrue(jiraRequests.getFirst().text().contains("résumé 日本.log"), jiraRequests.getFirst().text());

        chatFileName = "a\"\r\nX-Evil: 1\r\n.log";
        service("20MB").add(CALLER, "PROJ-9", FILE_ID);
        assertFalse(jiraRequests.getLast().text().contains("\nX-Evil"), jiraRequests.getLast().text());
    }

    @Test
    void add_aFileOverTheDefaultBufferAndUnderTheLimit_isUploadedWhole() {
        chatBody = new byte[3 * 1024 * 1024];
        Arrays.fill(chatBody, (byte) 'x');

        service("4MB").add(CALLER, "PROJ-9", FILE_ID);

        assertTrue(jiraRequests.getFirst().body().length > chatBody.length);
    }

    @Test
    void add_aFileExactlyAtTheLimit_isUploaded() {
        chatBody = new byte[2048];

        service("2KB").add(CALLER, "PROJ-9", FILE_ID);

        assertEquals(1, jiraRequests.size());
    }

    @Test
    void add_aFileOverTheLimit_sendsNothingToJira_andNamesTheFileItsSizeAndTheLimit() {
        chatBody = new byte[3 * 1024 * 1024];

        String message = refusal(() -> service("2MB").add(CALLER, "PROJ-9", FILE_ID));

        assertTrue(message.contains("trace.log") && message.contains("3.0 MB") && message.contains("2.0 MB"), message);
        assertTrue(jiraRequests.isEmpty());
    }

    @Test
    void add_aFileLlmApiRefuses_passesItsReasonOn_andSendsNothingToJira() {
        chatStatus = 422;
        chatBody = "{\"message\":\"photo.png is empty\"}".getBytes(StandardCharsets.UTF_8);

        assertEquals("photo.png is empty", refusal(() -> service("20MB").add(CALLER, "PROJ-9", FILE_ID)));

        chatBody = new byte[0];
        assertEquals("The file can't be read", refusal(() -> service("20MB").add(CALLER, "PROJ-9", FILE_ID)));
        assertTrue(jiraRequests.isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"404,no longer in the chat", "403,couldn't be read", "500,couldn't be read"})
    void add_aFailedFetch_sendsNothingToJira(int status, String expected) {
        chatStatus = status;
        chatBody = "{}".getBytes(StandardCharsets.UTF_8);

        String message = refusal(() -> service("20MB").add(CALLER, "PROJ-9", FILE_ID));

        assertTrue(message.contains(expected), message);
        assertTrue(jiraRequests.isEmpty());
    }

    @Test
    void add_aSuccessfulAnswerThatIsNotAFile_isNeverSentToJira() {
        chatFileName = null;
        chatContentType = "application/json";
        chatBody = "{\"message\":\"unknown exception\"}".getBytes(StandardCharsets.UTF_8);

        assertTrue(refusal(() -> service("20MB").add(CALLER, "PROJ-9", FILE_ID)).contains("couldn't be read"));
        assertTrue(jiraRequests.isEmpty());
    }

    @Test
    void add_needsAnIssueKeyAndAFileId() {
        refusal(() -> service("20MB").add(CALLER, "../../admin", FILE_ID));
        refusal(() -> service("20MB").add(CALLER, "PROJ-9", "../token"));
        refusal(() -> service("20MB").add(CALLER, "PROJ-9", null));

        assertTrue(chatRequests.isEmpty() && jiraRequests.isEmpty());
    }

    @ParameterizedTest
    @CsvSource({"403,permission to add attachments", "404,wasn't found", "413,Jira's own limit"})
    void add_eachJiraRefusal_hasItsOwnSentence(int status, String expected) {
        jiraWriteStatus = status;

        String message = refusal(() -> service("20MB").add(CALLER, "PROJ-9", FILE_ID));

        assertTrue(message.contains(expected) && message.contains("PROJ-9"), message);
        assertFalse(message.contains("rest/api"), message);
    }

    // --- delete --------------------------------------------------------------------------------------------------

    @Test
    void delete_removesTheCallersOwnAttachment() {
        attachments = attachment("501", "trace.log", "acc-me");

        WriteResult result = service("20MB").delete(CALLER, "PROJ-9", "501");

        Received last = jiraRequests.getLast();
        assertEquals("DELETE", last.method());
        assertEquals(JIRA + "attachment/501", last.path());
        assertEquals("Removed trace.log from PROJ-9", result.message());
    }

    /** Jira lists every attachment with its details, which passes the clients' default 256 KB buffer. */
    @Test
    void delete_onAnIssueWithVeryManyAttachments_stillReadsThemAll() {
        String one = attachment("501", "a-rather-long-file-name-for-a-log.log", "acc-me");
        attachments = "[" + String.join(",", java.util.Collections.nCopies(5000, one.substring(1, one.length() - 1))) + "]";
        assertTrue(attachments.length() > 256 * 1024);

        service("20MB").delete(CALLER, "PROJ-9", "501");

        assertEquals("DELETE", jiraRequests.getLast().method());
    }

    @Test
    void delete_someoneElsesAttachment_isRefused() {
        attachments = attachment("501", "trace.log", "acc-other");

        String message = refusal(() -> service("20MB").delete(CALLER, "PROJ-9", "501"));

        assertTrue(message.contains("trace.log") && message.contains("you added"), message);
        assertNothingDeleted();
    }

    @Test
    void delete_anAttachmentWithNoAuthor_isRefused() {
        attachments = "[{\"id\":\"501\",\"filename\":\"trace.log\",\"size\":3}]";

        refusal(() -> service("20MB").delete(CALLER, "PROJ-9", "501"));

        assertNothingDeleted();
    }

    @Test
    void delete_anAttachmentOfAnotherIssue_isRefused() {
        attachments = attachment("777", "other.log", "acc-me");

        String message = refusal(() -> service("20MB").delete(CALLER, "PROJ-9", "501"));

        assertTrue(message.contains("PROJ-9"), message);
        assertNothingDeleted();
    }

    @ParameterizedTest
    @CsvSource({"403,permission to remove", "404,already gone"})
    void delete_eachJiraRefusal_hasItsOwnSentence(int status, String expected) {
        attachments = attachment("501", "trace.log", "acc-me");
        jiraWriteStatus = status;

        String message = refusal(() -> service("20MB").delete(CALLER, "PROJ-9", "501"));

        assertTrue(message.contains(expected), message);
    }

    // --- helpers -------------------------------------------------------------------------------------------------

    private JiraAttachmentService service(String maxSize) {
        String base = "http://%s:%d".formatted(InetAddress.getLoopbackAddress().getHostAddress(), server.getAddress().getPort());
        DataSize limit = DataSize.parse(maxSize);
        JsonMapper jsonMapper = JsonMapper.builder().build();

        BrokerIdentity brokerIdentity = mock(BrokerIdentity.class);
        when(brokerIdentity.filter()).thenReturn((request, next) -> next.exchange(ClientRequest.from(request)
                .headers(headers -> headers.setBearerAuth("delegated-" + request.attribute(BrokerIdentity.BROKER_USER).orElseThrow()))
                .build()));
        WebClient chat = new ChatAttachmentClientConfig().chatAttachmentWebClient(base + "/api/broker/attachments", limit,
                jsonMapper, brokerIdentity);

        TokenResponse token = mock(TokenResponse.class);
        when(token.accessToken()).thenReturn("atlassian-token");
        AtlassianTokenBrokerService broker = mock(AtlassianTokenBrokerService.class);
        when(broker.atlassianAccessToken(any())).thenReturn(token);
        AtlassianClientConfig atlassian = new AtlassianClientConfig(new AtlassianRequestAuthorizationFilter(broker),
                new AtlassianErrorResponseFilter(jsonMapper));
        ReflectionTestUtils.setField(atlassian, "atlassianApiUri", base);

        return new JiraAttachmentService(atlassian.atlassianApiWebClient(jsonMapper), chat, limit, "cloud-id",
                "https://jira.example/browse/{key}");
    }

    private static String attachment(String id, String fileName, String accountId) {
        return "[{\"id\":\"%s\",\"filename\":\"%s\",\"size\":3,\"author\":{\"accountId\":\"%s\"}}]".formatted(id, fileName, accountId);
    }

    private void assertNothingDeleted() {
        assertTrue(jiraRequests.stream().noneMatch(request -> request.method().equals("DELETE")));
    }

    private static String refusal(Runnable call) {
        return assertThrows(McpToolFailureException.class, call::run).getMessage();
    }

    private static Received received(HttpExchange exchange) throws IOException {
        return new Received(exchange.getRequestMethod(), exchange.getRequestURI().getPath(),
                exchange.getRequestURI().getQuery(), exchange.getRequestHeaders().getFirst("Content-Type"),
                exchange.getRequestHeaders().getFirst("X-Atlassian-Token"),
                exchange.getRequestHeaders().getFirst("Authorization"), exchange.getRequestBody().readAllBytes());
    }

    private static void respond(HttpExchange exchange, int status, String contentType, String body) throws IOException {
        respond(exchange, status, contentType, body.getBytes(StandardCharsets.UTF_8));
    }

    private static void respond(HttpExchange exchange, int status, String contentType, byte[] body) throws IOException {
        exchange.getResponseHeaders().add("Content-Type", contentType);
        exchange.sendResponseHeaders(status, body.length == 0 ? -1 : body.length);
        try (var out = exchange.getResponseBody()) {
            out.write(body);
        } catch (IOException _) {
            //The client may close early once it has seen a Content-Length over its limit.
        }
    }
}
