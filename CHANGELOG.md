# CHANGELOG

Inspired from [Keep a Changelog](https://keepachangelog.com/en/1.0.0/)

## [Unreleased]

### Features

### Enhancements
- Register the scheduled experiment jobs and history indices as system indices. ([#638](https://github.com/opensearch-project/search-relevance/pull/638))

### Bug Fixes
* Reject imported judgment ratings outside 0–40, which overflow DCG@K or produce negative gain, at the request boundary before creating a judgment, using the same numeric precision as evaluation ([#627](https://github.com/opensearch-project/search-relevance/issues/627))
* Validate manual judgment rating edits on the server ([#601](https://github.com/opensearch-project/search-relevance/pull/601))
* Add missing `slf4j-api` runtime dependency so LLM_JUDGMENT no longer crashes the node with `NoClassDefFoundError` on the first completed remote-model predict call ([#322](https://github.com/opensearch-project/search-relevance/pull/322))

### Infrastructure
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
