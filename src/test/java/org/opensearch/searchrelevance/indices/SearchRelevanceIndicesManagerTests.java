/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.indices;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.RETURNS_SELF;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.opensearch.searchrelevance.indices.SearchRelevanceIndices.QUERY_SET;
import static org.opensearch.searchrelevance.indices.SearchRelevanceIndices.SCHEDULED_EXPERIMENT_HISTORY;

import java.io.IOException;
import java.security.Principal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.lucene.search.TotalHits;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.ResourceNotFoundException;
import org.opensearch.action.DocWriteRequest;
import org.opensearch.action.DocWriteResponse;
import org.opensearch.action.StepListener;
import org.opensearch.action.admin.indices.create.CreateIndexRequest;
import org.opensearch.action.admin.indices.create.CreateIndexResponse;
import org.opensearch.action.admin.indices.mapping.put.PutMappingRequest;
import org.opensearch.action.delete.DeleteRequestBuilder;
import org.opensearch.action.delete.DeleteResponse;
import org.opensearch.action.index.IndexRequestBuilder;
import org.opensearch.action.search.SearchRequest;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.support.WriteRequest;
import org.opensearch.cluster.ClusterState;
import org.opensearch.cluster.metadata.IndexMetadata;
import org.opensearch.cluster.metadata.MappingMetadata;
import org.opensearch.cluster.metadata.Metadata;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.common.CheckedRunnable;
import org.opensearch.common.settings.Settings;
import org.opensearch.common.util.concurrent.ThreadContext;
import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.index.shard.ShardId;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.core.xcontent.ToXContent;
import org.opensearch.core.xcontent.XContentBuilder;
import org.opensearch.identity.PluginSubject;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.index.reindex.BulkByScrollResponse;
import org.opensearch.index.reindex.DeleteByQueryAction;
import org.opensearch.index.reindex.DeleteByQueryRequest;
import org.opensearch.search.SearchHit;
import org.opensearch.search.SearchHits;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.search.sort.SortOrder;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.searchrelevance.model.QuerySet;
import org.opensearch.searchrelevance.shared.PluginClient;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.threadpool.ThreadPool;
import org.opensearch.transport.client.AdminClient;
import org.opensearch.transport.client.Client;
import org.opensearch.transport.client.IndicesAdminClient;

public class SearchRelevanceIndicesManagerTests extends OpenSearchTestCase {
    @Mock
    private Client client;
    @Mock
    private Client pluginClient;
    @Mock
    private ClusterService clusterService;

    @Mock
    private ClusterState clusterState;
    @Mock
    private Metadata metadata;
    @Mock
    private AdminClient adminClient;
    @Mock
    private IndicesAdminClient indicesAdminClient;

    private AutoCloseable openMocks;
    private SearchRelevanceIndicesManager indicesManager;

    @Override
    public void setUp() throws Exception {
        super.setUp();
        openMocks = MockitoAnnotations.openMocks(this);

        // Setup mock chain
        when(clusterService.state()).thenReturn(clusterState);
        when(clusterState.metadata()).thenReturn(metadata);
        when(pluginClient.admin()).thenReturn(adminClient);
        when(adminClient.indices()).thenReturn(indicesAdminClient);

        indicesManager = new SearchRelevanceIndicesManager(clusterService, client, pluginClient);
    }

    @Override
    public void tearDown() throws Exception {
        super.tearDown();
        openMocks.close();
    }

    public void testCreateIndexIfAbsentWhenIndexDoesNotExist() {
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(false);
        StepListener<Void> stepListener = new StepListener<>();

        indicesManager.createIndexIfAbsent(QUERY_SET, stepListener);

        ArgumentCaptor<CreateIndexRequest> requestCaptor = ArgumentCaptor.forClass(CreateIndexRequest.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<ActionListener<CreateIndexResponse>> listenerCaptor = ArgumentCaptor.forClass(ActionListener.class);
        verify(indicesAdminClient).create(requestCaptor.capture(), listenerCaptor.capture());

        CreateIndexRequest capturedRequest = requestCaptor.getValue();
        assertEquals(QUERY_SET.getIndexName(), capturedRequest.index());
        assertEquals(QUERY_SET.getMapping(), capturedRequest.mappings());

        CreateIndexResponse response = new CreateIndexResponse(true, true, QUERY_SET.getIndexName());
        listenerCaptor.getValue().onResponse(response);
    }

    public void testCreateIndexIfAbsentWhenIndexExists() {
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(true);
        StepListener<Void> stepListener = new StepListener<>();

        indicesManager.createIndexIfAbsent(QUERY_SET, stepListener);

        // create index should be not be called
        verify(indicesAdminClient, never()).create(any(CreateIndexRequest.class), any());
    }

    public void testCreateIndexIfAbsentWhenCreationFails() {
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(false);
        StepListener<Void> stepListener = new StepListener<>();

        indicesManager.createIndexIfAbsent(QUERY_SET, stepListener);

        ArgumentCaptor<CreateIndexRequest> requestCaptor = ArgumentCaptor.forClass(CreateIndexRequest.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<ActionListener<CreateIndexResponse>> listenerCaptor = ArgumentCaptor.forClass(ActionListener.class);
        verify(indicesAdminClient).create(requestCaptor.capture(), listenerCaptor.capture());

        CreateIndexRequest capturedRequest = requestCaptor.getValue();
        assertEquals(QUERY_SET.getIndexName(), capturedRequest.index());
        assertEquals(QUERY_SET.getMapping(), capturedRequest.mappings());

        Exception exception = new RuntimeException("Creation failed");
        listenerCaptor.getValue().onFailure(exception);
    }

    public void testPutDocOnProtectedIndexNotifiesListenerWhenIndexCreationFails() throws IOException {
        QuerySet querySet = new QuerySet("test_id", "test_name", "test_description", "test_timestamp", "test_sampling", List.of());
        XContentBuilder xContentBuilder = querySet.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);

        when(metadata.hasIndex(SearchRelevanceIndices.EXPERIMENT.getIndexName())).thenReturn(false);

        @SuppressWarnings("unchecked")
        ActionListener<DocWriteResponse> listener = mock(ActionListener.class);
        indicesManager.putDoc("test_id", xContentBuilder, SearchRelevanceIndices.EXPERIMENT, listener);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<ActionListener<CreateIndexResponse>> createListenerCaptor = ArgumentCaptor.forClass(ActionListener.class);
        verify(indicesAdminClient).create(any(CreateIndexRequest.class), createListenerCaptor.capture());

        RuntimeException creationFailure = new RuntimeException("Creation failed");
        createListenerCaptor.getValue().onFailure(creationFailure);

        verify(listener).onFailure(any(Exception.class));
    }

    public void testPutDocWhenSucceeded() throws IOException {
        QuerySet querySet = new QuerySet("test_id", "test_name", "test_description", "test_timestamp", "test_sampling", List.of());
        XContentBuilder xContentBuilder = querySet.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);

        IndexRequestBuilder indexRequestBuilder = mock(IndexRequestBuilder.class);
        when(pluginClient.prepareIndex(QUERY_SET.getIndexName())).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setId("test_id")).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setOpType(DocWriteRequest.OpType.CREATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setSource(xContentBuilder)).thenReturn(indexRequestBuilder);

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.putDoc("test_id", xContentBuilder, QUERY_SET, listener);

        verify(indexRequestBuilder).execute(any(ActionListener.class));
        verify(indexRequestBuilder).setId("test_id");
        verify(indexRequestBuilder).setOpType(DocWriteRequest.OpType.CREATE);
        verify(indexRequestBuilder).setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE);
        verify(indexRequestBuilder).setSource(xContentBuilder);
    }

    public void testUpdateDoc() throws IOException {
        XContentBuilder xContentBuilder = XContentFactory.jsonBuilder().startObject().field("name", "test_name").endObject();
        IndexRequestBuilder indexRequestBuilder = mock(IndexRequestBuilder.class, RETURNS_SELF);
        when(pluginClient.prepareIndex(QUERY_SET.getIndexName())).thenReturn(indexRequestBuilder);

        indicesManager.updateDoc("test_id", xContentBuilder, QUERY_SET, mock(ActionListener.class));

        verify(indexRequestBuilder).setId("test_id");
        verify(indexRequestBuilder).setOpType(DocWriteRequest.OpType.INDEX);
        verify(indexRequestBuilder).setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE);
        verify(indexRequestBuilder).execute(any(ActionListener.class));
    }

    public void testUpdateDocWithSeqNoAndPrimaryTerm() throws IOException {
        XContentBuilder xContentBuilder = XContentFactory.jsonBuilder().startObject().field("name", "test_name").endObject();
        IndexRequestBuilder indexRequestBuilder = mock(IndexRequestBuilder.class, RETURNS_SELF);
        when(pluginClient.prepareIndex(QUERY_SET.getIndexName())).thenReturn(indexRequestBuilder);

        indicesManager.updateDocWithSeqNoAndPrimaryTerm("test_id", xContentBuilder, QUERY_SET, 5L, 2L, mock(ActionListener.class));

        verify(indexRequestBuilder).setIfSeqNo(5L);
        verify(indexRequestBuilder).setIfPrimaryTerm(2L);
        verify(indexRequestBuilder).execute(any(ActionListener.class));
    }

    public void testPutDocWhenFailed() throws IOException {
        QuerySet querySet = new QuerySet("test_id", "test_name", "test_description", "test_timestamp", "test_sampling", List.of());
        XContentBuilder xContentBuilder = querySet.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);

        when(pluginClient.prepareIndex(QUERY_SET.getIndexName())).thenThrow(
            new SearchRelevanceException("No such index", RestStatus.INTERNAL_SERVER_ERROR)
        );

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        SearchRelevanceException exception = assertThrows(
            SearchRelevanceException.class,
            () -> indicesManager.putDoc("test_id", xContentBuilder, QUERY_SET, listener)
        );

        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, exception.status());
        assertTrue(exception.getMessage().contains("Failed to store doc"));
    }

    public void testGetDocByDocIdWhenSucceeded() throws IOException {
        String docId = "test_id";
        QuerySet querySet = new QuerySet(docId, "test_name", "test_description", "test_timestamp", "test_sampling", List.of());
        XContentBuilder xContentBuilder = querySet.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);

        Map<String, Object> sourceMap = new HashMap<>();
        sourceMap.put("id", docId);
        sourceMap.put("name", "test_name");
        sourceMap.put("description", "test_description");
        SearchHit[] hits = new SearchHit[] { new SearchHit(1, docId, Map.of(), Map.of()).sourceRef(BytesReference.bytes(xContentBuilder)) };
        SearchHits searchHits = new SearchHits(hits, new TotalHits(1, TotalHits.Relation.EQUAL_TO), 1.0f);

        SearchResponse searchResponse = mock(SearchResponse.class);
        when(searchResponse.getHits()).thenReturn(searchHits);

        doAnswer(invocation -> {
            ActionListener<SearchResponse> listener = invocation.getArgument(1);
            listener.onResponse(searchResponse);
            return null;
        }).when(pluginClient).search(any(SearchRequest.class), any(ActionListener.class));

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.getDocByDocId(docId, QUERY_SET, listener);

        ArgumentCaptor<SearchRequest> requestCaptor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(pluginClient).search(requestCaptor.capture(), any(ActionListener.class));

        SearchRequest capturedRequest = requestCaptor.getValue();
        assertEquals(QUERY_SET.getIndexName(), capturedRequest.indices()[0]);
        assertEquals(QueryBuilders.termQuery("_id", docId).toString(), capturedRequest.source().query().toString());

        ArgumentCaptor<SearchResponse> responseCaptor = ArgumentCaptor.forClass(SearchResponse.class);
        verify(listener).onResponse(responseCaptor.capture());

        SearchResponse capturedResponse = responseCaptor.getValue();
        assertEquals(searchResponse, capturedResponse);
    }

    public void testGetDocByDocIdWhenFailed() {
        String docId = "non_existent_id";

        SearchHit[] emptyHits = new SearchHit[0];
        SearchHits searchHits = new SearchHits(emptyHits, new TotalHits(0, TotalHits.Relation.EQUAL_TO), 0.0f);

        SearchResponse emptyResponse = mock(SearchResponse.class);
        when(emptyResponse.getHits()).thenReturn(searchHits);

        doAnswer(invocation -> {
            ActionListener<SearchResponse> listener = invocation.getArgument(1);
            listener.onResponse(emptyResponse);
            return null;
        }).when(pluginClient).search(any(SearchRequest.class), any(ActionListener.class));

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.getDocByDocId(docId, QUERY_SET, listener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exceptionCaptor.capture());

        Exception capturedException = exceptionCaptor.getValue();
        assertTrue(capturedException instanceof ResourceNotFoundException);
        assertEquals("Document not found: " + docId, capturedException.getMessage());
    }

    public void testListDocsWhenSucceeded() throws IOException {
        QuerySet querySet1 = new QuerySet("id1", "name1", "desc1", "timestamp1", "sampling1", List.of());
        QuerySet querySet2 = new QuerySet("id2", "name2", "desc2", "timestamp2", "sampling2", List.of());

        SearchHit[] hits = new SearchHit[] {
            new SearchHit(1, "id1", Map.of(), Map.of()).sourceRef(
                BytesReference.bytes(querySet1.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS))
            ),
            new SearchHit(2, "id2", Map.of(), Map.of()).sourceRef(
                BytesReference.bytes(querySet2.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS))
            ) };
        SearchHits searchHits = new SearchHits(hits, new TotalHits(2, TotalHits.Relation.EQUAL_TO), 1.0f);

        SearchResponse searchResponse = mock(SearchResponse.class);
        when(searchResponse.getHits()).thenReturn(searchHits);

        SearchSourceBuilder searchSourceBuilder = new SearchSourceBuilder().query(QueryBuilders.matchAllQuery())
            .from(0)
            .size(10)
            .sort("timestamp", SortOrder.DESC);

        doAnswer(invocation -> {
            ActionListener<SearchResponse> listener = invocation.getArgument(1);
            listener.onResponse(searchResponse);
            return null;
        }).when(pluginClient).search(any(SearchRequest.class), any(ActionListener.class));

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.listDocsBySearchRequest(searchSourceBuilder, QUERY_SET, listener);

        ArgumentCaptor<SearchRequest> requestCaptor = ArgumentCaptor.forClass(SearchRequest.class);
        verify(pluginClient).search(requestCaptor.capture(), any(ActionListener.class));

        SearchRequest capturedRequest = requestCaptor.getValue();
        assertEquals(QUERY_SET.getIndexName(), capturedRequest.indices()[0]);
        assertEquals(searchSourceBuilder, capturedRequest.source());
        assertEquals(QueryBuilders.matchAllQuery().toString(), capturedRequest.source().query().toString());

        ArgumentCaptor<SearchResponse> responseCaptor = ArgumentCaptor.forClass(SearchResponse.class);
        verify(listener).onResponse(responseCaptor.capture());

        SearchResponse capturedResponse = responseCaptor.getValue();
        assertEquals(2, capturedResponse.getHits().getTotalHits().value());
    }

    public void testListDocsWhenFailed() {
        SearchSourceBuilder searchSourceBuilder = new SearchSourceBuilder().query(QueryBuilders.matchAllQuery()).from(0).size(10);

        doAnswer(invocation -> {
            ActionListener<SearchResponse> listener = invocation.getArgument(1);
            listener.onFailure(new RuntimeException("Search operation failed"));
            return null;
        }).when(pluginClient).search(any(SearchRequest.class), any(ActionListener.class));

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.listDocsBySearchRequest(searchSourceBuilder, QUERY_SET, listener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exceptionCaptor.capture());

        Exception capturedException = exceptionCaptor.getValue();
        assertTrue(capturedException instanceof SearchRelevanceException);
        assertEquals("Failed to list documents", capturedException.getMessage());
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, ((SearchRelevanceException) capturedException).status());
    }

    public void testDeleteDocByDocIdWhenSucceeded() {
        String docId = "test_id";

        DeleteRequestBuilder deleteRequestBuilder = mock(DeleteRequestBuilder.class);
        when(pluginClient.prepareDelete(QUERY_SET.getIndexName(), docId)).thenReturn(deleteRequestBuilder);
        when(deleteRequestBuilder.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE)).thenReturn(deleteRequestBuilder);

        DeleteResponse deleteResponse = new DeleteResponse(new ShardId(QUERY_SET.getIndexName(), "_na_", 0), docId, 1L, 1L, 1L, true);

        doAnswer(invocation -> {
            ActionListener<DeleteResponse> listener = invocation.getArgument(0);
            listener.onResponse(deleteResponse);
            return null;
        }).when(deleteRequestBuilder).execute(any(ActionListener.class));

        @SuppressWarnings("unchecked")
        ActionListener<DeleteResponse> listener = mock(ActionListener.class);
        indicesManager.deleteDocByDocId(docId, QUERY_SET, listener);

        verify(deleteRequestBuilder).setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE);
        verify(deleteRequestBuilder).execute(any(ActionListener.class));

        ArgumentCaptor<DeleteResponse> responseCaptor = ArgumentCaptor.forClass(DeleteResponse.class);
        verify(listener).onResponse(responseCaptor.capture());

        DeleteResponse capturedResponse = responseCaptor.getValue();
        assertEquals(docId, capturedResponse.getId());
        assertTrue(capturedResponse.getResult() == DocWriteResponse.Result.DELETED);
    }

    public void testDeleteDocByDocIdWhenDocIdNotFound() {
        String docId = "non_existent_id";

        DeleteRequestBuilder deleteRequestBuilder = mock(DeleteRequestBuilder.class);
        when(pluginClient.prepareDelete(QUERY_SET.getIndexName(), docId)).thenReturn(deleteRequestBuilder);
        when(deleteRequestBuilder.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE)).thenReturn(deleteRequestBuilder);

        DeleteResponse deleteResponse = new DeleteResponse(new ShardId(QUERY_SET.getIndexName(), "_na_", 0), docId, -1L, 1L, 1L, false);

        doAnswer(invocation -> {
            ActionListener<DeleteResponse> listener = invocation.getArgument(0);
            listener.onResponse(deleteResponse);
            return null;
        }).when(deleteRequestBuilder).execute(any(ActionListener.class));

        @SuppressWarnings("unchecked")
        ActionListener<DeleteResponse> listener = mock(ActionListener.class);
        indicesManager.deleteDocByDocId(docId, QUERY_SET, listener);

        ArgumentCaptor<DeleteResponse> responseCaptor = ArgumentCaptor.forClass(DeleteResponse.class);
        verify(listener).onResponse(responseCaptor.capture());

        DeleteResponse capturedResponse = responseCaptor.getValue();
        assertEquals(docId, capturedResponse.getId());
        assertTrue(capturedResponse.getResult() == DocWriteResponse.Result.NOT_FOUND);
    }

    public void testDeleteDocByDocIdWhenFailed() {
        String docId = "test_id";

        DeleteRequestBuilder deleteRequestBuilder = mock(DeleteRequestBuilder.class);
        when(pluginClient.prepareDelete(QUERY_SET.getIndexName(), docId)).thenReturn(deleteRequestBuilder);
        when(deleteRequestBuilder.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE)).thenReturn(deleteRequestBuilder);

        doAnswer(invocation -> {
            ActionListener<DeleteResponse> listener = invocation.getArgument(0);
            listener.onFailure(new RuntimeException("Delete operation failed"));
            return null;
        }).when(deleteRequestBuilder).execute(any(ActionListener.class));

        @SuppressWarnings("unchecked")
        ActionListener<DeleteResponse> listener = mock(ActionListener.class);
        indicesManager.deleteDocByDocId(docId, QUERY_SET, listener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exceptionCaptor.capture());

        Exception capturedException = exceptionCaptor.getValue();
        assertTrue(capturedException instanceof SearchRelevanceException);
        assertEquals("Failed to delete doc", capturedException.getMessage());
        assertEquals(RestStatus.INTERNAL_SERVER_ERROR, ((SearchRelevanceException) capturedException).status());
    }

    // ==================== Schema Version-Based Mapping Update Tests ====================

    /**
     * Test that when index does not exist, it is created (no mapping update)
     */
    public void testCreateIndexIfAbsentSync_IndexDoesNotExist_CreatesIndex() throws IOException {
        // Setup: index does not exist
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(false);

        // Mock the sync create index call (createIndexIfAbsentSync uses sync version without listener)
        org.opensearch.action.support.PlainActionFuture<CreateIndexResponse> createFuture =
            new org.opensearch.action.support.PlainActionFuture<>();
        createFuture.onResponse(new CreateIndexResponse(true, true, QUERY_SET.getIndexName()));
        when(indicesAdminClient.create(any(CreateIndexRequest.class))).thenReturn(createFuture);

        // Execute via putDoc (which calls executeWithIndexCreationSynchronizedMode -> createIndexIfAbsentSync)
        QuerySet querySet = new QuerySet("test_id", "test_name", "test_description", "test_timestamp", "test_sampling", List.of());
        XContentBuilder xContentBuilder = querySet.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);

        IndexRequestBuilder indexRequestBuilder = mock(IndexRequestBuilder.class);
        when(pluginClient.prepareIndex(QUERY_SET.getIndexName())).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setId("test_id")).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setOpType(DocWriteRequest.OpType.CREATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setSource(xContentBuilder)).thenReturn(indexRequestBuilder);

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.putDoc("test_id", xContentBuilder, QUERY_SET, listener);

        // Verify: create index was called (sync version), putMapping was NOT called
        verify(indicesAdminClient).create(any(CreateIndexRequest.class));
        verify(indicesAdminClient, never()).putMapping(any(PutMappingRequest.class), any(ActionListener.class));
    }

    /**
     * Test that when index exists with same schema version, no mapping update occurs
     */
    public void testCreateIndexIfAbsentSync_IndexExistsWithSameVersion_NoUpdate() throws IOException {
        // Setup: index exists with same schema version as current
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(true);

        // Mock IndexMetadata with schema version matching current
        IndexMetadata indexMetadata = mock(IndexMetadata.class);
        MappingMetadata mappingMetadata = mock(MappingMetadata.class);
        when(metadata.index(QUERY_SET.getIndexName())).thenReturn(indexMetadata);
        when(indexMetadata.mapping()).thenReturn(mappingMetadata);

        // Create mapping source with current schema version
        Map<String, Object> metaMap = new HashMap<>();
        metaMap.put(SearchRelevanceIndices.META_SCHEMA_VERSION_KEY, QUERY_SET.getSchemaVersion());
        Map<String, Object> mappingSource = new HashMap<>();
        mappingSource.put("_meta", metaMap);
        when(mappingMetadata.sourceAsMap()).thenReturn(mappingSource);

        // Execute via putDoc
        QuerySet querySet = new QuerySet("test_id", "test_name", "test_description", "test_timestamp", "test_sampling", List.of());
        XContentBuilder xContentBuilder = querySet.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);

        IndexRequestBuilder indexRequestBuilder = mock(IndexRequestBuilder.class);
        when(pluginClient.prepareIndex(QUERY_SET.getIndexName())).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setId("test_id")).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setOpType(DocWriteRequest.OpType.CREATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setSource(xContentBuilder)).thenReturn(indexRequestBuilder);

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.putDoc("test_id", xContentBuilder, QUERY_SET, listener);

        // Verify: create index NOT called, putMapping NOT called (version is same)
        verify(indicesAdminClient, never()).create(any(CreateIndexRequest.class), any(ActionListener.class));
        verify(indicesAdminClient, never()).putMapping(any(PutMappingRequest.class), any(ActionListener.class));
    }

    /**
     * Test that when index exists without _meta.schema_version (legacy index, version 0),
     * NO mapping update occurs when current version is also 0.
     */
    public void testCreateIndexIfAbsentSync_LegacyIndexWithoutSchemaVersion_UpdatesMapping() throws IOException {
        // Setup: index exists with no schema version (legacy index = version 0)
        // Current JSON schema_version is 1, so mapping update IS needed
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(true);

        // Mock IndexMetadata with no _meta field (legacy index)
        IndexMetadata indexMetadata = mock(IndexMetadata.class);
        MappingMetadata mappingMetadata = mock(MappingMetadata.class);
        when(metadata.index(QUERY_SET.getIndexName())).thenReturn(indexMetadata);
        when(indexMetadata.mapping()).thenReturn(mappingMetadata);

        // No _meta field in mapping source (simulating legacy index = version 0)
        Map<String, Object> mappingSource = new HashMap<>();
        mappingSource.put("properties", new HashMap<>());
        when(mappingMetadata.sourceAsMap()).thenReturn(mappingSource);

        // Execute via putDoc
        QuerySet querySet = new QuerySet("test_id", "test_name", "test_description", "test_timestamp", "test_sampling", List.of());
        XContentBuilder xContentBuilder = querySet.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);

        IndexRequestBuilder indexRequestBuilder = mock(IndexRequestBuilder.class);
        when(pluginClient.prepareIndex(QUERY_SET.getIndexName())).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setId("test_id")).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setOpType(DocWriteRequest.OpType.CREATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setSource(xContentBuilder)).thenReturn(indexRequestBuilder);

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.putDoc("test_id", xContentBuilder, QUERY_SET, listener);

        // Verify: create index NOT called, putMapping IS called (version 0 < 1)
        verify(indicesAdminClient, never()).create(any(CreateIndexRequest.class), any(ActionListener.class));
        verify(indicesAdminClient).putMapping(any(PutMappingRequest.class), any(ActionListener.class));
    }

    /**
     * Test that when index exists with null mapping (unexpected state),
     * an exception is thrown.
     */
    public void testCreateIndexIfAbsentSync_IndexExistsWithNullMapping_ThrowsException() throws IOException {
        // Setup: index exists but has no mapping - unexpected state, should throw exception
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(true);

        IndexMetadata indexMetadata = mock(IndexMetadata.class);
        when(metadata.index(QUERY_SET.getIndexName())).thenReturn(indexMetadata);
        when(indexMetadata.mapping()).thenReturn(null); // No mapping = unexpected state

        // Execute via putDoc
        QuerySet querySet = new QuerySet("test_id", "test_name", "test_description", "test_timestamp", "test_sampling", List.of());
        XContentBuilder xContentBuilder = querySet.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);

        IndexRequestBuilder indexRequestBuilder = mock(IndexRequestBuilder.class);
        when(pluginClient.prepareIndex(QUERY_SET.getIndexName())).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setId("test_id")).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setOpType(DocWriteRequest.OpType.CREATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setSource(xContentBuilder)).thenReturn(indexRequestBuilder);

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);

        // Expect exception when mapping is null
        SearchRelevanceException exception = assertThrows(SearchRelevanceException.class, () -> {
            indicesManager.putDoc("test_id", xContentBuilder, QUERY_SET, listener);
        });

        assertTrue(exception.getMessage().contains("Failed to get schema version for index"));
    }

    /**
     * Test that when index exists with explicit schema_version matching current version,
     * NO mapping update occurs.
     */
    public void testCreateIndexIfAbsentSync_IndexExistsWithSameExplicitVersion_NoUpdate() throws IOException {
        // Setup: index exists with explicit schema version 1 (same as current)
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(true);

        IndexMetadata indexMetadata = mock(IndexMetadata.class);
        MappingMetadata mappingMetadata = mock(MappingMetadata.class);
        when(metadata.index(QUERY_SET.getIndexName())).thenReturn(indexMetadata);
        when(indexMetadata.mapping()).thenReturn(mappingMetadata);

        // Set explicit schema_version = 1 (same as current JSON version)
        Map<String, Object> metaMap = new HashMap<>();
        metaMap.put(SearchRelevanceIndices.META_SCHEMA_VERSION_KEY, 1);
        Map<String, Object> mappingSource = new HashMap<>();
        mappingSource.put("_meta", metaMap);
        mappingSource.put("properties", new HashMap<>());
        when(mappingMetadata.sourceAsMap()).thenReturn(mappingSource);

        // Execute via putDoc
        QuerySet querySet = new QuerySet("test_id", "test_name", "test_description", "test_timestamp", "test_sampling", List.of());
        XContentBuilder xContentBuilder = querySet.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);

        IndexRequestBuilder indexRequestBuilder = mock(IndexRequestBuilder.class);
        when(pluginClient.prepareIndex(QUERY_SET.getIndexName())).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setId("test_id")).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setOpType(DocWriteRequest.OpType.CREATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setSource(xContentBuilder)).thenReturn(indexRequestBuilder);

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.putDoc("test_id", xContentBuilder, QUERY_SET, listener);

        // Verify: putMapping NOT called (explicit version 1 >= current version 1)
        verify(indicesAdminClient, never()).create(any(CreateIndexRequest.class), any(ActionListener.class));
        verify(indicesAdminClient, never()).putMapping(any(PutMappingRequest.class), any(ActionListener.class));
    }

    /**
     * Test that when index exists with newer schema_version than current,
     * NO mapping update occurs (future-proofing for downgrades).
     */
    public void testCreateIndexIfAbsentSync_IndexExistsWithNewerVersion_NoUpdate() throws IOException {
        // Setup: index exists with schema version 5 (newer than current 0)
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(true);

        IndexMetadata indexMetadata = mock(IndexMetadata.class);
        MappingMetadata mappingMetadata = mock(MappingMetadata.class);
        when(metadata.index(QUERY_SET.getIndexName())).thenReturn(indexMetadata);
        when(indexMetadata.mapping()).thenReturn(mappingMetadata);

        // Set explicit schema_version = 5 (newer than current)
        Map<String, Object> metaMap = new HashMap<>();
        metaMap.put(SearchRelevanceIndices.META_SCHEMA_VERSION_KEY, 5);
        Map<String, Object> mappingSource = new HashMap<>();
        mappingSource.put("_meta", metaMap);
        mappingSource.put("properties", new HashMap<>());
        when(mappingMetadata.sourceAsMap()).thenReturn(mappingSource);

        // Execute via putDoc
        QuerySet querySet = new QuerySet("test_id", "test_name", "test_description", "test_timestamp", "test_sampling", List.of());
        XContentBuilder xContentBuilder = querySet.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);

        IndexRequestBuilder indexRequestBuilder = mock(IndexRequestBuilder.class);
        when(pluginClient.prepareIndex(QUERY_SET.getIndexName())).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setId("test_id")).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setOpType(DocWriteRequest.OpType.CREATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setSource(xContentBuilder)).thenReturn(indexRequestBuilder);

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.putDoc("test_id", xContentBuilder, QUERY_SET, listener);

        // Verify: putMapping NOT called (version 5 >= current version 0)
        verify(indicesAdminClient, never()).create(any(CreateIndexRequest.class), any(ActionListener.class));
        verify(indicesAdminClient, never()).putMapping(any(PutMappingRequest.class), any(ActionListener.class));
    }

    /**
     * Test that when index exists with older schema_version than current,
     * mapping update IS triggered.
     * Note: This test simulates the scenario by setting index version to -2 (older than any valid version).
     * In real usage, this would happen when JSON schema_version is bumped (e.g., 0 -> 1).
     */
    public void testCreateIndexIfAbsentSync_IndexExistsWithOlderVersion_UpdatesMapping() throws IOException {
        // Setup: index exists with schema version -2 (older than current 0)
        // This simulates what happens when we bump JSON version from 0 to 1 and index still has 0
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(true);

        IndexMetadata indexMetadata = mock(IndexMetadata.class);
        MappingMetadata mappingMetadata = mock(MappingMetadata.class);
        when(metadata.index(QUERY_SET.getIndexName())).thenReturn(indexMetadata);
        when(indexMetadata.mapping()).thenReturn(mappingMetadata);

        // Set explicit schema_version = -2 (older than current version 0)
        Map<String, Object> metaMap = new HashMap<>();
        metaMap.put(SearchRelevanceIndices.META_SCHEMA_VERSION_KEY, -2);
        Map<String, Object> mappingSource = new HashMap<>();
        mappingSource.put("_meta", metaMap);
        mappingSource.put("properties", new HashMap<>());
        when(mappingMetadata.sourceAsMap()).thenReturn(mappingSource);

        // Mock putMapping to invoke listener (async 2-arg version)
        doAnswer(invocation -> {
            ActionListener<org.opensearch.action.support.clustermanager.AcknowledgedResponse> putListener = invocation.getArgument(1);
            putListener.onResponse(new org.opensearch.action.support.clustermanager.AcknowledgedResponse(true));
            return null;
        }).when(indicesAdminClient).putMapping(any(PutMappingRequest.class), any(ActionListener.class));

        // Execute via putDoc
        QuerySet querySet = new QuerySet("test_id", "test_name", "test_description", "test_timestamp", "test_sampling", List.of());
        XContentBuilder xContentBuilder = querySet.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);

        IndexRequestBuilder indexRequestBuilder = mock(IndexRequestBuilder.class);
        when(pluginClient.prepareIndex(QUERY_SET.getIndexName())).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setId("test_id")).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setOpType(DocWriteRequest.OpType.CREATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setSource(xContentBuilder)).thenReturn(indexRequestBuilder);

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);
        indicesManager.putDoc("test_id", xContentBuilder, QUERY_SET, listener);

        // Verify: putMapping WAS called (version -2 < current version 0)
        verify(indicesAdminClient, never()).create(any(CreateIndexRequest.class), any(ActionListener.class));
        verify(indicesAdminClient).putMapping(any(PutMappingRequest.class), any(ActionListener.class));
    }

    /**
     * Test that when putMapping fails, the error is logged but does not block the operation.
     * The mapping update is best-effort — reads work with old mapping, writes will retry.
     */
    public void testCreateIndexIfAbsentSync_MappingUpdateFails_ContinuesWithWarning() throws IOException {
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(true);

        IndexMetadata indexMetadata = mock(IndexMetadata.class);
        MappingMetadata mappingMetadata = mock(MappingMetadata.class);
        when(metadata.index(QUERY_SET.getIndexName())).thenReturn(indexMetadata);
        when(indexMetadata.mapping()).thenReturn(mappingMetadata);

        Map<String, Object> metaMap = new HashMap<>();
        metaMap.put(SearchRelevanceIndices.META_SCHEMA_VERSION_KEY, -1);
        Map<String, Object> mappingSource = new HashMap<>();
        mappingSource.put("_meta", metaMap);
        when(mappingMetadata.sourceAsMap()).thenReturn(mappingSource);

        // Mock putMapping to fail
        doAnswer(invocation -> {
            ActionListener<org.opensearch.action.support.clustermanager.AcknowledgedResponse> putListener = invocation.getArgument(1);
            putListener.onFailure(new RuntimeException("Mapping update failed"));
            return null;
        }).when(indicesAdminClient).putMapping(any(PutMappingRequest.class), any(ActionListener.class));

        QuerySet querySet = new QuerySet("test_id", "test_name", "test_description", "test_timestamp", "test_sampling", List.of());
        XContentBuilder xContentBuilder = querySet.toXContent(XContentFactory.jsonBuilder(), ToXContent.EMPTY_PARAMS);

        IndexRequestBuilder indexRequestBuilder = mock(IndexRequestBuilder.class);
        when(pluginClient.prepareIndex(QUERY_SET.getIndexName())).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setId("test_id")).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setOpType(DocWriteRequest.OpType.CREATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setRefreshPolicy(WriteRequest.RefreshPolicy.IMMEDIATE)).thenReturn(indexRequestBuilder);
        when(indexRequestBuilder.setSource(xContentBuilder)).thenReturn(indexRequestBuilder);

        @SuppressWarnings("unchecked")
        ActionListener<SearchResponse> listener = mock(ActionListener.class);

        // Should NOT throw — mapping update failure is best-effort
        indicesManager.putDoc("test_id", xContentBuilder, QUERY_SET, listener);

        // Verify putMapping was attempted
        verify(indicesAdminClient).putMapping(any(PutMappingRequest.class), any(ActionListener.class));
    }

    // ==================== Async createIndexIfAbsent with Retry Tests ====================

    /**
     * Test that when index exists with older version, mapping update succeeds on first attempt.
     */
    public void testCreateIndexIfAbsent_MappingUpdateSucceedsOnFirstAttempt() {
        // Setup: index exists with older schema version
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(true);

        IndexMetadata indexMetadata = mock(IndexMetadata.class);
        MappingMetadata mappingMetadata = mock(MappingMetadata.class);
        when(metadata.index(QUERY_SET.getIndexName())).thenReturn(indexMetadata);
        when(indexMetadata.mapping()).thenReturn(mappingMetadata);

        // Set explicit schema_version = -1 (older than current version 0)
        Map<String, Object> metaMap = new HashMap<>();
        metaMap.put(SearchRelevanceIndices.META_SCHEMA_VERSION_KEY, -1);
        Map<String, Object> mappingSource = new HashMap<>();
        mappingSource.put("_meta", metaMap);
        when(mappingMetadata.sourceAsMap()).thenReturn(mappingSource);

        // Mock successful putMapping (async 2-arg version used by updateMappingSync)
        doAnswer(invocation -> {
            ActionListener<org.opensearch.action.support.clustermanager.AcknowledgedResponse> putListener = invocation.getArgument(1);
            putListener.onResponse(new org.opensearch.action.support.clustermanager.AcknowledgedResponse(true));
            return null;
        }).when(indicesAdminClient).putMapping(any(PutMappingRequest.class), any(ActionListener.class));

        StepListener<Void> stepListener = new StepListener<>();
        indicesManager.createIndexIfAbsent(QUERY_SET, stepListener);

        // Verify: putMapping was called once
        verify(indicesAdminClient).putMapping(any(PutMappingRequest.class), any(ActionListener.class));

        // Verify: stepListener was called with success (no exception)
        assertNull(stepListener.result());
    }

    /**
     * Test that when mapping update fails all 3 retries, stepListener.onFailure is called.
     */
    public void testCreateIndexIfAbsent_MappingUpdateFailsAfterRetries_ServiceFails() {
        // Setup: index exists with older schema version
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(true);

        IndexMetadata indexMetadata = mock(IndexMetadata.class);
        MappingMetadata mappingMetadata = mock(MappingMetadata.class);
        when(metadata.index(QUERY_SET.getIndexName())).thenReturn(indexMetadata);
        when(indexMetadata.mapping()).thenReturn(mappingMetadata);

        // Set explicit schema_version = -1 (older than current version 0)
        Map<String, Object> metaMap = new HashMap<>();
        metaMap.put(SearchRelevanceIndices.META_SCHEMA_VERSION_KEY, -1);
        Map<String, Object> mappingSource = new HashMap<>();
        mappingSource.put("_meta", metaMap);
        when(mappingMetadata.sourceAsMap()).thenReturn(mappingSource);

        // Mock putMapping to always fail (async 2-arg version)
        doAnswer(invocation -> {
            ActionListener<org.opensearch.action.support.clustermanager.AcknowledgedResponse> putListener = invocation.getArgument(1);
            putListener.onFailure(new RuntimeException("Mapping update failed"));
            return null;
        }).when(indicesAdminClient).putMapping(any(PutMappingRequest.class), any(ActionListener.class));

        StepListener<Void> stepListener = new StepListener<>();
        indicesManager.createIndexIfAbsent(QUERY_SET, stepListener);

        // Verify: putMapping was called 3 times (initial + 2 retries)
        verify(indicesAdminClient, org.mockito.Mockito.times(3)).putMapping(any(PutMappingRequest.class), any(ActionListener.class));

        // Verify: stepListener was called with failure
        try {
            stepListener.result();
            fail("Expected exception from stepListener");
        } catch (Exception e) {
            assertTrue(e instanceof SearchRelevanceException);
            assertTrue(e.getMessage().contains("Failed to update mapping"));
            assertTrue(e.getMessage().contains("after 3 attempts"));
        }
    }

    /**
     * Test that when schema version check fails, stepListener.onFailure is called.
     */
    public void testCreateIndexIfAbsent_SchemaVersionCheckFails_ServiceFails() {
        // Setup: index exists but getExistingSchemaVersion throws exception
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(true);

        IndexMetadata indexMetadata = mock(IndexMetadata.class);
        when(metadata.index(QUERY_SET.getIndexName())).thenReturn(indexMetadata);
        when(indexMetadata.mapping()).thenReturn(null); // This will cause exception in getExistingSchemaVersion

        StepListener<Void> stepListener = new StepListener<>();
        indicesManager.createIndexIfAbsent(QUERY_SET, stepListener);

        // Verify: putMapping was NOT called (failed before getting there)
        verify(indicesAdminClient, never()).putMapping(any(PutMappingRequest.class), any(ActionListener.class));

        // Verify: stepListener was called with failure
        try {
            stepListener.result();
            fail("Expected exception from stepListener");
        } catch (Exception e) {
            assertTrue(e instanceof SearchRelevanceException);
            assertTrue(e.getMessage().contains("Failed to check schema version"));
        }
    }

    /**
     * Test that when index exists with same version, no mapping update and stepListener succeeds.
     */
    public void testCreateIndexIfAbsent_SameVersion_NoUpdateAndSucceeds() {
        // Setup: index exists with same schema version as current
        when(metadata.hasIndex(QUERY_SET.getIndexName())).thenReturn(true);

        IndexMetadata indexMetadata = mock(IndexMetadata.class);
        MappingMetadata mappingMetadata = mock(MappingMetadata.class);
        when(metadata.index(QUERY_SET.getIndexName())).thenReturn(indexMetadata);
        when(indexMetadata.mapping()).thenReturn(mappingMetadata);

        // Set explicit schema_version = 0 (same as current)
        Map<String, Object> metaMap = new HashMap<>();
        metaMap.put(SearchRelevanceIndices.META_SCHEMA_VERSION_KEY, QUERY_SET.getSchemaVersion());
        Map<String, Object> mappingSource = new HashMap<>();
        mappingSource.put("_meta", metaMap);
        when(mappingMetadata.sourceAsMap()).thenReturn(mappingSource);

        StepListener<Void> stepListener = new StepListener<>();
        indicesManager.createIndexIfAbsent(QUERY_SET, stepListener);

        // Verify: putMapping was NOT called (versions are same)
        verify(indicesAdminClient, never()).putMapping(any(PutMappingRequest.class), any(ActionListener.class));

        // Verify: stepListener was called with success
        assertNull(stepListener.result());
    }

    // ==================== patchDoc Tests ====================

    public void testPatchDocWhenSucceeded() {
        String docId = "test_id";
        Map<String, Object> updates = Map.of("name", "New Name", "description", "New Description");

        doAnswer(invocation -> {
            ActionListener<org.opensearch.action.update.UpdateResponse> listener = invocation.getArgument(1);
            org.opensearch.action.update.UpdateResponse updateResponse = mock(org.opensearch.action.update.UpdateResponse.class);
            when(updateResponse.getId()).thenReturn(docId);
            listener.onResponse(updateResponse);
            return null;
        }).when(pluginClient).update(any(org.opensearch.action.update.UpdateRequest.class), any(ActionListener.class));

        @SuppressWarnings("unchecked")
        ActionListener<org.opensearch.action.update.UpdateResponse> listener = mock(ActionListener.class);
        indicesManager.patchDoc(docId, updates, QUERY_SET, listener);

        verify(pluginClient).update(any(org.opensearch.action.update.UpdateRequest.class), any(ActionListener.class));
    }

    public void testPatchDocWithNullDocId() {
        Map<String, Object> updates = Map.of("name", "New Name");

        @SuppressWarnings("unchecked")
        ActionListener<org.opensearch.action.update.UpdateResponse> listener = mock(ActionListener.class);
        indicesManager.patchDoc(null, updates, QUERY_SET, listener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exceptionCaptor.capture());
        assertTrue(exceptionCaptor.getValue() instanceof SearchRelevanceException);
        assertTrue(exceptionCaptor.getValue().getMessage().contains("Document ID cannot be null"));
    }

    public void testPatchDocWithEmptyUpdates() {
        @SuppressWarnings("unchecked")
        ActionListener<org.opensearch.action.update.UpdateResponse> listener = mock(ActionListener.class);
        indicesManager.patchDoc("test_id", Map.of(), QUERY_SET, listener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exceptionCaptor.capture());
        assertTrue(exceptionCaptor.getValue() instanceof SearchRelevanceException);
        assertTrue(exceptionCaptor.getValue().getMessage().contains("Updates map cannot be null"));
    }

    public void testPatchDocWithNullIndex() {
        Map<String, Object> updates = Map.of("name", "New Name");

        @SuppressWarnings("unchecked")
        ActionListener<org.opensearch.action.update.UpdateResponse> listener = mock(ActionListener.class);
        indicesManager.patchDoc("test_id", updates, null, listener);

        ArgumentCaptor<Exception> exceptionCaptor = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(exceptionCaptor.capture());
        assertTrue(exceptionCaptor.getValue() instanceof SearchRelevanceException);
        assertTrue(exceptionCaptor.getValue().getMessage().contains("Index cannot be null"));
    }

    public void testDeleteByQueryRunsAsThePluginSubjectOnEveryIndex() {
        for (SearchRelevanceIndices index : SearchRelevanceIndices.values()) {
            Client plugin = mock(Client.class);
            SearchRelevanceIndicesManager manager = new SearchRelevanceIndicesManager(clusterService, client, plugin);
            @SuppressWarnings("unchecked")
            ActionListener<BulkByScrollResponse> listener = mock(ActionListener.class);

            manager.deleteByQuery("experiment-id", "experimentId", index, listener);

            ArgumentCaptor<DeleteByQueryRequest> request = ArgumentCaptor.forClass(DeleteByQueryRequest.class);
            verify(plugin).execute(eq(DeleteByQueryAction.INSTANCE), request.capture(), same(listener));
            assertArrayEquals(index.getIndexName(), new String[] { index.getIndexName() }, request.getValue().indices());
            assertEquals(QueryBuilders.termQuery("experimentId", "experiment-id"), request.getValue().getSearchRequest().source().query());
        }
        verifyNoInteractions(client);
    }

    public void testGetDocByDocIdSyncSearchesAsThePluginSubject() {
        Client plugin = mock(Client.class);
        @SuppressWarnings("unchecked")
        org.opensearch.common.action.ActionFuture<SearchResponse> future = mock(org.opensearch.common.action.ActionFuture.class);
        SearchResponse response = mock(SearchResponse.class);
        when(future.actionGet()).thenReturn(response);
        when(plugin.search(any(SearchRequest.class))).thenReturn(future);
        SearchRelevanceIndicesManager manager = new SearchRelevanceIndicesManager(clusterService, client, plugin);

        assertSame(response, manager.getDocByDocIdSync("doc-id", QUERY_SET));

        ArgumentCaptor<SearchRequest> request = ArgumentCaptor.forClass(SearchRequest.class);
        verify(plugin).search(request.capture());
        assertArrayEquals(new String[] { QUERY_SET.getIndexName() }, request.getValue().indices());
        assertEquals(QueryBuilders.termQuery("_id", "doc-id"), request.getValue().source().query());
        verifyNoInteractions(client);
    }

    public void testDeleteByQueryOnSystemIndexRunsOutsideTheCallerContextAndAnswersInIt() throws Exception {
        ThreadContext threadContext = new ThreadContext(Settings.EMPTY);
        ThreadPool threadPool = mock(ThreadPool.class);
        when(threadPool.getThreadContext()).thenReturn(threadContext);
        Client nodeClient = mock(Client.class);
        when(nodeClient.settings()).thenReturn(Settings.EMPTY);
        when(nodeClient.threadPool()).thenReturn(threadPool);
        AtomicReference<String> callerSeenByDelete = new AtomicReference<>("not called");
        AtomicReference<ActionListener<BulkByScrollResponse>> sentListener = new AtomicReference<>();
        doAnswer(invocation -> {
            callerSeenByDelete.set(threadContext.getHeader("caller"));
            sentListener.set(invocation.getArgument(2));
            return null;
        }).when(nodeClient).execute(eq(DeleteByQueryAction.INSTANCE), any(DeleteByQueryRequest.class), any());
        PluginClient plugin = new PluginClient(nodeClient);
        plugin.setSubject(new StashingSubject(threadContext));
        SearchRelevanceIndicesManager manager = new SearchRelevanceIndicesManager(clusterService, client, plugin);

        CompletableFuture<String> callerSeenByListener = new CompletableFuture<>();
        ActionListener<BulkByScrollResponse> listener = ActionListener.wrap(
            response -> callerSeenByListener.complete(threadContext.getHeader("caller")),
            callerSeenByListener::completeExceptionally
        );
        try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
            threadContext.putHeader("caller", "caller");
            manager.deleteByQuery("experiment-id", "experimentId", SCHEDULED_EXPERIMENT_HISTORY, listener);
            assertEquals("the caller's context is back after the call", "caller", threadContext.getHeader("caller"));
        }
        assertNotNull("the delete was sent to the node client", sentListener.get());
        assertNull("the delete must not run in the caller's context", callerSeenByDelete.get());

        // Answer from a thread whose context does not carry the caller header, as a responding thread would.
        ExecutorService responder = Executors.newSingleThreadExecutor();
        try {
            responder.execute(() -> sentListener.get().onResponse(mock(BulkByScrollResponse.class)));
            assertEquals("the listener runs in the caller's context", "caller", callerSeenByListener.get(10, TimeUnit.SECONDS));
        } finally {
            responder.shutdownNow();
            responder.awaitTermination(10, TimeUnit.SECONDS);
        }
    }

    /** Stands in for the plugin subject, stashing and restoring the context around its body as the real subjects do. */
    private static final class StashingSubject implements PluginSubject {

        private final ThreadContext threadContext;

        StashingSubject(ThreadContext threadContext) {
            this.threadContext = threadContext;
        }

        @Override
        public Principal getPrincipal() {
            return () -> "plugin:test";
        }

        @Override
        public <E extends Exception> void runAs(CheckedRunnable<E> runnable) throws E {
            try (ThreadContext.StoredContext ignored = threadContext.stashContext()) {
                runnable.run();
            }
        }
    }
}
