/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.transport.experiment;

import java.util.Optional;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.action.support.HandledTransportAction;
import org.opensearch.common.inject.Inject;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.searchrelevance.dao.ExperimentDao;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.searchrelevance.indices.SearchFailureStatus;
import org.opensearch.searchrelevance.utils.ExperimentSearchCheck;
import org.opensearch.tasks.Task;
import org.opensearch.transport.TransportService;

/**
 * Transport action for searching experiments.
 */
public class SearchExperimentTransportAction extends HandledTransportAction<SearchRequest, SearchResponse> {
    private final ExperimentDao experimentDao;

    private static final Logger LOGGER = LogManager.getLogger(SearchExperimentTransportAction.class);

    /** Starts the message for a search source with a part the experiment search does not accept. */
    static final String REFUSED_PART_MESSAGE = "The experiment search does not support ";

    @Inject
    public SearchExperimentTransportAction(TransportService transportService, ActionFilters actionFilters, ExperimentDao experimentDao) {
        super(SearchExperimentAction.NAME, transportService, actionFilters, SearchRequest::new);
        this.experimentDao = experimentDao;
    }

    @Override
    protected void doExecute(Task task, SearchRequest request, ActionListener<SearchResponse> listener) {
        ActionListener<SearchResponse> once = ActionListener.notifyOnce(listener);
        SearchSourceBuilder sourceBuilder = request.source() == null ? new SearchSourceBuilder() : request.source();
        // Experiments live in a system index, so this search runs with the plugin's permissions.
        Optional<String> refusedPart = ExperimentSearchCheck.refusedPart(sourceBuilder);
        if (refusedPart.isPresent()) {
            once.onFailure(
                new SearchRelevanceException(
                    REFUSED_PART_MESSAGE + refusedPart.get() + "; use only " + ExperimentSearchCheck.ACCEPTED_FIELDS_TEXT,
                    RestStatus.BAD_REQUEST
                )
            );
            return;
        }
        try {
            experimentDao.searchExperimentWithCheckedSource(sourceBuilder, once);
        } catch (Exception e) {
            RestStatus status = SearchFailureStatus.CHECKED_CALLER_SEARCH.of(e);
            LOGGER.log(SearchFailureStatus.logLevel(status), "Failed to process search experiment request", e);
            once.onFailure(new SearchRelevanceException("Failed to search Experiment", e, status));
        }
    }
}
