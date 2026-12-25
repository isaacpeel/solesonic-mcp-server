package com.solesonic.mcp.tool.general;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;

import static java.time.format.DateTimeFormatter.ISO_LOCAL_DATE;
import static java.time.format.DateTimeFormatter.ISO_LOCAL_DATE_TIME;
import static java.time.format.DateTimeFormatter.ISO_LOCAL_TIME;

@SuppressWarnings("unused")
@Service
public class DateTools {

    private static final Logger log = LoggerFactory.getLogger(DateTools.class);

    public static final String GET_CURRENT_DATE = "get_current_date";
    public static final String GET_CURRENT_TIME = "get_current_time";
    public static final String GET_CURRENT_DATE_TIME = "get_current_date_time";

    public static final String GET_CURRENT_DATE_DESC = """
            Returns the current date in ISO format (YYYY-MM-DD).
            Optionally accepts a timezone identifier (e.g., 'America/New_York', 'Europe/London').
            If no timezone is provided, uses the user's own time zone, or US Eastern when that isn't known.
            The timezone used is returned with the result.
            """;

    public static final String GET_CURRENT_TIME_DESC = """
            Returns the current time in ISO format (HH:mm:ss.SSS).
            Optionally accepts a timezone identifier (e.g., 'America/New_York', 'Europe/London').
            If no timezone is provided, uses the user's own time zone, or US Eastern when that isn't known.
            The timezone used is returned with the result.
            """;

    public static final String GET_CURRENT_DATE_TIME_DESC = """
            Returns the current date and time in ISO format (YYYY-MM-DDTHH:mm:ss.SSS).
            Optionally accepts a timezone identifier (e.g., 'America/New_York', 'Europe/London').
            If no timezone is provided, uses the user's own time zone, or US Eastern when that isn't known.
            The timezone used is returned with the result.
            """;

    @McpTool(name = GET_CURRENT_DATE, description = GET_CURRENT_DATE_DESC)
    @PreAuthorize("hasAuthority('ROLE_MCP-TIME')")
    public DateResponse getCurrentDate(
            McpSyncRequestContext requestContext,
            @McpToolParam(description = "Optional timezone identifier (e.g., 'America/New_York', 'UTC'). Leave out for the user's own time zone.",
                    required = false)
            String timezone
    ) {
        ZoneId zoneId = resolveZoneId(requestContext, timezone);

        log.info("Getting current date for timezone: {}", zoneId);

        LocalDate currentDate = LocalDate.now(zoneId);

        return new DateResponse(
                currentDate.format(ISO_LOCAL_DATE),
                zoneId.getId()
        );
    }

    @McpTool(name = GET_CURRENT_TIME, description = GET_CURRENT_TIME_DESC)
    @PreAuthorize("hasAuthority('ROLE_MCP-TIME')")
    public TimeResponse getCurrentTime(
            McpSyncRequestContext requestContext,
            @McpToolParam(description = "Optional timezone identifier (e.g., 'America/New_York', 'UTC'). Leave out for the user's own time zone.",
                    required = false)
            String timezone
    ) {
        ZoneId zoneId = resolveZoneId(requestContext, timezone);

        log.info("Getting current time for timezone: {}", zoneId);

        LocalTime currentTime = LocalTime.now(zoneId);

        return new TimeResponse(
                currentTime.format(ISO_LOCAL_TIME),
                zoneId.getId()
        );
    }

    @McpTool(name = GET_CURRENT_DATE_TIME, description = GET_CURRENT_DATE_TIME_DESC)
    @PreAuthorize("hasAuthority('ROLE_MCP-TIME')")
    public DateTimeResponse getCurrentDateTime(
            McpSyncRequestContext requestContext,
            @McpToolParam(description = "Optional timezone identifier (e.g., 'America/New_York', 'UTC'). Leave out for the user's own time zone.",
                    required = false)
            String timezone
    ) {
        ZoneId zoneId = resolveZoneId(requestContext, timezone);

        log.info("Getting current date and time for timezone: {}", zoneId);

        LocalDateTime currentDateTime = LocalDateTime.now(zoneId);

        return new DateTimeResponse(
                currentDateTime.format(ISO_LOCAL_DATE_TIME),
                zoneId.getId()
        );
    }

    private ZoneId resolveZoneId(McpSyncRequestContext requestContext, String timezone) {
        if (timezone == null || timezone.isBlank()) {
            return CallerTimeZone.of(requestContext);
        }

        return ZoneId.of(timezone);
    }

    public record DateResponse(String date, String timezone) {}

    public record TimeResponse(String time, String timezone) {}

    public record DateTimeResponse(String dateTime, String timezone) {}
}
