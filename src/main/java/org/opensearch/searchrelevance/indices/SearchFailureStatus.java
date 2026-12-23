/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.indices;

import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.Logger;
import org.opensearch.ExceptionsHelper;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.searchrelevance.utils.NotifyOnce;

/**
 * Maps a failed search to the status its caller sees, depending on who wrote the search and whose permissions it ran with.
 */
public enum SearchFailureStatus {

    /** A search the plugin builds and runs with its own permissions: every failure is a server fault. */
    PLUGIN(status -> false),

    /**
     * A caller's search that passed {@code ExperimentSearchCheck} and runs with the plugin's permissions. Errors in
     * the caller's search keep their status; a refusal of the plugin's own permissions stays a server fault.
     */
    CHECKED_CALLER_SEARCH(Set.of(RestStatus.BAD_REQUEST, RestStatus.NOT_FOUND, RestStatus.TOO_MANY_REQUESTS)::contains),

    /** A caller's search run with the caller's own permissions: client errors and 503 keep their status. */
    CALLER(status -> status.getStatus() < 500 || status == RestStatus.SERVICE_UNAVAILABLE);

    /** Statuses that are logged at DEBUG, because they describe the caller's request and not a fault of the cluster. */
    private static final Set<RestStatus> CALLER_ERRORS = Set.of(
        RestStatus.BAD_REQUEST,
        RestStatus.UNAUTHORIZED,
        RestStatus.FORBIDDEN,
        RestStatus.NOT_FOUND
    );

    private final Predicate<RestStatus> keepsStatus;

    SearchFailureStatus(Predicate<RestStatus> keepsStatus) {
        this.keepsStatus = keepsStatus;
    }

    /**
     * Gives the status to report for a failed search.
     *
     * @param e the failure
     * @return the status of the failure when this mapping keeps it, otherwise 500
     */
    public RestStatus of(Exception e) {
        RestStatus status = ExceptionsHelper.status(e);
        return keepsStatus.test(status) ? status : RestStatus.INTERNAL_SERVER_ERROR;
    }

    /**
     * Runs a search transport action's search. A failure thrown before the listener is notified is logged and reported
     * with the status this mapping gives; see {@link NotifyOnce#run}.
     *
     * @param listener the transport action's listener
     * @param logger the transport action's logger
     * @param resource names what is searched, for the log and the message
     * @param search runs the search and notifies the listener it is given
     */
    public void runSearch(
        ActionListener<SearchResponse> listener,
        Logger logger,
        String resource,
        Consumer<ActionListener<SearchResponse>> search
    ) {
        NotifyOnce.run(listener, search, e -> {
            RestStatus status = of(e);
            logger.log(logLevel(status), "Failed to process search " + resource + " request", e);
            return new SearchRelevanceException("Failed to search " + resource, e, status);
        });
    }

    /**
     * Gives the log level for a failure reported with a status.
     *
     * @param status the reported status
     * @return DEBUG for 400, 401, 403 and 404; WARN for everything else, including 408, 429 and 5xx
     */
    public static Level logLevel(RestStatus status) {
        return CALLER_ERRORS.contains(status) ? Level.DEBUG : Level.WARN;
    }
}
