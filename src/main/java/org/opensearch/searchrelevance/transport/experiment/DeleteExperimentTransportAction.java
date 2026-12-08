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

            // The evaluation results and the experiment variants are deleted first, and the experiment only after both
            // succeeded. If either fails, the request fails and the experiment stays, so a retry of the delete runs the
            // cleanup again instead of leaving results and variants of an experiment that no longer exists.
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
                    () -> deleteExperimentAndSchedule(experimentId, listener)
                )
            );
        } catch (Exception e) {
            listener.onFailure(e);
        }
    }

    private void deleteExperimentAndSchedule(String experimentId, ActionListener<DeleteResponse> listener) {
        experimentDao.deleteExperiment(experimentId, listener);

        // The schedule of the experiment is removed once its documents are gone; a failure here is only logged, as before.
        scheduledJobsDao.deleteScheduledJob(experimentId, new ActionListener<>() {
            @Override
            public void onResponse(DeleteResponse deleteResponse) {}

            @Override
            public void onFailure(Exception e) {
                log.error("Failed to delete schedule job for the experiment [{}]", experimentId, e);
            }
        });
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
     * or a listed bulk or search failure fails {@code listener} instead. A missing index has nothing to delete.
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
                    log.error("Failed to delete the {} of experiment [{}], so the experiment is kept: {}", what, experimentId, failure);
                    listener.onFailure(
                        new SearchRelevanceException(
                            "Failed to delete the " + what + " of experiment [" + experimentId + "]: " + failure,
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
