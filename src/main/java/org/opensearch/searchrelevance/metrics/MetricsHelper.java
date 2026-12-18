/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.metrics;

import static org.opensearch.searchrelevance.common.MetricsConstants.METRICS_PAIRWISE_COMPARISON_FIELD_NAME;
import static org.opensearch.searchrelevance.common.MetricsConstants.PAIRWISE_FIELD_NAME_A;
import static org.opensearch.searchrelevance.common.MetricsConstants.PAIRWISE_FIELD_NAME_B;
import static org.opensearch.searchrelevance.common.MetricsConstants.PAIRWISE_FIELD_NAME_DOC_IDS;
import static org.opensearch.searchrelevance.common.MetricsConstants.PAIRWISE_FIELD_NAME_SEARCH_CONFIGURATION_ID;
import static org.opensearch.searchrelevance.common.MetricsConstants.PAIRWISE_FIELD_NAME_SNAPSHOTS;
import static org.opensearch.searchrelevance.common.MetricsConstants.PAIRWISE_FIELD_NAME_TOOK;
import static org.opensearch.searchrelevance.metrics.PairwiseComparisonMetrics.calculatePairwiseMetrics;
import static org.opensearch.searchrelevance.model.builder.SearchRequestBuilder.buildSearchRequest;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.common.inject.Inject;
import org.opensearch.core.action.ActionListener;
import org.opensearch.search.SearchHit;
import org.opensearch.searchrelevance.model.QuerySetEntry;
import org.opensearch.searchrelevance.model.SearchConfigurationDetails;
import org.opensearch.searchrelevance.utils.SearchTook;
import org.opensearch.transport.client.Client;

import lombok.extern.log4j.Log4j2;
import reactor.util.annotation.NonNull;

@Log4j2
/**
 * Manager for other local index operations.
 */
public class MetricsHelper {
    private final Client client;

    @Inject
    public MetricsHelper(@NonNull Client client) {
        this.client = client;
    }

    /**
     * Create a pairwise comparison metrics in experiment results
     * Pairwise comparison will not read any judgment but directly comparing two docIds
     * Pairwise comparison will not create evaluation results
     */
    public void processPairwiseMetrics(
        QuerySetEntry queryEntry,
        Map<String, SearchConfigurationDetails> searchConfigurations,
        int size,
        ActionListener<Map<String, Object>> listener
    ) {
        Map<String, PairwiseConfigSnapshot> searchConfigToSnapshot = Collections.synchronizedMap(new HashMap<>());
        AtomicBoolean hasFailure = new AtomicBoolean(false);
        AtomicInteger pendingSearches = new AtomicInteger(searchConfigurations.size());

        for (Map.Entry<String, SearchConfigurationDetails> entry : searchConfigurations.entrySet()) {
            String searchConfigId = entry.getKey();
            SearchConfigurationDetails configDetails = entry.getValue();

            SearchRequest searchRequest = buildSearchRequest(
                configDetails.getIndex(),
                configDetails.getQuery(),
                queryEntry,
                configDetails.getPipeline(),
                size
            );

            client.search(searchRequest, new ActionListener<SearchResponse>() {
                @Override
                public void onResponse(SearchResponse response) {
                    if (hasFailure.get()) return;

                    try {
                        List<String> docIds = Arrays.stream(response.getHits().getHits())
                            .map(SearchHit::getId)
                            .distinct()
                            .collect(Collectors.toList());

                        searchConfigToSnapshot.put(searchConfigId, new PairwiseConfigSnapshot(docIds, SearchTook.from(response)));
                        if (pendingSearches.decrementAndGet() == 0) {
                            createPairwiseResults(searchConfigToSnapshot, listener);
                        }
                    } catch (Exception e) {
                        handleFailure(e, hasFailure, listener);
                    }
                }

                @Override
                public void onFailure(Exception e) {
                    handleFailure(e, hasFailure, listener);
                }
            });
        }
    }

    private void createPairwiseResults(
        Map<String, PairwiseConfigSnapshot> searchConfigToSnapshot,
        ActionListener<Map<String, Object>> listener
    ) {
        try {
            Map<String, Object> results = new HashMap<>();

            if (searchConfigToSnapshot == null || searchConfigToSnapshot.isEmpty()) {
                results.put(METRICS_PAIRWISE_COMPARISON_FIELD_NAME, Collections.emptyMap());
                listener.onResponse(results);
                return;
            }
            // Add doc IDs and cluster latency for each search configuration
            List<Map<String, Object>> snapShots = new ArrayList<>();
            searchConfigToSnapshot.forEach((configId, configSnapshot) -> {
                Map<String, Object> snapshot = new HashMap<>();
                snapshot.put(PAIRWISE_FIELD_NAME_SEARCH_CONFIGURATION_ID, configId);
                List<String> docIds = configSnapshot != null ? configSnapshot.docIds : null;
                snapshot.put(PAIRWISE_FIELD_NAME_DOC_IDS, docIds != null ? docIds : Collections.emptyList());
                if (configSnapshot != null && configSnapshot.took != null) {
                    snapshot.put(PAIRWISE_FIELD_NAME_TOOK, configSnapshot.took);
                }
                snapShots.add(snapshot);
            });
            results.put(PAIRWISE_FIELD_NAME_SNAPSHOTS, snapShots);

            // Prepare input for pairwise calculation
            Map<String, List<String>> pairwiseInput = new HashMap<>();
            List<String> configIds = new ArrayList<>(searchConfigToSnapshot.keySet());

            if (configIds.size() >= 2) {
                pairwiseInput.put(PAIRWISE_FIELD_NAME_A, docIdsOf(searchConfigToSnapshot.get(configIds.get(0))));
                pairwiseInput.put(PAIRWISE_FIELD_NAME_B, docIdsOf(searchConfigToSnapshot.get(configIds.get(1))));
            }

            // Calculate and add pairwise metrics
            results.put(METRICS_PAIRWISE_COMPARISON_FIELD_NAME, calculatePairwiseMetrics(pairwiseInput));

            listener.onResponse(results);
        } catch (Exception e) {
            listener.onFailure(e);
        }
    }

    private void handleFailure(Exception error, AtomicBoolean hasFailure, ActionListener<?> listener) {
        if (hasFailure.compareAndSet(false, true)) {
            listener.onFailure(error);
        }
    }

    private static List<String> docIdsOf(PairwiseConfigSnapshot snapshot) {
        if (snapshot == null || snapshot.docIds == null) {
            return Collections.emptyList();
        }
        return snapshot.docIds;
    }

    /**
     * Per-config search snapshot used while pairwise results are assembled.
     */
    private static final class PairwiseConfigSnapshot {
        private final List<String> docIds;
        private final Long took;

        private PairwiseConfigSnapshot(List<String> docIds, Long took) {
            this.docIds = docIds;
            this.took = took;
        }
    }
}
