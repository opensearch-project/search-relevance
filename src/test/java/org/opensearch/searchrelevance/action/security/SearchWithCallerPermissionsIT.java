/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.action.security;

import static org.opensearch.searchrelevance.common.PluginConstants.EXPERIMENTS_URI;
import static org.opensearch.searchrelevance.common.PluginConstants.JUDGMENTS_URL;
import static org.opensearch.searchrelevance.common.PluginConstants.QUERYSETS_URL;
import static org.opensearch.searchrelevance.common.PluginConstants.SEARCH_CONFIGURATIONS_URL;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import org.apache.hc.client5.http.auth.AuthScope;
import org.apache.hc.client5.http.auth.UsernamePasswordCredentials;
import org.apache.hc.client5.http.impl.auth.BasicCredentialsProvider;
import org.apache.hc.client5.http.impl.nio.PoolingAsyncClientConnectionManagerBuilder;
import org.apache.hc.client5.http.ssl.ClientTlsStrategyBuilder;
import org.apache.hc.client5.http.ssl.NoopHostnameVerifier;
import org.apache.hc.core5.http.HttpHost;
import org.apache.hc.core5.ssl.SSLContextBuilder;
import org.opensearch.client.Request;
import org.opensearch.client.Response;
import org.opensearch.client.ResponseException;
import org.opensearch.client.RestClient;
import org.opensearch.searchrelevance.BaseSearchRelevanceIT;
import org.opensearch.test.OpenSearchIntegTestCase;

import com.carrotsearch.randomizedtesting.annotations.ThreadLeakScope;

/**
 * Checks that the query set, judgment and search configuration search APIs run with the caller's own index permissions,
 * and that the experiment search refuses queries that read other documents.
 */
@ThreadLeakScope(ThreadLeakScope.Scope.NONE)
@OpenSearchIntegTestCase.ClusterScope(scope = OpenSearchIntegTestCase.Scope.SUITE)
public class SearchWithCallerPermissionsIT extends BaseSearchRelevanceIT {

    private static final String PASSWORD = "Caller-Search-Passw0rd!";
    private static final String READER = "sr_reader";
    private static final String NO_INDEX_READ = "sr_no_index_read";
    private static final String OTHER_INDEX = "caller-search-other";
    private static final String TERMS_LOOKUP = "{\"query\":{\"terms\":{\"name\":{\"index\":\""
        + OTHER_INDEX
        + "\",\"id\":\"1\",\"path\":\"vals\"}}}}";

    /** Creates the data and users; the REST client exists only once the test has started. */
    private void prepare() throws Exception {
        assumeTrue("needs the security plugin", isHttps());
        admin(
            "PUT",
            OTHER_INDEX,
            "{\"mappings\":{\"properties\":{\"vals\":{\"type\":\"keyword\"},\"name\":{\"type\":\"keyword\"}}}}",
            true
        );
        admin("PUT", OTHER_INDEX + "/_doc/1?refresh=true", "{\"vals\":[\"alpha\"],\"name\":\"alpha\"}", false);
        for (String name : List.of("alpha", "beta")) {
            admin(
                "PUT",
                QUERYSETS_URL,
                "{\"name\":\"" + name + "\",\"description\":\"d\",\"sampling\":\"manual\",\"querySetQueries\":[{\"queryText\":\"q\"}]}",
                false
            );
        }
        admin(
            "PUT",
            SEARCH_CONFIGURATIONS_URL,
            "{\"name\":\"sc\",\"index\":\"" + OTHER_INDEX + "\",\"query\":\"{\\\"query\\\": {\\\"match_all\\\": {}}}\"}",
            false
        );
        ClassLoader classLoader = getClass().getClassLoader();
        admin("PUT", JUDGMENTS_URL, Files.readString(Path.of(classLoader.getResource("judgment/ImportJudgments.json").toURI())), false);
        admin("POST", "search-relevance-*/_refresh", null, false);
        role(READER, "[{\"index_patterns\":[\"search-relevance-*\"],\"allowed_actions\":[\"indices:data/read/*\"]}]");
        role(NO_INDEX_READ, "[]");
    }

    /** A caller who can read the plugin's indices gets the query sets that match. */
    @SuppressWarnings("unchecked")
    public void testACallerWithReadOnTheIndexGetsResults() throws Exception {
        prepare();
        Response response = as(READER, "POST", QUERYSETS_URL + "/_search", "{\"query\":{\"term\":{\"name\":\"alpha\"}}}");
        assertEquals(200, response.getStatusLine().getStatusCode());
        List<Map<String, Object>> hits = hits(response);
        assertFalse(hits.isEmpty());
        for (Map<String, Object> hit : hits) {
            assertEquals("alpha", ((Map<String, Object>) hit.get("_source")).get("name"));
        }
    }

    /** Each of the three search APIs refuses a caller who has the API permission but cannot read its index. */
    public void testACallerWithoutReadOnTheIndexIsRefused() throws Exception {
        prepare();
        for (String url : List.of(QUERYSETS_URL, JUDGMENTS_URL, SEARCH_CONFIGURATIONS_URL)) {
            ResponseException e = expectThrows(ResponseException.class, () -> as(NO_INDEX_READ, "POST", url + "/_search", "{}"));
            assertEquals(url, 403, e.getResponse().getStatusLine().getStatusCode());
        }
    }

    /** A terms lookup is checked against the caller, so it cannot read an index the caller cannot read. */
    public void testATermsLookupOnAnIndexTheCallerCannotReadIsRefused() throws Exception {
        prepare();
        ResponseException direct = expectThrows(ResponseException.class, () -> as(READER, "GET", OTHER_INDEX + "/_search", null));
        assertEquals(403, direct.getResponse().getStatusLine().getStatusCode());
        ResponseException lookup = expectThrows(
            ResponseException.class,
            () -> as(READER, "POST", QUERYSETS_URL + "/_search", TERMS_LOOKUP)
        );
        assertEquals(403, lookup.getResponse().getStatusLine().getStatusCode());
    }

    /** The experiment search runs on a system index as the plugin, so it refuses a query that reads other documents. */
    public void testTheExperimentSearchRefusesATermsLookup() throws Exception {
        prepare();
        ResponseException e = expectThrows(ResponseException.class, () -> as(READER, "POST", EXPERIMENTS_URI + "/_search", TERMS_LOOKUP));
        assertEquals(400, e.getResponse().getStatusLine().getStatusCode());
        Response plain = as(READER, "POST", EXPERIMENTS_URI + "/_search", "{\"query\":{\"match_all\":{}}}");
        assertEquals(200, plain.getStatusLine().getStatusCode());
    }

    private void role(String user, String indexPermissions) throws Exception {
        admin(
            "PUT",
            "_plugins/_security/api/roles/" + user + "_role",
            "{\"cluster_permissions\":[\"cluster:admin/opensearch/search_relevance/*\"],\"index_permissions\":" + indexPermissions + "}",
            false
        );
        admin("PUT", "_plugins/_security/api/internalusers/" + user, "{\"password\":\"" + PASSWORD + "\"}", false);
        admin("PUT", "_plugins/_security/api/rolesmapping/" + user + "_role", "{\"users\":[\"" + user + "\"]}", false);
    }

    private void admin(String method, String path, String body, boolean ignoreExisting) throws Exception {
        Request request = new Request(method, path);
        if (body != null) {
            request.setJsonEntity(body);
        }
        try {
            client().performRequest(request);
        } catch (ResponseException e) {
            if (!ignoreExisting || e.getResponse().getStatusLine().getStatusCode() != 400) {
                throw e;
            }
        }
    }

    private Response as(String user, String method, String path, String body) throws Exception {
        Request request = new Request(method, path);
        if (body != null) {
            request.setJsonEntity(body);
        }
        try (RestClient userClient = clientFor(user)) {
            return userClient.performRequest(request);
        }
    }

    private RestClient clientFor(String user) {
        return RestClient.builder(getClusterHosts().toArray(new HttpHost[0])).setHttpClientConfigCallback(builder -> {
            BasicCredentialsProvider credentials = new BasicCredentialsProvider();
            credentials.setCredentials(new AuthScope(null, -1), new UsernamePasswordCredentials(user, PASSWORD.toCharArray()));
            try {
                return builder.setDefaultCredentialsProvider(credentials)
                    .setConnectionManager(
                        PoolingAsyncClientConnectionManagerBuilder.create()
                            .setTlsStrategy(
                                ClientTlsStrategyBuilder.create()
                                    .setHostnameVerifier(NoopHostnameVerifier.INSTANCE)
                                    .setSslContext(SSLContextBuilder.create().loadTrustMaterial(null, (chain, auth) -> true).build())
                                    .build()
                            )
                            .build()
                    );
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }).build();
    }

    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> hits(Response response) throws Exception {
        return (List<Map<String, Object>>) ((Map<String, Object>) entityAsMap(response).get("hits")).get("hits");
    }
}
