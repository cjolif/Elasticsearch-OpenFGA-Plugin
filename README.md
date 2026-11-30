# Elasticsearch OpenFGA Authorization Plugin

A plugin for Elasticsearch 9.x that provides document-level authorization using [OpenFGA](https://openfga.dev/). The plugin intercepts search and get requests, filters results based on user permissions defined in OpenFGA, and returns only authorized documents to the client.

## Features

- **Document-Level Authorization**: Filter search results based on OpenFGA permissions
- **Batch Authorization Checks**: Efficiently check multiple documents in parallel
- **Configurable Index Filtering**: Whitelist/blacklist indices to control when authorization is applied
- **Performance Optimized**: Minimal latency impact through batching and parallel execution
- **Fail-Closed by Default**: When OpenFGA is unavailable, requests on protected indices fail instead of returning unfiltered results
- **Circuit Breaker**: Automatically detect and handle OpenFGA service failures

## Architecture

The plugin uses Elasticsearch's `ActionFilter` interface to intercept requests **after** Elasticsearch returns results but **before** sending them to the client. This post-filtering approach:

1. Client sends search/get request with `X-User-ID` header
2. Request proceeds to Elasticsearch core
3. Elasticsearch returns raw results
4. Plugin extracts resource IDs from documents
5. Plugin performs batch authorization checks with OpenFGA
6. Plugin filters out unauthorized documents
7. Filtered results are returned to the client

## Prerequisites

The following tools must be installed on your system to build and run this plugin:

- **Java 21** or later — required for both building and running the plugin (Elasticsearch 9.x compatibility)
- **Elasticsearch 9.0.1** or later — the target platform for the plugin
- **OpenFGA server 0.9.5+** — the authorization backend ([openfga.dev](https://openfga.dev/))
- **Docker** (optional) — required only for running integration tests with Testcontainers

> **Note:** You do not need to install Gradle. The project includes a [Gradle Wrapper](https://docs.gradle.org/current/userguide/gradle_wrapper.html) (`./gradlew`) that automatically downloads the correct Gradle version (9.x).

## Installation

### Building the Plugin

```bash
# Clone the repository
git clone <repository-url>
cd elasticsearch-openfga-plugin

# Build the plugin ZIP
./gradlew build

# The plugin ZIP will be created at:
# build/distributions/elasticsearch-openfga-plugin-1.0.0.zip
```

### Installing on Elasticsearch

```bash
# Install the plugin
bin/elasticsearch-plugin install file:///path/to/elasticsearch-openfga-plugin-1.0.0.zip

# Restart Elasticsearch
systemctl restart elasticsearch
```

### Verifying Installation

```bash
# Check if the plugin is loaded
curl -X GET "localhost:9200/_cat/plugins?v"

# You should see: elasticsearch-openfga-plugin
```

## Configuration

Add the following settings to `elasticsearch.yml`:

### Required Settings

```yaml
# OpenFGA server URL
openfga.server.url: "http://localhost:8080"

# OpenFGA store ID (obtain from your OpenFGA server)
openfga.server.store_id: "01HXYZ1234ABCD"
```

### Authorization Settings

```yaml
# OpenFGA object type (default: "document")
openfga.authorization.object_type: "document"

# OpenFGA relation to check (default: "viewer")
openfga.authorization.relation: "viewer"

# OpenFGA user type, used to build the user identifier "{user_type}:{user_id}" (default: "user")
openfga.authorization.user_type: "user"

# HTTP header containing user ID (default: "X-User-ID")
openfga.authorization.user_header: "X-User-ID"

# Document field containing resource ID (default: "resource_id")
openfga.authorization.resource_field: "resource_id"

# Policy for documents without resource ID (default: "DENY")
# Options: DENY, ALLOW, USE_DOCUMENT_ID
openfga.authorization.missing_resource_policy: "DENY"
```

### Security Settings

```yaml
# API token for OpenFGA authentication (optional)
openfga.server.api_token: "your-api-token-here"
```

### Performance Settings

```yaml
# Maximum documents per batch request (default: 50)
openfga.batch.max_size: 50

# Maximum parallel batch requests (default: 10)
openfga.batch.max_parallel: 10

# Request timeout in milliseconds (default: 5000)
openfga.server.timeout_ms: 5000
```

### Index Filtering

```yaml
# Skip authorization for these index patterns (blacklist)
openfga.indices.blacklist:
  - ".kibana*"
  - ".elastic*"
  - ".security*"
  - "logs-public-*"

# Require authorization only for these patterns (whitelist)
# If empty, all indices (except blacklisted) require authorization
openfga.indices.whitelist:
  - "documents-*"
  - "files-*"
```

### Circuit Breaker

```yaml
# Number of failures before opening circuit (default: 5)
openfga.circuit_breaker.failure_threshold: 5

# Time to wait before attempting to close circuit (default: 60000ms)
openfga.circuit_breaker.reset_timeout_ms: 60000
```

### Runtime Control

```yaml
# Enable/disable the plugin without uninstalling (default: true)
openfga.enabled: true
```

## Usage

### Document Structure

Documents must contain a field with the resource ID for authorization:

```json
{
  "title": "Confidential Report",
  "resource_id": "doc-12345",
  "content": "..."
}
```

The field name is configurable via `openfga.authorization.resource_field`.

### OpenFGA Model Example

Create an authorization model in OpenFGA:

```
model
  schema 1.1

type user

type document
  relations
    define viewer: [user]
    define editor: [user] or viewer
```

### Creating Relationships

Grant user access to documents:

```bash
# Using OpenFGA API
curl -X POST http://localhost:8080/stores/{store_id}/write \
  -H "Content-Type: application/json" \
  -d '{
    "writes": {
      "tuple_keys": [{
        "user": "user:alice",
        "relation": "viewer",
        "object": "document:doc-12345"
      }]
    }
  }'
```

### Making Requests

Include the user ID in the request header:

```bash
# Search with authorization
curl -X GET "localhost:9200/documents/_search" \
  -H "X-User-ID: alice" \
  -H "Content-Type: application/json" \
  -d '{
    "query": {
      "match_all": {}
    }
  }'

# Only documents where alice has viewer permission will be returned
```

## Performance Considerations

### Expected Latency Impact

- **Small result sets (<50 docs)**: 10-20ms added latency
- **Large result sets (500 docs)**: 50-100ms added latency
- **Blacklisted indices**: No latency impact (authorization skipped)

### Optimization Tips

1. **Use Index Blacklist**: Skip authorization for public/system indices
2. **Adjust Batch Size**: Increase `batch.max_size` for better throughput
3. **Parallel Batches**: Increase `batch.max_parallel` for large result sets
4. **Cache Results**: Consider implementing caching layer (future enhancement)
5. **Limit Page Size**: Avoid deep pagination with large page sizes

### Batching Math

The plugin batches authorization checks for efficiency:

- 100 documents with batch size 50 → 2 API calls in parallel → ~10ms total
- 500 documents with batch size 50 → 10 API calls in parallel → ~50ms total

## Error Handling

The plugin is **fail-closed**: it never returns documents it could not authorize.

- **OpenFGA unavailable** (timeout, connection error, server error): search and get requests on protected indices fail with an error instead of returning unfiltered results. Indices excluded by the blacklist/whitelist are not affected.
- **No answer for a single document** while the rest of the batch succeeds: that document is treated as unauthorized and filtered out.

### Circuit Breaker

The circuit breaker stops the plugin from waiting on an OpenFGA server that keeps failing.

> "Open" and "closed" follow the electrical meaning: an **open** circuit blocks calls to OpenFGA, a **closed** circuit lets them through. An open circuit does not open access to documents; it is the fast path of the fail-closed behavior above.

1. After `failure_threshold` consecutive failures, the circuit opens.
2. While it is open, requests on protected indices fail immediately with a circuit breaker error, without calling OpenFGA.
3. Once `reset_timeout_ms` has elapsed since the last failure, the circuit closes again and calls to OpenFGA resume. It reopens after another `failure_threshold` consecutive failures.

## Monitoring

### Log Messages

The plugin logs at different levels:

```
# INFO: Successful operations
[INFO] OpenFGA client service initialized successfully
[INFO] Batch check completed successfully: 45/50 documents authorized

# WARN: Non-critical issues
[WARN] No user ID found in request headers, denying access
[WARN] OpenFGA check failed, denying all documents

# ERROR: Critical failures
[ERROR] Circuit breaker opened after 5 consecutive failures
[ERROR] Failed to initialize OpenFGA client service
```

### Metrics to Monitor

- Authorization check latency (p50, p95, p99)
- OpenFGA API success rate
- Circuit breaker state
- Documents filtered per request

## Troubleshooting

### No Results Returned

**Symptom**: Queries return 0 results when documents exist

**Possible Causes**:

1. User has no permissions in OpenFGA
2. Resource ID field is missing from documents
3. `missing_resource_policy` is set to `DENY`

**Solutions**:

- Verify permissions in OpenFGA
- Check document structure for `resource_id` field
- Temporarily set `missing_resource_policy: ALLOW` for testing

### Authorization Not Applied

**Symptom**: All documents returned regardless of permissions

**Possible Causes**:

1. Plugin disabled (`enabled: false`)
2. Index matches blacklist pattern

**Solutions**:

- Check `openfga.enabled` setting
- Review blacklist/whitelist configuration

### High Latency

**Symptom**: Queries are slow

**Possible Causes**:

1. OpenFGA server is slow/overloaded
2. Batch size too small
3. Too many sequential batches

**Solutions**:

- Increase `batch.max_size` to 50-100
- Increase `batch.max_parallel` to 20-50
- Scale OpenFGA server

### Circuit Breaker Open

**Symptom**: All requests fail with circuit breaker error

**Solutions**:

1. Check OpenFGA server health
2. Verify network connectivity
3. Wait for reset timeout to elapse
4. Restart Elasticsearch to reset circuit

## Getting Started — Step-by-Step Tutorial

This tutorial walks you through setting up the plugin end-to-end in a local environment using Docker.

### Step 1: Start OpenFGA

```bash
docker run -d --name openfga -p 8080:8080 openfga/openfga run
```

Verify it's running:

```bash
curl http://localhost:8080/healthz
```

### Step 2: Create an OpenFGA Store

```bash
curl -X POST http://localhost:8080/stores \
  -H "Content-Type: application/json" \
  -d '{"name": "elasticsearch-demo"}'
```

Note the `id` from the response — this is your **store ID** (e.g., `01HXYZ1234ABCD`).

### Step 3: Create an Authorization Model

Using the store ID from the previous step:

```bash
curl -X POST http://localhost:8080/stores/{store_id}/authorization-models \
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
                { "type": "user" }
              ]
            }
          }
        }
      }
    ]
  }'
```

### Step 4: Build the Plugin

```bash
./gradlew build
```

The plugin ZIP is created at `build/distributions/elasticsearch-openfga-plugin-1.0.0.zip`.

### Step 5: Install Elasticsearch with the Plugin

If you're running Elasticsearch locally:

```bash
# Install the plugin
bin/elasticsearch-plugin install file:///absolute/path/to/elasticsearch-openfga-plugin-1.0.0.zip
```

### Step 6: Configure Elasticsearch

Add the following to your `elasticsearch.yml`, replacing `{store_id}` with the value from Step 2:

```yaml
openfga.server.url: "http://localhost:8080"
openfga.server.store_id: "{store_id}"
openfga.authorization.object_type: "document"
openfga.authorization.relation: "viewer"
openfga.authorization.resource_field: "resource_id"
openfga.authorization.user_header: "X-User-ID"
```

Start (or restart) Elasticsearch:

```bash
bin/elasticsearch
```

### Step 7: Index Sample Documents

```bash
# Document that alice will be able to see
curl -X POST "localhost:9200/documents/_doc/1" \
  -H "Content-Type: application/json" \
  -d '{"title": "Public Report", "resource_id": "doc-1", "content": "Hello world"}'

# Document that only bob will be able to see
curl -X POST "localhost:9200/documents/_doc/2" \
  -H "Content-Type: application/json" \
  -d '{"title": "Secret Report", "resource_id": "doc-2", "content": "Top secret"}'

# Document that both alice and bob can see
curl -X POST "localhost:9200/documents/_doc/3" \
  -H "Content-Type: application/json" \
  -d '{"title": "Shared Report", "resource_id": "doc-3", "content": "Shared content"}'
```

### Step 8: Grant Permissions in OpenFGA

```bash
curl -X POST http://localhost:8080/stores/{store_id}/write \
  -H "Content-Type: application/json" \
  -d '{
    "writes": {
      "tuple_keys": [
        {"user": "user:alice", "relation": "viewer", "object": "document:doc-1"},
        {"user": "user:alice", "relation": "viewer", "object": "document:doc-3"},
        {"user": "user:bob",   "relation": "viewer", "object": "document:doc-2"},
        {"user": "user:bob",   "relation": "viewer", "object": "document:doc-3"}
      ]
    }
  }'
```

### Step 9: Query as Different Users

Search as **alice** — should return `doc-1` and `doc-3`:

```bash
curl -X GET "localhost:9200/documents/_search" \
  -H "X-User-ID: alice" \
  -H "Content-Type: application/json" \
  -d '{"query": {"match_all": {}}}'
```

Search as **bob** — should return `doc-2` and `doc-3`:

```bash
curl -X GET "localhost:9200/documents/_search" \
  -H "X-User-ID: bob" \
  -H "Content-Type: application/json" \
  -d '{"query": {"match_all": {}}}'
```

Search as **charlie** (no permissions) — should return no documents:

```bash
curl -X GET "localhost:9200/documents/_search" \
  -H "X-User-ID: charlie" \
  -H "Content-Type: application/json" \
  -d '{"query": {"match_all": {}}}'
```

### Step 10: Clean Up

```bash
docker stop openfga && docker rm openfga
```

## Development

### Running Tests

```bash
# Run unit tests
./gradlew test

# Run Docker integration tests (starts containers, builds, installs, tests)
./docker/test.sh

# Run tests only (containers already running)
./docker/test.sh --skip-setup
```

### Project Structure

```
src/main/java/net/j/elasticsearch/openfga/
├── OpenFgaAuthorizationPlugin.java      # Main plugin class
├── client/
│   ├── OpenFgaClientService.java        # OpenFGA SDK wrapper
│   ├── BatchCheckRequest.java           # Batch request builder
│   └── *Exception.java                  # Exception classes
├── config/
│   └── OpenFgaPluginSettings.java       # Configuration
├── filter/
│   ├── OpenFgaAuthorizationFilter.java  # Core authorization logic
│   └── IndexAuthorizationFilter.java    # Index filtering
└── extractor/
    ├── ResourceIdExtractor.java         # Resource ID extraction
    └── UserContextExtractor.java        # User header extraction
```

## Limitations

1. **Post-Filtering Impact**: Documents are fetched before filtering, impacting deep pagination
2. **Aggregation Accuracy**: Aggregations reflect pre-filter counts, not post-filter
3. **No Query Rewriting**: Cannot optimize queries based on permissions
4. **Header-Based Auth**: Relies on upstream authentication to populate user header

## Future Enhancements

### High Priority

- [ ] **Over-fetching for pagination correctness** — Post-filtering breaks pagination: requesting a page of 10 may return fewer results after unauthorized documents are removed. Implement over-fetching (e.g., 2x requested size), filter, and backfill with `search_after` if the page is short. Cap iterations to bound latency.
- [ ] **GetResponse/MultiGetResponse filter tests** — Both Get and MultiGet response filtering are implemented but have zero test coverage. Add tests for authorized access, unauthorized access (returns `found: false`), non-existent documents, and mixed multi-get scenarios.

### Medium Priority

- [ ] **Circuit breaker behavior tests** — The circuit breaker open/close/reset logic is untested. Add tests for: opening after threshold failures, blocking requests while open, and resetting after timeout.
- [ ] **OpenFGA client error path tests** — `executeSdkBatchCheck` has four catch branches (timeout, execution exception, interruption, generic) with no test coverage.
- [ ] **Authorization caching** — Add a short TTL cache (e.g., 5 seconds) for user+resource authorization decisions to reduce OpenFGA calls for repeated queries by the same user.
- [ ] **Stricter settings validation** — Validate URL format for `serverUrl` and non-empty values for `objectType`/`relation` at startup, instead of failing at runtime with cryptic SDK errors.

### Low Priority

- [ ] **Index alias expansion** — Blacklist/whitelist checks don't resolve index aliases. An alias pointing to a system index could bypass the blacklist.
- [ ] **Metrics and monitoring** — Expose filtered document counts, circuit breaker state, and authorization latency for production observability.
- [ ] **Pre-filtering using OpenFGA ListObjects API** — Query-time optimization to reduce the number of documents fetched before filtering.
- [ ] **Scroll API support** — The scroll API may bypass the authorization filter. Ensure scrolled results are also filtered.
- [ ] **Aggregation adjustment** — Aggregations currently reflect pre-filter counts, which can be misleading. Adjust counts to match post-filter results where possible.
- [ ] **Dynamic configuration updates** — Allow settings changes (e.g., enabling/disabling the plugin, updating index lists) without restarting Elasticsearch.

## Security Considerations

- **Header Spoofing**: Use with reverse proxy that validates user identity
- **Network Security**: Secure communication with OpenFGA (use HTTPS)
- **API Token**: Store API tokens securely, use `Filtered` setting property
- **Fail-Closed**: Requests fail rather than return unauthorized documents when OpenFGA is unavailable — no data leaks during outages

## License

This project is licensed under the MIT License. See the [LICENSE](LICENSE) file for details.

## Contributing

[Add contribution guidelines here]

## Support

For issues and questions:

- GitHub Issues: [repository-url]/issues
- Documentation: [documentation-url]
- OpenFGA Docs: https://openfga.dev/docs
