package com.solesonic.service.woodpecker;

import com.solesonic.service.woodpecker.WoodpeckerService.Outcome;
import org.apache.commons.lang3.StringUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/** One line for each deploy that was asked for. All callers share one Woodpecker token, so this is what records who asked. */
public final class DeployAudit {
    /** Not {@code security.audit}, which fail2ban parses. */
    public static final String LOGGER = "woodpecker.audit";
    private static final Logger auditLog = LoggerFactory.getLogger(LOGGER);
    private static final int MAX_VALUE = 400;

    private DeployAudit() {
    }

    public static void started(UUID userId, String pipeline, List<String> agents, String branch, Long run, Outcome outcome) {
        auditLog.info("action=woodpecker_start_pipeline user={} pipeline=\"{}\" agents=\"{}\" branch=\"{}\" run={} outcome={}",
                userId, value(pipeline), value(agents == null ? null : String.join(",", agents)), value(branch), run,
                outcome.name().toLowerCase(Locale.ROOT));
    }

    /** Callers choose these values, so none may start a new line or close its quotes. */
    private static String value(String value) {
        return StringUtils.abbreviate(
                StringUtils.defaultString(value).replaceAll("[\\p{Cntrl}\\u0085\\u2028\\u2029\"]", ""), MAX_VALUE);
    }
}
