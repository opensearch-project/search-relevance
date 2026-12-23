/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.dao;

import static org.opensearch.searchrelevance.indices.SearchRelevanceIndices.SCHEDULED_JOBS;

import java.io.IOException;

import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.opensearch.action.StepListener;
import org.opensearch.action.delete.DeleteResponse;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.ToXContent;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.searchrelevance.indices.SearchRelevanceIndicesManager;
import org.opensearch.searchrelevance.model.ScheduledJob;

/**
 * Data access object layer for index storing schedules
 * of experiment runs.
 */
public class ScheduledJobsDao {
    private static final Logger LOGGER = LogManager.getLogger(ScheduledJobsDao.class);
    private final SearchRelevanceIndicesManager searchRelevanceIndicesManager;

    public ScheduledJobsDao(SearchRelevanceIndicesManager searchRelevanceIndicesManager) {
        this.searchRelevanceIndicesManager = searchRelevanceIndicesManager;
    }

    /**
     * Create scheduled jobs index if not exists
     * @param stepListener - step listener for async operation
     */
    public void createIndexIfAbsent(final StepListener<Void> stepListener) {
        searchRelevanceIndicesManager.createIndexIfAbsent(SCHEDULED_JOBS, stepListener);
    }

    /**
     * Stores scheduled job to in the system index
     * @param scheduledJob - Scheduled job content to be stored
     * @param listener - action listener for async operation
     */
    public void putScheduledJob(final ScheduledJob scheduledJob, final ActionListener listener) {
        if (scheduledJob == null) {
            listener.onFailure(new SearchRelevanceException("Scheduled job cannot be null", RestStatus.BAD_REQUEST));
            return;
        }
        try {
            searchRelevanceIndicesManager.putDoc(
                scheduledJob.getId(),
                scheduledJob.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS),
                SCHEDULED_JOBS,
                listener
            );
        } catch (IOException e) {
            throw new SearchRelevanceException("Failed to store scheduled job", e, RestStatus.INTERNAL_SERVER_ERROR);
        }
    }

    public void updateScheduledJob(final ScheduledJob scheduledJob, final ActionListener listener) {
        if (scheduledJob == null) {
            listener.onFailure(new SearchRelevanceException("Scheduled job cannot be null", RestStatus.BAD_REQUEST));
            return;
        }
        try {
            searchRelevanceIndicesManager.updateDoc(
                scheduledJob.getId(),
                scheduledJob.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS),
                SCHEDULED_JOBS,
                listener
            );
        } catch (IOException e) {
            throw new SearchRelevanceException("Failed to store scheduled job", e, RestStatus.INTERNAL_SERVER_ERROR);
        }
    }

    /**
     * Delete scheduled job by scheduledJobId
     * @param scheduledJobId - id to be deleted
     * @param listener - action listener for async operation
     */
    public void deleteScheduledJob(final String scheduledJobId, final ActionListener<DeleteResponse> listener) {
        searchRelevanceIndicesManager.deleteDocByDocId(scheduledJobId, SCHEDULED_JOBS, listener);
    }

    /**
     * Get scheduled job by scheduledJobId
     * @param scheduledJobId - id to be deleted
     * @param listener - action listener for async operation
     */
    public SearchResponse getScheduledJob(String scheduledJobId, ActionListener<SearchResponse> listener) {
        if (scheduledJobId == null || scheduledJobId.isEmpty()) {
            listener.onFailure(new SearchRelevanceException("jobId must not be null or empty", RestStatus.BAD_REQUEST));
            return null;
        }
        return searchRelevanceIndicesManager.getDocByDocId(scheduledJobId, SCHEDULED_JOBS, listener);
    }

    /**
     * Lists scheduled jobs with a caller's source; see {@link SearchRelevanceIndicesManager#searchSystemIndexForCaller}.
     *
     * @param sourceBuilder the caller's source; null or a missing query matches all scheduled jobs
     * @param listener receives the response or the failure
     */
    public void listScheduledJob(SearchSourceBuilder sourceBuilder, ActionListener<SearchResponse> listener) {
        searchRelevanceIndicesManager.searchSystemIndexForCaller(sourceBuilder, SCHEDULED_JOBS, "The scheduled experiment list", listener);
    }
}
