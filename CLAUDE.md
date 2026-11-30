# CLAUDE.md — Project Guidelines

## Project Overview

Elasticsearch 9.0.1 plugin providing document-level authorization via [OpenFGA](https://openfga.dev/). Intercepts search/get responses and filters out documents the user is not authorized to view.

## Build & Test

```bash
./gradlew build          # compile + test + buildPluginZip
./gradlew test           # unit tests only
./gradlew buildPluginZip # produce plugin zip (no tests)
```

- Java 21 required
- Output zip: `build/distributions/elasticsearch-openfga-plugin-1.0.0.zip`
- The zip **must** include `plugin-descriptor.properties` and `entitlement-policy.yaml` at root level (configured in `build.gradle`)

## Docker Integration Testing

```bash
docker-compose -f docker/docker-compose.yml up -d   # start ES + OpenFGA
docker cp build/distributions/elasticsearch-openfga-plugin-1.0.0.zip es-openfga-test:/tmp/
docker exec es-openfga-test elasticsearch-plugin install --batch file:///tmp/elasticsearch-openfga-plugin-1.0.0.zip
docker restart es-openfga-test
```

Always use `--batch` flag when installing the plugin in Docker (no TTY for interactive prompts).

## Package & Architecture

- Package: `net.j.elasticsearch.openfga`
- License: MIT

### Key files

| File | Role |
|------|------|
| `OpenFgaAuthorizationPlugin.java` | Main plugin entry point, ES lifecycle |
| `filter/OpenFgaAuthorizationFilter.java` | ActionFilter — intercepts requests, filters responses |
| `filter/IndexAuthorizationFilter.java` | Index blacklist/whitelist pattern matching |
| `client/OpenFgaClientService.java` | OpenFGA SDK client wrapper with circuit breaker |
| `client/BatchCheckRequest.java` | Batch request builder + result types |
| `config/OpenFgaPluginSettings.java` | All `openfga.*` settings |
| `extractor/ResourceIdExtractor.java` | Extracts resource ID from document source |
| `extractor/UserContextExtractor.java` | Extracts user ID from thread context headers |

### Important design decisions

1. **OpenFGA Java SDK v0.9.5** — We use the official `dev.openfga:openfga-sdk` for authorization checks. ES 9.x classloader isolation keeps Jackson (bundled with the SDK) from conflicting with ES core. The SDK's `clientBatchCheck()` handles parallelism and batching internally.
2. **Supplier-based lazy init** — `getActionFilters()` is called before `createComponents()` in ES plugin lifecycle. The filter receives `Supplier<T>` wrappers resolved at request time.
3. **SDK-managed threading** — The OpenFGA SDK manages its own `HttpClient` and threading. No need to inject ES thread pools.
4. **Entitlements (ES 9.x)** — ES 9.x replaced the Java Security Manager with an entitlement system. Network access and thread management are declared via `entitlement-policy.yaml` using `ALL-UNNAMED` scope (no more `doPrivileged` or `plugin-security.policy`). The file must be at the **root level** of the plugin zip.
5. **Index blacklist before user header check** — internal ES actions (ML datafeeds, etc.) target system indices and have no user header. Blacklist check must come first to let them through.
6. **`getRestHeaders()`** — must be overridden to propagate `X-User-ID` from HTTP request into `ThreadContext`.
7. **Single-pass source extraction** — ES 9.x enforces single-call semantics on `SearchHit.getSourceAsMap()`. The filter uses `getSourceRef()` + manual JSON parsing to avoid consuming the source.
8. **Unpooled SearchHit copies** — ES 9.x uses reference counting on `SearchHit`. When constructing a filtered response, hits must be copied via `SearchHit.unpooled()` with source transferred via `sourceRef()`, otherwise `_source` is lost when the original response's refcount drops.

## Conventions

- Settings prefix: `openfga.*` (defined in `OpenFgaPluginSettings`)
- Default index blacklist: `.kibana*`, `.elastic*`, `.security*`, `.monitoring*`, `.ml-*`, `.transform*`, `.async-search*`, `.apm*`
- Missing user header on authorized indices returns `SecurityException`
- Always fail-closed: when OpenFGA is unavailable, requests on protected indices fail with an error (no fail-open mode); documents without a check result are filtered out
- Tests use JUnit 5 + Mockito
