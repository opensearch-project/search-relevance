/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.transport.experiment;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.Before;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.action.delete.DeleteResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.index.IndexNotFoundException;
import org.opensearch.index.reindex.BulkByScrollResponse;
import org.opensearch.index.reindex.ScrollableHitSource;
import org.opensearch.searchrelevance.dao.EvaluationResultDao;
import org.opensearch.searchrelevance.dao.ExperimentDao;
import org.opensearch.searchrelevance.dao.ExperimentVariantDao;
import org.opensearch.searchrelevance.dao.ScheduledExperimentHistoryDao;
import org.opensearch.searchrelevance.dao.ScheduledJobsDao;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.searchrelevance.transport.OpenSearchDocRequest;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.transport.RemoteTransportException;
import org.opensearch.transport.TransportService;

public class DeleteExperimentTransportActionTests extends OpenSearchTestCase {

    @Mock
    private ClusterService clusterService;
    @Mock
    private TransportService transportService;
    @Mock
    private ActionFilters actionFilters;
    @Mock
    private ExperimentDao experimentDao;
    @Mock
    private ExperimentVariantDao experimentVariantDao;
    @Mock
    private EvaluationResultDao evaluationResultDao;
    @Mock
    private ScheduledJobsDao scheduledJobsDao;
    @Mock
    private ScheduledExperimentHistoryDao scheduledExperimentHistoryDao;

    private DeleteExperimentTransportAction transportAction;

    @Before
    public void setup() {
        MockitoAnnotations.openMocks(this);
        transportAction = new DeleteExperimentTransportAction(
            clusterService,
            transportService,
            actionFilters,
            experimentDao,
            evaluationResultDao,
            experimentVariantDao,
            scheduledJobsDao,
            scheduledExperimentHistoryDao
        );
    }

    public void testSuccessfulDeletion() {
        String experimentId = "test-experiment-id";
        OpenSearchDocRequest request = new OpenSearchDocRequest(experimentId);

        DeleteResponse mockDeleteResponse = mock(DeleteResponse.class);
        when(mockDeleteResponse.status()).thenReturn(RestStatus.OK);

        // Mock successful experiment deletion
        doAnswer(invocation -> {
            ActionListener<DeleteResponse> listener = invocation.getArgument(1);
            listener.onResponse(mockDeleteResponse);
            return null;
        }).when(experimentDao).deleteExperiment(eq(experimentId), any(ActionListener.class));

        // Mock successful evaluation results deletion
        BulkByScrollResponse mockBulkResponse = createSuccessfulBulkResponse();
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onResponse(mockBulkResponse);
            return null;
        }).when(evaluationResultDao).deleteEvaluationResultByExperimentId(eq(experimentId), any(ActionListener.class));

        // Mock successful experiment variants deletion
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onResponse(mockBulkResponse);
            return null;
        }).when(experimentVariantDao).deleteExperimentVariantByExperimentId(eq(experimentId), any(ActionListener.class));

        // Mock successful scheduled job deletion
        doAnswer(invocation -> {
            ActionListener<DeleteResponse> listener = invocation.getArgument(1);
            listener.onResponse(mockDeleteResponse);
            return null;
        }).when(scheduledJobsDao).deleteScheduledJob(eq(experimentId), any(ActionListener.class));

        // Mock successful scheduled experiment history deletion
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onResponse(mockBulkResponse);
            return null;
        }).when(scheduledExperimentHistoryDao).deleteScheduledExperimentHistoryByExperimentId(eq(experimentId), any(ActionListener.class));

        ActionListener<DeleteResponse> responseListener = mock(ActionListener.class);
        transportAction.doExecute(null, request, responseListener);

        verify(experimentDao).deleteExperiment(eq(experimentId), any(ActionListener.class));
        verify(evaluationResultDao).deleteEvaluationResultByExperimentId(eq(experimentId), any(ActionListener.class));
        verify(experimentVariantDao).deleteExperimentVariantByExperimentId(eq(experimentId), any(ActionListener.class));
        verify(scheduledJobsDao).deleteScheduledJob(eq(experimentId), any(ActionListener.class));
        verify(scheduledExperimentHistoryDao).deleteScheduledExperimentHistoryByExperimentId(eq(experimentId), any(ActionListener.class));
    }

    public void testNullExperimentId() {
        OpenSearchDocRequest request = new OpenSearchDocRequest((String) null);

        ActionListener<DeleteResponse> responseListener = mock(ActionListener.class);
        transportAction.doExecute(null, request, responseListener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(responseListener).onFailure(exceptionCaptor.capture());

        Exception exception = exceptionCaptor.getValue();
        assertTrue(exception instanceof SearchRelevanceException);
        assertTrue(exception.getMessage().contains("Experiment ID cannot be null or empty"));
        assertEquals(RestStatus.BAD_REQUEST, ((SearchRelevanceException) exception).status());

        verify(experimentDao, never()).deleteExperiment(any(), any(ActionListener.class));
    }

    public void testEvaluationResultBulkFailuresFailTheRequestAndKeepTheExperiment() {
        answerEvaluationResults(createBulkResponseWithBulkFailures());
        answerVariants(createSuccessfulBulkResponse());

        ActionListener<DeleteResponse> responseListener = execute();

        assertCleanupFailureKeepsTheExperiment(responseListener, "evaluation results");
        verify(experimentVariantDao, never()).deleteExperimentVariantByExperimentId(any(), any(ActionListener.class));
    }

    public void testEvaluationResultSearchFailuresFailTheRequestAndKeepTheExperiment() {
        answerEvaluationResults(createBulkResponseWithSearchFailures());

        ActionListener<DeleteResponse> responseListener = execute();

        assertCleanupFailureKeepsTheExperiment(responseListener, "evaluation results");
    }

    public void testEvaluationResultTimeoutFailsTheRequestAndKeepsTheExperiment() {
        BulkByScrollResponse timedOut = createSuccessfulBulkResponse();
        when(timedOut.isTimedOut()).thenReturn(true);
        answerEvaluationResults(timedOut);

        ActionListener<DeleteResponse> responseListener = execute();

        assertCleanupFailureKeepsTheExperiment(responseListener, "evaluation results");
    }

    public void testExperimentVariantBulkFailuresFailTheRequestAndKeepTheExperiment() {
        answerEvaluationResults(createSuccessfulBulkResponse());
        answerVariants(createBulkResponseWithBulkFailures());

        ActionListener<DeleteResponse> responseListener = execute();

        assertCleanupFailureKeepsTheExperiment(responseListener, "experiment variants");
    }

    public void testExperimentVariantSearchFailuresFailTheRequestAndKeepTheExperiment() {
        answerEvaluationResults(createSuccessfulBulkResponse());
        answerVariants(createBulkResponseWithSearchFailures());

        ActionListener<DeleteResponse> responseListener = execute();

        assertCleanupFailureKeepsTheExperiment(responseListener, "experiment variants");
    }

    public void testAFailedCleanupRequestFailsTheDeleteWithItsErrorAndKeepsTheExperiment() {
        RuntimeException failure = new RuntimeException("shard not available");
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onFailure(failure);
            return null;
        }).when(evaluationResultDao).deleteEvaluationResultByExperimentId(eq(EXPERIMENT_ID), any(ActionListener.class));

        ActionListener<DeleteResponse> responseListener = execute();

        verify(responseListener).onFailure(failure);
        verify(responseListener, never()).onResponse(any());
        verify(experimentDao, never()).deleteExperiment(any(), any(ActionListener.class));
    }

    public void testAMissingCleanupIndexHasNothingToDelete() {
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onFailure(new IndexNotFoundException("search-relevance-evaluation-result"));
            return null;
        }).when(evaluationResultDao).deleteEvaluationResultByExperimentId(eq(EXPERIMENT_ID), any(ActionListener.class));
        answerVariants(createSuccessfulBulkResponse());
        DeleteResponse deleted = answerExperimentDelete();

        ActionListener<DeleteResponse> responseListener = execute();

        verify(responseListener).onResponse(deleted);
        verify(responseListener, never()).onFailure(any());
    }

    public void testARetryAfterAFailedCleanupDeletesEverything() {
        BulkByScrollResponse failed = createBulkResponseWithBulkFailures();
        BulkByScrollResponse succeeded = createSuccessfulBulkResponse();
        AtomicInteger attempts = new AtomicInteger();
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onResponse(attempts.incrementAndGet() == 1 ? failed : succeeded);
            return null;
        }).when(evaluationResultDao).deleteEvaluationResultByExperimentId(eq(EXPERIMENT_ID), any(ActionListener.class));
        answerVariants(succeeded);
        DeleteResponse deleted = answerExperimentDelete();

        ActionListener<DeleteResponse> first = execute();
        verify(first).onFailure(any());
        verify(experimentDao, never()).deleteExperiment(any(), any(ActionListener.class));

        ActionListener<DeleteResponse> retry = execute();
        verify(retry).onResponse(deleted);
        verify(retry, never()).onFailure(any());
        verify(experimentDao).deleteExperiment(eq(EXPERIMENT_ID), any(ActionListener.class));
        verify(experimentVariantDao).deleteExperimentVariantByExperimentId(eq(EXPERIMENT_ID), any(ActionListener.class));
    }

    public void testTheCleanupRunsBeforeTheExperimentDelete() {
        answerEvaluationResults(createSuccessfulBulkResponse());
        answerVariants(createSuccessfulBulkResponse());
        DeleteResponse deleted = answerExperimentDelete();

        ActionListener<DeleteResponse> responseListener = execute();

        InOrder order = inOrder(scheduledJobsDao, evaluationResultDao, experimentVariantDao, experimentDao, scheduledExperimentHistoryDao);
        order.verify(scheduledJobsDao).deleteScheduledJob(eq(EXPERIMENT_ID), any(ActionListener.class));
        order.verify(evaluationResultDao).deleteEvaluationResultByExperimentId(eq(EXPERIMENT_ID), any(ActionListener.class));
        order.verify(experimentVariantDao).deleteExperimentVariantByExperimentId(eq(EXPERIMENT_ID), any(ActionListener.class));
        order.verify(experimentDao).deleteExperiment(eq(EXPERIMENT_ID), any(ActionListener.class));
        order.verify(scheduledExperimentHistoryDao)
            .deleteScheduledExperimentHistoryByExperimentId(eq(EXPERIMENT_ID), any(ActionListener.class));
        verify(responseListener, times(1)).onResponse(deleted);
        verify(responseListener, never()).onFailure(any());
    }

    public void testAnExperimentDeleteThatThrowsAfterAnsweringSendsOneResponse() {
        answerEvaluationResults(createSuccessfulBulkResponse());
        answerVariants(createSuccessfulBulkResponse());
        DeleteResponse deleted = mock(DeleteResponse.class);
        doAnswer(invocation -> {
            ActionListener<DeleteResponse> listener = invocation.getArgument(1);
            listener.onResponse(deleted);
            throw new IllegalStateException("thrown after answering");
        }).when(experimentDao).deleteExperiment(eq(EXPERIMENT_ID), any(ActionListener.class));

        ActionListener<DeleteResponse> responseListener = execute();

        verify(responseListener, times(1)).onResponse(deleted);
        verify(responseListener, never()).onFailure(any());
    }

    public void testAMissingIndexReportedThroughAnotherNodeHasNothingToDelete() {
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onFailure(
                new RemoteTransportException("[node][127.0.0.1:9300]", new IndexNotFoundException("search-relevance-evaluation-result"))
            );
            return null;
        }).when(evaluationResultDao).deleteEvaluationResultByExperimentId(eq(EXPERIMENT_ID), any(ActionListener.class));
        answerVariants(createSuccessfulBulkResponse());
        DeleteResponse deleted = answerExperimentDelete();

        ActionListener<DeleteResponse> responseListener = execute();

        verify(responseListener).onResponse(deleted);
        verify(responseListener, never()).onFailure(any());
    }

    public void testAMissingVariantsIndexHasNothingToDelete() {
        answerEvaluationResults(createSuccessfulBulkResponse());
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onFailure(new IndexNotFoundException("search-relevance-experiment-variant"));
            return null;
        }).when(experimentVariantDao).deleteExperimentVariantByExperimentId(eq(EXPERIMENT_ID), any(ActionListener.class));
        DeleteResponse deleted = answerExperimentDelete();

        ActionListener<DeleteResponse> responseListener = execute();

        verify(responseListener).onResponse(deleted);
        verify(responseListener, never()).onFailure(any());
    }

    public void testACancelledCleanupFailsTheRequestAndKeepsTheExperiment() {
        BulkByScrollResponse cancelled = createSuccessfulBulkResponse();
        when(cancelled.getReasonCancelled()).thenReturn("by user request");
        answerEvaluationResults(cancelled);

        ActionListener<DeleteResponse> responseListener = execute();

        assertCleanupFailureKeepsTheExperiment(responseListener, "evaluation results");
    }

    public void testVersionConflictsInTheCleanupFailTheRequestAndKeepTheExperiment() {
        answerEvaluationResults(createSuccessfulBulkResponse());
        BulkByScrollResponse conflicts = createSuccessfulBulkResponse();
        when(conflicts.getVersionConflicts()).thenReturn(2L);
        answerVariants(conflicts);

        ActionListener<DeleteResponse> responseListener = execute();

        assertCleanupFailureKeepsTheExperiment(responseListener, "experiment variants");
    }

    public void testAScheduleDeleteThatThrowsDoesNotStopTheDelete() {
        doAnswer(invocation -> { throw new IllegalStateException("scheduler unavailable"); }).when(scheduledJobsDao)
            .deleteScheduledJob(eq(EXPERIMENT_ID), any(ActionListener.class));
        answerEvaluationResults(createSuccessfulBulkResponse());
        answerVariants(createSuccessfulBulkResponse());
        DeleteResponse deleted = answerExperimentDelete();

        ActionListener<DeleteResponse> responseListener = execute();

        verify(responseListener).onResponse(deleted);
        verify(scheduledExperimentHistoryDao).deleteScheduledExperimentHistoryByExperimentId(eq(EXPERIMENT_ID), any(ActionListener.class));
    }

    private static final String EXPERIMENT_ID = "test-experiment-id";

    private ActionListener<DeleteResponse> execute() {
        ActionListener<DeleteResponse> responseListener = mock(ActionListener.class);
        transportAction.doExecute(null, new OpenSearchDocRequest(EXPERIMENT_ID), responseListener);
        return responseListener;
    }

    private void answerEvaluationResults(BulkByScrollResponse response) {
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onResponse(response);
            return null;
        }).when(evaluationResultDao).deleteEvaluationResultByExperimentId(eq(EXPERIMENT_ID), any(ActionListener.class));
    }

    private void answerVariants(BulkByScrollResponse response) {
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onResponse(response);
            return null;
        }).when(experimentVariantDao).deleteExperimentVariantByExperimentId(eq(EXPERIMENT_ID), any(ActionListener.class));
    }

    private DeleteResponse answerExperimentDelete() {
        DeleteResponse deleted = mock(DeleteResponse.class);
        doAnswer(invocation -> {
            ActionListener<DeleteResponse> listener = invocation.getArgument(1);
            listener.onResponse(deleted);
            return null;
        }).when(experimentDao).deleteExperiment(eq(EXPERIMENT_ID), any(ActionListener.class));
        return deleted;
    }

    private void assertCleanupFailureKeepsTheExperiment(ActionListener<DeleteResponse> responseListener, String ignoredWhat) {
        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(responseListener, times(1)).onFailure(failure.capture());
        verify(responseListener, never()).onResponse(any());
        String message = failure.getValue().getMessage();
        assertEquals("Failed to delete the results or variants of experiment [" + EXPERIMENT_ID + "]; retry the delete", message);
        verify(experimentDao, never()).deleteExperiment(any(), any(ActionListener.class));
        verify(scheduledExperimentHistoryDao, never()).deleteScheduledExperimentHistoryByExperimentId(any(), any(ActionListener.class));
    }

    public void testScheduledJobDeletionFailureIsLogged() {
        String experimentId = "test-experiment-id";
        OpenSearchDocRequest request = new OpenSearchDocRequest(experimentId);

        DeleteResponse mockDeleteResponse = mock(DeleteResponse.class);
        doAnswer(invocation -> {
            ActionListener<DeleteResponse> listener = invocation.getArgument(1);
            listener.onResponse(mockDeleteResponse);
            return null;
        }).when(experimentDao).deleteExperiment(eq(experimentId), any(ActionListener.class));

        BulkByScrollResponse successBulkResponse = createSuccessfulBulkResponse();
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onResponse(successBulkResponse);
            return null;
        }).when(evaluationResultDao).deleteEvaluationResultByExperimentId(eq(experimentId), any(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onResponse(successBulkResponse);
            return null;
        }).when(experimentVariantDao).deleteExperimentVariantByExperimentId(eq(experimentId), any(ActionListener.class));

        // Mock scheduled job deletion failure
        doAnswer(invocation -> {
            ActionListener<DeleteResponse> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("Scheduled job not found"));
            return null;
        }).when(scheduledJobsDao).deleteScheduledJob(eq(experimentId), any(ActionListener.class));

        // Mock successful scheduled experiment history deletion
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onResponse(successBulkResponse);
            return null;
        }).when(scheduledExperimentHistoryDao).deleteScheduledExperimentHistoryByExperimentId(eq(experimentId), any(ActionListener.class));

        ActionListener<DeleteResponse> responseListener = mock(ActionListener.class);
        transportAction.doExecute(null, request, responseListener);

        // Verify all deletions are attempted
        verify(experimentDao).deleteExperiment(eq(experimentId), any(ActionListener.class));
        verify(evaluationResultDao).deleteEvaluationResultByExperimentId(eq(experimentId), any(ActionListener.class));
        verify(experimentVariantDao).deleteExperimentVariantByExperimentId(eq(experimentId), any(ActionListener.class));
        verify(scheduledJobsDao).deleteScheduledJob(eq(experimentId), any(ActionListener.class));
        verify(scheduledExperimentHistoryDao).deleteScheduledExperimentHistoryByExperimentId(eq(experimentId), any(ActionListener.class));
    }

    public void testScheduledExperimentHistoryDeletionFailureIsLogged() {
        String experimentId = "test-experiment-id";
        OpenSearchDocRequest request = new OpenSearchDocRequest(experimentId);

        DeleteResponse mockDeleteResponse = mock(DeleteResponse.class);
        doAnswer(invocation -> {
            ActionListener<DeleteResponse> listener = invocation.getArgument(1);
            listener.onResponse(mockDeleteResponse);
            return null;
        }).when(experimentDao).deleteExperiment(eq(experimentId), any(ActionListener.class));

        BulkByScrollResponse successBulkResponse = createSuccessfulBulkResponse();
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onResponse(successBulkResponse);
            return null;
        }).when(evaluationResultDao).deleteEvaluationResultByExperimentId(eq(experimentId), any(ActionListener.class));

        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onResponse(successBulkResponse);
            return null;
        }).when(experimentVariantDao).deleteExperimentVariantByExperimentId(eq(experimentId), any(ActionListener.class));

        // Mock successful scheduled job deletion
        doAnswer(invocation -> {
            ActionListener<DeleteResponse> listener = invocation.getArgument(1);
            listener.onResponse(mockDeleteResponse);
            return null;
        }).when(scheduledJobsDao).deleteScheduledJob(eq(experimentId), any(ActionListener.class));

        // Mock scheduled experiment history deletion failure
        doAnswer(invocation -> {
            ActionListener<BulkByScrollResponse> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("Scheduled experiment history not found"));
            return null;
        }).when(scheduledExperimentHistoryDao).deleteScheduledExperimentHistoryByExperimentId(eq(experimentId), any(ActionListener.class));

        ActionListener<DeleteResponse> responseListener = mock(ActionListener.class);
        transportAction.doExecute(null, request, responseListener);

        // Verify all deletions are attempted
        verify(experimentDao).deleteExperiment(eq(experimentId), any(ActionListener.class));
        verify(evaluationResultDao).deleteEvaluationResultByExperimentId(eq(experimentId), any(ActionListener.class));
        verify(experimentVariantDao).deleteExperimentVariantByExperimentId(eq(experimentId), any(ActionListener.class));
        verify(scheduledJobsDao).deleteScheduledJob(eq(experimentId), any(ActionListener.class));
        verify(scheduledExperimentHistoryDao).deleteScheduledExperimentHistoryByExperimentId(eq(experimentId), any(ActionListener.class));
    }

    // Helper methods to create mock BulkByScrollResponse objects
    private BulkByScrollResponse createSuccessfulBulkResponse() {
        BulkByScrollResponse mockResponse = mock(BulkByScrollResponse.class);
        when(mockResponse.getBulkFailures()).thenReturn(Collections.emptyList());
        when(mockResponse.getSearchFailures()).thenReturn(Collections.emptyList());
        return mockResponse;
    }

    @SuppressWarnings("unchecked")
    private BulkByScrollResponse createBulkResponseWithBulkFailures() {
        BulkByScrollResponse mockResponse = mock(BulkByScrollResponse.class);

        // Create a non-empty list to simulate bulk failures
        List mockFailures = Collections.singletonList(new Object());
        when(mockResponse.getBulkFailures()).thenReturn(mockFailures);
        when(mockResponse.getSearchFailures()).thenReturn(Collections.emptyList());

        return mockResponse;
    }

    @SuppressWarnings("unchecked")
    private BulkByScrollResponse createBulkResponseWithSearchFailures() {
        BulkByScrollResponse mockResponse = mock(BulkByScrollResponse.class);

        // Create a non-empty list to simulate search failures
        List mockFailures = Collections.singletonList(mock(ScrollableHitSource.SearchFailure.class));
        when(mockResponse.getBulkFailures()).thenReturn(Collections.emptyList());
        when(mockResponse.getSearchFailures()).thenReturn(mockFailures);

        return mockResponse;
    }
}
