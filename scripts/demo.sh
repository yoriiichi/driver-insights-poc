#!/usr/bin/env bash
# End-to-end demo: ingest -> re-ingest (hash skip) -> approve -> explain-only answer
# -> rule change (v2 workbook) -> answer narrating how the driver changed
set -euo pipefail
BASE=http://localhost:8080/api/v1

approve_pending() {
  for id in $(curl -sf "$BASE/review/rule-cards?status=pending" | python3 -c "import sys,json;[print(c['id']) for c in json.load(sys.stdin)]"); do
    curl -sf -X POST $BASE/review/rule-cards/$id/approve > /dev/null && echo "approved $id"
  done
}

ask() {
  curl -sf -X POST $BASE/chat -H 'Content-Type: application/json' \
    -d '{"question":"Why is the Treadmill classified as heavy?","module":"drivers"}' | python3 -m json.tool
}

echo "--- 1. Ingest dictionary (markdown) ---"
curl -sf -F "file=@samples/driver_dictionary.md" $BASE/modules/drivers/documents | python3 -m json.tool

echo "--- 2. Ingest Excel, tab 'Driver Queries' only ---"
curl -sf -F "file=@samples/driver_queries.xlsx" -F "tabs=Driver Queries" $BASE/modules/drivers/excel | python3 -m json.tool

echo "--- 3. Re-ingest same dictionary -> expect skipped_unchanged (hash match) ---"
curl -sf -F "file=@samples/driver_dictionary.md" $BASE/modules/drivers/documents | python3 -m json.tool

echo "--- 4. Approve pending rule cards ---"
approve_pending

echo "--- 5. Ask -> explain-only answer (rule + dictionary, no live data) ---"
ask

echo "--- 6. Ingest CHANGED workbook under the same doc name -> v2, old card goes stale ---"
curl -sf -F "file=@samples/driver_queries_v2.xlsx;filename=driver_queries.xlsx" \
  -F "tabs=Driver Queries" $BASE/modules/drivers/excel | python3 -m json.tool

echo "--- 7. Approve the v2 rule card ---"
approve_pending

echo "--- 8. Ask again -> answer narrates how the driver changed (v1 -> v2) ---"
ask
