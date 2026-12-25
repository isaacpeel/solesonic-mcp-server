package com.solesonic.mcp.tool.general;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.annotation.context.McpSyncRequestContext;

import java.time.ZoneId;
import java.util.Map;

/**
 * The time zone of the user a tool is called for, which solesonic-llm-api sends as request metadata
 * ({@code _meta}) rather than as a parameter, so no model has to pass it on. Other clients send none,
 * and get {@link #DEFAULT_TIME_ZONE}.
 */
public final class CallerTimeZone {
    private static final Logger log = LoggerFactory.getLogger(CallerTimeZone.class);

    public static final String TIME_ZONE_KEY = "solesonic/timeZone";

    /** Eastern time, as in solesonic-llm-api. A region, so it follows the clock changes. */
    public static final ZoneId DEFAULT_TIME_ZONE = ZoneId.of("America/New_York");

    private static final int MAX_LOGGED_CHARACTERS = 64;

    private CallerTimeZone() {
    }

    /** The caller's zone; the default when none was sent, and with a warning when it isn't a known zone name. */
    public static ZoneId of(McpSyncRequestContext requestContext) {
        Map<String, Object> requestMeta = requestContext.requestMeta();
        Object sent = requestMeta == null ? null : requestMeta.get(TIME_ZONE_KEY);

        if (sent == null) {
            return DEFAULT_TIME_ZONE;
        }

        if (sent instanceof String name && ZoneId.getAvailableZoneIds().contains(name)) {
            return ZoneId.of(name);
        }

        String printable = sent.toString().replaceAll("\\p{C}", "");
        log.warn("Ignoring the caller's time zone: '{}' is not a zone name",
                printable.substring(0, Math.min(printable.length(), MAX_LOGGED_CHARACTERS)));

        return DEFAULT_TIME_ZONE;
    }
}
