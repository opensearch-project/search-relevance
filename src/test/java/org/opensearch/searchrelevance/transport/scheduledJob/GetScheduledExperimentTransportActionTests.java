/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.transport.scheduledJob;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.opensearch.searchrelevance.util.TestUtils.TERMS_LOOKUP_REFUSAL;
import static org.opensearch.searchrelevance.util.TestUtils.answerSearch;
import static org.opensearch.searchrelevance.util.TestUtils.indicesManager;
import static org.opensearch.searchrelevance.util.TestUtils.markIndexCurrent;
import static org.opensearch.searchrelevance.util.TestUtils.termsLookupQuery;

import org.junit.Before;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.cluster.metadata.Metadata;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.search.sort.SortOrder;
import org.opensearch.searchrelevance.dao.ScheduledJobsDao;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.searchrelevance.indices.SearchRelevanceIndices;
import org.opensearch.searchrelevance.transport.OpenSearchDocRequest;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

/** Tests that the scheduled experiment list request goes through the experiment search check. */
public class GetScheduledExperimentTransportActionTests extends OpenSearchTestCase {

    @Mock
    private ClusterService clusterService;
    @Mock
    private TransportService transportService;
    @Mock
    private ActionFilters actionFilters;
    @Mock
    private Client client;
    @Mock
    private Client pluginClient;
    @Mock
    private ActionListener<SearchResponse> listener;
    @Mock
    private Metadata metadata;

    private GetScheduledExperimentTransportAction transportAction;

    @Before
    public void setup() {
        MockitoAnnotations.openMocks(this);
        transportAction = new GetScheduledExperimentTransportAction(
            clusterService,
            transportService,
            actionFilters,
            new ScheduledJobsDao(indicesManager(client, pluginClient, metadata))
        );
    }

    /** A list request with a terms lookup fails with 400 and nothing is searched. */
    public void testAListRequestWithATermsLookupIsRefusedWithoutSearching() {
        OpenSearchDocRequest request = new OpenSearchDocRequest(new SearchSourceBuilder().query(termsLookupQuery()));

        transportAction.doExecute(null, request, listener);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals(RestStatus.BAD_REQUEST, ((SearchRelevanceException) failure.getValue()).status());
        assertEquals("The scheduled experiment list" + TERMS_LOOKUP_REFUSAL, failure.getValue().getMessage());
        verifyNoInteractions(client, pluginClient);
    }

    /** A listener that throws on a refusal of a list request is notified once. */
    public void testAListenerThatThrowsOnARefusalIsNotifiedOnce() {
        doThrow(new IllegalStateException("listener failed")).when(listener).onFailure(any());
        OpenSearchDocRequest request = new OpenSearchDocRequest(new SearchSourceBuilder().query(termsLookupQuery()));

        transportAction.doExecute(null, request, listener);

        verify(listener, times(1)).onFailure(any());
        verifyNoInteractions(client, pluginClient);
    }

    /** The sources that the REST list handler builds pass the check and are searched as built. */
    public void testTheRestListSourcesAreSearched() {
        markIndexCurrent(metadata, SearchRelevanceIndices.SCHEDULED_JOBS);
        SearchResponse response = mock(SearchResponse.class);
        answerSearch(pluginClient, response, null);
        SearchSourceBuilder[] sources = {
            new SearchSourceBuilder().query(QueryBuilders.matchAllQuery()).size(5).sort("timestamp", SortOrder.DESC),
            new SearchSourceBuilder().query(QueryBuilders.matchAllQuery()).size(5).sort("_score", SortOrder.DESC) };

        for (SearchSourceBuilder source : sources) {
            transportAction.doExecute(null, new OpenSearchDocRequest(source), listener);
        }

        ArgumentCaptor<SearchRequest> searched = ArgumentCaptor.forClass(SearchRequest.class);
        verify(pluginClient, times(2)).search(searched.capture(), any());
        assertEquals(sources[0], searched.getAllValues().get(0).source());
        assertEquals(sources[1], searched.getAllValues().get(1).source());
        verify(listener, times(2)).onResponse(response);
        verify(listener, never()).onFailure(any());
    }
}
