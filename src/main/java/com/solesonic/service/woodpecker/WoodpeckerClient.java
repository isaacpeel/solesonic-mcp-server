package com.solesonic.service.woodpecker;

import com.solesonic.mcp.exception.woodpecker.WoodpeckerFailureException;
import com.solesonic.model.woodpecker.WoodpeckerApi.Repository;
import com.solesonic.model.woodpecker.WoodpeckerApi.Run;
import com.solesonic.model.woodpecker.WoodpeckerApi.StartOptions;
import com.solesonic.model.woodpecker.WoodpeckerApi.WorkflowName;
import org.apache.commons.lang3.exception.ExceptionUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.util.retry.Retry;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeoutException;

import static com.solesonic.mcp.config.woodpecker.WoodpeckerClientConfig.WOODPECKER_WEB_CLIENT;

/** Woodpecker's API. Every failure is a {@link WoodpeckerFailureException}. */
@Component
public class WoodpeckerClient {
    private static final Logger log = LoggerFactory.getLogger(WoodpeckerClient.class);

    private static final int BRANCH_PAGE = 50;
    private static final int MAX_BRANCH_PAGES = 20;
    private static final Duration READ_LIMIT = Duration.ofSeconds(10);
    /** Longer than a read, because Woodpecker asks GitHub first. */
    private static final Duration START_LIMIT = Duration.ofSeconds(30);

    private final WebClient webClient;
    private final Duration readLimit;
    private final Duration startLimit;

    @Autowired
    public WoodpeckerClient(@Qualifier(WOODPECKER_WEB_CLIENT) WebClient webClient) {
        this(webClient, READ_LIMIT, START_LIMIT);
    }

    public WoodpeckerClient(WebClient webClient, Duration readLimit, Duration startLimit) {
        this.webClient = webClient;
        this.readLimit = readLimit;
        this.startLimit = startLimit;
    }

    public Repository repository(String owner, String name) {
        return read(new ParameterizedTypeReference<Repository>() {
        }, "/api/repos/lookup/{owner}/{name}", owner, name)
                .orElseThrow(() -> WoodpeckerFailureException.answered("an empty answer"));
    }

    /** The names of all the repository's branches, as GitHub has them now. */
    public List<String> branches(long repositoryId) {
        List<String> branches = new ArrayList<>();

        for (int page = 1; page <= MAX_BRANCH_PAGES; page++) {
            List<String> found = read(new ParameterizedTypeReference<List<String>>() {
            }, "/api/repos/{id}/branches?page={page}&perPage={perPage}", repositoryId, page, BRANCH_PAGE).orElse(List.of());
            branches.addAll(found);

            if (found.size() < BRANCH_PAGE) {
                break;
            }
        }

        return branches;
    }

    /** The names of a branch's workflows, whatever their conditions. */
    public List<String> workflows(long repositoryId, String branch) {
        return read(new ParameterizedTypeReference<List<WorkflowName>>() {
        }, "/api/repos/{id}/workflows?branch={branch}", repositoryId, branch).orElse(List.of())
                .stream().map(WorkflowName::name).toList();
    }

    /** The newest 50 runs started by hand, newest first and without their workflows. */
    public List<Run> runs(long repositoryId) {
        return read(new ParameterizedTypeReference<List<Run>>() {
        }, "/api/repos/{id}/pipelines?event=manual&perPage=50", repositoryId).orElse(List.of());
    }

    public Run run(long repositoryId, long number) {
        return read(new ParameterizedTypeReference<Run>() {
        }, "/api/repos/{id}/pipelines/{number}", repositoryId, number)
                .orElseThrow(() -> WoodpeckerFailureException.answered("an empty answer"));
    }

    /** Starts a run, and never sends it twice. Empty when no workflow matched, so that Woodpecker started nothing. */
    public Optional<Run> start(long repositoryId, StartOptions options) {
        return webClient.post().uri("/api/repos/{id}/pipelines", repositoryId)
                .bodyValue(options)
                .retrieve()
                .bodyToMono(Run.class)
                .timeout(startLimit)
                .onErrorMap(WoodpeckerClient::startFailure)
                .blockOptional();
    }

    private <T> Optional<T> read(ParameterizedTypeReference<T> type, String uri, Object... values) {
        return webClient.get().uri(uri, values)
                .retrieve()
                .bodyToMono(type)
                .retryWhen(Retry.max(1)
                        .filter(WebClientRequestException.class::isInstance)
                        .onRetryExhaustedThrow((_, signal) -> signal.failure()))
                .timeout(readLimit)
                .onErrorMap(WoodpeckerClient::readFailure)
                .blockOptional();
    }

    private static Throwable readFailure(Throwable failure) {
        if (failure instanceof WoodpeckerFailureException) {
            return failure;
        }

        log.warn("A Woodpecker read failed: {}", failure.toString());

        return failure instanceof WebClientRequestException || failure instanceof TimeoutException
                ? WoodpeckerFailureException.unreachable()
                : WoodpeckerFailureException.answered("an answer izzy-bot can't read");
    }

    private static Throwable startFailure(Throwable failure) {
        if (failure instanceof WoodpeckerFailureException) {
            return failure;
        }

        log.warn("A Woodpecker start failed: {}", failure.toString());

        boolean neverSent = ExceptionUtils.indexOfType(failure, ConnectException.class) >= 0
                || ExceptionUtils.indexOfType(failure, UnknownHostException.class) >= 0;

        return neverSent ? WoodpeckerFailureException.neverSent() : WoodpeckerFailureException.notConfirmed();
    }
}
