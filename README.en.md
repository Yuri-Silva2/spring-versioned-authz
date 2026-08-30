# Spring Versioned AuthZ

**English** | [Português](README.md)

Distributed authorization caching with versioned permission snapshots for Spring Boot.

Calling an identity service on every request adds latency and couples request availability to that service. A local cache helps, but permission revocation becomes a distributed invalidation problem. This starter combines permission snapshots, a versioned local cache, monotonic tenant versions, RabbitMQ notifications, and periodic Redis version refreshes.

> [!IMPORTANT]
> This project currently declares no public artifact repository in its build. The Maven coordinates below describe the artifact built from this repository; install or publish it through a repository available to your application before consuming it.

## Contents

- [Why](#why)
- [How it works](#how-it-works)
- [Quick start](#quick-start)
- [Default Redis snapshot format](#default-redis-snapshot-format)
- [Authorization](#authorization)
- [Rich decisions](#rich-decisions)
- [Custom loaders](#custom-loaders)
- [Bypass policies](#bypass-policies)
- [RabbitMQ invalidation](#rabbitmq-invalidation)
- [Observability](#observability)
- [Configuration](#configuration)
- [Consistency model](#consistency-model)
- [Failure scenarios](#failure-scenarios)
- [Architecture](#architecture)
- [Trade-offs](#trade-offs)
- [Limitations](#limitations)
- [Testing](#testing)

## Why

`spring-versioned-authz` evaluates a permission from a user snapshot for a tenant. The snapshot is cached locally under a key that includes the tenant permission version. When the version changes, a new cache key is used; old entries naturally stop participating in authorization decisions.

```mermaid
flowchart LR
    S[Source of truth] --> R[(Redis snapshots and tenant version)]
    S --> E[PermissionVersionChanged]
    E --> Q[(RabbitMQ)]
    R --> A[Service A]
    R --> B[Service B]
    Q --> A
    Q --> B
    A --> AC[Version provider + L1 cache + AuthorizationService]
    B --> BC[Version provider + L1 cache + AuthorizationService]
```

## How it works

For `can(UUID userId, UUID tenantId, String permission)` or `decide(...)`:

1. `AuthorizationService` checks `AuthorizationBypassPolicy`.
2. If bypassed, it returns an allowed decision with `BYPASS` source.
3. Otherwise, `TenantPermissionVersionProvider` resolves the tenant version from its local version cache, refreshing from Redis when required.
4. The L1 `PermissionCache` is queried with `(tenantId, userId, version)`.
5. On a miss, `PermissionSnapshotProvider` delegates to `PermissionSnapshotLoader`.
6. The permission is evaluated against the resulting `PermissionSet`.
7. The service returns a boolean or an `AuthorizationDecision`.

## Quick start

Build and install the current source locally:

```bash
./mvnw install
```

Then use the coordinates declared by this project:

```xml
<dependency>
    <groupId>io.foco.versionedauthz</groupId>
    <artifactId>spring-versioned-authz</artifactId>
    <version>1.2.4</version>
</dependency>
```

The project targets Java 21 and uses Spring Boot 4.0.1 as its parent.

Configure Redis for Spring Data Redis so a `StringRedisTemplate` is available. Redis is required by the built-in tenant-version provider; a custom snapshot loader does not remove that requirement.

## Default Redis snapshot format

When a `StringRedisTemplate` exists and the application does not define a `PermissionSnapshotLoader`, auto-configuration creates `RedisPermissionSnapshotLoader`.

For prefix `authz` (the default), user roles are stored in a Redis set:

```text
authz:tenant:{tenantId}:user:{userId}:roles
```

Each role has a set of permissions:

```text
authz:tenant:{tenantId}:role:{roleId}:perms
```

The loader unions permissions from all roles and removes duplicates. A missing role set or permission set produces an empty contribution.

```bash
TENANT=11111111-1111-1111-1111-111111111111
USER=22222222-2222-2222-2222-222222222222

SADD "authz:tenant:${TENANT}:user:${USER}:roles" admin viewer
SADD "authz:tenant:${TENANT}:role:admin:perms" ORDER_READ ORDER_APPROVE
SADD "authz:tenant:${TENANT}:role:viewer:perms" ORDER_READ
SET "authz:tenant:${TENANT}:version" 1
```

## Authorization

The auto-configured authorization bean is named `authz`.

```java
@PreAuthorize("@authz.can(#userId, #tenantId, 'ORDER_READ')")
public Order getOrder(UUID userId, UUID tenantId) {
    // ...
}
```

Use `can(...)` when only an allow/deny result is needed.

## Rich decisions

Use `decide(...)` for diagnostics, tests, or administrative APIs:

```java
AuthorizationDecision decision = authz.decide(userId, tenantId, "ORDER_APPROVE");

boolean allowed = decision.allowed();
long version = decision.version();
CacheSource source = decision.source();
AuthorizationDecisionReason reason = decision.reason();
```

`CacheSource` values are `BYPASS`, `L1_HIT`, and `L1_MISS`. `AuthorizationDecisionReason` values are `BYPASS_POLICY_ALLOWED`, `PERMISSION_GRANTED`, and `PERMISSION_NOT_FOUND`.

## Custom loaders

Applications can replace the default Redis snapshot format by defining the existing SPI:

```java
@Bean
PermissionSnapshotLoader permissionSnapshotLoader() {
    return (userId, tenantId) -> new PermissionSet(Set.of("ORDER_READ"));
}
```

When this bean is present, `RedisPermissionSnapshotLoader` backs off. The custom loader is still called through `PermissionSnapshotProvider`.

## Bypass policies

The default `AuthorizationBypassPolicy` always returns `false`. An application can provide its own policy:

```java
@Bean
AuthorizationBypassPolicy authorizationBypassPolicy() {
    return userId -> trustedAutomationUsers.contains(userId);
}
```

The starter does not access `SecurityContextHolder`; resolving the current application principal, if needed, belongs to the consuming application.

## RabbitMQ invalidation

RabbitMQ is optional. Rabbit infrastructure is created only when:

- `authz.rabbit.enabled=true` (the default), and
- a Spring AMQP `ConnectionFactory` bean exists.

The listener is additionally created only when `authz.rabbit.queue` is configured. It consumes this payload:

```json
{
  "tenantId": "11111111-1111-1111-1111-111111111111",
  "version": 12
}
```

This is `PermissionVersionChanged(UUID tenantId, long version)`.

```text
eventVersion > localVersion   -> apply version and invalidate that tenant's L1 entries
eventVersion <= localVersion  -> ignore
```

This protects the listener from duplicate and out-of-order delivery. It does not provide exactly-once delivery.

## Observability

### Logs

```yaml
authz:
  observability:
    log-decisions: true
    log-events: true
```

Decision logs:

```text
authz decision userId=... tenantId=... permission=ORDER_READ allowed=true version=7 source=L1_HIT reason=PERMISSION_GRANTED
```

Version-event logs:

```text
permission version event tenantId=... eventVersion=12 localVersion=11 outcome=APPLIED
```

### Metrics

With `authz.observability.metrics-enabled=true` and a `MeterRegistry` bean, the starter records Micrometer counters. The application selects and configures any exporter, such as Prometheus, Datadog, or OTLP.

| Metric | Tags | Meaning |
| --- | --- | --- |
| `authz.decisions` | `result=allowed|denied`, `source=hit|miss|bypass` | Authorization decisions |
| `authz.events` | `outcome=applied|ignored` | Permission-version events observed by the listener |
| `authz.cache.invalidations` | none | Tenant L1 invalidations caused by applied events |

`userId`, `tenantId`, `permission`, versions, and role IDs are intentionally not metric tags. They are high-cardinality values and belong in logs, not Prometheus-style labels.

## Configuration

| Property | Default | Description |
| --- | --- | --- |
| `authz.cache.l1-ttl` | `10m` | Expiry after write for the local Caffeine permission cache |
| `authz.cache.version-refresh-interval` | `30s` | Interval before a cached tenant version is refreshed from Redis |
| `authz.redis.key-prefix` | `authz` | Prefix for snapshot and tenant-version Redis keys |
| `authz.rabbit.enabled` | `true` | Enables RabbitMQ infrastructure when a `ConnectionFactory` is available |
| `authz.rabbit.exchange` | `authz.events` | Durable topic exchange name |
| `authz.rabbit.queue` | unset | Queue name; required to create the listener, queue, and binding |
| `authz.rabbit.routing-key` | `authz.#` | Binding routing key when a queue is configured |
| `authz.observability.log-decisions` | `false` | Emits authorization decision logs at INFO |
| `authz.observability.log-events` | `false` | Emits permission-version event logs at INFO |
| `authz.observability.metrics-enabled` | `false` | Enables metrics when a `MeterRegistry` is available |

```yaml
authz:
  cache:
    l1-ttl: 10m
    version-refresh-interval: 30s
  redis:
    key-prefix: authz
  rabbit:
    enabled: true
    exchange: authz.events
    queue: orders-service.authz
    routing-key: authz.#
  observability:
    log-decisions: false
    log-events: false
    metrics-enabled: true
```

## Consistency model

Authorization is eventually consistent. An applied RabbitMQ version event quickly makes a service use a new cache key. If a service misses an event, the next configured Redis version refresh can discover the newer tenant version; with the default configuration, that refresh is attempted after 30 seconds from the local version load.

This is not immediate, strongly consistent revocation. The starter does not publish events or update snapshots. Reliable publication of permission-version changes is the responsibility of the source-of-truth application; a producer may choose to use a transactional outbox, but this starter does not implement one.

## Failure scenarios

<details>
<summary>What if an event is delivered twice?</summary>

The first event can apply if its version is newer. The duplicate has `eventVersion <= localVersion` and is ignored without another invalidation.
</details>

<details>
<summary>What if events arrive out of order?</summary>

Only a version greater than the locally known version applies. Older events cannot move the local version backward.
</details>

<details>
<summary>What if a service misses an event?</summary>

When the tenant-version provider next refreshes from Redis, it can observe the newer version and subsequent decisions use a new L1 cache key. This depends on Redis containing the current version and does not guarantee an immediate update.
</details>

<details>
<summary>What if Redis is unavailable?</summary>

When a Redis read is required for a tenant version or default snapshot, the Redis exception propagates. The starter has no retry, fallback snapshot, or fail-open behavior.
</details>

<details>
<summary>What if I do not want the default Redis snapshot schema?</summary>

Provide a `PermissionSnapshotLoader` bean. It replaces `RedisPermissionSnapshotLoader`, while tenant version resolution continues to use Redis.
</details>

## Architecture

```mermaid
flowchart TD
    AS[AuthorizationService] --> TVP[TenantPermissionVersionProvider]
    AS --> PC[PermissionCache]
    AS --> PSP[PermissionSnapshotProvider]
    PSP --> PSL[PermissionSnapshotLoader]
    PSL -. default .-> RPSL[RedisPermissionSnapshotLoader]
    PVCL[PermissionVersionChangedListener] --> TVP
    PVCL --> PC
    AS --> AM[AuthzMetrics]
    PVCL --> AM
```

## Trade-offs

| Approach | Latency and coupling | Revocation behavior | Operational cost |
| --- | --- | --- | --- |
| Identity-service call per request | A remote call is part of every decision | May reflect changes immediately, but makes authorization dependent on the source's availability and latency | Little cache complexity, stronger service coupling |
| Redis snapshot per decision | Each decision depends on a remote Redis read | Reflects the snapshot available in Redis | More Redis operations on the critical path |
| Local cache alone | Very fast read path after warm-up | Can remain stale without an additional invalidation or versioning strategy | Simple to operate, but with weak control over revocations |
| Versioned L1 cache + events + periodic refresh | The decision path remains local after warm-up | Events accelerate convergence; periodic version refresh recovers changes not observed by the consumer | Requires Redis versioning and, optionally, messaging |

## Limitations

- Authorization is eventually consistent; immediate revocation is not guaranteed.
- Authorization is based on permission strings scoped by user and tenant. It is not a resource-level policy engine.
- Redis is required for tenant-version resolution, even when a custom `PermissionSnapshotLoader` is provided.
- The default Redis snapshot loader expects the documented Redis `SET` schema.
- RabbitMQ invalidation is optional and requires a `ConnectionFactory` and a configured consumer queue.
- Updating the authorization source of truth, advancing permission versions, and reliably publishing version-change events are outside the starter's scope.
- The starter does not implement application-level retry or circuit breaking for Redis operations.
- RabbitMQ delivery and retry semantics remain the responsibility of the configured broker and listener infrastructure; the starter does not provide its own retry topology.

## Testing

Run the suite with:

```bash
./mvnw test
```

On Windows:

```powershell
.\mvnw.cmd test
```

The suite covers authorization decisions, bypass, L1 hit/miss behavior, Redis snapshot loading, tenant-version refresh, monotonic event handling, tenant-local invalidation, optional Rabbit bootstrap, logs, metrics, and loader/policy customization.
