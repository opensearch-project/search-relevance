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
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.opensearch.core.xcontent.DeprecationHandler;
import org.opensearch.core.xcontent.MediaTypeRegistry;
import org.opensearch.core.xcontent.NamedXContentRegistry;
import org.opensearch.core.xcontent.XContentHelper;
import org.opensearch.core.xcontent.XContentParser;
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

    /** Queries without children, with their names. Matched by exact class, so a plugin subclass is not accepted. */
    private static final Map<Class<? extends QueryBuilder>, String> LEAF_QUERIES = Map.ofEntries(
        Map.entry(MatchAllQueryBuilder.class, MatchAllQueryBuilder.NAME),
        Map.entry(MatchNoneQueryBuilder.class, MatchNoneQueryBuilder.NAME),
        Map.entry(MatchQueryBuilder.class, MatchQueryBuilder.NAME),
        Map.entry(MatchPhraseQueryBuilder.class, MatchPhraseQueryBuilder.NAME),
        Map.entry(MatchPhrasePrefixQueryBuilder.class, MatchPhrasePrefixQueryBuilder.NAME),
        Map.entry(MultiMatchQueryBuilder.class, MultiMatchQueryBuilder.NAME),
        Map.entry(TermQueryBuilder.class, TermQueryBuilder.NAME),
        Map.entry(RangeQueryBuilder.class, RangeQueryBuilder.NAME),
        Map.entry(ExistsQueryBuilder.class, ExistsQueryBuilder.NAME),
        Map.entry(IdsQueryBuilder.class, IdsQueryBuilder.NAME),
        Map.entry(PrefixQueryBuilder.class, PrefixQueryBuilder.NAME),
        Map.entry(WildcardQueryBuilder.class, WildcardQueryBuilder.NAME),
        Map.entry(QueryStringQueryBuilder.class, QueryStringQueryBuilder.NAME),
        Map.entry(SimpleQueryStringBuilder.class, SimpleQueryStringBuilder.NAME)
    );

    /** Queries with clauses, with their names and clauses. The clauses are checked too. */
    private static final Map<Class<? extends QueryBuilder>, CompoundQuery> COMPOUND_QUERIES = Map.of(
        BoolQueryBuilder.class,
        new CompoundQuery(BoolQueryBuilder.NAME, query -> {
            BoolQueryBuilder bool = (BoolQueryBuilder) query;
            return Stream.of(bool.must(), bool.should(), bool.mustNot(), bool.filter()).flatMap(List::stream).toList();
        }),
        ConstantScoreQueryBuilder.class,
        new CompoundQuery(ConstantScoreQueryBuilder.NAME, query -> List.of(((ConstantScoreQueryBuilder) query).innerQuery())),
        DisMaxQueryBuilder.class,
        new CompoundQuery(DisMaxQueryBuilder.NAME, query -> ((DisMaxQueryBuilder) query).innerQueries())
    );

    /** The accepted top-level source fields, as the source writes them, in the order {@link #acceptedParts} copies them. */
    private static final List<AcceptedField> ACCEPTED = List.of(
        new AcceptedField("query", (source, copy) -> copy.query(source.query())),
        new AcceptedField("from", (source, copy) -> {
            if (source.from() >= 0) {
                copy.from(source.from());
            }
        }),
        new AcceptedField("size", (source, copy) -> {
            if (source.size() >= 0) {
                copy.size(source.size());
            }
        }),
        new AcceptedField("sort", (source, copy) -> {
            if (source.sorts() != null) {
                source.sorts().forEach(copy::sort);
            }
        }),
        new AcceptedField("_source", (source, copy) -> copy.fetchSource(source.fetchSource())),
        new AcceptedField("track_total_hits", (source, copy) -> {
            if (source.trackTotalHitsUpTo() != null) {
                copy.trackTotalHitsUpTo(source.trackTotalHitsUpTo());
            }
        }),
        new AcceptedField("timeout", (source, copy) -> copy.timeout(source.timeout()))
    );

    private static final Set<String> ACCEPTED_FIELDS = ACCEPTED.stream().map(AcceptedField::name).collect(Collectors.toUnmodifiableSet());

    private static final String ACCEPTED_FIELDS_TEXT = "source fields: " + String.join(", ", new TreeSet<>(ACCEPTED_FIELDS));

    private static final String ACCEPTED_QUERIES_TEXT = "query types: "
        + String.join(
            ", ",
            new TreeSet<>(
                Stream.of(
                    LEAF_QUERIES.values().stream(),
                    COMPOUND_QUERIES.values().stream().map(CompoundQuery::name),
                    Stream.of("terms without a lookup")
                ).flatMap(Function.identity()).toList()
            )
        );

    private static final String UNREADABLE_SOURCE = "a source that cannot be read back";

    private static final String ACCEPTED_SORTS_TEXT = "sort kinds: " + ScoreSortBuilder.NAME + ", field sort without nested options";

    private ExperimentSearchCheck() {}

    /**
     * A part of a search source that the experiment search refuses.
     *
     * @param part names the refused part
     * @param accepted names the accepted parts of the same kind, such as the accepted query types for a refused query
     */
    public record Refusal(String part, String accepted) {
        /**
         * Builds the message for the caller.
         *
         * @param api names the API that refuses the part, such as {@code The experiment search}
         * @return the message, which names the API, the refused part and the accepted parts of its kind
         */
        public String message(String api) {
            return api + " does not support " + part + "; use only these " + accepted;
        }
    }

    private record AcceptedField(String name, BiConsumer<SearchSourceBuilder, SearchSourceBuilder> copier) {
    }

    private record CompoundQuery(String name, Function<QueryBuilder, List<QueryBuilder>> clauses) {
    }

    /**
     * Checks a search source against the allowlist.
     *
     * @param source the caller's search source; null is accepted
     * @return the first refused part, or empty when the whole source is accepted
     */
    public static Optional<Refusal> refusal(SearchSourceBuilder source) {
        if (source == null) {
            return Optional.empty();
        }
        Optional<String> refusedField = refusedField(source);
        if (refusedField.isPresent()) {
            return Optional.of(new Refusal(refusedField.get(), ACCEPTED_FIELDS_TEXT));
        }
        if (source.sorts() != null) {
            for (SortBuilder<?> sort : source.sorts()) {
                Optional<String> refusedSort = refusedSort(sort);
                if (refusedSort.isPresent()) {
                    return Optional.of(new Refusal(refusedSort.get(), ACCEPTED_SORTS_TEXT));
                }
            }
        }
        return source.query() == null
            ? Optional.empty()
            : refusedQuery(source.query()).map(part -> new Refusal(part, ACCEPTED_QUERIES_TEXT));
    }

    /**
     * Copies the accepted parts of a search source into a new source, so that a part outside the allowlist is never
     * searched. Run {@link #refusal} first: the query and the sorts are copied as they are.
     *
     * @param source the caller's search source; null gives an empty source
     * @return a new source with only the accepted parts of the source
     */
    public static SearchSourceBuilder acceptedParts(SearchSourceBuilder source) {
        SearchSourceBuilder copy = new SearchSourceBuilder();
        if (source != null) {
            ACCEPTED.forEach(field -> field.copier().accept(source, copy));
        }
        return copy;
    }

    /**
     * Names the first top-level field outside the allowlist, in sorted order. The source is read back from its own
     * XContent, so a field added to the source later is refused until it is reviewed here. A part that the XContent does
     * not write is not refused here: {@link #acceptedParts} still copies it when it is accepted, and drops any other.
     */
    private static Optional<String> refusedField(SearchSourceBuilder source) {
        TreeSet<String> refused = new TreeSet<>();
        try (
            XContentParser parser = MediaTypeRegistry.JSON.xContent()
                .createParser(
                    NamedXContentRegistry.EMPTY,
                    DeprecationHandler.THROW_UNSUPPORTED_OPERATION,
                    XContentHelper.toXContent(source, MediaTypeRegistry.JSON, false).streamInput()
                )
        ) {
            if (parser.nextToken() != XContentParser.Token.START_OBJECT) {
                return Optional.of(UNREADABLE_SOURCE);
            }
            while (parser.nextToken() == XContentParser.Token.FIELD_NAME) {
                String field = parser.currentName();
                parser.nextToken();
                parser.skipChildren();
                if (ACCEPTED_FIELDS.contains(field) == false) {
                    refused.add(field);
                }
            }
        } catch (IOException | RuntimeException e) {
            return Optional.of(UNREADABLE_SOURCE);
        }
        return refused.stream().findFirst().map(field -> "source field [" + field + "]");
    }

    private static Optional<String> refusedSort(SortBuilder<?> sort) {
        if (sort.getClass() == ScoreSortBuilder.class) {
            return Optional.empty();
        }
        if (sort.getClass() != FieldSortBuilder.class) {
            return Optional.of("sort [" + sort.getWriteableName() + "]");
        }
        FieldSortBuilder fieldSort = (FieldSortBuilder) sort;
        // A nested sort carries its own filter query.
        @SuppressWarnings("deprecation")
        boolean nested = fieldSort.getNestedSort() != null || fieldSort.getNestedFilter() != null || fieldSort.getNestedPath() != null;
        return nested ? Optional.of("sort [" + FieldSortBuilder.NAME + "] with nested options") : Optional.empty();
    }

    private static Optional<String> refusedQuery(QueryBuilder query) {
        Class<?> type = query.getClass();
        if (LEAF_QUERIES.containsKey(type)) {
            return Optional.empty();
        }
        if (type == TermsQueryBuilder.class) {
            return ((TermsQueryBuilder) query).termsLookup() == null ? Optional.empty() : Optional.of("terms query with a lookup");
        }
        CompoundQuery compound = COMPOUND_QUERIES.get(type);
        if (compound == null) {
            return Optional.of("query [" + query.getName() + "]");
        }
        for (QueryBuilder clause : compound.clauses().apply(query)) {
            Optional<String> refused = refusedQuery(clause);
            if (refused.isPresent()) {
                return refused;
            }
        }
        return Optional.empty();
    }
}
