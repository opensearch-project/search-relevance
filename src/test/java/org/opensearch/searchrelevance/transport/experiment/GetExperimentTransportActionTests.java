/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.transport.experiment;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.opensearch.searchrelevance.util.TestUtils.indicesManager;
import static org.opensearch.searchrelevance.util.TestUtils.termsLookupQuery;

import org.junit.Before;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;
import org.opensearch.action.search.SearchResponse;
import org.opensearch.action.support.ActionFilters;
import org.opensearch.cluster.service.ClusterService;
import org.opensearch.core.action.ActionListener;
import org.opensearch.core.rest.RestStatus;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.searchrelevance.dao.ExperimentDao;
import org.opensearch.searchrelevance.exception.SearchRelevanceException;
import org.opensearch.searchrelevance.transport.OpenSearchDocRequest;
import org.opensearch.test.OpenSearchTestCase;
import org.opensearch.transport.TransportService;
import org.opensearch.transport.client.Client;

/** Tests that the experiment list request goes through the experiment search check. */
public class GetExperimentTransportActionTests extends OpenSearchTestCase {

    @Mock
    private ClusterService clusterService;
    @Mock
    private TransportService transportService;
    @Mock
    private ActionFilters actionFilters;
    @Mock
    private Client client;
    @Mock
    private Client pluginClient;
    @Mock
    private ActionListener<SearchResponse> listener;

    private GetExperimentTransportAction transportAction;

    @Before
    public void setup() {
        MockitoAnnotations.openMocks(this);
        transportAction = new GetExperimentTransportAction(
            clusterService,
            transportService,
            actionFilters,
            new ExperimentDao(indicesManager(client, pluginClient))
        );
    }

    /** A list request with a terms lookup fails with 400 and nothing is searched. */
    public void testAListRequestWithATermsLookupIsRefusedWithoutSearching() {
        OpenSearchDocRequest request = new OpenSearchDocRequest(new SearchSourceBuilder().query(termsLookupQuery()));

        transportAction.doExecute(null, request, listener);

        ArgumentCaptor<Exception> failure = ArgumentCaptor.forClass(Exception.class);
        verify(listener).onFailure(failure.capture());
        assertEquals(RestStatus.BAD_REQUEST, ((SearchRelevanceException) failure.getValue()).status());
        assertTrue(failure.getValue().getMessage(), failure.getValue().getMessage().contains("terms query with a lookup"));
        verifyNoInteractions(client, pluginClient);
    }
}
