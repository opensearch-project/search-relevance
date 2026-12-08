/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.utils;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import org.opensearch.index.query.BoolQueryBuilder;
import org.opensearch.index.query.ConstantScoreQueryBuilder;
import org.opensearch.index.query.DisMaxQueryBuilder;
import org.opensearch.index.query.ExistsQueryBuilder;
import org.opensearch.index.query.IdsQueryBuilder;
import org.opensearch.index.query.MatchAllQueryBuilder;
import org.opensearch.index.query.MatchNoneQueryBuilder;
import org.opensearch.index.query.MatchPhrasePrefixQueryBuilder;
import org.opensearch.index.query.MatchPhraseQueryBuilder;
import org.opensearch.index.query.MatchQueryBuilder;
import org.opensearch.index.query.MultiMatchQueryBuilder;
import org.opensearch.index.query.PrefixQueryBuilder;
import org.opensearch.index.query.QueryBuilder;
import org.opensearch.index.query.QueryStringQueryBuilder;
import org.opensearch.index.query.RangeQueryBuilder;
import org.opensearch.index.query.SimpleQueryStringBuilder;
import org.opensearch.index.query.TermQueryBuilder;
import org.opensearch.index.query.TermsQueryBuilder;
import org.opensearch.index.query.WildcardQueryBuilder;
import org.opensearch.search.builder.SearchSourceBuilder;
import org.opensearch.search.sort.FieldSortBuilder;
import org.opensearch.search.sort.ScoreSortBuilder;
import org.opensearch.search.sort.SortBuilder;

/**
 * Accepts only the parts of a search source that the experiment search needs, and names the first part it refuses.
 * The experiment index is a system index, so this search runs with the plugin's permissions; an allowlist keeps
 * new query types, plugin queries and search pipelines from running with those permissions.
 */
public final class ExperimentSearchCheck {

    /** Queries without children. Matched by exact class, so a plugin subclass is not accepted. */
    private static final Set<Class<? extends QueryBuilder>> LEAF_QUERIES = Set.of(
        MatchAllQueryBuilder.class,
        MatchNoneQueryBuilder.class,
        MatchQueryBuilder.class,
        MatchPhraseQueryBuilder.class,
        MatchPhrasePrefixQueryBuilder.class,
        MultiMatchQueryBuilder.class,
        TermQueryBuilder.class,
        RangeQueryBuilder.class,
        ExistsQueryBuilder.class,
        IdsQueryBuilder.class,
        PrefixQueryBuilder.class,
        WildcardQueryBuilder.class,
        QueryStringQueryBuilder.class,
        SimpleQueryStringBuilder.class
    );

    private ExperimentSearchCheck() {}

    /**
     * Checks a search source against the allowlist.
     *
     * @param source the caller's search source; null is accepted
     * @return the name of the first refused part, or empty when the whole source is accepted
     */
    public static Optional<String> refusedPart(SearchSourceBuilder source) {
        if (source == null) {
            return Optional.empty();
        }
        // equals() does not compare an inline search pipeline, so it is checked on its own.
        if (source.searchPipelineSource() != null) {
            return Optional.of("search_pipeline");
        }
        if (source.sorts() != null) {
            for (SortBuilder<?> sort : source.sorts()) {
                if (isAcceptedSort(sort) == false) {
                    return Optional.of("sort [" + sort.getWriteableName() + "]");
                }
            }
        }
        if (source.query() != null) {
            Optional<String> refusedQuery = refusedQuery(source.query());
            if (refusedQuery.isPresent()) {
                return refusedQuery;
            }
        }
        if (onlyAcceptedFields(source).equals(source) == false) {
            return Optional.of("a source field other than query, from, size, sort, _source, track_total_hits and timeout");
        }
        return Optional.empty();
    }

    /** Copies the accepted fields only; the copy equals the source exactly when nothing else is set. */
    private static SearchSourceBuilder onlyAcceptedFields(SearchSourceBuilder source) {
        SearchSourceBuilder copy = new SearchSourceBuilder();
        if (source.query() != null) {
            copy.query(source.query());
        }
        if (source.from() >= 0) {
            copy.from(source.from());
        }
        if (source.size() >= 0) {
            copy.size(source.size());
        }
        if (source.sorts() != null) {
            source.sorts().forEach(copy::sort);
        }
        if (source.fetchSource() != null) {
            copy.fetchSource(source.fetchSource());
        }
        if (source.trackTotalHitsUpTo() != null) {
            copy.trackTotalHitsUpTo(source.trackTotalHitsUpTo());
        }
        if (source.timeout() != null) {
            copy.timeout(source.timeout());
        }
        return copy;
    }

    private static boolean isAcceptedSort(SortBuilder<?> sort) {
        if (sort.getClass() == ScoreSortBuilder.class) {
            return true;
        }
        if (sort.getClass() != FieldSortBuilder.class) {
            return false;
        }
        FieldSortBuilder fieldSort = (FieldSortBuilder) sort;
        // A nested sort carries its own filter query.
        @SuppressWarnings("deprecation")
        boolean hasNestedFilter = fieldSort.getNestedFilter() != null || fieldSort.getNestedPath() != null;
        return fieldSort.getNestedSort() == null && hasNestedFilter == false;
    }

    private static Optional<String> refusedQuery(QueryBuilder query) {
        Class<?> type = query.getClass();
        if (LEAF_QUERIES.contains(type)) {
            return Optional.empty();
        }
        if (type == TermsQueryBuilder.class) {
            return ((TermsQueryBuilder) query).termsLookup() == null ? Optional.empty() : Optional.of("terms query with a lookup");
        }
        if (type == BoolQueryBuilder.class) {
            BoolQueryBuilder bool = (BoolQueryBuilder) query;
            return firstRefused(List.of(bool.must(), bool.should(), bool.mustNot(), bool.filter()));
        }
        if (type == ConstantScoreQueryBuilder.class) {
            return refusedQuery(((ConstantScoreQueryBuilder) query).innerQuery());
        }
        if (type == DisMaxQueryBuilder.class) {
            return firstRefused(List.of(((DisMaxQueryBuilder) query).innerQueries()));
        }
        return Optional.of("query [" + query.getName() + "]");
    }

    private static Optional<String> firstRefused(List<List<QueryBuilder>> clauseLists) {
        for (List<QueryBuilder> clauses : clauseLists) {
            for (QueryBuilder clause : clauses) {
                Optional<String> refused = refusedQuery(clause);
                if (refused.isPresent()) {
                    return refused;
                }
            }
        }
        return Optional.empty();
    }
}
