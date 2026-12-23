/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.indices;

import java.util.List;

import org.apache.logging.log4j.Level;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.test.OpenSearchTestCase;

/** Tests the status each search kind reports for a failure, and the log level for each status. */
public class SearchFailureStatusTests extends OpenSearchTestCase {

    private static final List<RestStatus> STATUSES = List.of(
        RestStatus.BAD_REQUEST,
        RestStatus.UNAUTHORIZED,
        RestStatus.FORBIDDEN,
        RestStatus.NOT_FOUND,
        RestStatus.REQUEST_TIMEOUT,
        RestStatus.TOO_MANY_REQUESTS,
        RestStatus.INTERNAL_SERVER_ERROR,
        RestStatus.BAD_GATEWAY,
        RestStatus.SERVICE_UNAVAILABLE
    );

    /** The plugin's own searches report every failure as 500. */
    public void testThePluginSearchReportsEveryFailureAsAServerError() {
        for (RestStatus status : STATUSES) {
            assertEquals(status.name(), RestStatus.INTERNAL_SERVER_ERROR, SearchFailureStatus.PLUGIN.of(failure(status)));
        }
    }

    /** A checked caller search keeps 400, 404 and 429 only. */
    public void testACheckedCallerSearchKeepsOnlyTheCallersErrors() {
        List<RestStatus> kept = List.of(RestStatus.BAD_REQUEST, RestStatus.NOT_FOUND, RestStatus.TOO_MANY_REQUESTS);
        for (RestStatus status : STATUSES) {
            RestStatus expected = kept.contains(status) ? status : RestStatus.INTERNAL_SERVER_ERROR;
            assertEquals(status.name(), expected, SearchFailureStatus.CHECKED_CALLER_SEARCH.of(failure(status)));
        }
    }

    /** A caller's own search keeps every 4xx and 503. */
    public void testACallerSearchKeepsClientErrorsAndUnavailable() {
        for (RestStatus status : STATUSES) {
            boolean kept = status.getStatus() < 500 || status == RestStatus.SERVICE_UNAVAILABLE;
            assertEquals(status.name(), kept ? status : RestStatus.INTERNAL_SERVER_ERROR, SearchFailureStatus.CALLER.of(failure(status)));
        }
    }

    /** 400, 401, 403 and 404 are logged at DEBUG; 408, 429 and every 5xx at WARN. */
    public void testTheLogLevelForEachStatus() {
        List<RestStatus> debug = List.of(RestStatus.BAD_REQUEST, RestStatus.UNAUTHORIZED, RestStatus.FORBIDDEN, RestStatus.NOT_FOUND);
        for (RestStatus status : STATUSES) {
            assertEquals(status.name(), debug.contains(status) ? Level.DEBUG : Level.WARN, SearchFailureStatus.logLevel(status));
        }
    }

    private static Exception failure(RestStatus status) {
        return new OpenSearchStatusException("failed", status);
    }
}
