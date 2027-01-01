/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * The OpenSearch Contributors require contributions made to
 * this file be licensed under the Apache-2.0 license or a
 * compatible open source license.
 */
package org.opensearch.searchrelevance.metrics;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.opensearch.searchrelevance.metrics.calculator.JudgmentThresholdCalculator;
import org.opensearch.test.OpenSearchTestCase;

/**
 * Property tests for {@link EvaluationMetrics}: rules that must hold for any result list and any judgment list,
 * checked on many random cases per run. The last three tests pin down current behaviour that a reader of the
 * metrics might not expect, so that a change to it is a visible, deliberate change.
 */
public class EvaluationMetricsPropertyTests extends OpenSearchTestCase {

    private static final int CASES = 200;
    private static final String[] RANKED_METRICS = { "Precision@", "Recall@", "MAP@", "NDCG@" };

    // ----------------------------------------------------------------
    // Helpers
    // ----------------------------------------------------------------

    /** A random judgment list with graded ratings 0 to 3, and at least one rating above 0. */
    private Map<String, String> randomJudgments(String prefix) {
        int size = randomIntBetween(1, 40);
        Map<String, String> judgments = new LinkedHashMap<>();
        for (int i = 0; i < size; i++) {
            judgments.put(prefix + "j" + i, Integer.toString(randomIntBetween(0, 3)));
        }
        judgments.put(prefix + "j" + size, Integer.toString(randomIntBetween(1, 3)));
        return judgments;
    }

    /** A random result list mixing judged and unjudged documents, possibly shorter than k. */
    private List<String> randomResults(Map<String, String> judgments, String prefix, int length) {
        List<String> candidates = new ArrayList<>(judgments.keySet());
        for (int i = 0; i < 15; i++) {
            candidates.add(prefix + "u" + i);
        }
        Collections.shuffle(candidates, random());
        return new ArrayList<>(candidates.subList(0, Math.min(length, candidates.size())));
    }

    private static Map<String, Double> metrics(List<String> docs, Map<String, String> judgments, int k) {
        Map<String, Double> out = new HashMap<>();
        for (Map<String, Object> m : EvaluationMetrics.calculateEvaluationMetrics(docs, judgments, k)) {
            out.put((String) m.get("metric"), ((Number) m.get("value")).doubleValue());
        }
        return out;
    }

    private static double rating(Map<String, String> judgments, String doc) {
        return judgments.containsKey(doc) ? Double.parseDouble(judgments.get(doc)) : 0.0;
    }

    // ----------------------------------------------------------------
    // Rules that must hold for every input
    // ----------------------------------------------------------------

    public void testEveryMetricStaysBetweenZeroAndOne() {
        for (int c = 0; c < CASES; c++) {
            int k = randomIntBetween(1, 20);
            Map<String, String> judgments = randomJudgments("c" + c);
            List<String> docs = randomResults(judgments, "c" + c, randomIntBetween(0, k));
            for (Map.Entry<String, Double> e : metrics(docs, judgments, k).entrySet()) {
                if (e.getKey().startsWith("DCG@")) {
                    assertTrue("DCG must not be negative, case " + c, e.getValue() >= 0.0);
                    continue;
                }
                assertTrue(e.getKey() + " = " + e.getValue() + " is outside [0, 1], case " + c, e.getValue() >= 0.0 && e.getValue() <= 1.0);
            }
        }
    }

    public void testDocumentsBelowKDoNotChangeMetricsAtK() {
        for (int c = 0; c < CASES; c++) {
            int k = randomIntBetween(1, 10);
            Map<String, String> judgments = randomJudgments("c" + c);
            List<String> docs = randomResults(judgments, "c" + c, randomIntBetween(k + 1, k + 20));
            List<String> reordered = new ArrayList<>(docs.subList(0, k));
            List<String> tail = new ArrayList<>(docs.subList(k, docs.size()));
            Collections.shuffle(tail, random());
            reordered.addAll(tail);
            assertEquals(
                "reordering results below rank " + k + " changed a metric, case " + c,
                metrics(docs, judgments, k),
                metrics(reordered, judgments, k)
            );
        }
    }

    public void testJudgmentsRatedZeroDoNotChangeNdcgOrDcg() {
        for (int c = 0; c < CASES; c++) {
            int k = randomIntBetween(1, 20);
            Map<String, String> judgments = randomJudgments("c" + c);
            List<String> docs = randomResults(judgments, "c" + c, randomIntBetween(0, k));
            Map<String, String> deeper = new LinkedHashMap<>(judgments);
            for (String d : docs) {
                deeper.putIfAbsent(d, "0");
            }
            for (int i = 0; i < randomIntBetween(1, 40); i++) {
                deeper.put("c" + c + "extra" + i, "0");
            }
            Map<String, Double> before = metrics(docs, judgments, k);
            Map<String, Double> after = metrics(docs, deeper, k);
            assertEquals("NDCG changed when documents rated 0 were judged, case " + c, before.get("NDCG@" + k), after.get("NDCG@" + k));
            assertEquals("DCG changed when documents rated 0 were judged, case " + c, before.get("DCG@" + k), after.get("DCG@" + k));
        }
    }

    public void testMovingABetterDocumentUpNeverLowersAScore() {
        for (int c = 0; c < CASES; c++) {
            int k = randomIntBetween(2, 10);
            Map<String, String> judgments = randomJudgments("c" + c);
            List<String> docs = randomResults(judgments, "c" + c, k);
            if (docs.size() < 2) {
                continue;
            }
            int lower = randomIntBetween(1, docs.size() - 1);
            int upper = randomIntBetween(0, lower - 1);
            if (rating(judgments, docs.get(lower)) <= rating(judgments, docs.get(upper))) {
                continue;
            }
            List<String> improved = new ArrayList<>(docs);
            Collections.swap(improved, upper, lower);
            Map<String, Double> before = metrics(docs, judgments, k);
            Map<String, Double> after = metrics(improved, judgments, k);
            for (String m : new String[] { "NDCG@" + k, "DCG@" + k, "MAP@" + k, "MRR" }) {
                assertTrue(m + " went down from " + before.get(m) + " to " + after.get(m) + ", case " + c, after.get(m) >= before.get(m));
            }
            for (String m : new String[] { "Precision@" + k, "Recall@" + k, "Coverage@" + k }) {
                assertEquals(m + " changed though the same documents are in the top " + k + ", case " + c, before.get(m), after.get(m));
            }
        }
    }

    public void testMapNeverExceedsRecall() {
        // Average precision divides by every relevant judged document, so it can never be higher than recall at the same depth.
        for (int c = 0; c < CASES; c++) {
            int k = randomIntBetween(1, 20);
            Map<String, String> judgments = randomJudgments("c" + c);
            List<String> docs = randomResults(judgments, "c" + c, randomIntBetween(0, k));
            Map<String, Double> m = metrics(docs, judgments, k);
            assertTrue(
                "MAP " + m.get("MAP@" + k) + " is above recall " + m.get("Recall@" + k) + ", case " + c,
                m.get("MAP@" + k) <= m.get("Recall@" + k) + 0.01
            );
        }
    }

    public void testIdealRankingScoresNdcgOne() {
        for (int c = 0; c < CASES; c++) {
            int k = randomIntBetween(1, 20);
            Map<String, String> judgments = randomJudgments("c" + c);
            List<String> ideal = new ArrayList<>(judgments.keySet());
            ideal.sort((a, b) -> Double.compare(rating(judgments, b), rating(judgments, a)));
            assertEquals("ideal ranking, case " + c, 1.0, metrics(ideal, judgments, k).get("NDCG@" + k), 0.0);
        }
    }

    public void testCoverageIsTheShareOfResultsThatAreJudged() {
        for (int c = 0; c < CASES; c++) {
            int k = randomIntBetween(1, 20);
            Map<String, String> judgments = randomJudgments("c" + c);
            List<String> docs = randomResults(judgments, "c" + c, randomIntBetween(1, k));
            long judged = docs.stream().filter(judgments::containsKey).count();
            double expected = Math.round((double) judged / docs.size() * 100.0) / 100.0;
            assertEquals("case " + c, expected, metrics(docs, judgments, k).get("Coverage@" + k), 0.0);
        }
    }

    public void testOrderOfTheJudgmentListDoesNotMatter() {
        for (int c = 0; c < CASES; c++) {
            int k = randomIntBetween(1, 20);
            Map<String, String> judgments = randomJudgments("c" + c);
            List<String> docs = randomResults(judgments, "c" + c, randomIntBetween(0, k));
            List<String> keys = new ArrayList<>(judgments.keySet());
            Collections.shuffle(keys, random());
            Map<String, String> shuffled = new LinkedHashMap<>();
            for (String key : keys) {
                shuffled.put(key, judgments.get(key));
            }
            assertEquals("case " + c, metrics(docs, judgments, k), metrics(docs, shuffled, k));
        }
    }

    // ----------------------------------------------------------------
    // Current behaviour, pinned so that changing it is deliberate
    // ----------------------------------------------------------------

    /**
     * The binary relevance threshold, max(0.5 x top rating, 90th percentile), is worked out from the judgment list,
     * so judging more documents changes which ratings count as relevant, and with them Precision, Recall, MAP and MRR
     * for a result list that did not change. NDCG is not affected.
     */
    public void testThresholdAndPrecisionMoveWhenDocumentsRatedZeroAreJudged() {
        Map<String, String> judgments = new LinkedHashMap<>();
        for (int i = 0; i < 3; i++) {
            judgments.put("g2-" + i, "2");
        }
        for (int i = 0; i < 5; i++) {
            judgments.put("g1-" + i, "1");
        }
        for (int i = 0; i < 12; i++) {
            judgments.put("g0-" + i, "0");
        }
        List<String> docs = List.of("g2-0", "g1-0", "g2-1", "g1-1", "g1-2", "g0-0", "g0-1", "g0-2", "g0-3", "g0-4");
        Map<String, String> deeper = new LinkedHashMap<>(judgments);
        for (int i = 0; i < 20; i++) {
            deeper.put("extra-" + i, "0");
        }

        assertEquals(2.0, JudgmentThresholdCalculator.computeThreshold(judgments), 0.0);
        assertEquals(1.0, JudgmentThresholdCalculator.computeThreshold(deeper), 0.0);
        Map<String, Double> before = metrics(docs, judgments, 10);
        Map<String, Double> after = metrics(docs, deeper, 10);
        assertEquals(0.2, before.get("Precision@10"), 0.0);
        assertEquals(0.5, after.get("Precision@10"), 0.0);
        assertEquals(before.get("NDCG@10"), after.get("NDCG@10"));
    }

    /** When the top grade is common, only the top grade counts as relevant for Precision, Recall, MAP and MRR. */
    public void testOnlyTheTopGradeCountsWhenItIsCommon() {
        Map<String, String> judgments = new LinkedHashMap<>();
        for (int i = 0; i < 6; i++) {
            judgments.put("exact-" + i, "3");
        }
        for (int i = 0; i < 4; i++) {
            judgments.put("substitute-" + i, "2");
        }
        assertEquals(3.0, JudgmentThresholdCalculator.computeThreshold(judgments), 0.0);
        List<String> substitutesOnly = List.of("substitute-0", "substitute-1", "substitute-2", "substitute-3");
        Map<String, Double> m = metrics(substitutesOnly, judgments, 4);
        assertEquals(0.0, m.get("Precision@4"), 0.0);
        assertEquals(0.0, m.get("MRR"), 0.0);
        assertTrue("NDCG still gives graded credit", m.get("NDCG@4") > 0.0);
    }

    /** With fewer than k results, Precision@k divides by the number of results returned, not by k as trec_eval does. */
    public void testPrecisionDividesByResultsReturnedWhenFewerThanK() {
        Map<String, String> judgments = Map.of("rel", "1", "non", "0");
        assertEquals(0.5, metrics(List.of("rel", "non"), judgments, 10).get("Precision@10"), 0.0);
    }
}
