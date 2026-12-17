#!/bin/bash -e

# SPDX-License-Identifier: Apache-2.0
#
# The OpenSearch Contributors require contributions made to
# this file be licensed under the Apache-2.0 license or a
# compatible open source license.

# This script quickly sets up a local Search Relevance Workbench from scratch with:
# * An "ecommerce" style sample data
# You can now exercise all the capabilities of Hybrid Optimizer!
#
# Prerequisites: OpenSearch 3.10 or newer with SRW and UBI plugins installed
# The embedding model needs more heap than the ./gradlew run default of 512 MB, so start with
#   ./gradlew run -Dtests.heap.size=4g
#
# Optional arguments:
#   --skip-ecommerce          Skip deleting and re-loading the ecommerce index
#   --opensearch_url <url>    OpenSearch base URL (default: http://localhost:9200)
#
# It will clear out any existing data except ecommerce index if you pass --skip-ecommerce as a parameter.

# Helper script
exe() { (set -x ; "$@") | jq | tee RES; echo; }

# Ansi color code variables
MAJOR='\033[0;34m[HO DEMO] '
RESET='\033[0m' # No Color

# Defaults
OPENSEARCH_URL="http://localhost:9200"
SKIP_ECOMMERCE=false

# Parse arguments
while [ $# -gt 0 ]; do
  case "$1" in
    --skip-ecommerce)
      SKIP_ECOMMERCE=true
      ;;
    --opensearch_url)
      OPENSEARCH_URL="$2"
      shift
      ;;
    --opensearch_url=*)
      OPENSEARCH_URL="${1#--opensearch_url=}"
      ;;
  esac
  shift
done

echo -e "${MAJOR}Configuring the ML Commons plugin.${RESET}"
curl -s -X PUT "$OPENSEARCH_URL/_cluster/settings" -H 'Content-Type: application/json' --data-binary '{
  "persistent": {
        "plugins": {
            "ml_commons": {
                "only_run_on_ml_node": "false",
                "model_access_control_enabled": "true",
                "native_memory_threshold": "99"
            }
        }
    }
}'

echo
echo -e "${MAJOR}Register a model group.${RESET}"
# Register with a fixed custom id so re-running this script is idempotent;
# a prior run's "already exists" (409) is treated as success. This relies on
# https://github.com/opensearch-project/ml-commons/issues/5140, fixed in 3.10.
model_group_id="search-relevance-hybrid-optimizer-model-group"
http_status=$(curl -s -o RES -w '%{http_code}' -X POST "$OPENSEARCH_URL/_plugins/_ml/model_groups/_register" \
  -H 'Content-Type: application/json' \
  --data-binary "{
    \"model_group_id\": \"$model_group_id\",
    \"name\": \"neural_search_model_group\",
    \"description\": \"A model group for neural search models\"
  }")
cat RES | jq

if [ "$http_status" != "200" ] && [ "$http_status" != "409" ]; then
  echo "Error: failed to create model group (HTTP $http_status), see response above."
  exit 1
fi
echo "Using model group with id: $model_group_id"

echo -e "${MAJOR}Registering a model in the model group.${RESET}"
response=$(curl -s -X POST "$OPENSEARCH_URL/_plugins/_ml/models/_register" \
  -H 'Content-Type: application/json' \
  --data-binary "{
     \"name\": \"huggingface/sentence-transformers/all-MiniLM-L6-v2\",
     \"version\": \"1.0.1\",
     \"model_group_id\": \"$model_group_id\",
     \"model_format\": \"TORCH_SCRIPT\"
  }")

# Extract the task_id from the JSON response
task_id=$(echo "$response" | jq -r '.task_id')

# Use the extracted task_id
echo "Created Model, get status with task id: $task_id"


echo -e "${MAJOR}Waiting for the model to be registered.${RESET}"
max_attempts=10
attempts=0

# Wait for task to be COMPLETED
while [[ "$(curl -s "$OPENSEARCH_URL/_plugins/_ml/tasks/$task_id" | jq -r '.state')" != "COMPLETED" && $attempts -lt $max_attempts ]]; do
    echo "Waiting for task to complete... attempt $((attempts + 1))/$max_attempts"
    sleep 5
    attempts=$((attempts + 1))
done

if [[ $attempts -ge $max_attempts ]]; then
    echo "Limit of attempts reached. Something went wrong with registering the model. Check OpenSearch logs."
    exit 1
else
    response=$(curl -s "$OPENSEARCH_URL/_plugins/_ml/tasks/$task_id")
    model_id=$(echo "$response" | jq -r '.model_id')
    echo "Task completed successfully! Model registered with id: $model_id"
fi

echo -e "${MAJOR}Deploying the model.${RESET}"
response=$(curl -s -X POST "$OPENSEARCH_URL/_plugins/_ml/models/$model_id/_deploy")

# Extract the task_id from the JSON response
deploy_task_id=$(echo "$response" | jq -r '.task_id')

echo "Model deployment started, get status with task id: $deploy_task_id"

echo -e "${MAJOR}Waiting for the model to be deployed.${RESET}"
# Reset attempts
attempts=0

deploy_state=""
while [[ $attempts -lt $max_attempts ]]; do
    deploy_state=$(curl -s "$OPENSEARCH_URL/_plugins/_ml/tasks/$deploy_task_id" | jq -r '.state')
    if [[ "$deploy_state" == "COMPLETED" || "$deploy_state" == "FAILED" ]]; then
        break
    fi
    echo "Waiting for task to complete... attempt $((attempts + 1))/$max_attempts"
    sleep 5
    attempts=$((attempts + 1))
done

if [[ "$deploy_state" != "COMPLETED" ]]; then
    echo "Error: model deployment did not complete (task state: $deploy_state)."
    curl -s "$OPENSEARCH_URL/_plugins/_ml/tasks/$deploy_task_id" | jq -r '.error // empty'
    echo "A common cause is the ML memory circuit breaker on a small heap. Try restarting OpenSearch with ./gradlew run -Dtests.heap.size=4g"
    exit 1
fi
echo "Task completed successfully! Model deployed with id: $model_id"

# Check state of deployed model
attempts=0
while [[ "$(curl -s "$OPENSEARCH_URL/_plugins/_ml/models/$model_id" | jq -r '.model_state')" != "DEPLOYED" && $attempts -lt $max_attempts ]]; do
    echo "Waiting for task to complete... attempt $((attempts + 1))/$max_attempts"
    sleep 5
    attempts=$((attempts + 1))
done

if [[ $attempts -ge $max_attempts ]]; then
    echo "Limit of attempts reached. Something went wrong with deploying the model. Check OpenSearch logs."
    exit 1
else
    echo "Task completed successfully! Model deployment successful with model id: $model_id"
fi

echo -e "${MAJOR}Creating an ingest pipeline for embedding generation during index time.${RESET}"
curl -s -X PUT "$OPENSEARCH_URL/_ingest/pipeline/embeddings-pipeline" \
  -H 'Content-Type: application/json' \
  --data-binary "{
     \"description\": \"A text embedding pipeline\",
       \"processors\": [
         {
          \"text_embedding\": {
          \"model_id\": \"$model_id\",
          \"field_map\": {
            \"title\": \"title_embedding\"
          }
        }
      }
    ]
  }"

# Once we get remote cluster connection working, we can eliminate this.
if [ "$SKIP_ECOMMERCE" = false ]; then
  echo Deleting ecommerce sample data
  (curl -s -X DELETE "$OPENSEARCH_URL/ecommerce" > /dev/null) || true

  ECOMMERCE_DATA_FILE="esci_us_opensearch-2025-06-06.json"
  # Check if data file exists locally, if not download it
  if [ ! -f "$ECOMMERCE_DATA_FILE" ]; then
    echo "Data file not found locally. Downloading from S3..."
    wget https://o19s-public-datasets.s3.amazonaws.com/esci_us_opensearch-2025-06-06.json
  fi

  echo "Creating ecommerce index using predefined schema"

  curl -s -X PUT "$OPENSEARCH_URL/ecommerce" -H 'Content-Type: application/json' --data-binary @../data-esci/schema.json

  echo
  echo Populating ecommerce index

  # Get total line count of the file
  TOTAL_LINES=$(wc -l < "$ECOMMERCE_DATA_FILE")
  echo "Total lines in file: $TOTAL_LINES"

  # Calculate number of chunks. Each product is two lines (action + document), and each
  # product queues an embedding job on the ML predict thread pool (queue size 10,000).
  # Keep chunks well under that, or the excess documents are rejected with HTTP 429.
  CHUNK_SIZE=10000
  CHUNKS=$(( (TOTAL_LINES + CHUNK_SIZE - 1) / CHUNK_SIZE ))
  echo "Will process file in $CHUNKS chunks of $CHUNK_SIZE lines each"

  # Process file in chunks
  for (( i=0; i<CHUNKS; i++ )); do
    START_LINE=$(( i * CHUNK_SIZE + 1 ))
    END_LINE=$(( (i + 1) * CHUNK_SIZE ))

    # Ensure we don't go past the end of the file
    if [ $END_LINE -gt $TOTAL_LINES ]; then
      END_LINE=$TOTAL_LINES
    fi

    LINES_TO_PROCESS=$(( END_LINE - START_LINE + 1 ))
    echo "Processing chunk $((i+1))/$CHUNKS: lines $START_LINE-$END_LINE ($LINES_TO_PROCESS lines)"

    # Use sed to extract the chunk and pipe to curl for indexing. A bulk request returns
    # HTTP 200 even when individual documents fail, so check each item's status.
    BULK_RESPONSE=$(sed -n "${START_LINE},${END_LINE}p" "$ECOMMERCE_DATA_FILE" | \
      curl -s -X POST "$OPENSEARCH_URL/ecommerce/_bulk?pipeline=embeddings-pipeline" \
      -H 'Content-Type: application/x-ndjson' --data-binary @-)
    CHUNK_FAILURES=$(echo "$BULK_RESPONSE" | jq '[.items[]? | .index | select(.status >= 300)] | length')
    if [ "$CHUNK_FAILURES" != "0" ]; then
      echo "  Warning: $CHUNK_FAILURES documents failed to index in this chunk. First error:"
      echo "$BULK_RESPONSE" | jq -c '[.items[]? | .index | select(.status >= 300)][0].error'
    fi

    # Give OpenSearch a moment to process the chunk
    sleep 1
  done

  curl -s -X POST "$OPENSEARCH_URL/ecommerce/_refresh" > /dev/null
  EXPECTED_DOCS=$(grep -c '"index"' "$ECOMMERCE_DATA_FILE")
  INDEXED_DOCS=$(curl -s "$OPENSEARCH_URL/ecommerce/_count" | jq '.count')
  if [ "$INDEXED_DOCS" != "$EXPECTED_DOCS" ]; then
    echo "Error: indexed $INDEXED_DOCS of $EXPECTED_DOCS products into ecommerce. See the warnings above."
    exit 1
  fi
  echo "All $INDEXED_DOCS products indexed successfully"

fi

curl -XPUT "$OPENSEARCH_URL/_cluster/settings" -H 'Content-Type: application/json' -d'
{
  "persistent" : {
    "plugins.search_relevance.workbench_enabled" : true
  }
}
'

echo "Deleting queryset, search config, judgment and experiment indexes"
(curl -s -X DELETE "$OPENSEARCH_URL/search-relevance-search-config" > /dev/null) || true
(curl -s -X DELETE "$OPENSEARCH_URL/search-relevance-queryset" > /dev/null) || true
(curl -s -X DELETE "$OPENSEARCH_URL/search-relevance-judgment" > /dev/null) || true
(curl -s -X DELETE "$OPENSEARCH_URL/.plugins-search-relevance-experiment" > /dev/null) || true
(curl -s -X DELETE "$OPENSEARCH_URL/search-relevance-evaluation-result" > /dev/null) || true
(curl -s -X DELETE "$OPENSEARCH_URL/search-relevance-experiment-variant" > /dev/null) || true

sleep 2

echo "Deleting UBI indexes"
(curl -s -X DELETE "$OPENSEARCH_URL/ubi_queries" > /dev/null) || true
(curl -s -X DELETE "$OPENSEARCH_URL/ubi_events" > /dev/null) || true

echo "Creating UBI indexes using mappings"
curl -s -X POST "$OPENSEARCH_URL/_plugins/ubi/initialize"

echo "Loading sample UBI data"
curl  -X POST "$OPENSEARCH_URL/index-name/_bulk?pretty" --data-binary @../data-esci/ubi_queries_events.ndjson -H "Content-Type: application/x-ndjson"

echo "Refreshing UBI indexes to make indexed data available for query sampling"
curl -XPOST "$OPENSEARCH_URL/ubi_queries/_refresh"
echo ""
curl -XPOST "$OPENSEARCH_URL/ubi_events/_refresh"

QUERY_BODY=$(cat << 'EOF'
{
  "query": {
    "match_all": {}
  },
  "size": 0
}
EOF
)

NUMBER_OF_QUERIES=$(curl -s -XGET "$OPENSEARCH_URL/ubi_queries/_search" \
  -H "Content-Type: application/json" \
  -d "${QUERY_BODY}" | jq -r '.hits.total.value')

NUMBER_OF_EVENTS=$(curl -s -XGET "$OPENSEARCH_URL/ubi_events/_search" \
  -H "Content-Type: application/json" \
  -d "${QUERY_BODY}" | jq -r '.hits.total.value')

echo
echo "Indexed UBI data: $NUMBER_OF_QUERIES queries and $NUMBER_OF_EVENTS events"

echo ""
echo "Create Query Sets by Sampling UBI Data"
exe curl -s -X POST "$OPENSEARCH_URL/_plugins/_search_relevance/query_sets" \
-H "Content-type: application/json" \
-d'{
   	"name": "Top 2 Queries",
   	"description": "The 2 most frequent queries sourced from user searches.",
   	"sampling": "topn",
   	"querySetSize": 2
}'

QUERY_SET_UBI=`jq -r '.query_set_id' < RES`

echo ""
echo "Upload ESCI Query Set"

exe curl -s -X PUT "$OPENSEARCH_URL/_plugins/_search_relevance/query_sets" \
-H "Content-type: application/json" \
--data-binary @../data-esci/esci_us_queryset.json



QUERY_SET_ESCI=`jq -r '.query_set_id' < RES`

echo ""
echo "Create Implicit Judgments"
exe curl -s -X PUT "$OPENSEARCH_URL/_plugins/_search_relevance/judgments" \
-H "Content-type: application/json" \
-d'{
   	"clickModel": "coec",
    "maxRank": 50,
   	"name": "Implicit Judgements",
   	"type": "UBI_JUDGMENT"
  }'

UBI_JUDGMENT_LIST_ID=`jq -r '.judgment_id' < RES`

# wait for judgments to be created in the background
sleep 2

echo ""
echo "List experiments"
exe curl -s -X GET "$OPENSEARCH_URL/_plugins/_search_relevance/experiments" \
-H "Content-type: application/json" \
-d'{
     "sort": {
       "timestamp": {
         "order": "desc"
       }
     },
     "size": 3
   }'

echo ""
echo "Upload ESCI Judgments"

exe curl -s -X PUT "$OPENSEARCH_URL/_plugins/_search_relevance/judgments" \
-H "Content-type: application/json" \
--data-binary @../data-esci/esci_us_judgments.json



ESCI_JUDGMENT_LIST_ID=`jq -r '.judgment_id' < RES`

echo ""
echo ""
echo "BEGIN HYBRID OPTIMIZER DEMO"
echo ""
echo "Creating Search Pipeline for Hybrid Query Normalization"
curl -s -X PUT "$OPENSEARCH_URL/_search/pipeline/normalization-pipeline" \
-H "Content-Type: application/json" \
-d"{
    \"description\": \"Post processor for hybrid search\",
    \"phase_results_processors\": [
        {
            \"normalization-processor\": {
                \"normalization\": {
                    \"technique\": \"min_max\"
                },
                \"combination\": {
                    \"technique\": \"arithmetic_mean\"
                }
            }
        }
    ]
}"
echo ""
echo "Creating Hybrid Query to be Optimized with model $model_id"

exe curl -s -X PUT "$OPENSEARCH_URL/_plugins/_search_relevance/search_configurations" \
-H "Content-type: application/json" \
-d"{
      \"name\": \"hybrid_query\",
      \"query\": \"{\\\"query\\\":{\\\"hybrid\\\":{\\\"queries\\\":[{\\\"multi_match\\\":{\\\"query\\\":\\\"%SearchText%\\\",\\\"fields\\\":[\\\"asin\\\",\\\"title\\\",\\\"category\\\",\\\"bullet_points\\\",\\\"description\\\",\\\"brand\\\",\\\"color\\\"]}},{\\\"neural\\\":{\\\"title_embedding\\\":{\\\"query_text\\\":\\\"%SearchText%\\\",\\\"k\\\":100,\\\"model_id\\\":\\\"${model_id}\\\"}}}]}},\\\"size\\\":10}\",
      \"index\": \"ecommerce\",
      \"searchPipeline\": \"normalization-pipeline\"
}"

SC_HYBRID=`jq -r '.search_configuration_id' < RES`

echo ""
echo "Create HYBRID OPTIMIZER Experiment"

exe curl -s -X PUT "$OPENSEARCH_URL/_plugins/_search_relevance/experiments" \
-H "Content-type: application/json" \
-d"{
   	\"name\": \"Demo Hybrid Optimizer w/ ESCI\",
   	\"querySetId\": \"$QUERY_SET_ESCI\",
   	\"searchConfigurationList\": [\"$SC_HYBRID\"],
    \"judgmentList\": [\"$ESCI_JUDGMENT_LIST_ID\"],
   	\"size\": 10,
   	\"type\": \"HYBRID_OPTIMIZER\"
  }"

EX_HO=`jq -r '.experiment_id' < RES`

echo ""
echo "Experiment id: $EX_HO"

echo ""
echo "Show HYBRID OPTIMIZER Experiment"
exe curl -s -X GET "$OPENSEARCH_URL/_plugins/_search_relevance/experiments/$EX_HO"