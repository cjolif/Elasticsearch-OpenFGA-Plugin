#!/usr/bin/env bash
#
# Docker integration test suite for the Elasticsearch OpenFGA plugin.
#
# Usage:
#   ./docker/test.sh              # full run (start containers, build, install, test)
#   ./docker/test.sh --skip-setup # skip container startup and plugin install, run tests only
#
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "$SCRIPT_DIR/.." && pwd)"
COMPOSE_FILE="$SCRIPT_DIR/docker-compose.yml"
PLUGIN_ZIP="$PROJECT_DIR/build/distributions/elasticsearch-openfga-plugin-1.0.0.zip"

ES_URL="http://localhost:9200"
OPENFGA_URL="http://localhost:8080"
ES_CONTAINER="es-openfga-test"

PASSED=0
FAILED=0
SKIP_SETUP=false

for arg in "$@"; do
  case $arg in
    --skip-setup) SKIP_SETUP=true ;;
  esac
done

# ── Helpers ──────────────────────────────────────────────

red()   { printf "\033[31m%s\033[0m" "$*"; }
green() { printf "\033[32m%s\033[0m" "$*"; }
bold()  { printf "\033[1m%s\033[0m" "$*"; }

pass() {
  PASSED=$((PASSED + 1))
  echo "  $(green PASS) $1"
}

fail() {
  FAILED=$((FAILED + 1))
  echo "  $(red FAIL) $1"
  [ -n "${2:-}" ] && echo "       Expected: $2" && echo "       Got:      $3"
}

assert_eq() {
  local label="$1" expected="$2" actual="$3"
  if [ "$expected" = "$actual" ]; then
    pass "$label"
  else
    fail "$label" "$expected" "$actual"
  fi
}

assert_contains() {
  local label="$1" needle="$2" haystack="$3"
  if echo "$haystack" | grep -q "$needle"; then
    pass "$label"
  else
    fail "$label" "contains '$needle'" "$haystack"
  fi
}

assert_not_contains() {
  local label="$1" needle="$2" haystack="$3"
  if ! echo "$haystack" | grep -q "$needle"; then
    pass "$label"
  else
    fail "$label" "does not contain '$needle'" "$haystack"
  fi
}

wait_for_url() {
  local url="$1" label="$2" max_attempts="${3:-30}"
  echo -n "  Waiting for $label..."
  for i in $(seq 1 "$max_attempts"); do
    if curl -sf "$url" >/dev/null 2>&1; then
      echo " ready"
      return 0
    fi
    sleep 2
  done
  echo " $(red 'timed out')"
  return 1
}

http_status() {
  curl -s -o /dev/null -w "%{http_code}" "$@" 2>/dev/null
}

http_body() {
  curl -s "$@" 2>/dev/null
}

json_field() {
  python3 -c "import sys,json; print(json.load(sys.stdin)$1)" 2>/dev/null
}

# ── Setup ────────────────────────────────────────────────

if [ "$SKIP_SETUP" = false ]; then
  echo ""
  bold "=== Setup ==="; echo ""

  # Start containers
  echo "  Starting Docker containers..."
  docker compose -f "$COMPOSE_FILE" up -d 2>&1 | sed 's/^/    /'

  wait_for_url "$OPENFGA_URL/healthz" "OpenFGA"
  wait_for_url "$ES_URL/_cluster/health" "Elasticsearch"

  # Build plugin
  echo "  Building plugin..."
  (cd "$PROJECT_DIR" && ./gradlew buildPluginZip -q 2>&1) | sed 's/^/    /'

  # Install plugin
  echo "  Installing plugin..."
  docker exec "$ES_CONTAINER" elasticsearch-plugin remove elasticsearch-openfga-plugin 2>/dev/null || true
  docker cp "$PLUGIN_ZIP" "$ES_CONTAINER":/tmp/plugin.zip
  docker exec "$ES_CONTAINER" elasticsearch-plugin install --batch file:///tmp/plugin.zip 2>&1 | sed 's/^/    /'

  # Configure ES with OpenFGA settings if not already set
  docker exec "$ES_CONTAINER" bash -c '
    if ! grep -q "openfga.server.url" /usr/share/elasticsearch/config/elasticsearch.yml; then
      echo "" >> /usr/share/elasticsearch/config/elasticsearch.yml
      echo "# OpenFGA plugin settings" >> /usr/share/elasticsearch/config/elasticsearch.yml
      echo "openfga.server.url: \"http://openfga:8080\"" >> /usr/share/elasticsearch/config/elasticsearch.yml
    fi
  '

  # Restart ES to load plugin
  echo "  Restarting Elasticsearch..."
  docker restart "$ES_CONTAINER" >/dev/null

  wait_for_url "$ES_URL/_cluster/health" "Elasticsearch"
fi

# ── OpenFGA Setup ────────────────────────────────────────

echo ""
bold "=== OpenFGA Setup ==="; echo ""

# Create store (or reuse existing)
STORE_ID=$(http_body "$OPENFGA_URL/stores" | json_field "['stores'][0]['id']" 2>/dev/null || echo "")

if [ -z "$STORE_ID" ] || [ "$STORE_ID" = "None" ]; then
  echo "  Creating OpenFGA store..."
  STORE_ID=$(http_body -X POST "$OPENFGA_URL/stores" \
    -H "Content-Type: application/json" \
    -d '{"name": "elasticsearch-test"}' | json_field "['id']")
fi
echo "  Store ID: $STORE_ID"

# Ensure store_id is in ES config
docker exec "$ES_CONTAINER" bash -c "
  if ! grep -q 'openfga.server.store_id' /usr/share/elasticsearch/config/elasticsearch.yml; then
    echo 'openfga.server.store_id: \"$STORE_ID\"' >> /usr/share/elasticsearch/config/elasticsearch.yml
    echo '  Added store_id to elasticsearch.yml'
  fi
"

# Create authorization model (idempotent — check if one exists)
MODEL_ID=$(http_body "$OPENFGA_URL/stores/$STORE_ID/authorization-models" \
  | json_field "['authorization_models'][0]['id']" 2>/dev/null || echo "")

if [ -z "$MODEL_ID" ] || [ "$MODEL_ID" = "None" ]; then
  echo "  Creating authorization model..."
  MODEL_ID=$(http_body -X POST "$OPENFGA_URL/stores/$STORE_ID/authorization-models" \
    -H "Content-Type: application/json" \
    -d '{
      "schema_version": "1.1",
      "type_definitions": [
        {"type": "user"},
        {
          "type": "document",
          "relations": {"viewer": {"this": {}}},
          "metadata": {
            "relations": {
              "viewer": {
                "directly_related_user_types": [{"type": "user"}]
              }
            }
          }
        }
      ]
    }' | json_field "['authorization_model_id']")
fi
echo "  Model ID: $MODEL_ID"

# Write authorization tuples (ignore "already exists" errors)
echo "  Writing authorization tuples..."
write_tuple() {
  http_body -X POST "$OPENFGA_URL/stores/$STORE_ID/write" \
    -H "Content-Type: application/json" \
    -d "{
      \"authorization_model_id\": \"$MODEL_ID\",
      \"writes\": {\"tuple_keys\": [{\"user\": \"user:$1\", \"relation\": \"viewer\", \"object\": \"document:$2\"}]}
    }" >/dev/null 2>&1
}

write_tuple alice doc-public
write_tuple alice doc-alice-private
write_tuple bob doc-public
write_tuple bob doc-bob-private
echo "  Tuples written (alice: doc-public, doc-alice-private; bob: doc-public, doc-bob-private)"

# ── Index Test Documents ─────────────────────────────────

echo ""
bold "=== Index Test Data ==="; echo ""

curl -s -X DELETE "$ES_URL/documents" >/dev/null 2>&1 || true
sleep 1

BULK_RESULT=$(http_body -X POST "$ES_URL/documents/_bulk" -H "Content-Type: application/json" -d '
{"index":{"_id":"1"}}
{"resource_id":"doc-public","title":"Public Document","tags":["public"]}
{"index":{"_id":"2"}}
{"resource_id":"doc-alice-private","title":"Alice Private Document","tags":["private","alice"]}
{"index":{"_id":"3"}}
{"resource_id":"doc-bob-private","title":"Bob Private Document","tags":["private","bob"]}
{"index":{"_id":"4"}}
{"title":"No Resource ID Document"}
')

BULK_ERRORS=$(echo "$BULK_RESULT" | json_field "['errors']")
assert_eq "Bulk index succeeded" "False" "$BULK_ERRORS"

sleep 1  # wait for refresh

# ── Tests ────────────────────────────────────────────────

echo ""
bold "=== Search Tests ==="; echo ""

# Test: Alice search
RESULT=$(http_body "$ES_URL/documents/_search" -H "X-User-ID: alice")
HIT_COUNT=$(echo "$RESULT" | json_field "['hits']['total']['value']")
assert_eq "Alice sees 2 documents" "2" "$HIT_COUNT"
assert_contains "Alice sees doc-public" "doc-public" "$RESULT"
assert_contains "Alice sees doc-alice-private" "doc-alice-private" "$RESULT"
assert_not_contains "Alice does NOT see doc-bob-private" "doc-bob-private" "$RESULT"

# Test: Bob search
RESULT=$(http_body "$ES_URL/documents/_search" -H "X-User-ID: bob")
HIT_COUNT=$(echo "$RESULT" | json_field "['hits']['total']['value']")
assert_eq "Bob sees 2 documents" "2" "$HIT_COUNT"
assert_contains "Bob sees doc-public" "doc-public" "$RESULT"
assert_contains "Bob sees doc-bob-private" "doc-bob-private" "$RESULT"
assert_not_contains "Bob does NOT see doc-alice-private" "doc-alice-private" "$RESULT"

# Test: Charlie (no permissions)
RESULT=$(http_body "$ES_URL/documents/_search" -H "X-User-ID: charlie")
HIT_COUNT=$(echo "$RESULT" | json_field "['hits']['total']['value']")
assert_eq "Charlie sees 0 documents" "0" "$HIT_COUNT"

# Test: Missing user header
STATUS=$(http_status "$ES_URL/documents/_search")
assert_eq "Missing user header returns 401" "401" "$STATUS"

RESULT=$(http_body "$ES_URL/documents/_search")
assert_contains "Error mentions X-User-ID header" "X-User-ID" "$RESULT"

echo ""
bold "=== Get Tests ==="; echo ""

# Test: Alice GET authorized doc
RESULT=$(http_body "$ES_URL/documents/_doc/1" -H "X-User-ID: alice")
FOUND=$(echo "$RESULT" | json_field "['found']")
assert_eq "Alice can GET doc-public" "True" "$FOUND"
assert_contains "GET response includes _source" "Public Document" "$RESULT"

# Test: Alice GET her own private doc
RESULT=$(http_body "$ES_URL/documents/_doc/2" -H "X-User-ID: alice")
FOUND=$(echo "$RESULT" | json_field "['found']")
assert_eq "Alice can GET doc-alice-private" "True" "$FOUND"

# Test: Alice GET bob's doc — should be not found
RESULT=$(http_body "$ES_URL/documents/_doc/3" -H "X-User-ID: alice")
FOUND=$(echo "$RESULT" | json_field "['found']")
assert_eq "Alice cannot GET doc-bob-private (found=false)" "False" "$FOUND"

# Test: Bob GET his own doc
RESULT=$(http_body "$ES_URL/documents/_doc/3" -H "X-User-ID: bob")
FOUND=$(echo "$RESULT" | json_field "['found']")
assert_eq "Bob can GET doc-bob-private" "True" "$FOUND"

# Test: GET non-existent document
RESULT=$(http_body "$ES_URL/documents/_doc/999" -H "X-User-ID: alice")
FOUND=$(echo "$RESULT" | json_field "['found']")
assert_eq "GET non-existent doc returns found=false" "False" "$FOUND"

echo ""
bold "=== Multi-Get Tests ==="; echo ""

# Test: Alice multi-get (authorized + unauthorized)
RESULT=$(http_body "$ES_URL/_mget" -H "X-User-ID: alice" -H "Content-Type: application/json" \
  -d '{"docs":[{"_index":"documents","_id":"1"},{"_index":"documents","_id":"2"},{"_index":"documents","_id":"3"}]}')

DOC1_FOUND=$(echo "$RESULT" | json_field "['docs'][0]['found']")
DOC2_FOUND=$(echo "$RESULT" | json_field "['docs'][1]['found']")
DOC3_FOUND=$(echo "$RESULT" | json_field "['docs'][2]['found']")
assert_eq "Alice mget: doc-public found" "True" "$DOC1_FOUND"
assert_eq "Alice mget: doc-alice-private found" "True" "$DOC2_FOUND"
assert_eq "Alice mget: doc-bob-private not found" "False" "$DOC3_FOUND"

# Test: Bob multi-get
RESULT=$(http_body "$ES_URL/_mget" -H "X-User-ID: bob" -H "Content-Type: application/json" \
  -d '{"docs":[{"_index":"documents","_id":"1"},{"_index":"documents","_id":"2"},{"_index":"documents","_id":"3"}]}')

DOC1_FOUND=$(echo "$RESULT" | json_field "['docs'][0]['found']")
DOC2_FOUND=$(echo "$RESULT" | json_field "['docs'][1]['found']")
DOC3_FOUND=$(echo "$RESULT" | json_field "['docs'][2]['found']")
assert_eq "Bob mget: doc-public found" "True" "$DOC1_FOUND"
assert_eq "Bob mget: doc-alice-private not found" "False" "$DOC2_FOUND"
assert_eq "Bob mget: doc-bob-private found" "True" "$DOC3_FOUND"

echo ""
bold "=== System Index Tests ==="; echo ""

# Test: System indices pass through without user header
STATUS=$(http_status "$ES_URL/.kibana/_search")
assert_eq "System index .kibana passes through (no 401)" "404" "$STATUS"

STATUS=$(http_status "$ES_URL/.elastic-connectors/_search")
assert_eq "System index .elastic-connectors passes through (no 401)" "404" "$STATUS"

echo ""
bold "=== Missing Resource ID Tests ==="; echo ""

# Test: Document without resource_id (default DENY policy)
RESULT=$(http_body "$ES_URL/documents/_search" -H "X-User-ID: alice")
assert_not_contains "Document without resource_id is denied" "No Resource ID Document" "$RESULT"

echo ""
bold "=== Plugin Control Tests ==="; echo ""

# Test: Plugin is listed
RESULT=$(http_body "$ES_URL/_cat/plugins")
assert_contains "Plugin is installed" "elasticsearch-openfga-plugin" "$RESULT"

# ── Summary ──────────────────────────────────────────────

TOTAL=$((PASSED + FAILED))
echo ""
echo "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"
if [ "$FAILED" -eq 0 ]; then
  echo "  $(green "All $TOTAL tests passed")"
else
  echo "  $(green "$PASSED passed"), $(red "$FAILED failed") out of $TOTAL tests"
fi
echo "━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━━"
echo ""

exit "$FAILED"
