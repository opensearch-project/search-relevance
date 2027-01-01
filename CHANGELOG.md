# CHANGELOG

Inspired from [Keep a Changelog](https://keepachangelog.com/en/1.0.0/)

## [Unreleased]

### Features

### Enhancements
- Register the scheduled experiment jobs and history indices as system indices. ([#638](https://github.com/opensearch-project/search-relevance/pull/638))

### Bug Fixes
- Let a user with the search relevance permissions but no permissions on the plugin's indices delete experiments and update judgment ratings: the experiment's evaluation results and variants are now deleted before the experiment, and a failed cleanup fails the delete so a retry can finish it ([#663](https://github.com/opensearch-project/search-relevance/pull/663))
- Run the judgment retry on the generic thread pool so it no longer blocks a transport thread ([#656](https://github.com/opensearch-project/search-relevance/pull/656))
- Store an evaluation result, with every metric at 0 and the query's total hit count, for a query that returns zero search results, instead of skipping it: the query now appears in the experiment's results and is linked to its variant. Zero-result queries used to count as failed variants and were left out of the results; they now count as succeeded with all-zero metrics, so an experiment's averages and status can change after upgrading even though relevance hasn't ([#398](https://github.com/opensearch-project/search-relevance/pull/398))
- Run the query set, judgment and search configuration search APIs with the caller's own index permissions. A role with only the search relevance cluster permissions now gets 403 from these three APIs: also give it `indices:data/read/search` on `search-relevance-queryset`, `search-relevance-judgment` and `search-relevance-search-config`. The experiment search API accepts only query, from, size, sort, _source, track_total_hits and timeout, with core query types, and refuses other parts with 400 ([#678](https://github.com/opensearch-project/search-relevance/pull/678))

### Infrastructure
- Add property tests for evaluation metrics ([#690](https://github.com/opensearch-project/search-relevance/pull/690))
- Add SPDX license header checker and missing headers ([#574](https://github.com/opensearch-project/search-relevance/pull/574))
- Attach a normalization search pipeline to the `hybrid_query_1` search configuration in `demo.sh` so evaluations using it no longer produce NDCG values above 1 from repeated unnormalized hybrid hits ([#639](https://github.com/opensearch-project/search-relevance/pull/639))
- Rescale the ESCI demo judgments (`esci_us_judgments.json`) from 0/1/10/100 to a graded 0–3 scale so DCG@K no longer overflows and demo experiments evaluate every query ([#640](https://github.com/opensearch-project/search-relevance/pull/640))
- Use the ESCI query set and judgments for the `demo.sh` POINTWISE experiment and name it "Demo Search Evaluation w/ ESCI", and name the PAIRWISE experiment "Demo Query Set Comparison" ([#674](https://github.com/opensearch-project/search-relevance/pull/674))
- Use the ESCI query set and judgments for the `demo_hybrid_optimizer.sh` experiment, and fix the script silently dropping most of the `ecommerce` catalog and continuing after a failed model deployment ([#674](https://github.com/opensearch-project/search-relevance/pull/674))

### Documentation

### Maintenance

### Refactoring
* Run search relevance index operations as the plugin subject instead of stashing the thread context ([#612](https://github.com/opensearch-project/search-relevance/pull/612))
* Stop clearing the thread context in the scheduled experiment job runner, as job-scheduler now runs every job in a clean context ([#643](https://github.com/opensearch-project/search-relevance/pull/643))
* Remove the unused evaluation path from `MetricsHelper`, which still skipped zero-hit queries but had no callers since experiments moved to the task managers ([#680](https://github.com/opensearch-project/search-relevance/pull/680))
