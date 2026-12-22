/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.utils;

import static org.opensearch.searchrelevance.utils.ExperimentSearchCheck.refusedPart;

import java.util.Map;

import org.opensearch.common.unit.TimeValue;
import org.opensearch.core.ParseField;
import org.opensearch.index.query.BoolQueryBuilder;
import org.opensearch.index.query.ConstantScoreQueryBuilder;
import org.opensearch.index.query.DisMaxQueryBuilder;
import org.opensearch.index.query.MoreLikeThisQueryBuilder;
import org.opensearch.index.query.QueryBuilder;
import org.opensearch.index.query.QueryBuilders;
import org.opensearch.index.query.TermQueryBuilder;
import org.opensearch.index.query.TermsQueryBuilder;
import org.opensearch.index.query.WrapperQueryBuilder;
import org.opensearch.indices.TermsLookup;
import org.opensearch.script.Script;
import org.opensearch.search.aggregations.AggregationBuilders;
import org.opensearch.search.builder.PointInTimeBuilder;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.search.collapse.CollapseBuilder;
import org.opensearch.search.fetch.subphase.highlight.HighlightBuilder;
import org.opensearch.search.rescore.QueryRescorerBuilder;
import org.opensearch.search.slice.SliceBuilder;
import org.opensearch.search.sort.NestedSortBuilder;
import org.opensearch.search.sort.SortBuilders;
import org.opensearch.search.sort.SortOrder;
import org.opensearch.search.suggest.SuggestBuilder;
import org.opensearch.search.suggest.SuggestBuilders;
import org.opensearch.test.OpenSearchTestCase;

/** Tests the allowlist the experiment search applies to a caller's search source. */
public class ExperimentSearchCheckTests extends OpenSearchTestCase {

    private static TermsQueryBuilder lookup() {
        return new TermsQueryBuilder("name", new TermsLookup("other", "1", "vals"));
    }

    private static SearchSourceBuilder query(QueryBuilder query) {
        return new SearchSourceBuilder().query(query);
    }

    /** No source and an empty source are accepted. */
    public void testAnEmptySourceIsAccepted() {
        assertTrue(refusedPart(null).isEmpty());
        assertTrue(refusedPart(new SearchSourceBuilder()).isEmpty());
    }

    /** The shapes the docs and the test scripts use are accepted, with every accepted source field set. */
    public void testTheDocumentedSearchesAreAccepted() {
        assertTrue(refusedPart(documentedSource()).isEmpty());
    }

    private static SearchSourceBuilder documentedSource() {
        return new SearchSourceBuilder().query(
            QueryBuilders.boolQuery()
                .must(QueryBuilders.termQuery("type", "HYBRID_OPTIMIZER"))
                .must(QueryBuilders.termQuery("status", "COMPLETED"))
        )
            .from(10)
            .size(10)
            .sort(SortBuilders.fieldSort("timestamp").order(SortOrder.DESC))
            .sort(SortBuilders.scoreSort())
            .fetchSource(null, new String[] { "results" })
            .trackTotalHitsUpTo(1000)
            .timeout(TimeValue.timeValueSeconds(5));
    }

    /** Each accepted query type is accepted, alone and inside bool, constant_score and dis_max. */
    public void testEachAcceptedQueryTypeIsAccepted() {
        QueryBuilder[] accepted = {
            QueryBuilders.matchAllQuery(),
            new org.opensearch.index.query.MatchNoneQueryBuilder(),
            QueryBuilders.matchQuery("f", "v"),
            QueryBuilders.matchPhraseQuery("f", "v"),
            QueryBuilders.matchPhrasePrefixQuery("f", "v"),
            QueryBuilders.multiMatchQuery("v", "f", "g"),
            QueryBuilders.termQuery("f", "v"),
            QueryBuilders.termsQuery("f", "a", "b"),
            QueryBuilders.rangeQuery("f").gte(1),
            QueryBuilders.existsQuery("f"),
            QueryBuilders.idsQuery().addIds("1"),
            QueryBuilders.prefixQuery("f", "v"),
            QueryBuilders.wildcardQuery("f", "v*"),
            QueryBuilders.queryStringQuery("f:v"),
            QueryBuilders.simpleQueryStringQuery("v") };
        for (QueryBuilder query : accepted) {
            assertTrue(query.getName(), refusedPart(query(query)).isEmpty());
            assertTrue(query.getName(), refusedPart(query(QueryBuilders.boolQuery().filter(query))).isEmpty());
            assertTrue(query.getName(), refusedPart(query(new ConstantScoreQueryBuilder(query))).isEmpty());
            assertTrue(query.getName(), refusedPart(query(new DisMaxQueryBuilder().add(query))).isEmpty());
        }
    }

    /** A terms lookup is refused, also nested in every clause of bool and in constant_score and dis_max. */
    public void testATermsLookupIsRefusedWherever() {
        assertEquals("terms query with a lookup", refusedPart(query(lookup())).orElseThrow());
        BoolQueryBuilder[] bools = {
            QueryBuilders.boolQuery().must(lookup()),
            QueryBuilders.boolQuery().should(lookup()),
            QueryBuilders.boolQuery().mustNot(lookup()),
            QueryBuilders.boolQuery().filter(lookup()),
            QueryBuilders.boolQuery().filter(QueryBuilders.boolQuery().must(QueryBuilders.matchAllQuery()).should(lookup())) };
        for (BoolQueryBuilder bool : bools) {
            assertTrue(bool.toString(), refusedPart(query(bool)).isPresent());
        }
        assertTrue(refusedPart(query(new ConstantScoreQueryBuilder(lookup()))).isPresent());
        assertTrue(refusedPart(query(new DisMaxQueryBuilder().add(QueryBuilders.matchAllQuery()).add(lookup()))).isPresent());
    }

    /** Query types outside the list are refused by name, including ones that are rewritten into another query. */
    public void testOtherQueryTypesAreRefused() {
        QueryBuilder[] refused = {
            new MoreLikeThisQueryBuilder(new String[] { "f" }, new String[] { "text" }, null),
            new WrapperQueryBuilder("{\"match_all\":{}}"),
            new org.opensearch.index.query.TemplateQueryBuilder(Map.of("match_all", Map.of())),
            QueryBuilders.nestedQuery("p", QueryBuilders.matchAllQuery(), org.apache.lucene.search.join.ScoreMode.None),
            QueryBuilders.functionScoreQuery(QueryBuilders.matchAllQuery()),
            QueryBuilders.boostingQuery(QueryBuilders.matchAllQuery(), QueryBuilders.matchAllQuery()),
            QueryBuilders.scriptQuery(new Script("true")),
            QueryBuilders.fuzzyQuery("f", "v"),
            QueryBuilders.regexpQuery("f", "v.*") };
        for (QueryBuilder query : refused) {
            assertEquals("query [" + query.getName() + "]", refusedPart(query(query)).orElseThrow());
            assertTrue(query.getName(), refusedPart(query(QueryBuilders.boolQuery().must(query))).isPresent());
        }
    }

    private static final String QUERY_TYPES = "query types: bool, constant_score, dis_max, exists, ids, match, match_all, match_none, "
        + "match_phrase, match_phrase_prefix, multi_match, prefix, query_string, range, simple_query_string, term, "
        + "terms without a lookup, wildcard";

    private static String message(SearchSourceBuilder source) {
        return ExperimentSearchCheck.refusal(source).orElseThrow().message();
    }

    /** A refused query names the accepted query types, including for a refused clause inside an accepted query. */
    public void testARefusedQueryNamesTheAcceptedQueryTypes() {
        String prefix = "The experiment search does not support ";
        assertEquals(
            prefix + "query [nested]; use only these " + QUERY_TYPES,
            message(query(QueryBuilders.nestedQuery("p", QueryBuilders.matchAllQuery(), org.apache.lucene.search.join.ScoreMode.None)))
        );
        assertEquals(prefix + "terms query with a lookup; use only these " + QUERY_TYPES, message(query(lookup())));
        assertEquals(
            prefix + "query [fuzzy]; use only these " + QUERY_TYPES,
            message(query(QueryBuilders.boolQuery().must(QueryBuilders.fuzzyQuery("f", "v"))))
        );
    }

    /** A refused sort names the accepted sort kinds. */
    public void testARefusedSortNamesTheAcceptedSortKinds() {
        String accepted = "; use only these sort kinds: _score, field sort without nested options";
        assertEquals(
            "The experiment search does not support sort [_geo_distance]" + accepted,
            message(new SearchSourceBuilder().sort(SortBuilders.geoDistanceSort("loc", 0, 0)))
        );
        assertEquals(
            "The experiment search does not support sort [field_sort] with nested options" + accepted,
            message(new SearchSourceBuilder().sort(SortBuilders.fieldSort("f").setNestedSort(new NestedSortBuilder("p"))))
        );
    }

    /** A refused source field names the accepted source fields. */
    public void testARefusedFieldNamesTheAcceptedFields() {
        assertEquals(
            "The experiment search does not support source field [post_filter]; "
                + "use only these source fields: _source, from, query, size, sort, timeout, track_total_hits",
            message(new SearchSourceBuilder().postFilter(QueryBuilders.matchAllQuery()))
        );
    }

    /** A subclass of an accepted query type, as a plugin could register, is refused. */
    public void testASubclassOfAnAcceptedQueryIsRefused() {
        TermQueryBuilder subclass = new TermQueryBuilder("f", "v") {
        };
        assertTrue(refusedPart(query(subclass)).isPresent());
    }

    private static SearchSourceBuilder[] sourcesWithOtherFields() {
        return new SearchSourceBuilder[] {
            new SearchSourceBuilder().postFilter(QueryBuilders.matchAllQuery()),
            new SearchSourceBuilder().aggregation(AggregationBuilders.terms("t").field("f")),
            new SearchSourceBuilder().addRescorer(new QueryRescorerBuilder(QueryBuilders.matchAllQuery())),
            new SearchSourceBuilder().suggest(new SuggestBuilder().addSuggestion("s", SuggestBuilders.termSuggestion("f").text("v"))),
            new SearchSourceBuilder().highlighter(new HighlightBuilder().field("f")),
            new SearchSourceBuilder().collapse(new CollapseBuilder("f")),
            new SearchSourceBuilder().scriptField("s", new Script("1")),
            new SearchSourceBuilder().pipeline("my-pipeline"),
            new SearchSourceBuilder().minScore(1f),
            new SearchSourceBuilder().explain(true),
            new SearchSourceBuilder().storedField("f"),
            new SearchSourceBuilder().docValueField("f"),
            new SearchSourceBuilder().indexBoost("i", 2f),
            new SearchSourceBuilder().searchAfter(new Object[] { 1 }),
            new SearchSourceBuilder().terminateAfter(5),
            new SearchSourceBuilder().profile(true) };
    }

    /** Every source field outside the list is refused. */
    public void testOtherSourceFieldsAreRefused() {
        for (SearchSourceBuilder source : sourcesWithOtherFields()) {
            assertTrue(source.toString(), refusedPart(source).isPresent());
        }
    }

    /** The copy carries every accepted part, and the accepted parts are the accepted fields. */
    public void testTheCopyCarriesEveryAcceptedPart() throws java.io.IOException {
        SearchSourceBuilder copy = ExperimentSearchCheck.acceptedParts(documentedSource());
        assertEquals(documentedSource().toString(), copy.toString());
        assertEquals(
            ExperimentSearchCheck.ACCEPTED_FIELDS,
            org.opensearch.common.xcontent.XContentHelper.convertToMap(
                org.opensearch.core.common.bytes.BytesReference.bytes(
                    copy.toXContent(
                        org.opensearch.common.xcontent.XContentFactory.jsonBuilder(),
                        org.opensearch.core.xcontent.ToXContent.EMPTY_PARAMS
                    )
                ),
                false,
                org.opensearch.core.xcontent.MediaTypeRegistry.JSON
            ).v2().keySet()
        );
    }

    /** The copy carries no other part, whether or not the check refuses it. */
    public void testTheCopyCarriesNoOtherPart() {
        for (SearchSourceBuilder source : sourcesWithOtherFields()) {
            assertEquals(source.toString(), "{}", ExperimentSearchCheck.acceptedParts(source).toString());
        }
        assertEquals("{}", ExperimentSearchCheck.acceptedParts(null).toString());
    }

    /** An inline search pipeline is refused. */
    public void testAnInlineSearchPipelineIsRefused() {
        SearchSourceBuilder source = new SearchSourceBuilder().searchPipelineSource(
            Map.of("request_processors", java.util.List.of(Map.of("filter_query", Map.of("query", Map.of("match_all", Map.of())))))
        );
        assertEquals("source field [search_pipeline]", refusedPart(source).orElseThrow());
    }

    /** Sorts other than a plain field or the score are refused, and so is a nested field sort, which carries a filter. */
    public void testOnlyPlainSortsAreAccepted() {
        SearchSourceBuilder[] refused = {
            new SearchSourceBuilder().sort(
                SortBuilders.scriptSort(new Script("1"), org.opensearch.search.sort.ScriptSortBuilder.ScriptSortType.NUMBER)
            ),
            new SearchSourceBuilder().sort(SortBuilders.geoDistanceSort("loc", 0, 0)),
            new SearchSourceBuilder().sort(SortBuilders.fieldSort("f").setNestedSort(new NestedSortBuilder("p").setFilter(lookup()))),
            new SearchSourceBuilder().sort(SortBuilders.fieldSort("f").setNestedSort(new NestedSortBuilder("p"))) };
        for (SearchSourceBuilder source : refused) {
            assertTrue(source.toString(), refusedPart(source).isPresent());
        }
    }

    /** Source fields that only change what a hit carries, or how the search is run, are refused too. */
    public void testFetchAndExecutionFieldsAreRefused() {
        Map<String, SearchSourceBuilder> refused = new java.util.LinkedHashMap<>();
        refused.put("pit", new SearchSourceBuilder().pointInTimeBuilder(new PointInTimeBuilder("id")));
        refused.put("slice", new SearchSourceBuilder().slice(new SliceBuilder(0, 2)));
        refused.put("ext", new SearchSourceBuilder().ext(java.util.List.of(new TestExt())));
        refused.put("derived", new SearchSourceBuilder().derivedField("d", "keyword", new Script("emit('x')")));
        refused.put("version", new SearchSourceBuilder().version(true));
        refused.put("seq_no_primary_term", new SearchSourceBuilder().seqNoAndPrimaryTerm(true));
        refused.put("track_scores", new SearchSourceBuilder().trackScores(true));
        refused.put("stats", new SearchSourceBuilder().stats(java.util.List.of("group")));
        refused.put("include_named_queries_score", new SearchSourceBuilder().includeNamedQueriesScores(true));
        refused.put("verbose_pipeline", new SearchSourceBuilder().verbosePipeline(true));
        refused.forEach((field, source) -> assertEquals(field, "source field [" + field + "]", refusedPart(source).orElse("accepted")));
    }

    /** Empty parts have no effect and are accepted; the same parts with content are refused. */
    public void testEmptyPartsOfAParsedSourceAreAccepted() throws java.io.IOException {
        for (String json : new String[] { "{\"sort\":[]}", "{\"aggs\":{}}", "{\"ext\":{}}" }) {
            assertTrue(json, refusedPart(parse(json)).isEmpty());
        }
        assertEquals("source field [aggregations]", refusedPart(parse("{\"aggs\":{\"t\":{\"terms\":{\"field\":\"f\"}}}}")).orElseThrow());
    }

    /**
     * Pins the keys that the search source declares. The check reads the serialized source, so an option added by a
     * core upgrade fails here and is reviewed for whether {@code toXContent} writes it.
     */
    public void testTheSourceKeysAreTheReviewedOnes() throws IllegalAccessException {
        java.util.Set<String> keys = new java.util.TreeSet<>();
        for (java.lang.reflect.Field field : SearchSourceBuilder.class.getFields()) {
            if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) && field.getType() == ParseField.class) {
                keys.add(((ParseField) field.get(null)).getPreferredName());
            }
        }
        assertEquals(
            new java.util.TreeSet<>(
                java.util.List.of(
                    "_source",
                    "aggregations",
                    "aggs",
                    "collapse",
                    "derived",
                    "docvalue_fields",
                    "explain",
                    "ext",
                    "fields",
                    "from",
                    "highlight",
                    "ignore_failure",
                    "include_named_queries_score",
                    "indices_boost",
                    "min_score",
                    "pit",
                    "post_filter",
                    "profile",
                    "query",
                    "rescore",
                    "script",
                    "script_fields",
                    "search_after",
                    "search_pipeline",
                    "seq_no_primary_term",
                    "size",
                    "slice",
                    "sort",
                    "stats",
                    "stored_fields",
                    "suggest",
                    "terminate_after",
                    "timeout",
                    "track_scores",
                    "track_total_hits",
                    "verbose_pipeline",
                    "version"
                )
            ),
            keys
        );
    }

    private static SearchSourceBuilder parse(String json) throws java.io.IOException {
        org.opensearch.core.xcontent.NamedXContentRegistry registry = new org.opensearch.core.xcontent.NamedXContentRegistry(
            new org.opensearch.search.SearchModule(org.opensearch.common.settings.Settings.EMPTY, java.util.List.of()).getNamedXContents()
        );
        try (
            org.opensearch.core.xcontent.XContentParser parser = org.opensearch.common.xcontent.json.JsonXContent.jsonXContent.createParser(
                registry,
                org.opensearch.core.xcontent.DeprecationHandler.THROW_UNSUPPORTED_OPERATION,
                json
            )
        ) {
            return SearchSourceBuilder.fromXContent(parser);
        }
    }

    /** A minimal search extension, standing in for one a plugin registers. */
    private static final class TestExt extends org.opensearch.search.SearchExtBuilder {
        @Override
        public String getWriteableName() {
            return "test_ext";
        }

        @Override
        public void writeTo(org.opensearch.core.common.io.stream.StreamOutput out) {}

        @Override
        public org.opensearch.core.xcontent.XContentBuilder toXContent(
            org.opensearch.core.xcontent.XContentBuilder builder,
            org.opensearch.core.xcontent.ToXContent.Params params
        ) throws java.io.IOException {
            return builder.field("test_ext", true);
        }

        @Override
        public int hashCode() {
            return 1;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof TestExt;
        }
    }
}
