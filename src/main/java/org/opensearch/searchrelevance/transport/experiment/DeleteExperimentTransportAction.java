/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.transport.experiment;

import java.util.function.Consumer;

import org.opensearch.ExceptionsHelper;
import org.opensearch.action.delete.DeleteResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.action.support.HandledTransportAction;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.inject.Inject;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.index.IndexNotFoundException;
import org.opensearch.index.reindex.BulkByScrollResponse;
import org.opensearch.searchrelevance.dao.EvaluationResultDao;
import org.opensearch.searchrelevance.dao.ExperimentDao;
import org.opensearch.searchrelevance.dao.ExperimentVariantDao;
import org.opensearch.searchrelevance.dao.ScheduledExperimentHistoryDao;
import org.opensearch.searchrelevance.dao.ScheduledJobsDao;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.searchrelevance.transport.OpenSearchDocRequest;
import org.opensearch.tasks.Task;
import org.opensearch.transport.TransportService;

import lombok.extern.log4j.Log4j2;

/**
 * Transport action to delete an experiment.
 */
@Log4j2
public class DeleteExperimentTransportAction extends HandledTransportAction<OpenSearchDocRequest, DeleteResponse> {
    private final ClusterService clusterService;
    private final ExperimentDao experimentDao;
    private final ExperimentVariantDao experimentVariantDao;
    private final EvaluationResultDao evaluationResultDao;
    private final ScheduledJobsDao scheduledJobsDao;
    private final ScheduledExperimentHistoryDao scheduledExperimentHistoryDao;

    @Inject
    public DeleteExperimentTransportAction(
        ClusterService clusterService,
        TransportService transportService,
        ActionFilters actionFilters,
        ExperimentDao experimentDao,
        EvaluationResultDao evaluationResultDao,
        ExperimentVariantDao experimentVariantDao,
        ScheduledJobsDao scheduledJobsDao,
        ScheduledExperimentHistoryDao scheduledExperimentHistoryDao
    ) {
        super(DeleteExperimentAction.NAME, transportService, actionFilters, OpenSearchDocRequest::new);
        this.clusterService = clusterService;
        this.experimentDao = experimentDao;
        this.experimentVariantDao = experimentVariantDao;
        this.evaluationResultDao = evaluationResultDao;
        this.scheduledJobsDao = scheduledJobsDao;
        this.scheduledExperimentHistoryDao = scheduledExperimentHistoryDao;
    }

    @Override
    protected void doExecute(Task task, OpenSearchDocRequest request, ActionListener<DeleteResponse> requestListener) {
        // Each path ends in one response, also when a step throws after an earlier one answered.
        ActionListener<DeleteResponse> listener = ActionListener.notifyOnce(requestListener);
        try {
            String experimentId = request.getId();
            if (experimentId == null || experimentId.trim().isEmpty()) {
                listener.onFailure(new SearchRelevanceException("Experiment ID cannot be null or empty", RestStatus.BAD_REQUEST));
                return;
            }

            // The schedule is removed first, so no new scheduled run starts during the cleanup; a run already in progress
            // can still write results after the cleanup started. Then the evaluation results and the experiment variants
            // are deleted, and the experiment only after both succeeded. If either fails, the request fails and the
            // experiment stays, so a retry of the delete runs the cleanup again.
            deleteScheduledJob(experimentId);
            deleteCleanup(
                "evaluation results",
                experimentId,
                l -> evaluationResultDao.deleteEvaluationResultByExperimentId(experimentId, l),
                listener,
                () -> deleteCleanup(
                    "experiment variants",
                    experimentId,
                    l -> experimentVariantDao.deleteExperimentVariantByExperimentId(experimentId, l),
                    listener,
                    () -> deleteExperimentAndHistory(experimentId, listener)
                )
            );
        } catch (Exception e) {
            listener.onFailure(e);
        }
    }

    private void deleteScheduledJob(String experimentId) {
        // A failure here is only logged, as before, and must not stop the delete.
        try {
            scheduledJobsDao.deleteScheduledJob(experimentId, new ActionListener<>() {
                @Override
                public void onResponse(DeleteResponse deleteResponse) {}

                @Override
                public void onFailure(Exception e) {
                    log.error("Failed to delete schedule job for the experiment [{}]", experimentId, e);
                }
            });
        } catch (Exception e) {
            log.error("Failed to delete schedule job for the experiment [{}]", experimentId, e);
        }
    }

    private void deleteExperimentAndHistory(String experimentId, ActionListener<DeleteResponse> listener) {
        experimentDao.deleteExperiment(experimentId, listener);

        // The history of the scheduled runs is removed after the experiment; a failure here is only logged, as before.
        scheduledExperimentHistoryDao.deleteScheduledExperimentHistoryByExperimentId(experimentId, new ActionListener<>() {
            @Override
            public void onResponse(BulkByScrollResponse bulkByScrollResponse) {}

            @Override
            public void onFailure(Exception e) {
                log.error("Failed to delete schedule experiment history for the experiment [{}]", experimentId, e);
            }
        });
    }

    /**
     * Runs one cleanup delete by query, then {@code next} if it deleted everything it found. A request failure, a timeout,
     * a cancellation, a version conflict, or a listed bulk or search failure fails {@code listener} instead. A missing
     * index has nothing to delete.
     */
    private void deleteCleanup(
        String what,
        String experimentId,
        Consumer<ActionListener<BulkByScrollResponse>> delete,
        ActionListener<DeleteResponse> listener,
        Runnable next
    ) {
        delete.accept(new ActionListener<>() {
            @Override
            public void onResponse(BulkByScrollResponse response) {
                String failure = describeFailure(response);
                if (failure != null) {
                    // The details name indices and documents, so they go to the log and the caller gets a generic message.
                    log.error("Failed to delete the {} of experiment [{}], so the experiment is kept: {}", what, experimentId, failure);
                    listener.onFailure(
                        new SearchRelevanceException(
                            "Failed to delete the results or variants of experiment [" + experimentId + "]; retry the delete",
                            RestStatus.INTERNAL_SERVER_ERROR
                        )
                    );
                    return;
                }
                runNext(next, listener);
            }

            @Override
            public void onFailure(Exception e) {
                if (ExceptionsHelper.unwrapCause(e) instanceof IndexNotFoundException) {
                    runNext(next, listener);
                    return;
                }
                log.error("Failed to delete the {} of experiment [{}], so the experiment is kept", what, experimentId, e);
                listener.onFailure(e);
            }
        });
    }

    private void runNext(Runnable next, ActionListener<DeleteResponse> listener) {
        try {
            next.run();
        } catch (Exception e) {
            listener.onFailure(e);
        }
    }

    private String describeFailure(BulkByScrollResponse response) {
        if (response.isTimedOut()) {
            return "the delete timed out";
        }
        if (response.getReasonCancelled() != null) {
            return "the delete was cancelled: " + response.getReasonCancelled();
        }
        if (response.getVersionConflicts() > 0) {
            // The delete proceeds on conflicts, so a document changed during the delete was left in place.
            return response.getVersionConflicts() + " version conflicts";
        }
        if (hasBulkFailures(response)) {
            return String.valueOf(response.getBulkFailures());
        }
        if (hasSearchFailures(response)) {
            return String.valueOf(response.getSearchFailures());
        }
        return null;
    }

    private boolean hasBulkFailures(BulkByScrollResponse bulkByScrollResponse) {
        return (bulkByScrollResponse.getBulkFailures() != null && !bulkByScrollResponse.getBulkFailures().isEmpty());
    }

    private boolean hasSearchFailures(BulkByScrollResponse bulkByScrollResponse) {
        return (bulkByScrollResponse.getSearchFailures() != null && !bulkByScrollResponse.getSearchFailures().isEmpty());
    }
}
