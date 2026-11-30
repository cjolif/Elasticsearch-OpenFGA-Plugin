# Testing Guide

This document describes how to test the Elasticsearch OpenFGA Authorization Plugin.

## Running Unit Tests

The plugin includes comprehensive unit tests for all components.

```bash
# Run all unit tests
./gradlew test

# Run tests with coverage report
./gradlew test jacocoTestReport

# Run tests for a specific class
./gradlew test --tests ResourceIdExtractorTest

# Run tests in verbose mode
./gradlew test --info
```

### Test Coverage

The test suite covers:
- **ResourceIdExtractor**: Field extraction, nested fields, missing resource policies
- **IndexAuthorizationFilter**: Whitelist/blacklist matching, pattern matching
- **UserContextExtractor**: Header extraction, validation
- **BatchCheckRequest**: Batch building, splitting, correlation tracking
- **OpenFgaPluginSettings**: Configuration loading, validation, defaults

## Integration Testing

### Setup Test Environment

Use Docker Compose to start Elasticsearch and OpenFGA:

```bash
docker-compose -f docker/docker-compose.yml up -d

# Wait for services to be ready
docker-compose -f docker/docker-compose.yml ps

# Check Elasticsearch
curl http://localhost:9200

# Check OpenFGA
curl http://localhost:8080/healthz
```

### Install Plugin for Testing

```bash
# Build the plugin
./gradlew buildPluginZip

# Install on the dockerized Elasticsearch
docker cp build/distributions/elasticsearch-openfga-plugin-1.0.0.zip \
  es-openfga-test:/tmp/

docker exec es-openfga-test \
  bin/elasticsearch-plugin install file:///tmp/elasticsearch-openfga-plugin-1.0.0.zip

# Restart Elasticsearch
docker-compose -f docker/docker-compose.yml restart elasticsearch
```

### Configure OpenFGA

Create a test authorization model and store:

```bash
# Create a store
STORE_RESPONSE=$(curl -X POST http://localhost:8080/stores \
  -H "Content-Type: application/json" \
  -d '{
    "name": "test-store"
  }')

STORE_ID=$(echo $STORE_RESPONSE | jq -r '.id')
echo "Store ID: $STORE_ID"

# Create authorization model
curl -X POST "http://localhost:8080/stores/$STORE_ID/authorization-models" \
  -H "Content-Type: application/json" \
  -d '{
    "schema_version": "1.1",
    "type_definitions": [
      {
        "type": "user"
      },
      {
        "type": "document",
        "relations": {
          "viewer": {
            "this": {}
          }
        },
        "metadata": {
          "relations": {
            "viewer": {
              "directly_related_user_types": [
                {"type": "user"}
              ]
            }
          }
        }
      }
    ]
  }'
```

### Configure Elasticsearch

Add configuration to the running container:

```bash
# Create config file
cat > /tmp/openfga-config.yml << EOF
openfga.server.url: "http://openfga:8080"
openfga.server.store_id: "$STORE_ID"
openfga.authorization.object_type: "document"
openfga.authorization.relation: "viewer"
openfga.enabled: true
EOF

# Copy to Elasticsearch
docker cp /tmp/openfga-config.yml es-openfga-test:/usr/share/elasticsearch/config/

# Append to elasticsearch.yml
docker exec es-openfga-test bash -c \
  "cat /usr/share/elasticsearch/config/openfga-config.yml >> /usr/share/elasticsearch/config/elasticsearch.yml"

# Restart
docker-compose -f docker/docker-compose.yml restart elasticsearch
```

### Create Test Data

```bash
# Create an index
curl -X PUT "http://localhost:9200/documents" \
  -H "Content-Type: application/json" \
  -d '{
    "mappings": {
      "properties": {
        "resource_id": { "type": "keyword" },
        "title": { "type": "text" },
        "content": { "type": "text" }
      }
    }
  }'

# Index test documents
curl -X POST "http://localhost:9200/documents/_doc/1" \
  -H "Content-Type: application/json" \
  -d '{
    "resource_id": "doc-public",
    "title": "Public Document",
    "content": "This is public"
  }'

curl -X POST "http://localhost:9200/documents/_doc/2" \
  -H "Content-Type: application/json" \
  -d '{
    "resource_id": "doc-alice-private",
    "title": "Alice Private Document",
    "content": "This is private to Alice"
  }'

curl -X POST "http://localhost:9200/documents/_doc/3" \
  -H "Content-Type: application/json" \
  -d '{
    "resource_id": "doc-bob-private",
    "title": "Bob Private Document",
    "content": "This is private to Bob"
  }'

# Refresh index
curl -X POST "http://localhost:9200/documents/_refresh"
```

### Create Authorization Relationships

```bash
# Grant Alice access to public and her private document
curl -X POST "http://localhost:8080/stores/$STORE_ID/write" \
  -H "Content-Type: application/json" \
  -d '{
    "writes": {
      "tuple_keys": [
        {
          "user": "user:alice",
          "relation": "viewer",
          "object": "document:doc-public"
        },
        {
          "user": "user:alice",
          "relation": "viewer",
          "object": "document:doc-alice-private"
        }
      ]
    }
  }'

# Grant Bob access to public and his private document
curl -X POST "http://localhost:8080/stores/$STORE_ID/write" \
  -H "Content-Type: application/json" \
  -d '{
    "writes": {
      "tuple_keys": [
        {
          "user": "user:bob",
          "relation": "viewer",
          "object": "document:doc-public"
        },
        {
          "user": "user:bob",
          "relation": "viewer",
          "object": "document:doc-bob-private"
        }
      ]
    }
  }'
```

### Test Authorization

```bash
# Test as Alice - should see 2 documents (public + alice-private)
curl -X GET "http://localhost:9200/documents/_search" \
  -H "X-User-ID: alice" \
  -H "Content-Type: application/json" \
  -d '{
    "query": { "match_all": {} }
  }'

# Test as Bob - should see 2 documents (public + bob-private)
curl -X GET "http://localhost:9200/documents/_search" \
  -H "X-User-ID: bob" \
  -H "Content-Type: application/json" \
  -d '{
    "query": { "match_all": {} }
  }'

# Test as Charlie (no permissions) - should see 0 documents
curl -X GET "http://localhost:9200/documents/_search" \
  -H "X-User-ID: charlie" \
  -H "Content-Type: application/json" \
  -d '{
    "query": { "match_all": {} }
  }'

# Test without user header - should get 401 error
curl -X GET "http://localhost:9200/documents/_search" \
  -H "Content-Type: application/json" \
  -d '{
    "query": { "match_all": {} }
  }'
```

### Test Get Requests

```bash
# Alice tries to get her private document - should succeed
curl -X GET "http://localhost:9200/documents/_doc/2" \
  -H "X-User-ID: alice"

# Alice tries to get Bob's document - should return not found
curl -X GET "http://localhost:9200/documents/_doc/3" \
  -H "X-User-ID: alice"

# Bob tries to get his private document - should succeed
curl -X GET "http://localhost:9200/documents/_doc/3" \
  -H "X-User-ID: bob"
```

### Test Blacklist/Whitelist

```bash
# Create a public index (should be in blacklist)
curl -X PUT "http://localhost:9200/.kibana" \
  -H "Content-Type: application/json"

curl -X POST "http://localhost:9200/.kibana/_doc/1" \
  -H "Content-Type: application/json" \
  -d '{ "title": "Kibana Data" }'

# Search without user header - should work (blacklisted)
curl -X GET "http://localhost:9200/.kibana/_search" \
  -H "Content-Type: application/json" \
  -d '{ "query": { "match_all": {} } }'
```

## Performance Testing

### Latency Measurement

```bash
# Test search latency with authorization
for i in {1..10}; do
  curl -w "@curl-format.txt" -o /dev/null -s \
    -X GET "http://localhost:9200/documents/_search" \
    -H "X-User-ID: alice" \
    -H "Content-Type: application/json" \
    -d '{ "query": { "match_all": {} } }'
done

# curl-format.txt:
# time_total: %{time_total}\n
```

### Batch Size Testing

Test different batch sizes to optimize performance:

```bash
# Create many documents
for i in {1..1000}; do
  curl -X POST "http://localhost:9200/documents/_doc" \
    -H "Content-Type: application/json" \
    -d "{
      \"resource_id\": \"doc-$i\",
      \"title\": \"Document $i\"
    }"
done

# Grant access to all
curl -X POST "http://localhost:8080/stores/$STORE_ID/write" \
  -H "Content-Type: application/json" \
  -d "$(cat <<EOF
{
  "writes": {
    "tuple_keys": $(for i in {1..1000}; do
      echo "{\"user\":\"user:alice\",\"relation\":\"viewer\",\"object\":\"document:doc-$i\"}"
    done | jq -s .)
  }
}
EOF
)"

# Search and measure latency
time curl -X GET "http://localhost:9200/documents/_search?size=1000" \
  -H "X-User-ID: alice" \
  -H "Content-Type: application/json" \
  -d '{ "query": { "match_all": {} } }'
```

## Cleanup

```bash
# Stop services
docker-compose -f docker/docker-compose.yml down -v

# Clean up
docker volume prune -f
```

## Troubleshooting Tests

### Plugin Not Loading

```bash
# Check plugin is installed
docker exec es-openfga-test bin/elasticsearch-plugin list

# Check Elasticsearch logs
docker logs es-openfga-test

# Look for initialization errors
docker logs es-openfga-test | grep -i "openfga"
```

### OpenFGA Connection Issues

```bash
# Check OpenFGA health
curl http://localhost:8080/healthz

# Check network connectivity from Elasticsearch
docker exec es-openfga-test curl http://openfga:8080/healthz

# Check OpenFGA logs
docker logs openfga-server
```

### Authorization Not Working

```bash
# Verify relationships exist
curl "http://localhost:8080/stores/$STORE_ID/read" \
  -H "Content-Type: application/json" \
  -d '{
    "tuple_key": {
      "user": "user:alice",
      "relation": "viewer",
      "object": "document:doc-public"
    }
  }'

# Test authorization directly
curl -X POST "http://localhost:8080/stores/$STORE_ID/check" \
  -H "Content-Type: application/json" \
  -d '{
    "tuple_key": {
      "user": "user:alice",
      "relation": "viewer",
      "object": "document:doc-public"
    }
  }'
```

## Continuous Integration

For CI/CD pipelines, use Testcontainers:

```java
@Testcontainers
class IntegrationTest {
    @Container
    static ElasticsearchContainer elasticsearch =
        new ElasticsearchContainer("docker.elastic.co/elasticsearch/elasticsearch:8.12.0");

    @Container
    static GenericContainer<?> openfga =
        new GenericContainer<>("openfga/openfga:latest")
            .withExposedPorts(8080);

    // ... test methods
}
```
