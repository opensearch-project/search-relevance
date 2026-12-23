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
import static org.opensearch.searchrelevance.common.PluginConstants.JUDGMENT_INDEX;
import static org.opensearch.searchrelevance.common.PluginConstants.QUERYSETS_URL;
import static org.opensearch.searchrelevance.common.PluginConstants.QUERY_SET_INDEX;
import static org.opensearch.searchrelevance.common.PluginConstants.SEARCH_CONFIGURATIONS_URL;
import static org.opensearch.searchrelevance.common.PluginConstants.SEARCH_CONFIGURATION_INDEX;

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
import org.opensearch.searchrelevance.indices.SearchRelevanceIndices;
import org.opensearch.test.OpenSearchIntegTestCase;

import com.carrotsearch.randomizedtesting.annotations.ThreadLeakScope;

/**
 * Checks that the query set, judgment and search configuration search APIs run with the caller's own index permissions,
 * and that the experiment search accepts only the parts of a search it needs.
 */
@ThreadLeakScope(ThreadLeakScope.Scope.NONE)
@OpenSearchIntegTestCase.ClusterScope(scope = OpenSearchIntegTestCase.Scope.SUITE)
public class SearchWithCallerPermissionsIT extends BaseSearchRelevanceIT {

    private static final String PASSWORD = "Caller-Search-Passw0rd!";
    private static final String READER = "sr_reader";
    private static final String NO_INDEX_READ = "sr_no_index_read";
    private static final String LOOKUP_READER = "sr_lookup_reader";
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
        // The three search APIs need only indices:data/read/search on their three indices.
        role(
            READER,
            "[{\"index_patterns\":[\""
                + QUERY_SET_INDEX
                + "\",\""
                + JUDGMENT_INDEX
                + "\",\""
                + SEARCH_CONFIGURATION_INDEX
                + "\"],\"allowed_actions\":[\"indices:data/read/search\"]}]"
        );
        role(NO_INDEX_READ, "[]");
        role(
            LOOKUP_READER,
            "[{\"index_patterns\":[\"search-relevance-*\",\"caller-search-*\"],\"allowed_actions\":[\"indices:data/read/*\"]}]"
        );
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

    /** A caller who can also read the lookup index gets the matching query set, so the lookup runs as the caller. */
    @SuppressWarnings("unchecked")
    public void testATermsLookupOnAnIndexTheCallerCanReadSucceeds() throws Exception {
        prepare();
        Response response = as(LOOKUP_READER, "POST", QUERYSETS_URL + "/_search", TERMS_LOOKUP);
        assertEquals(200, response.getStatusLine().getStatusCode());
        List<Map<String, Object>> hits = hits(response);
        assertFalse(hits.isEmpty());
        for (Map<String, Object> hit : hits) {
            assertEquals("alpha", ((Map<String, Object>) hit.get("_source")).get("name"));
        }
    }

    /** A terms lookup on a missing index is the caller's 404, not an empty result. */
    public void testATermsLookupOnAMissingIndexIsNotFound() throws Exception {
        prepare();
        String missingLookup = TERMS_LOOKUP.replace(OTHER_INDEX, "caller-search-missing");
        ResponseException e = expectThrows(
            ResponseException.class,
            () -> as(LOOKUP_READER, "POST", QUERYSETS_URL + "/_search", missingLookup)
        );
        assertEquals(404, e.getResponse().getStatusLine().getStatusCode());
    }

    /** Each search API returns the documents of its own index and of no other. */
    public void testEachApiReturnsItsOwnDocuments() throws Exception {
        prepare();
        Map<String, SearchRelevanceIndices> apis = Map.of(
            QUERYSETS_URL,
            SearchRelevanceIndices.QUERY_SET,
            JUDGMENTS_URL,
            SearchRelevanceIndices.JUDGMENT,
            SEARCH_CONFIGURATIONS_URL,
            SearchRelevanceIndices.SEARCH_CONFIGURATION
        );
        for (Map.Entry<String, SearchRelevanceIndices> api : apis.entrySet()) {
            Response response = as(READER, "POST", api.getKey() + "/_search", "{}");
            assertEquals(api.getKey(), 200, response.getStatusLine().getStatusCode());
            List<Map<String, Object>> hits = hits(response);
            assertFalse(api.getKey(), hits.isEmpty());
            for (Map<String, Object> hit : hits) {
                assertEquals(api.getKey(), api.getValue().getIndexName(), hit.get("_index"));
            }
        }
    }

    /** The experiment search runs on a system index as the plugin, so it refuses every part of a search it does not need. */
    @SuppressWarnings("unchecked")
    public void testTheExperimentSearchRefusesPartsOutsideTheAllowlist() throws Exception {
        prepare();
        String fields = "; use only these source fields: _source, from, query, size, sort, timeout, track_total_hits";
        String queryTypes = "; use only these query types: bool, constant_score, dis_max, exists, ids, match, match_all, "
            + "match_none, match_phrase, match_phrase_prefix, multi_match, prefix, query_string, range, simple_query_string, "
            + "term, terms without a lookup, wildcard";
        Map<String, String> refused = Map.of(
            TERMS_LOOKUP,
            "terms query with a lookup" + queryTypes,
            "{\"post_filter\":{\"match_all\":{}}}",
            "source field [post_filter]" + fields,
            "{\"aggs\":{\"f\":{\"filter\":{\"match_all\":{}}}}}",
            "source field [aggregations]" + fields,
            "{\"query\":{\"match_all\":{}},\"search_pipeline\":{\"request_processors\":[{\"filter_query\":"
                + "{\"query\":{\"match_all\":{}}}}]}}",
            "source field [search_pipeline]" + fields,
            "{\"query\":{\"template\":{\"match_all\":{}}}}",
            "query [template]" + queryTypes,
            "{\"query\":{\"nested\":{\"path\":\"p\",\"query\":{\"match_all\":{}}}}}",
            "query [nested]" + queryTypes
        );
        for (Map.Entry<String, String> entry : refused.entrySet()) {
            ResponseException e = expectThrows(
                ResponseException.class,
                () -> as(READER, "POST", EXPERIMENTS_URI + "/_search", entry.getKey())
            );
            assertEquals(entry.getKey(), 400, e.getResponse().getStatusLine().getStatusCode());
            Map<String, Object> error = (Map<String, Object>) entityAsMap(e.getResponse()).get("error");
            assertEquals(entry.getKey(), "The experiment search does not support " + entry.getValue(), error.get("reason"));
        }
        Response plain = as(
            READER,
            "POST",
            EXPERIMENTS_URI + "/_search",
            "{\"query\":{\"bool\":{\"must\":[{\"term\":{\"status\":\"COMPLETED\"}}]}},\"size\":10}"
        );
        assertEquals(200, plain.getStatusLine().getStatusCode());
    }

    /** The experiment list API with size and sort parameters passes the check, for a field sort and for _score. */
    public void testTheExperimentListWithSortParametersSucceeds() throws Exception {
        prepare();
        for (String body : List.of(
            "{\"size\":5,\"sort\":{\"timestamp\":{\"order\":\"desc\"}}}",
            "{\"size\":5,\"sort\":{\"_score\":{\"order\":\"desc\"}}}"
        )) {
            Response response = as(READER, "GET", EXPERIMENTS_URI, body);
            assertEquals(body, 200, response.getStatusLine().getStatusCode());
        }
    }

    /** A syntax error in an accepted experiment query is the caller's error, so it is reported as 400, not 500. */
    public void testAnExperimentQueryWithASyntaxErrorIsABadRequest() throws Exception {
        prepare();
        // The first search creates the experiment index, so the second one reaches the shards.
        as(READER, "POST", EXPERIMENTS_URI + "/_search", "{}");
        ResponseException e = expectThrows(
            ResponseException.class,
            () -> as(READER, "POST", EXPERIMENTS_URI + "/_search", "{\"query\":{\"query_string\":{\"query\":\"status:(\"}}}")
        );
        assertEquals(400, e.getResponse().getStatusLine().getStatusCode());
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
