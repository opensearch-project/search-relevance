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
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.opensearch.searchrelevance.indices.SearchRelevanceIndices.EXPERIMENT;
import static org.opensearch.searchrelevance.indices.SearchRelevanceIndices.JUDGMENT;
import static org.opensearch.searchrelevance.indices.SearchRelevanceIndices.QUERY_SET;
import static org.opensearch.searchrelevance.indices.SearchRelevanceIndices.SEARCH_CONFIGURATION;

import org.opensearch.action.search.SearchResponse;
import org.opensearch.core.action.ActionListener;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.searchrelevance.indices.SearchFailureStatus;
import org.opensearch.searchrelevance.indices.SearchRelevanceIndicesManager;
import org.opensearch.test.OpenSearchTestCase;

/** Tests that each caller search DAO method searches its own index with the caller's permissions. */
public class CallerSearchDaoTests extends OpenSearchTestCase {

    private final SearchRelevanceIndicesManager manager = mock(SearchRelevanceIndicesManager.class);
    private final SearchSourceBuilder source = new SearchSourceBuilder();
    @SuppressWarnings("unchecked")
    private final ActionListener<SearchResponse> listener = mock(ActionListener.class);

    /** The query set search uses the caller search on the query set index. */
    public void testTheQuerySetSearchRunsAsTheCaller() {
        new QuerySetDao(manager).searchQuerySetAsCaller(source, listener);
        verify(manager).searchAsCaller(same(source), eq(QUERY_SET), same(listener));
        verify(manager, never()).listDocsBySearchRequest(any(), any(), any());
    }

    /** The judgment search uses the caller search on the judgment index. */
    public void testTheJudgmentSearchRunsAsTheCaller() {
        new JudgmentDao(manager).searchJudgmentAsCaller(source, listener);
        verify(manager).searchAsCaller(same(source), eq(JUDGMENT), same(listener));
        verify(manager, never()).listDocsBySearchRequest(any(), any(), any());
    }

    /** The search configuration search uses the caller search on the search configuration index. */
    public void testTheSearchConfigurationSearchRunsAsTheCaller() {
        new SearchConfigurationDao(manager).searchSearchConfigurationAsCaller(source, listener);
        verify(manager).searchAsCaller(same(source), eq(SEARCH_CONFIGURATION), same(listener));
        verify(manager, never()).listDocsBySearchRequest(any(), any(), any());
    }

    /** The experiment search runs as the plugin, and keeps the status of an error in the caller's checked search. */
    public void testTheCheckedExperimentSearchKeepsTheCallersErrors() {
        new ExperimentDao(manager).searchExperimentWithCheckedSource(source, listener);
        verify(manager).listDocsBySearchRequest(
            same(source),
            eq(EXPERIMENT),
            eq(SearchFailureStatus.CHECKED_CALLER_SEARCH),
            same(listener)
        );
    }
}
