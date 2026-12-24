/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.model;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.opensearch.core.xcontent.ToXContentObject;
import org.opensearch.core.xcontent.XContentBuilder;

/**
 * EvaluationResult is a system index object that store single searchConfiguration and queryText results.
 */
public class EvaluationResult implements ToXContentObject {
    public static final String ID = "id";
    public static final String TIMESTAMP = "timestamp";
    public static final String SEARCH_CONFIGURATION_ID = "searchConfigurationId";
    public static final String SEARCH_TEXT = "searchText";
    public static final String JUDGMENT_IDS = "judgmentIds";
    public static final String DOCUMENT_IDS = "documentIds";
    public static final String METRICS = "metrics";
    public static final String EXPERIMENT_ID = "experimentId";
    public static final String EXPERIMENT_VARIANT_ID = "experimentVariantId";
    public static final String EXPERIMENT_VARIANT_PARAMETERS = "experimentVariantParameters";
    public static final String SCHEDULED_RUN_ID = "scheduledRunId";
    /**
     * OpenSearch cluster query time in milliseconds ({@code SearchResponse.getTook()}).
     * This is not plugin queue time, judgment scoring, or Dashboards round-trip.
     */
    public static final String TOOK = "took";
    /**
     * Number of documents OpenSearch matched for the query ({@code SearchResponse.getHits().getTotalHits()}),
     * not only those returned. 0 marks a zero-search-result (ZSR) query, whose metrics are all 0
     * because there was nothing to score, rather than because the results were judged irrelevant.
     */
    public static final String TOTAL_HITS = "totalHits";

    /**
     * Identifier of the system index
     */
    private final String id;
    private final String timestamp;
    private final String searchConfigurationId;
    private final String searchText;
    private final List<String> judgmentIds;
    private final List<String> documentIds;
    private final List<Map<String, Object>> metrics;
    private final String experimentId;
    private final String experimentVariantId;
    private final String experimentVariantParameters;
    private final String scheduledRunId;
    /**
     * OpenSearch cluster query time in milliseconds ({@code SearchResponse.getTook()}),
     * not plugin queue time, judgment scoring, or Dashboards round-trip.
     * Null on documents written before this field existed, and on failed searches with no SearchResponse.
     */
    private final Long took;
    /**
     * Number of documents OpenSearch matched for the query; 0 for a zero-search-result query.
     * Exact up to OpenSearch's default tracking limit of 10,000, a lower bound beyond it.
     * Null on documents written before this field existed, and when the search configuration
     * turns off hit tracking.
     */
    private final Long totalHits;

    public EvaluationResult(
        String id,
        String timestamp,
        String searchConfigurationId,
        String searchText,
        List<String> judgmentIds,
        List<String> documentIds,
        List<Map<String, Object>> metrics,
        String experimentId,
        String experimentVariantId,
        String experimentVariantParameters,
        String scheduledRunId,
        Long took,
        Long totalHits
    ) {
        this.id = id;
        this.timestamp = timestamp;
        this.searchConfigurationId = searchConfigurationId;
        this.searchText = searchText;
        this.judgmentIds = judgmentIds;
        this.documentIds = documentIds;
        this.metrics = metrics;
        this.experimentId = experimentId;
        this.experimentVariantId = experimentVariantId;
        this.experimentVariantParameters = experimentVariantParameters;
        this.scheduledRunId = scheduledRunId;
        this.took = took;
        this.totalHits = totalHits;
    }

    public EvaluationResult(
        String id,
        String timestamp,
        String searchConfigurationId,
        String searchText,
        List<String> judgmentIds,
        List<String> documentIds,
        List<Map<String, Object>> metrics,
        String experimentId,
        String experimentVariantId,
        String experimentVariantParameters,
        String scheduledRunId,
        Long took
    ) {
        this(
            id,
            timestamp,
            searchConfigurationId,
            searchText,
            judgmentIds,
            documentIds,
            metrics,
            experimentId,
            experimentVariantId,
            experimentVariantParameters,
            scheduledRunId,
            took,
            null
        );
    }

    public EvaluationResult(
        String id,
        String timestamp,
        String searchConfigurationId,
        String searchText,
        List<String> judgmentIds,
        List<String> documentIds,
        List<Map<String, Object>> metrics,
        String experimentId,
        String experimentVariantId,
        String experimentVariantParameters,
        String scheduledRunId
    ) {
        this(
            id,
            timestamp,
            searchConfigurationId,
            searchText,
            judgmentIds,
            documentIds,
            metrics,
            experimentId,
            experimentVariantId,
            experimentVariantParameters,
            scheduledRunId,
            null
        );
    }

    public EvaluationResult(
        String id,
        String timestamp,
        String searchConfigurationId,
        String searchText,
        List<String> judgmentIds,
        List<String> documentIds,
        List<Map<String, Object>> metrics,
        String experimentId,
        String experimentVariantId,
        String experimentVariantParameters
    ) {
        this(
            id,
            timestamp,
            searchConfigurationId,
            searchText,
            judgmentIds,
            documentIds,
            metrics,
            experimentId,
            experimentVariantId,
            experimentVariantParameters,
            null
        );
    }

    public EvaluationResult(
        String id,
        String timestamp,
        String searchConfigurationId,
        String searchText,
        List<String> judgmentIds,
        List<String> documentIds,
        List<Map<String, Object>> metrics
    ) {
        this(id, timestamp, searchConfigurationId, searchText, judgmentIds, documentIds, metrics, null, null, null);
    }

    public EvaluationResult(
        String id,
        String timestamp,
        String searchConfigurationId,
        String searchText,
        List<String> judgmentIds,
        List<String> documentIds,
        List<Map<String, Object>> metrics,
        String scheduledRunId
    ) {
        this(id, timestamp, searchConfigurationId, searchText, judgmentIds, documentIds, metrics, null, null, null, scheduledRunId);
    }

    @Override
    public XContentBuilder toXContent(XContentBuilder builder, Params params) throws IOException {
        XContentBuilder xContentBuilder = builder.startObject();
        xContentBuilder.field(ID, this.id.trim());
        xContentBuilder.field(TIMESTAMP, this.timestamp.trim());
        xContentBuilder.field(SEARCH_CONFIGURATION_ID, this.searchConfigurationId.trim());
        xContentBuilder.field(SEARCH_TEXT, this.searchText.trim());
        xContentBuilder.field(JUDGMENT_IDS, this.judgmentIds == null ? new ArrayList<>() : this.judgmentIds);
        xContentBuilder.field(DOCUMENT_IDS, this.documentIds == null ? new ArrayList<>() : this.documentIds);
        xContentBuilder.field(METRICS, this.metrics);
        if (this.experimentId != null) {
            xContentBuilder.field(EXPERIMENT_ID, this.experimentId);
        }
        if (this.experimentVariantId != null) {
            xContentBuilder.field(EXPERIMENT_VARIANT_ID, this.experimentVariantId);
        }
        if (this.experimentVariantParameters != null) {
            xContentBuilder.field(EXPERIMENT_VARIANT_PARAMETERS, this.experimentVariantParameters);
        }
        if (this.scheduledRunId != null) {
            xContentBuilder.field(SCHEDULED_RUN_ID, this.scheduledRunId);
        }
        if (this.took != null) {
            xContentBuilder.field(TOOK, this.took);
        }
        if (this.totalHits != null) {
            xContentBuilder.field(TOTAL_HITS, this.totalHits);
        }
        return xContentBuilder.endObject();
    }

    public String id() {
        return id;
    }

    public String timestamp() {
        return timestamp;
    }

    public String searchConfigurationId() {
        return searchConfigurationId;
    }

    public String searchText() {
        return searchText;
    }

    public List<String> judgmentIds() {
        return judgmentIds;
    }

    public List<String> documentIds() {
        return documentIds;
    }

    public List<Map<String, Object>> metrics() {
        return metrics;
    }

    public String experimentId() {
        return experimentId;
    }

    public String experimentVariantId() {
        return experimentVariantId;
    }

    public String experimentVariantParameters() {
        return experimentVariantParameters;
    }

    public String scheduledRunId() {
        return scheduledRunId;
    }

    public Long took() {
        return took;
    }

    public Long totalHits() {
        return totalHits;
    }
}
