/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.judgments.clickmodel.coec;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import org.opensearch.action.search.SearchRequest;
import org.opensearch.core.action.ActionListener;
import org.opensearch.search.aggregations.AggregationBuilder;
import org.opensearch.search.aggregations.bucket.terms.TermsAggregationBuilder;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.searchrelevance.common.PluginConstants;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.transport.client.Client;

public class CoecClickModelTests extends OpenSearchTestCase {

    public void testCalculateCtrIncludesMaxRank() {
        Client client = mock(Client.class);
        CoecClickModel model = new CoecClickModel(client, new CoecClickModelParameters(2, PluginConstants.UBI_EVENTS_INDEX));
        Map<Integer, Long> clicks = Map.of(2, 2L);
        Map<Integer, Long> impressions = Map.of(2, 4L);
        List<Map<Integer, Double>> results = new ArrayList<>();

        model.calculateCTR(clicks, impressions, ActionListener.wrap(results::add, e -> fail("Unexpected failure: " + e.getMessage())));

        assertEquals(1, results.size());
        assertEquals(0.5, results.get(0).get(2), 0.0001);
    }

    public void testRankAggregationRequestsMaxRankBucket() {
        Client client = mock(Client.class);
        AtomicReference<SearchRequest> capturedRequest = new AtomicReference<>();
        doAnswer(invocation -> {
            capturedRequest.set(invocation.getArgument(0));
            ActionListener<?> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("stop after capturing the request"));
            return null;
        }).when(client).search(any(SearchRequest.class), any(ActionListener.class));

        CoecClickModel model = new CoecClickModel(client, new CoecClickModelParameters(2, "", "", PluginConstants.UBI_EVENTS_INDEX));
        model.calculateJudgments(ActionListener.wrap(r -> fail("Should not succeed"), e -> {}));

        SearchSourceBuilder source = capturedRequest.get().source();
        AggregationBuilder actions = source.aggregations().getAggregatorFactories().iterator().next();
        TermsAggregationBuilder positions = (TermsAggregationBuilder) actions.getSubAggregations().iterator().next();
        assertEquals(3, positions.size());
    }
}
