/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.dao;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.Map;

import org.junit.Before;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.update.UpdateResponse;
import org.opensearch.common.unit.TimeValue;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.index.query.TermsQueryBuilder;
import org.opensearch.indices.TermsLookup;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.search.sort.SortBuilders;
import org.opensearch.search.sort.SortOrder;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.searchrelevance.indices.SearchFailureStatus;
import org.opensearch.searchrelevance.indices.SearchRelevanceIndices;
import org.opensearch.searchrelevance.indices.SearchRelevanceIndicesManager;
import org.opensearch.test.OpenSearchTestCase;

public class ExperimentDaoTests extends OpenSearchTestCase {

    @Mock
    private SearchRelevanceIndicesManager searchRelevanceIndicesManager;

    private ExperimentDao experimentDao;

    @Before
    public void setup() {
        MockitoAnnotations.openMocks(this);
        experimentDao = new ExperimentDao(searchRelevanceIndicesManager);
    }

    public void testPatchExperiment_WithNameAndDescription() {
        String experimentId = "test-experiment-id";
        String name = "Test Name";
        String description = "Test Description";

        UpdateResponse mockResponse = mock(UpdateResponse.class);
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(3);
            listener.onResponse(mockResponse);
            return null;
        }).when(searchRelevanceIndicesManager)
            .patchDoc(eq(experimentId), any(Map.class), eq(SearchRelevanceIndices.EXPERIMENT), any(ActionListener.class));

        @SuppressWarnings("unchecked")
        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        experimentDao.patchExperiment(experimentId, name, description, listener);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> updatesCaptor = ArgumentCaptor.forClass(Map.class);
        verify(searchRelevanceIndicesManager).patchDoc(
            eq(experimentId),
            updatesCaptor.capture(),
            eq(SearchRelevanceIndices.EXPERIMENT),
            any(ActionListener.class)
        );

        Map<String, Object> capturedUpdates = updatesCaptor.getValue();
        assertEquals(2, capturedUpdates.size());
        assertEquals(name, capturedUpdates.get("name"));
        assertEquals(description, capturedUpdates.get("description"));

        verify(listener).onResponse(mockResponse);
    }

    public void testPatchExperiment_WithNameOnly() {
        String experimentId = "test-experiment-id";
        String name = "Test Name";

        UpdateResponse mockResponse = mock(UpdateResponse.class);
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(3);
            listener.onResponse(mockResponse);
            return null;
        }).when(searchRelevanceIndicesManager)
            .patchDoc(eq(experimentId), any(Map.class), eq(SearchRelevanceIndices.EXPERIMENT), any(ActionListener.class));

        @SuppressWarnings("unchecked")
        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        experimentDao.patchExperiment(experimentId, name, null, listener);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> updatesCaptor = ArgumentCaptor.forClass(Map.class);
        verify(searchRelevanceIndicesManager).patchDoc(
            eq(experimentId),
            updatesCaptor.capture(),
            eq(SearchRelevanceIndices.EXPERIMENT),
            any(ActionListener.class)
        );

        Map<String, Object> capturedUpdates = updatesCaptor.getValue();
        assertEquals(1, capturedUpdates.size());
        assertEquals(name, capturedUpdates.get("name"));
        assertNull(capturedUpdates.get("description"));
    }

    public void testPatchExperiment_WithDescriptionOnly() {
        String experimentId = "test-experiment-id";
        String description = "Test Description";

        UpdateResponse mockResponse = mock(UpdateResponse.class);
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(3);
            listener.onResponse(mockResponse);
            return null;
        }).when(searchRelevanceIndicesManager)
            .patchDoc(eq(experimentId), any(Map.class), eq(SearchRelevanceIndices.EXPERIMENT), any(ActionListener.class));

        @SuppressWarnings("unchecked")
        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        experimentDao.patchExperiment(experimentId, null, description, listener);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> updatesCaptor = ArgumentCaptor.forClass(Map.class);
        verify(searchRelevanceIndicesManager).patchDoc(
            eq(experimentId),
            updatesCaptor.capture(),
            eq(SearchRelevanceIndices.EXPERIMENT),
            any(ActionListener.class)
        );

        Map<String, Object> capturedUpdates = updatesCaptor.getValue();
        assertEquals(1, capturedUpdates.size());
        assertNull(capturedUpdates.get("name"));
        assertEquals(description, capturedUpdates.get("description"));
    }

    public void testPatchExperiment_Failure() {
        String experimentId = "test-experiment-id";
        String name = "Test Name";

        Exception expectedException = new RuntimeException("Update failed");
        doAnswer(invocation -> {
            ActionListener<UpdateResponse> listener = invocation.getArgument(3);
            listener.onFailure(expectedException);
            return null;
        }).when(searchRelevanceIndicesManager)
            .patchDoc(eq(experimentId), any(Map.class), eq(SearchRelevanceIndices.EXPERIMENT), any(ActionListener.class));

        @SuppressWarnings("unchecked")
        ActionListener<UpdateResponse> listener = mock(ActionListener.class);
        experimentDao.patchExperiment(experimentId, name, null, listener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exceptionCaptor.capture());
        assertSame(expectedException, exceptionCaptor.getValue());
    }

    @SuppressWarnings("unchecked")
    private SearchSourceBuilder searchedSource() {
        ArgumentCaptor<SearchSourceBuilder> captor = ArgumentCaptor.forClass(SearchSourceBuilder.class);
        verify(searchRelevanceIndicesManager).listDocsBySearchRequest(
            captor.capture(),
            eq(SearchRelevanceIndices.EXPERIMENT),
            eq(SearchFailureStatus.CHECKED_CALLER_SEARCH),
            any(ActionListener.class)
        );
        return captor.getValue();
    }

    /** A terms lookup fails with 400 and the index manager is not called. */
    public void testSearchExperiment_withATermsLookup_failsWithoutSearching() {
        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        SearchSourceBuilder source = new SearchSourceBuilder().query(new TermsQueryBuilder("name", new TermsLookup("other", "1", "vals")));

        experimentDao.searchExperiment(source, listener);

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(captor.capture());
        assertEquals(RestStatus.BAD_REQUEST, ((SearchRelevanceException) captor.getValue()).status());
        assertTrue(
            captor.getValue().getMessage(),
            captor.getValue()
                .getMessage()
                .startsWith("The experiment search does not support terms query with a lookup; use only these query types: ")
        );
        verifyNoInteractions(searchRelevanceIndicesManager);
    }

    /** The searched source is a new source with the accepted parts, including a timeout of -1 that is not written. */
    @SuppressWarnings("unchecked")
    public void testSearchExperiment_searchesACopyWithTheAcceptedParts() {
        SearchSourceBuilder source = new SearchSourceBuilder().query(QueryBuilders.termQuery("status", "COMPLETED"))
            .from(10)
            .size(5)
            .sort(SortBuilders.fieldSort("timestamp").order(SortOrder.DESC))
            .fetchSource(null, new String[] { "results" })
            .trackTotalHitsUpTo(1000)
            .timeout(TimeValue.MINUS_ONE);
        assertFalse("toXContent does not write a timeout of -1", source.toString().contains("timeout"));

        experimentDao.searchExperiment(source, mock(ActionListener.class));

        SearchSourceBuilder searched = searchedSource();
        assertNotSame(source, searched);
        assertEquals(source.toString(), searched.toString());
        assertEquals(TimeValue.MINUS_ONE, searched.timeout());
    }

    /** No source searches all experiments. */
    @SuppressWarnings("unchecked")
    public void testSearchExperiment_withoutASource_matchesAll() {
        experimentDao.searchExperiment(null, mock(ActionListener.class));

        assertEquals(QueryBuilders.matchAllQuery(), searchedSource().query());
    }
}
