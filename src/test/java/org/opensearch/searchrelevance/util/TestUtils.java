/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.util;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.cluster.ClusterState;
import org.opensearch.cluster.metadata.IndexMetadata;
import org.opensearch.cluster.metadata.MappingMetadata;
import org.opensearch.cluster.metadata.Metadata;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.xcontent.XContentHelper;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.index.query.TermsQueryBuilder;
import org.opensearch.indices.TermsLookup;
import org.opensearch.searchrelevance.indices.SearchRelevanceIndices;
import org.opensearch.searchrelevance.indices.SearchRelevanceIndicesManager;
import org.opensearch.transport.client.Client;

public class TestUtils {
    /**
     * Convert an xContentBuilder to a map
     * @param xContentBuilder to produce map from
     * @return Map from xContentBuilder
     */
    public static Map<String, Object> xContentBuilderToMap(XContentBuilder xContentBuilder) {
        return XContentHelper.convertToMap(BytesReference.bytes(xContentBuilder), true, xContentBuilder.contentType()).v2();
    }

    /** The end of the refusal message for {@link #termsLookupQuery()}, after the name of the API. */
    public static final String TERMS_LOOKUP_REFUSAL = " does not support terms query with a lookup; use only these query types: bool, "
        + "constant_score, dis_max, exists, ids, match, match_all, match_none, match_phrase, match_phrase_prefix, multi_match, "
        + "prefix, query_string, range, simple_query_string, term, terms without a lookup, wildcard";

    /**
     * Builds a terms query that looks up its terms in another index.
     * @return a terms query on field name with a lookup of document 1 of index other
     */
    public static TermsQueryBuilder termsLookupQuery() {
        return new TermsQueryBuilder("name", new TermsLookup("other", "1", "vals"));
    }

    /**
     * Builds an indices manager on mocked clients and an empty cluster state.
     * @param client the caller's client
     * @param pluginClient the plugin's client
     * @return the manager
     */
    public static SearchRelevanceIndicesManager indicesManager(Client client, Client pluginClient) {
        return indicesManager(client, pluginClient, mock(Metadata.class));
    }

    /**
     * Builds an indices manager on mocked clients and the given cluster metadata.
     * @param client the caller's client
     * @param pluginClient the plugin's client
     * @param metadata the cluster metadata the manager reads
     * @return the manager
     */
    public static SearchRelevanceIndicesManager indicesManager(Client client, Client pluginClient, Metadata metadata) {
        ClusterService clusterService = mock(ClusterService.class);
        ClusterState clusterState = mock(ClusterState.class);
        when(clusterService.state()).thenReturn(clusterState);
        when(clusterState.metadata()).thenReturn(metadata);
        return new SearchRelevanceIndicesManager(clusterService, client, pluginClient);
    }

    /**
     * Makes an index exist with its current schema in mocked metadata, so a search runs without creating the index.
     * @param metadata the mocked cluster metadata
     * @param index the index
     */
    public static void markIndexCurrent(Metadata metadata, SearchRelevanceIndices index) {
        IndexMetadata indexMetadata = mock(IndexMetadata.class);
        MappingMetadata mapping = mock(MappingMetadata.class);
        when(metadata.hasIndex(index.getIndexName())).thenReturn(true);
        when(metadata.index(index.getIndexName())).thenReturn(indexMetadata);
        when(indexMetadata.mapping()).thenReturn(mapping);
        when(mapping.sourceAsMap()).thenReturn(
            Map.of("_meta", Map.of(SearchRelevanceIndices.META_SCHEMA_VERSION_KEY, index.getSchemaVersion()))
        );
    }

    /**
     * Makes a mocked client answer every search with a response or a failure.
     * @param target the mocked client
     * @param response the response, used when failure is null
     * @param failure the failure, or null
     */
    @SuppressWarnings("unchecked")
    public static void answerSearch(Client target, SearchResponse response, Exception failure) {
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
