/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.utils;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import org.opensearch.common.xcontent.XContentFactory;
import org.opensearch.common.xcontent.XContentHelper;
import org.opensearch.core.common.bytes.BytesReference;
import org.opensearch.core.xcontent.MediaTypeRegistry;
import org.opensearch.core.xcontent.ToXContent;
import org.opensearch.core.xcontent.XContentBuilder;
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

    /** Top-level source fields the experiment search accepts, as the source writes them. */
    static final Set<String> ACCEPTED_FIELDS = Set.of("query", "from", "size", "sort", "_source", "track_total_hits", "timeout");

    /** The accepted fields as a sorted, comma-separated list, for messages. */
    static final String ACCEPTED_FIELDS_TEXT = String.join(", ", new TreeSet<>(ACCEPTED_FIELDS));

    private ExperimentSearchCheck() {}

    /**
     * A part of a search source that the experiment search refuses.
     *
     * @param part names the refused part
     */
    public record Refusal(String part) {
        /** @return the message for the caller, which names the refused part and the accepted parts */
        public String message() {
            return "The experiment search does not support " + part + "; use only " + ACCEPTED_FIELDS_TEXT;
        }
    }

    /**
     * Checks a search source against the allowlist.
     *
     * @param source the caller's search source; null is accepted
     * @return the first refused part, or empty when the whole source is accepted
     */
    public static Optional<Refusal> refusal(SearchSourceBuilder source) {
        return refusedPart(source).map(Refusal::new);
    }

    /**
     * Copies the accepted parts of a search source into a new source. A part that is not on the allowlist is not
     * copied, also when {@code toXContent} does not write it and the check therefore cannot see it.
     *
     * @param source the caller's search source; null gives an empty source
     * @return a new source with only the query, from, size, sorts, _source, track_total_hits and timeout of the source
     */
    public static SearchSourceBuilder acceptedParts(SearchSourceBuilder source) {
        SearchSourceBuilder copy = new SearchSourceBuilder();
        if (source == null) {
            return copy;
        }
        copy.query(source.query());
        if (source.from() >= 0) {
            copy.from(source.from());
        }
        if (source.size() >= 0) {
            copy.size(source.size());
        }
        if (source.sorts() != null) {
            source.sorts().forEach(copy::sort);
        }
        copy.fetchSource(source.fetchSource());
        if (source.trackTotalHitsUpTo() != null) {
            copy.trackTotalHitsUpTo(source.trackTotalHitsUpTo());
        }
        copy.timeout(source.timeout());
        return copy;
    }

    /**
     * Names the first refused part of a search source.
     *
     * @param source the caller's search source; null is accepted
     * @return the name of the first refused part, or empty when the whole source is accepted
     */
    static Optional<String> refusedPart(SearchSourceBuilder source) {
        if (source == null) {
            return Optional.empty();
        }
        Optional<String> refusedField = refusedField(source);
        if (refusedField.isPresent()) {
            return refusedField;
        }
        if (source.sorts() != null) {
            for (SortBuilder<?> sort : source.sorts()) {
                if (isAcceptedSort(sort) == false) {
                    return Optional.of("sort [" + sort.getWriteableName() + "]");
                }
            }
        }
        return source.query() == null ? Optional.empty() : refusedQuery(source.query());
    }

    /**
     * Names the first top-level field outside the allowlist. The source is read back from its own XContent, so a field
     * added to the source later is refused until it is reviewed here. A part that the XContent does not write is not
     * refused here, and {@link #acceptedParts} does not copy it.
     */
    private static Optional<String> refusedField(SearchSourceBuilder source) {
        Map<String, Object> fields;
        try (XContentBuilder builder = XContentFactory.jsonBuilder()) {
            source.toXContent(builder, ToXContent.EMPTY_PARAMS);
            fields = XContentHelper.convertToMap(BytesReference.bytes(builder), false, MediaTypeRegistry.JSON).v2();
        } catch (IOException | RuntimeException e) {
            return Optional.of("a source that cannot be read back");
        }
        return new TreeSet<>(fields.keySet()).stream()
            .filter(field -> ACCEPTED_FIELDS.contains(field) == false)
            .findFirst()
            .map(field -> "source field [" + field + "]");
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
