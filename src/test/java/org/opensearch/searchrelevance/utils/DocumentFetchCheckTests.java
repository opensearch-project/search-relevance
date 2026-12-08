/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.utils;

import java.util.Map;

import org.apache.lucene.search.join.ScoreMode;
import org.opensearch.index.query.AbstractGeometryQueryBuilder;
import org.opensearch.index.query.BoolQueryBuilder;
import org.opensearch.index.query.BoostingQueryBuilder;
import org.opensearch.index.query.DisMaxQueryBuilder;
import org.opensearch.index.query.GeoShapeQueryBuilder;
import org.opensearch.index.query.InnerHitBuilder;
import org.opensearch.index.query.MatchAllQueryBuilder;
import org.opensearch.index.query.MoreLikeThisQueryBuilder;
import org.opensearch.index.query.NestedQueryBuilder;
import org.opensearch.index.query.QueryBuilder;
import org.opensearch.index.query.TermsQueryBuilder;
import org.opensearch.index.query.WrapperQueryBuilder;
import org.opensearch.index.query.functionscore.FunctionScoreQueryBuilder;
import org.opensearch.index.query.functionscore.ScoreFunctionBuilders;
import org.opensearch.index.query.functionscore.ScriptScoreQueryBuilder;
import org.opensearch.indices.TermsLookup;
import org.opensearch.script.Script;
import org.opensearch.search.aggregations.AggregationBuilders;
import org.opensearch.search.aggregations.bucket.filter.FiltersAggregator;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.search.collapse.CollapseBuilder;
import org.opensearch.search.fetch.subphase.highlight.HighlightBuilder;
import org.opensearch.search.rescore.QueryRescorerBuilder;
import org.opensearch.search.sort.NestedSortBuilder;
import org.opensearch.search.sort.SortBuilders;
import org.opensearch.search.suggest.SuggestBuilder;
import org.opensearch.search.suggest.SuggestBuilders;
import org.opensearch.test.OpenSearchTestCase;

/** Tests which queries read documents other than the ones they search while they are rewritten. */
public class DocumentFetchCheckTests extends OpenSearchTestCase {

    public void testAQueryThatOnlySearchesIsAllowed() {
        assertFalse(DocumentFetchCheck.containsDocumentFetch(null));
        assertFalse(DocumentFetchCheck.containsDocumentFetch(new MatchAllQueryBuilder()));
        assertFalse(DocumentFetchCheck.containsDocumentFetch(new TermsQueryBuilder("field", "a", "b")));
        assertFalse(
            DocumentFetchCheck.containsDocumentFetch(new MoreLikeThisQueryBuilder(new String[] { "field" }, new String[] { "text" }, null))
        );
        assertFalse(DocumentFetchCheck.containsDocumentFetch(new GeoShapeQueryBuilder("shape", new org.opensearch.geometry.Point(1, 1))));
    }

    public void testATermsLookupFetches() {
        assertTrue(DocumentFetchCheck.containsDocumentFetch(new TermsQueryBuilder("field", new TermsLookup("other", "1", "path"))));
    }

    public void testMoreLikeThisWithLikeOrUnlikeDocumentsFetches() {
        MoreLikeThisQueryBuilder.Item item = new MoreLikeThisQueryBuilder.Item("other", "1");
        assertTrue(
            DocumentFetchCheck.containsDocumentFetch(
                new MoreLikeThisQueryBuilder(new String[] { "field" }, null, new MoreLikeThisQueryBuilder.Item[] { item })
            )
        );
        assertTrue(
            DocumentFetchCheck.containsDocumentFetch(
                new MoreLikeThisQueryBuilder(new String[] { "field" }, new String[] { "text" }, null).unlike(
                    new MoreLikeThisQueryBuilder.Item[] { item }
                )
            )
        );
    }

    public void testAGeoShapeWithAnIndexedShapeFetches() {
        assertTrue(DocumentFetchCheck.containsDocumentFetch(new GeoShapeQueryBuilder("shape", "shape-id").indexedShapeIndex("other")));
    }

    public void testAnyGeometryQueryWithAnIndexedShapeFetches() {
        // A plugin shape query such as xy_shape shares the base class and its indexed shape lookup.
        assertTrue(DocumentFetchCheck.containsDocumentFetch(new PluginShapeQueryBuilder("shape", "shape-id")));
        assertTrue(
            DocumentFetchCheck.containsDocumentFetch(new BoolQueryBuilder().filter(new PluginShapeQueryBuilder("shape", "shape-id")))
        );
    }

    /** Stands for a geometry query that a plugin registers, as the geospatial plugin does with xy_shape. */
    private static final class PluginShapeQueryBuilder extends AbstractGeometryQueryBuilder<PluginShapeQueryBuilder> {
        PluginShapeQueryBuilder(String fieldName, String indexedShapeId) {
            super(fieldName, indexedShapeId);
        }

        @Override
        public String getWriteableName() {
            return "xy_shape";
        }

        @Override
        protected org.apache.lucene.search.Query buildShapeQuery(
            org.opensearch.index.query.QueryShardContext context,
            org.opensearch.index.mapper.MappedFieldType fieldType
        ) {
            throw new UnsupportedOperationException();
        }

        @Override
        protected void doShapeQueryXContent(org.opensearch.core.xcontent.XContentBuilder builder, Params params) {}

        @Override
        protected PluginShapeQueryBuilder newShapeQueryBuilder(String fieldName, org.opensearch.geometry.Geometry shape) {
            throw new UnsupportedOperationException();
        }

        @Override
        protected PluginShapeQueryBuilder newShapeQueryBuilder(
            String fieldName,
            java.util.function.Supplier<org.opensearch.geometry.Geometry> shapeSupplier,
            String indexedShapeId
        ) {
            throw new UnsupportedOperationException();
        }
    }

    public void testAWrapperQueryIsRefused() {
        assertTrue(DocumentFetchCheck.containsDocumentFetch(new WrapperQueryBuilder("{\"match_all\":{}}")));
    }

    public void testAFetchNestedInsideOtherQueriesIsFound() {
        TermsQueryBuilder lookup = new TermsQueryBuilder("field", new TermsLookup("other", "1", "path"));
        assertTrue(
            DocumentFetchCheck.containsDocumentFetch(
                new NestedQueryBuilder("rule", new BoolQueryBuilder().must(new MatchAllQueryBuilder()).filter(lookup), ScoreMode.Avg)
            )
        );
    }

    public void testFetchesInsideFunctionScoreBoostingAndScriptScoreAreFound() {
        assertTrue(
            DocumentFetchCheck.containsDocumentFetch(
                new FunctionScoreQueryBuilder(
                    new MatchAllQueryBuilder(),
                    new FunctionScoreQueryBuilder.FilterFunctionBuilder[] {
                        new FunctionScoreQueryBuilder.FilterFunctionBuilder(lookup(), ScoreFunctionBuilders.weightFactorFunction(2)) }
                )
            )
        );
        assertTrue(
            DocumentFetchCheck.containsDocumentFetch(
                new BoolQueryBuilder().must(new BoostingQueryBuilder(new MatchAllQueryBuilder(), new BoolQueryBuilder().filter(lookup())))
            )
        );
        assertTrue(
            DocumentFetchCheck.containsDocumentFetch(
                new BoolQueryBuilder().should(
                    new ScriptScoreQueryBuilder(new BoolQueryBuilder().must(new BoolQueryBuilder().filter(lookup())), new Script("1"))
                )
            )
        );
        assertFalse(
            DocumentFetchCheck.containsDocumentFetch(
                new FunctionScoreQueryBuilder(
                    new MatchAllQueryBuilder(),
                    new FunctionScoreQueryBuilder.FilterFunctionBuilder[] {
                        new FunctionScoreQueryBuilder.FilterFunctionBuilder(
                            new MatchAllQueryBuilder(),
                            ScoreFunctionBuilders.weightFactorFunction(2)
                        ) }
                )
            )
        );
    }

    public void testANestedInnerHitHighlightQueryIsFound() {
        InnerHitBuilder innerHit = new InnerHitBuilder().setHighlightBuilder(new HighlightBuilder().highlightQuery(lookup()));
        assertTrue(
            DocumentFetchCheck.containsDocumentFetch(
                new NestedQueryBuilder("rule", new MatchAllQueryBuilder(), ScoreMode.Avg).innerHit(innerHit)
            )
        );
    }

    public void testAPlainSourceIsAllowed() {
        assertFalse(DocumentFetchCheck.sourceContainsDocumentFetch(null));
        assertFalse(
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().query(new MatchAllQueryBuilder())
                    .postFilter(new MatchAllQueryBuilder())
                    .aggregation(
                        AggregationBuilders.filter("f", new MatchAllQueryBuilder())
                            .subAggregation(AggregationBuilders.terms("t").field("x"))
                    )
                    .sort(SortBuilders.fieldSort("x"))
                    .highlighter(new HighlightBuilder().field("x"))
            )
        );
    }

    public void testEachPartOfASourceIsChecked() {
        assertTrue("post filter", DocumentFetchCheck.sourceContainsDocumentFetch(new SearchSourceBuilder().postFilter(lookup())));
        assertTrue(
            "filter aggregation",
            DocumentFetchCheck.sourceContainsDocumentFetch(new SearchSourceBuilder().aggregation(AggregationBuilders.filter("f", lookup())))
        );
        assertTrue(
            "filters aggregation",
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().aggregation(AggregationBuilders.filters("f", new FiltersAggregator.KeyedFilter("k", lookup())))
            )
        );
        assertTrue(
            "adjacency matrix",
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().aggregation(AggregationBuilders.adjacencyMatrix("m", Map.of("k", lookup())))
            )
        );
        assertTrue(
            "significant terms background filter",
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().aggregation(AggregationBuilders.significantTerms("s").field("x").backgroundFilter(lookup()))
            )
        );
        assertTrue(
            "significant text background filter",
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().aggregation(AggregationBuilders.significantText("s", "x").backgroundFilter(lookup()))
            )
        );
        assertTrue(
            "nested sub aggregation",
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().aggregation(
                    AggregationBuilders.terms("t")
                        .field("x")
                        .subAggregation(AggregationBuilders.terms("u").field("y").subAggregation(AggregationBuilders.filter("f", lookup())))
                )
            )
        );
        assertTrue(
            "top hits sort",
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().aggregation(
                    AggregationBuilders.topHits("h")
                        .sort(SortBuilders.fieldSort("x").setNestedSort(new NestedSortBuilder("rule").setFilter(lookup())))
                )
            )
        );
        assertTrue(
            "top hits highlight",
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().aggregation(
                    AggregationBuilders.topHits("h").highlighter(new HighlightBuilder().highlightQuery(lookup()))
                )
            )
        );
        assertTrue(
            "rescore",
            DocumentFetchCheck.sourceContainsDocumentFetch(new SearchSourceBuilder().addRescorer(new QueryRescorerBuilder(lookup())))
        );
        assertTrue(
            "sort nested filter",
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().sort(
                    SortBuilders.fieldSort("x")
                        .setNestedSort(new NestedSortBuilder("a").setNestedSort(new NestedSortBuilder("a.b").setFilter(lookup())))
                )
            )
        );
        assertTrue(
            "highlight query",
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().highlighter(new HighlightBuilder().highlightQuery(lookup()))
            )
        );
        assertTrue(
            "field highlight query",
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().highlighter(
                    new HighlightBuilder().field(new HighlightBuilder.Field("x").highlightQuery(lookup()))
                )
            )
        );
        assertTrue(
            "collapse inner hits",
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().collapse(
                    new CollapseBuilder("x").setInnerHits(
                        new InnerHitBuilder("i").setHighlightBuilder(new HighlightBuilder().highlightQuery(lookup()))
                    )
                )
            )
        );
        assertTrue(
            "suggestions are refused",
            DocumentFetchCheck.sourceContainsDocumentFetch(
                new SearchSourceBuilder().suggest(new SuggestBuilder().addSuggestion("s", SuggestBuilders.termSuggestion("x").text("y")))
            )
        );
    }

    public void testQueriesKnownOnlyByNameFetch() {
        for (String name : new String[] { "percolate", "has_child", "has_parent" }) {
            // Real default methods, so visit() reports the query to the visitor as a real query does.
            QueryBuilder named = org.mockito.Mockito.mock(QueryBuilder.class, org.mockito.Mockito.CALLS_REAL_METHODS);
            org.mockito.Mockito.doReturn(name).when(named).getWriteableName();
            assertTrue(name, DocumentFetchCheck.containsDocumentFetch(named));
            assertTrue(name + " in a bool filter", DocumentFetchCheck.containsDocumentFetch(new BoolQueryBuilder().filter(named)));
        }
    }

    public void testAFetchInsideDisMaxIsFound() {
        assertTrue(DocumentFetchCheck.containsDocumentFetch(new DisMaxQueryBuilder().add(new MatchAllQueryBuilder()).add(lookup())));
    }

    private static TermsQueryBuilder lookup() {
        return new TermsQueryBuilder("field", new TermsLookup("other", "1", "path"));
    }
}
