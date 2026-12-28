package com.solesonic.mcp.tool.general;

import com.solesonic.mcp.tool.general.DateTools.DateResponse;
import com.solesonic.mcp.tool.general.DateTools.DateTimeResponse;
import com.solesonic.mcp.tool.general.DateTools.TimeResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;

import java.lang.reflect.Method;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.Map;

import static java.time.format.DateTimeFormatter.ISO_LOCAL_DATE;
import static java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME;
import static java.time.format.DateTimeFormatter.ISO_LOCAL_TIME;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class DateToolsTest {

    private DateTools dateTools;
    private McpSyncRequestContext requestContext;

    @BeforeEach
    void setUp() {
        dateTools = new DateTools();
        requestContext = mock(McpSyncRequestContext.class);
    }

    @Test
    void getCurrentDateWithNullTimezoneReturnsEastern() {
        DateResponse response = dateTools.getCurrentDate(requestContext, null);

        assertNotNull(response);
        assertNotNull(response.date());
        assertEquals("America/New_York", response.timezone());
        assertDoesNotThrow(() -> LocalDate.parse(response.date(), ISO_LOCAL_DATE));
    }

    @Test
    void getCurrentDateWithBlankTimezoneReturnsEastern() {
        DateResponse response = dateTools.getCurrentDate(requestContext, "   ");

        assertNotNull(response);
        assertNotNull(response.date());
        assertEquals("America/New_York", response.timezone());
        assertDoesNotThrow(() -> LocalDate.parse(response.date(), ISO_LOCAL_DATE));
    }

    @Test
    void getCurrentDateWithSpecificTimezoneReturnsCorrectTimezone() {
        String timezone = "America/New_York";
        DateResponse response = dateTools.getCurrentDate(requestContext, timezone);

        assertNotNull(response);
        assertNotNull(response.date());
        assertEquals(timezone, response.timezone());
        assertDoesNotThrow(() -> LocalDate.parse(response.date(), ISO_LOCAL_DATE));
    }

    @Test
    void getCurrentDateWithUtcTimezoneReturnsUtc() {
        String timezone = "UTC";
        DateResponse response = dateTools.getCurrentDate(requestContext, timezone);

        assertNotNull(response);
        assertNotNull(response.date());
        assertEquals(timezone, response.timezone());
        assertDoesNotThrow(() -> LocalDate.parse(response.date(), ISO_LOCAL_DATE));
    }

    @Test
    void getCurrentDateWithInvalidTimezoneThrowsException() {
        assertThrows(Exception.class, () -> dateTools.getCurrentDate(requestContext, "Invalid/Timezone"));
    }

    @Test
    void getCurrentTimeWithNullTimezoneReturnsEastern() {
        TimeResponse response = dateTools.getCurrentTime(requestContext, null);

        assertNotNull(response);
        assertNotNull(response.time());
        assertEquals("America/New_York", response.timezone());
        assertDoesNotThrow(() -> LocalTime.parse(response.time(), ISO_LOCAL_TIME));
    }

    @Test
    void getCurrentTimeWithBlankTimezoneReturnsEastern() {
        TimeResponse response = dateTools.getCurrentTime(requestContext, "");

        assertNotNull(response);
        assertNotNull(response.time());
        assertEquals("America/New_York", response.timezone());
        assertDoesNotThrow(() -> LocalTime.parse(response.time(), ISO_LOCAL_TIME));
    }

    @Test
    void getCurrentTimeWithSpecificTimezoneReturnsCorrectTimezone() {
        String timezone = "Europe/London";
        TimeResponse response = dateTools.getCurrentTime(requestContext, timezone);

        assertNotNull(response);
        assertNotNull(response.time());
        assertEquals(timezone, response.timezone());
        assertDoesNotThrow(() -> LocalTime.parse(response.time(), ISO_LOCAL_TIME));
    }

    @Test
    void getCurrentTimeWithInvalidTimezoneThrowsException() {
        assertThrows(Exception.class, () -> dateTools.getCurrentTime(requestContext, "Not/A/Timezone"));
    }

    @Test
    void getCurrentDateTimeWithNullTimezoneReturnsEastern() {
        DateTimeResponse response = dateTools.getCurrentDateTime(requestContext, null);

        assertNotNull(response);
        assertNotNull(response.dateTime());
        assertEquals("America/New_York", response.timezone());
        assertDoesNotThrow(() -> LocalDateTime.parse(response.dateTime(), ISO_LOCAL_DATE_TIME));
    }

    @Test
    void getCurrentDateTimeWithBlankTimezoneReturnsEastern() {
        DateTimeResponse response = dateTools.getCurrentDateTime(requestContext, "  ");

        assertNotNull(response);
        assertNotNull(response.dateTime());
        assertEquals("America/New_York", response.timezone());
        assertDoesNotThrow(() -> LocalDateTime.parse(response.dateTime(), ISO_LOCAL_DATE_TIME));
    }

    @Test
    void getCurrentDateTimeWithSpecificTimezoneReturnsCorrectTimezone() {
        String timezone = "Asia/Tokyo";
        DateTimeResponse response = dateTools.getCurrentDateTime(requestContext, timezone);

        assertNotNull(response);
        assertNotNull(response.dateTime());
        assertEquals(timezone, response.timezone());
        assertDoesNotThrow(() -> LocalDateTime.parse(response.dateTime(), ISO_LOCAL_DATE_TIME));
    }

    @Test
    void getCurrentDateTimeWithUtcTimezoneReturnsUtc() {
        String timezone = "UTC";
        DateTimeResponse response = dateTools.getCurrentDateTime(requestContext, timezone);

        assertNotNull(response);
        assertNotNull(response.dateTime());
        assertEquals(timezone, response.timezone());
        assertDoesNotThrow(() -> LocalDateTime.parse(response.dateTime(), ISO_LOCAL_DATE_TIME));
    }

    @Test
    void getCurrentDateTimeWithInvalidTimezoneThrowsException() {
        assertThrows(Exception.class, () -> dateTools.getCurrentDateTime(requestContext, "Fake/Zone"));
    }

    private void callerZoneIs(Object zone) {
        when(requestContext.requestMeta()).thenReturn(Map.of("solesonic/timeZone", zone));
    }

    @Test
    void withoutATimezoneTheCallersZoneIsUsed() {
        callerZoneIs("Asia/Tokyo");

        assertEquals("Asia/Tokyo", dateTools.getCurrentDate(requestContext, null).timezone());
        assertEquals("Asia/Tokyo", dateTools.getCurrentTime(requestContext, " ").timezone());
        DateTimeResponse response = dateTools.getCurrentDateTime(requestContext, null);
        assertEquals("Asia/Tokyo", response.timezone());
        assertTrue(Duration.between(LocalDateTime.parse(response.dateTime()), LocalDateTime.now(ZoneId.of("Asia/Tokyo"))).abs().toMinutes() < 1);
    }

    @Test
    void aTimezoneTheModelGivesWinsOverTheCallers() {
        callerZoneIs("Asia/Tokyo");

        assertEquals("Europe/London", dateTools.getCurrentDate(requestContext, "Europe/London").timezone());
    }

    @Test
    void anUnknownCallerZoneCountsAsNone() {
        callerZoneIs("Mars/Olympus");
        assertEquals("America/New_York", dateTools.getCurrentDate(requestContext, null).timezone());

        callerZoneIs("+05:00");
        assertEquals("America/New_York", dateTools.getCurrentDate(requestContext, null).timezone());

        callerZoneIs(42);
        assertEquals("America/New_York", dateTools.getCurrentDate(requestContext, null).timezone());
    }

    /** A required parameter would make the model name a zone on every call, and the caller's would never be used. */
    @Test
    void theTimezoneParameterIsOptionalInTheSchema() {
        for (Method method : DateTools.class.getDeclaredMethods()) {
            if (method.isAnnotationPresent(McpTool.class)) {
                assertFalse(method.getParameters()[1].getAnnotation(McpToolParam.class).required(), method.getName());
            }
        }
    }
}
