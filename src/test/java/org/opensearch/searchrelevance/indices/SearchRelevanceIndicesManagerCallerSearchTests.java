/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.indices;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.opensearch.searchrelevance.indices.SearchRelevanceIndices.EXPERIMENT;
import static org.opensearch.searchrelevance.indices.SearchRelevanceIndices.QUERY_SET;

import org.mockito.ArgumentCaptor;
import org.opensearch.OpenSearchSecurityException;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.cluster.ClusterState;
import org.opensearch.cluster.metadata.Metadata;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.index.IndexNotFoundException;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.transport.client.Client;

/** Tests that the search API runs a caller's search with the caller's own permissions. */
public class SearchRelevanceIndicesManagerCallerSearchTests extends OpenSearchTestCase {

    private Client client;
    private Client pluginClient;
    private SearchRelevanceIndicesManager indicesManager;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        ClusterService clusterService = mock(ClusterService.class);
        ClusterState clusterState = mock(ClusterState.class);
        Metadata metadata = mock(Metadata.class);
        when(clusterService.state()).thenReturn(clusterState);
        when(clusterState.metadata()).thenReturn(metadata);
        client = mock(Client.class);
        // The index is absent, so the manager first creates it as the plugin subject.
        pluginClient = mock(Client.class, org.mockito.Mockito.RETURNS_DEEP_STUBS);
        indicesManager = new SearchRelevanceIndicesManager(clusterService, client, pluginClient);
    }

    public void testTheSearchRunsOnTheCallersClient() {
        SearchResponse response = mock(SearchResponse.class);
        answerSearch(client, response, null);
        SearchSourceBuilder source = new SearchSourceBuilder().query(QueryBuilders.matchAllQuery());

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.searchAsCaller(source, QUERY_SET, listener);

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(client).search(request.capture(), any());
        assertArrayEquals(new String[] { QUERY_SET.getIndexName() }, request.getValue().indices());
        assertSame(source, request.getValue().source());
        verify(pluginClient, never()).search(any(SearchRequest.class), any());
        verify(listener).onResponse(response);
    }

    public void testARefusalReachesTheCallerAsForbidden() {
        answerSearch(client, null, new OpenSearchSecurityException("no permissions", RestStatus.FORBIDDEN));

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.searchAsCaller(new SearchSourceBuilder(), QUERY_SET, listener);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals(RestStatus.FORBIDDEN, ((SearchRelevanceException) failure.getValue()).status());
    }

    public void testAMissingIndexGivesAnEmptyResponse() {
        answerSearch(client, null, new IndexNotFoundException(QUERY_SET.getIndexName()));

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.searchAsCaller(new SearchSourceBuilder(), QUERY_SET, listener);

        ArgumentCaptor<SearchResponse> response = ArgumentCaptor.forClass(SearchResponse.class);
        verify(listener).onResponse(response.capture());
        assertEquals(0, response.getValue().getHits().getHits().length);
    }

    public void testAnUnexpectedFailureIsAServerError() {
        answerSearch(client, null, new RuntimeException("boom"));

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.searchAsCaller(new SearchSourceBuilder(), QUERY_SET, listener);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, ((SearchRelevanceException) failure.getValue()).status());
    }

    public void testANullSourceSearchesAllDocuments() {
        answerSearch(client, mock(SearchResponse.class), null);

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.searchAsCaller(null, QUERY_SET, listener);

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(client).search(request.capture(), any());
        assertEquals(QueryBuilders.matchAllQuery(), request.getValue().source().query());
    }

    public void testASystemIndexCannotBeSearchedAsTheCaller() {
        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        expectThrows(IllegalArgumentException.class, () -> indicesManager.searchAsCaller(new SearchSourceBuilder(), EXPERIMENT, listener));
        verify(client, never()).search(any(SearchRequest.class), any());
    }

    @SuppressWarnings("unchecked")
    private static void answerSearch(Client target, SearchResponse response, Exception failure) {
        doAnswer(invocation -> {
            ActionListener<SearchResponse> l = invocation.getArgument(1);
            if (failure != null) {
                l.onFailure(failure);
            } else {
                l.onResponse(response);
            }
            return null;
        }).when(target).search(any(SearchRequest.class), any(ActionListener.class));
    }
}
