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
import static org.mockito.Mockito.verify;

import org.junit.Before;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.searchrelevance.dao.ExperimentDao;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.transport.TransportService;

/** Tests that the experiment search API checks the caller's source before it searches. */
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

    private SearchExperimentTransportAction transportAction;

    @Before
    public void setup() {
        MockitoAnnotations.openMocks(this);
        transportAction = new SearchExperimentTransportAction(transportService, actionFilters, experimentDao);
    }

    /** An accepted source goes to the DAO and its response reaches the listener. */
    public void testDoExecute_withSourceBuilder_callsDaoAndResponds() {
        SearchSourceBuilder builder = new SearchSourceBuilder();
        SearchRequest request = new SearchRequest().source(builder);

        doAnswer(invocation -> {
            ActionListener<SearchResponse> l = invocation.getArgument(1);
            l.onResponse(searchResponse);
            return null;
        }).when(experimentDao).searchExperimentWithCheckedSource(eq(builder), any());

        transportAction.doExecute(null, request, listener);

        verify(experimentDao).searchExperimentWithCheckedSource(eq(builder), any());
        verify(listener).onResponse(searchResponse);
    }

    /** A request without a source sends an empty source to the DAO. */
    public void testDoExecute_withoutSourceBuilder_constructsDefault() {
        SearchRequest request = new SearchRequest(); // no source set

        doAnswer(invocation -> {
            ActionListener<SearchResponse> l = invocation.getArgument(1);
            l.onResponse(searchResponse);
            return null;
        }).when(experimentDao).searchExperimentWithCheckedSource(any(SearchSourceBuilder.class), any());

        transportAction.doExecute(null, request, listener);

        ArgumentCaptor<SearchSourceBuilder> captor = ArgumentCaptor.forClass(SearchSourceBuilder.class);
        verify(experimentDao).searchExperimentWithCheckedSource(captor.capture(), any());
        assertNotNull(captor.getValue());
        verify(listener).onResponse(searchResponse);
    }

    /** An exception thrown by the DAO is reported as 500. */
    public void testDoExecute_whenDaoThrows_returnsFailure() {
        SearchSourceBuilder builder = new SearchSourceBuilder();
        SearchRequest request = new SearchRequest().source(builder);

        doThrow(new RuntimeException("boom")).when(experimentDao).searchExperimentWithCheckedSource(eq(builder), any());

        transportAction.doExecute(null, request, listener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exceptionCaptor.capture());
        Exception exception = exceptionCaptor.getValue();
        assertTrue(exception instanceof SearchRelevanceException);
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, ((SearchRelevanceException) exception).status());
    }

    /** A synchronous error in the caller's search keeps its 400, because the source was checked first. */
    public void testDoExecute_whenDaoThrowsABadRequest_keepsTheStatus() {
        SearchSourceBuilder builder = new SearchSourceBuilder();
        doThrow(new IllegalArgumentException("bad")).when(experimentDao).searchExperimentWithCheckedSource(eq(builder), any());

        transportAction.doExecute(null, new SearchRequest().source(builder), listener);

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(captor.capture());
        assertEquals(RestStatus.BAD_REQUEST, ((SearchRelevanceException) captor.getValue()).status());
    }

    /** A terms lookup is refused with 400 and nothing is searched. */
    public void testDoExecute_withATermsLookup_refusesWithoutSearching() {
        SearchSourceBuilder builder = new SearchSourceBuilder().query(
            new org.opensearch.index.query.TermsQueryBuilder("name", new org.opensearch.indices.TermsLookup("other", "1", "vals"))
        );

        transportAction.doExecute(null, new SearchRequest().source(builder), listener);

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(captor.capture());
        assertTrue(captor.getValue() instanceof SearchRelevanceException);
        assertEquals(RestStatus.BAD_REQUEST, ((SearchRelevanceException) captor.getValue()).status());
        assertTrue(captor.getValue().getMessage().contains("terms query with a lookup"));
        org.mockito.Mockito.verifyNoInteractions(experimentDao);
    }

    /** A refusal reaches the listener once, even when the listener throws. */
    public void testDoExecute_whenTheListenerThrowsOnARefusal_callsItOnce() {
        SearchSourceBuilder builder = new SearchSourceBuilder().postFilter(org.opensearch.index.query.QueryBuilders.matchAllQuery());
        doThrow(new IllegalStateException("listener failed")).when(listener).onFailure(any());

        expectThrows(IllegalStateException.class, () -> transportAction.doExecute(null, new SearchRequest().source(builder), listener));

        verify(listener, org.mockito.Mockito.times(1)).onFailure(any());
        org.mockito.Mockito.verifyNoInteractions(experimentDao);
    }
}
