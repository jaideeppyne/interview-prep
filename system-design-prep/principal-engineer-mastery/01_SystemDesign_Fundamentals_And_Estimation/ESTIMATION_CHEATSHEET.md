# Estimation Cheat Sheet

Use this before every HLD mock. Say assumptions out loud, round aggressively, and sanity-check the result.

## Time

| Unit | Approximation |
|------|---------------|
| 1 day | 86,400 seconds, round to 100,000 |
| 1 month | about 30 days |
| 1 year | about 365 days |

## Traffic

```text
QPS = daily_requests / 100,000
peak QPS = average QPS * peak factor
```

Common peak factors:

| Product | Peak factor |
|---------|-------------|
| Enterprise SaaS | 2-5x |
| Social/feed | 5-10x |
| Flash sale / ticketing | 10-100x |
| Batch/cron | bursty; estimate separately |

## Storage

```text
daily_storage = writes_per_day * average_object_size
annual_storage = daily_storage * 365 * replication_or_erasure_overhead
```

Useful units:

```text
1 KB  ~= 1,000 bytes
1 MB  ~= 1,000 KB
1 GB  ~= 1,000 MB
1 TB  ~= 1,000 GB
1 PB  ~= 1,000 TB
```

## Memory / Cache

```text
cache_memory = hot_items * average_item_size * overhead_factor
```

Use overhead factor `1.2x-2x` for metadata, allocator overhead, keys, and object wrappers.

Hit ratio sanity:

```text
origin_qps = total_qps * (1 - hit_ratio)
```

## Bandwidth

```text
bandwidth_bytes_per_sec = qps * response_size_bytes
bandwidth_bits_per_sec = bytes_per_sec * 8
```

Example:

```text
10,000 QPS * 100 KB = 1 GB/s ~= 8 Gbps
```

## Availability Budgets

| SLO | Allowed downtime / month |
|-----|--------------------------|
| 99% | about 7.2 hours |
| 99.9% | about 43 minutes |
| 99.99% | about 4.3 minutes |
| 99.999% | about 26 seconds |

## Latency Budget Template

```text
Client/network: ___ ms
Edge/LB/auth: ___ ms
Service logic: ___ ms
Cache: ___ ms
Database: ___ ms
Downstream calls: ___ ms
Queue/async: not on critical path
p99 target: ___ ms
```

## Fanout

```text
outbound_messages_per_sec = source_events_per_sec * average_recipients
```

Use fanout-on-write when:
- reads must be fast,
- follower count is modest,
- write amplification is acceptable.

Use fanout-on-read when:
- authors have huge fanout,
- writes must stay cheap,
- read merge cost is acceptable.

Hybrid is usually strongest for feeds.

## What To Say When You Do Not Know A Number

Use bounded assumptions:

```text
I do not know the exact production number, so I will pick a conservative round assumption and keep the design elastic. If this is 10x higher, the first bottleneck would be [component], and I would change [specific partitioning/cache/queue choice].
```

## Bad Math Checks

- Did you accidentally use daily active users as requests per second?
- Did you forget peak factor?
- Did you multiply by replication overhead?
- Did you confuse bytes and bits?
- Did you estimate average latency when the SLO is p99?
- Did you put async work on the critical path?
- Did you assume independent failures without checking shared dependencies?
