/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.indices;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.opensearch.searchrelevance.indices.SearchRelevanceIndices.EXPERIMENT;
import static org.opensearch.searchrelevance.indices.SearchRelevanceIndices.QUERY_SET;
import static org.opensearch.searchrelevance.indices.SearchRelevanceIndices.SCHEDULED_JOBS;
import static org.opensearch.searchrelevance.util.TestUtils.TERMS_LOOKUP_REFUSAL;
import static org.opensearch.searchrelevance.util.TestUtils.answerSearch;
import static org.opensearch.searchrelevance.util.TestUtils.markIndexCurrent;
import static org.opensearch.searchrelevance.util.TestUtils.termsLookupQuery;

import java.util.Map;

import org.apache.logging.log4j.Level;
import org.apache.logging.log4j.LogManager;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.opensearch.OpenSearchSecurityException;
import org.opensearch.OpenSearchStatusException;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.cluster.ClusterState;
import org.opensearch.cluster.metadata.Metadata;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.unit.TimeValue;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.index.IndexNotFoundException;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.search.sort.SortBuilders;
import org.opensearch.search.sort.SortOrder;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.test.MockLogAppender;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.transport.RemoteTransportException;
import org.opensearch.transport.client.Client;

/** Tests that the search APIs run a caller's search with the caller's own permissions and report failures correctly. */
public class SearchRelevanceIndicesManagerCallerSearchTests extends OpenSearchTestCase {

    private Client client;
    private Client pluginClient;
    private Metadata metadata;
    private SearchRelevanceIndicesManager indicesManager;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        ClusterService clusterService = mock(ClusterService.class);
        ClusterState clusterState = mock(ClusterState.class);
        metadata = mock(Metadata.class);
        when(clusterService.state()).thenReturn(clusterState);
        when(clusterState.metadata()).thenReturn(metadata);
        client = mock(Client.class);
        // The plugin's own searches first create the index, so the plugin client needs deep stubs.
        pluginClient = mock(Client.class, Mockito.RETURNS_DEEP_STUBS);
        indicesManager = new SearchRelevanceIndicesManager(clusterService, client, pluginClient);
    }

    /** The caller's search goes to the caller's client, and the plugin client is not used, not even to create the index. */
    public void testTheSearchRunsOnTheCallersClient() {
        SearchResponse response = mock(SearchResponse.class);
        answerSearch(client, response, null);
        SearchSourceBuilder source = new SearchSourceBuilder().query(QueryBuilders.matchAllQuery());

        ActionListener<SearchResponse> listener = listener();
        indicesManager.searchAsCaller(source, QUERY_SET, listener);

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(client).search(request.capture(), any());
        assertArrayEquals(new String[] { QUERY_SET.getIndexName() }, request.getValue().indices());
        assertSame(source, request.getValue().source());
        verifyNoInteractions(pluginClient);
        verify(listener).onResponse(response);
    }

    /** A refusal from the security plugin reaches the caller as 403. */
    public void testARefusalReachesTheCallerAsForbidden() {
        answerSearch(client, null, new OpenSearchSecurityException("no permissions", RestStatus.FORBIDDEN));
        assertEquals(RestStatus.FORBIDDEN, callerFailure().status());
    }

    /** A bad request in the caller's search keeps its 400 status. */
    public void testABadRequestKeepsItsStatus() {
        answerSearch(client, null, new IllegalArgumentException("bad query"));
        assertEquals(RestStatus.BAD_REQUEST, callerFailure().status());
    }

    /** A 503 keeps its status, so the caller can retry later. */
    public void testAnUnavailableClusterKeepsItsStatus() {
        answerSearch(client, null, new OpenSearchStatusException("unavailable", RestStatus.SERVICE_UNAVAILABLE));
        assertEquals(RestStatus.SERVICE_UNAVAILABLE, callerFailure().status());
    }

    /** A server-side failure other than 503 is reported as 500. */
    public void testAServerSideFailureBecomesAnInternalError() {
        answerSearch(client, null, new OpenSearchStatusException("bad gateway", RestStatus.BAD_GATEWAY));
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, callerFailure().status());
    }

    /** A checked caller search run as the plugin keeps 400, 404 and 429, and reports a refusal of the plugin as 500. */
    public void testACheckedCallerSearchKeepsOnlyTheCallersErrors() {
        Map<RestStatus, RestStatus> expected = Map.of(
            RestStatus.BAD_REQUEST,
            RestStatus.BAD_REQUEST,
            RestStatus.NOT_FOUND,
            RestStatus.NOT_FOUND,
            RestStatus.TOO_MANY_REQUESTS,
            RestStatus.TOO_MANY_REQUESTS,
            RestStatus.UNAUTHORIZED,
            RestStatus.INTERNAL_SERVER_ERROR,
            RestStatus.FORBIDDEN,
            RestStatus.INTERNAL_SERVER_ERROR,
            RestStatus.SERVICE_UNAVAILABLE,
            RestStatus.INTERNAL_SERVER_ERROR
        );
        experimentIndexIsCurrent();
        expected.forEach((cause, reported) -> {
            answerSearch(pluginClient, null, new OpenSearchStatusException("failed", cause));
            ActionListener<SearchResponse> listener = listener();
            indicesManager.searchSystemIndexForCaller(new SearchSourceBuilder(), EXPERIMENT, "The experiment search", listener);
            ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
            verify(listener).onFailure(failure.capture());
            assertEquals(cause.name(), reported, ((SearchRelevanceException) failure.getValue()).status());
        });
    }

    /** A caller's error is logged at DEBUG and a server fault at WARN. */
    public void testTheLogLevelFollowsTheStatus() throws Exception {
        try (MockLogAppender appender = MockLogAppender.createForLoggers(LogManager.getLogger(SearchRelevanceIndicesManager.class))) {
            appender.addExpectation(
                new MockLogAppender.SeenEventExpectation(
                    "server fault",
                    SearchRelevanceIndicesManager.class.getName(),
                    Level.WARN,
                    "*[INTERNAL_SERVER_ERROR]*"
                )
            );
            appender.addExpectation(
                new MockLogAppender.UnseenEventExpectation(
                    "caller error",
                    SearchRelevanceIndicesManager.class.getName(),
                    Level.WARN,
                    "*[FORBIDDEN]*"
                )
            );
            answerSearch(client, null, new OpenSearchSecurityException("no permissions", RestStatus.FORBIDDEN));
            indicesManager.searchAsCaller(new SearchSourceBuilder(), QUERY_SET, listener());
            answerSearch(client, null, new RuntimeException("boom"));
            indicesManager.searchAsCaller(new SearchSourceBuilder(), QUERY_SET, listener());
            appender.assertAllExpectationsMatched();
        }
    }

    /** A failure without a status is reported as 500. */
    public void testAnUnexpectedFailureIsAServerError() {
        answerSearch(client, null, new RuntimeException("boom"));
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, callerFailure().status());
    }

    /** A failure thrown before the search is sent keeps the caller's status as well. */
    public void testASynchronousRefusalKeepsItsStatus() {
        doThrow(new OpenSearchSecurityException("no permissions", RestStatus.FORBIDDEN)).when(client)
            .search(any(SearchRequest.class), any());
        assertEquals(RestStatus.FORBIDDEN, callerFailure().status());
    }

    /** A missing searched index gives an empty response, also when the failure arrives wrapped. */
    public void testAMissingSearchedIndexGivesAnEmptyResponse() {
        answerSearch(client, null, new RemoteTransportException("remote", new IndexNotFoundException(QUERY_SET.getIndexName())));

        ActionListener<SearchResponse> listener = listener();
        indicesManager.searchAsCaller(new SearchSourceBuilder(), QUERY_SET, listener);

        ArgumentCaptor<SearchResponse> response = ArgumentCaptor.forClass(SearchResponse.class);
        verify(listener).onResponse(response.capture());
        assertEquals(0, response.getValue().getHits().getHits().length);
    }

    /** A missing index that the caller's query reads, such as a terms lookup target, is the caller's 404. */
    public void testAMissingLookupIndexIsNotFound() {
        answerSearch(client, null, new IndexNotFoundException("lookup-target"));
        assertEquals(RestStatus.NOT_FOUND, callerFailure().status());
    }

    /** A source without a query matches all documents and keeps its other settings. */
    public void testASourceWithoutAQuerySearchesAllDocuments() {
        answerSearch(client, mock(SearchResponse.class), null);

        indicesManager.searchAsCaller(new SearchSourceBuilder().size(5), QUERY_SET, listener());

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(client).search(request.capture(), any());
        assertEquals(QueryBuilders.matchAllQuery(), request.getValue().source().query());
        assertEquals(5, request.getValue().source().size());
    }

    /** A null source matches all documents. */
    public void testANullSourceSearchesAllDocuments() {
        answerSearch(client, mock(SearchResponse.class), null);

        indicesManager.searchAsCaller(null, QUERY_SET, listener());

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(client).search(request.capture(), any());
        assertEquals(QueryBuilders.matchAllQuery(), request.getValue().source().query());
    }

    /** A system index is refused through the listener, and nothing is searched. */
    public void testASystemIndexIsRefusedThroughTheListener() throws Exception {
        ActionListener<SearchResponse> listener = listener();
        try (MockLogAppender appender = MockLogAppender.createForLoggers(LogManager.getLogger(SearchRelevanceIndicesManager.class))) {
            appender.addExpectation(
                new MockLogAppender.SeenEventExpectation(
                    "wiring error",
                    SearchRelevanceIndicesManager.class.getName(),
                    Level.ERROR,
                    "System index [*] was passed to a search with the caller's permissions"
                )
            );
            indicesManager.searchAsCaller(new SearchSourceBuilder(), EXPERIMENT, listener);
            appender.assertAllExpectationsMatched();
        }

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, ((SearchRelevanceException) failure.getValue()).status());
        verify(client, never()).search(any(SearchRequest.class), any());
    }

    /** An exception the listener throws on the response is logged and dropped, and is not reported as a failure. */
    public void testAListenerExceptionAfterTheResponseIsDropped() {
        answerSearch(client, mock(SearchResponse.class), null);
        ActionListener<SearchResponse> listener = listener();
        doThrow(new IllegalStateException("listener failed")).when(listener).onResponse(any());

        indicesManager.searchAsCaller(new SearchSourceBuilder(), QUERY_SET, listener);

        verify(listener).onResponse(any());
        verify(listener, never()).onFailure(any());
    }

    /** When the plugin's own search is refused, that is a server fault, so it stays 500. */
    public void testThePluginSearchReportsARefusalAsAServerError() {
        answerSearch(pluginClient, null, new OpenSearchSecurityException("no permissions", RestStatus.FORBIDDEN));

        ActionListener<SearchResponse> listener = listener();
        indicesManager.listDocsBySearchRequest(new SearchSourceBuilder(), QUERY_SET, listener);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, ((SearchRelevanceException) failure.getValue()).status());
        verify(client, never()).search(any(SearchRequest.class), any());
    }

    /** A refused source on a system index fails with 400, and no index is created or searched. */
    public void testASystemIndexSearchRefusesATermsLookupWithoutSearching() {
        ActionListener<SearchResponse> listener = listener();

        indicesManager.searchSystemIndexForCaller(
            new SearchSourceBuilder().query(termsLookupQuery()),
            EXPERIMENT,
            "The experiment search",
            listener
        );

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals(RestStatus.BAD_REQUEST, ((SearchRelevanceException) failure.getValue()).status());
        assertTrue(
            failure.getValue().getMessage(),
            failure.getValue().getMessage().startsWith("The experiment search does not support terms query with a lookup; ")
        );
        verifyNoInteractions(client, pluginClient);
    }

    /** A system index search sends a new source with only the accepted parts, including a timeout of -1 that is not written. */
    public void testASystemIndexSearchSendsACopyOfTheAcceptedParts() {
        experimentIndexIsCurrent();
        answerSearch(pluginClient, mock(SearchResponse.class), null);
        SearchSourceBuilder source = new SearchSourceBuilder().query(QueryBuilders.termQuery("status", "COMPLETED"))
            .from(10)
            .size(5)
            .sort(SortBuilders.fieldSort("timestamp").order(SortOrder.DESC))
            .fetchSource(null, new String[] { "results" })
            .trackTotalHitsUpTo(1000)
            .timeout(TimeValue.MINUS_ONE);
        SearchSourceBuilder expected = new SearchSourceBuilder().query(QueryBuilders.termQuery("status", "COMPLETED"))
            .from(10)
            .size(5)
            .sort(SortBuilders.fieldSort("timestamp").order(SortOrder.DESC))
            .fetchSource(null, new String[] { "results" })
            .trackTotalHitsUpTo(1000)
            .timeout(TimeValue.MINUS_ONE);

        indicesManager.searchSystemIndexForCaller(source, EXPERIMENT, "The experiment search", listener());

        SearchSourceBuilder searched = pluginSearchSource();
        assertNotSame(source, searched);
        assertEquals(expected, searched);
        verifyNoInteractions(client);
    }

    /** A system index search without a source matches all documents. */
    public void testASystemIndexSearchWithoutASourceMatchesAll() {
        experimentIndexIsCurrent();
        answerSearch(pluginClient, mock(SearchResponse.class), null);

        indicesManager.searchSystemIndexForCaller(null, EXPERIMENT, "The experiment search", listener());

        assertEquals(new SearchSourceBuilder().query(QueryBuilders.matchAllQuery()), pluginSearchSource());
    }

    private SearchSourceBuilder pluginSearchSource() {
        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(pluginClient).search(request.capture(), any());
        assertArrayEquals(new String[] { EXPERIMENT.getIndexName() }, request.getValue().indices());
        return request.getValue().source();
    }

    private void experimentIndexIsCurrent() {
        markIndexCurrent(metadata, EXPERIMENT);
    }

    /** A listener that throws on a response from the protected experiment index is notified once and nothing is rethrown. */
    public void testAListenerThatThrowsOnTheProtectedIndexIsNotifiedOnce() {
        experimentIndexIsCurrent();
        answerSearch(pluginClient, mock(SearchResponse.class), null);
        ActionListener<SearchResponse> listener = listener();
        doThrow(new IllegalStateException("listener failed")).when(listener).onResponse(any());

        indicesManager.listDocsBySearchRequest(new SearchSourceBuilder(), EXPERIMENT, listener);

        verify(listener).onResponse(any());
        verify(listener, never()).onFailure(any());
    }

    /** A listener that throws on a refusal of the checked search is notified once and nothing is rethrown. */
    public void testAListenerThatThrowsOnARefusalIsNotifiedOnce() {
        ActionListener<SearchResponse> listener = listener();
        doThrow(new IllegalStateException("listener failed")).when(listener).onFailure(any());

        indicesManager.searchSystemIndexForCaller(
            new SearchSourceBuilder().query(termsLookupQuery()),
            EXPERIMENT,
            "The experiment search",
            listener
        );

        verify(listener, times(1)).onFailure(any());
    }

    /** The checked search refuses an index that the check is not reviewed for with 500, and searches nothing. */
    public void testTheCheckedSearchRefusesAnotherIndex() {
        ActionListener<SearchResponse> listener = listener();

        indicesManager.searchSystemIndexForCaller(new SearchSourceBuilder(), QUERY_SET, "The experiment search", listener);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, ((SearchRelevanceException) failure.getValue()).status());
        verifyNoInteractions(client, pluginClient);
    }

    /** The scheduled job index goes through the same check. */
    public void testTheCheckedSearchRefusesATermsLookupOnTheScheduledJobIndex() {
        ActionListener<SearchResponse> listener = listener();

        indicesManager.searchSystemIndexForCaller(
            new SearchSourceBuilder().query(termsLookupQuery()),
            SCHEDULED_JOBS,
            "The scheduled experiment list",
            listener
        );

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals(RestStatus.BAD_REQUEST, ((SearchRelevanceException) failure.getValue()).status());
        assertEquals("The scheduled experiment list" + TERMS_LOOKUP_REFUSAL, failure.getValue().getMessage());
        verifyNoInteractions(client, pluginClient);
    }

    private SearchRelevanceException callerFailure() {
        ActionListener<SearchResponse> listener = listener();
        indicesManager.searchAsCaller(new SearchSourceBuilder(), QUERY_SET, listener);
        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        return (SearchRelevanceException) failure.getValue();
    }

    @SuppressWarnings("unchecked")
    private static ActionListener<SearchResponse> listener() {
        return mock(ActionListener.class);
    }
}
