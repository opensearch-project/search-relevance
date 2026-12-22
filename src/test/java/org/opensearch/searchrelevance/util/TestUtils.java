/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.util;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;

import org.opensearch.cluster.ClusterState;
import org.opensearch.cluster.metadata.Metadata;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.xcontent.XContentHelper;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.index.query.TermsQueryBuilder;
import org.opensearch.indices.TermsLookup;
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
        ClusterService clusterService = mock(ClusterService.class);
        ClusterState clusterState = mock(ClusterState.class);
        when(clusterService.state()).thenReturn(clusterState);
        when(clusterState.metadata()).thenReturn(mock(Metadata.class));
        return new SearchRelevanceIndicesManager(clusterService, client, pluginClient);
    }
}
