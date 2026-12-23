/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.transport.experiment;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.opensearch.searchrelevance.util.TestUtils.TERMS_LOOKUP_REFUSAL;
import static org.opensearch.searchrelevance.util.TestUtils.indicesManager;
import static org.opensearch.searchrelevance.util.TestUtils.termsLookupQuery;

import org.junit.Before;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.searchrelevance.dao.ExperimentDao;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

/** Tests that the experiment search API sends the caller's source to the DAO, which checks it before it searches. */
public class SearchExperimentTransportActionTests extends OpenSearchTestCase {

    @Mock
    private TransportService transportService;
    @Mock
    private ActionFilters actionFilters;
    @Mock
    private ExperimentDao experimentDao;
    @Mock
    private SearchResponse searchResponse;
    @Mock
    private ActionListener<SearchResponse> listener;
    @Mock
    private Client client;
    @Mock
    private Client pluginClient;

    private SearchExperimentTransportAction transportAction;

    @Before
    public void setup() {
        MockitoAnnotations.openMocks(this);
        transportAction = new SearchExperimentTransportAction(transportService, actionFilters, experimentDao);
    }

    /** The request's source goes to the DAO and its response reaches the listener. */
    public void testDoExecute_withSourceBuilder_callsDaoAndResponds() {
        SearchSourceBuilder builder = new SearchSourceBuilder();
        SearchRequest request = new SearchRequest().source(builder);

        doAnswer(invocation -> {
            ActionListener<SearchResponse> l = invocation.getArgument(1);
            l.onResponse(searchResponse);
            return null;
        }).when(experimentDao).searchExperiment(eq(builder), any());

        transportAction.doExecute(null, request, listener);

        verify(experimentDao).searchExperiment(eq(builder), any());
        verify(listener).onResponse(searchResponse);
    }

    /** An exception thrown by the DAO is reported as 500. */
    public void testDoExecute_whenDaoThrows_returnsFailure() {
        SearchSourceBuilder builder = new SearchSourceBuilder();
        SearchRequest request = new SearchRequest().source(builder);

        doThrow(new RuntimeException("boom")).when(experimentDao).searchExperiment(eq(builder), any());

        transportAction.doExecute(null, request, listener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exceptionCaptor.capture());
        Exception exception = exceptionCaptor.getValue();
        assertTrue(exception instanceof SearchRelevanceException);
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, ((SearchRelevanceException) exception).status());
    }

    /** A synchronous error in the caller's search keeps its 400, because the DAO checked the source first. */
    public void testDoExecute_whenDaoThrowsABadRequest_keepsTheStatus() {
        SearchSourceBuilder builder = new SearchSourceBuilder();
        doThrow(new IllegalArgumentException("bad")).when(experimentDao).searchExperiment(eq(builder), any());

        transportAction.doExecute(null, new SearchRequest().source(builder), listener);

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(captor.capture());
        assertEquals(RestStatus.BAD_REQUEST, ((SearchRelevanceException) captor.getValue()).status());
    }

    /** Through the real DAO and manager, a terms lookup is refused with 400 and nothing is searched. */
    public void testDoExecute_withATermsLookup_refusesWithoutSearching() {
        SearchSourceBuilder builder = new SearchSourceBuilder().query(termsLookupQuery());

        actionWithRealDao().doExecute(null, new SearchRequest().source(builder), listener);

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(captor.capture());
        assertTrue(captor.getValue() instanceof SearchRelevanceException);
        assertEquals(RestStatus.BAD_REQUEST, ((SearchRelevanceException) captor.getValue()).status());
        assertEquals("The experiment search" + TERMS_LOOKUP_REFUSAL, captor.getValue().getMessage());
        verifyNoInteractions(client, pluginClient);
    }

    /** A listener that throws on a refusal is notified once, and its exception is not rethrown. */
    public void testDoExecute_whenTheListenerThrowsOnARefusal_isNotifiedOnce() {
        SearchSourceBuilder builder = new SearchSourceBuilder().postFilter(QueryBuilders.matchAllQuery());
        doThrow(new IllegalStateException("listener failed")).when(listener).onFailure(any());

        actionWithRealDao().doExecute(null, new SearchRequest().source(builder), listener);

        verify(listener, times(1)).onFailure(any());
        verifyNoInteractions(client, pluginClient);
    }

    private SearchExperimentTransportAction actionWithRealDao() {
        return new SearchExperimentTransportAction(
            transportService,
            actionFilters,
            new ExperimentDao(indicesManager(client, pluginClient))
        );
    }
}
