# NioStore

![CI](https://github.com/ruihanchen/niostore/actions/workflows/ci.yml/badge.svg)

A Redis-compatible in-memory key-value server built from scratch with no production dependencies. It started as a Java 17 project to understand how single-threaded servers handle many connections. After Java 21 shipped virtual threads, I upgraded and added a second server implementation to answer a question I kept seeing argued but never measured: when does thread-per-request beat an event loop, and when doesn't it?

Both servers share the same RESP parser, command dispatcher, and store. The only difference is how they handle connections.

## What I found

With a 10ms simulated downstream call (I/O-bound), the virtual-thread server scales linearly with connections up to a point. The event loop can't overlap the sleep, so it's stuck at ~95 req/s no matter how many clients connect.

| connections | NioServer (event loop) | VirtualThreadServer |
|---|---|---|
| 1 | 87 | 87 |
| 10 | 95 | 885 |
| 50 | 95 | 4,433 |
| 100 | 95 | 8,772 |
| 500 | 95 | 35,461 |
| 1,000 | 95 | 34,483 |

NioServer processes commands serially: theoretical max is 1/service_time = 100 req/s. VirtualThreadServer overlaps the sleep across connections: theoretical max is connections/service_time.

| connections | VT predicted | VT measured | efficiency |
|---|---|---|---|
| 10 | 1,000 | 885 | 89% |
| 50 | 5,000 | 4,433 | 89% |
| 100 | 10,000 | 8,772 | 88% |
| 500 | 50,000 | 35,461 | 71% |
| 1,000 | 100,000 | 34,483 | 34% |

NioServer holds at ~95 regardless of connection count (95% of the single-thread ceiling). Up to c=100 the VT gap is a fixed per-request overhead, stable at ~11ms p50. At c=500 p50 starts climbing (12.9ms) and at c=1000 it jumps to 26ms. I assumed carrier-thread contention: 1,000 virtual threads competing for 24 default carriers. To test this I restricted the scheduler to a single carrier (`-Djdk.virtualThreadScheduler.parallelism=1`, `-Djdk.virtualThreadScheduler.maxPoolSize=1`). Throughput went up, not down: 42K vs 37K with default carriers. Multiple carriers are actually a cost here, not a benefit. The ReentrantLock serializes handler.handle(), so at most one virtual thread does CPU work at any moment. Extra carriers just add OS-level context switching for threads that are either sleeping or waiting for the lock. The remaining gap to the 100K theoretical ceiling is undiagnosed.

Without the simulated call (pure in-memory, CPU-bound), the event loop is slightly faster. There's nothing to overlap, and the virtual-thread server pays for lock contention and scheduling overhead.

| connections | NioServer | VirtualThreadServer |
|---|---|---|
| 1 | 4,052 | 4,045 |
| 50 | 44,643 | 37,037 |
| 100 | 48,077 | 41,667 |

Virtual threads didn't make anything faster. They made it possible for blocking calls to overlap. When there's no blocking, there's nothing to gain.

Measured with `redis-benchmark` through Docker on Windows 11. Numbers are directional, not publishable. The sweep script in the repo reproduces them.

## Architecture

```mermaid
flowchart LR
    subgraph NioServer
        A1[Clients] -->|TCP| B1[Selector]
        B1 --> C1[Connection buffer]
    end
    subgraph VirtualThreadServer
        A2[Clients] -->|TCP| B2[accept]
        B2 -->|per connection| C2[virtual thread]
    end
    C1 --> P[RespParser]
    C2 --> P
    P --> D[CommandDispatcher]
    D --> S[Store]
    D --> SW[sweep]
    SW --> S
```

**NioServer.** Single-threaded `Selector` event loop. One thread multiplexes all connections through non-blocking I/O. Partial frames are buffered per-connection in a `Connection` object attached to the `SelectionKey`. Same single-threaded multiplexing idea as Redis, different implementation.

**VirtualThreadServer.** One virtual thread per connection, blocking `ServerSocketChannel`. The per-connection buffer is just a local variable on the thread's stack. No `Selector`, no `SelectionKey`, about half the code.

Both bind to the same port (one at a time) and pass diff tests against real Redis.

## The pinning investigation

Getting from 93 req/s to 4,433 took three steps, not one. The full story is in [docs/devlog/pinning-investigation.md](docs/devlog/pinning-investigation.md).

Short version: I added `synchronized` to protect the shared store from concurrent virtual threads. That caused carrier-thread pinning. I replaced it with `ReentrantLock`, which fixed the pinning but didn't change throughput at all, because the lock still covered a 10ms sleep. Throughput only moved after I narrowed the lock to just the store mutation.

The part that stuck with me: I forgot to recompile between runs and spent ten minutes convinced the fix hadn't worked. The timestamps in the debug log gave it away. Lesson: if the numbers don't change, check your build before you check your theory.

Java 24 (JEP 491) removes the synchronized pinning problem at the JVM level. The diagnostic method (JFR, `-Djdk.tracePinnedThreads`) and the principle (don't hold locks across blocking calls) still apply to other pinning sources.

## Design decisions

The commit history shows the full path including wrong turns. These ADRs capture the decisions that shaped the final design:

[ADR-001: Concurrency model.](docs/adr/ADR-001-concurrency-model.md) Why NIO instead of thread-per-connection. Started with blocking `ServerSocket`, then threads, then the event loop. The first thread-per-connection version had a data race I didn't notice until the NIO rewrite made it irrelevant.

[ADR-002: Key expiry.](docs/adr/ADR-002-key-expiry.md) Lazy deletion plus a periodic sweep. Reached for `ConcurrentHashMap` to fix an iteration bug, benchmarked it, 27% slower. The bug was iterator invalidation, not thread contention.

[ADR-003: Lock granularity.](docs/adr/ADR-003-lock-granularity.md) Reconsidered `ConcurrentHashMap` now that the virtual-thread server actually has thread contention. Still doesn't work because DEL and SET are compound operations across multiple maps. Landed on `ReentrantLock` around just the handler, after going through `synchronized` on the whole method first.

## Supported commands

| Category | Commands |
|---|---|
| Strings | SET (EX/PX), GET, DEL, INCR, MGET, MSET |
| Hashes | HSET, HGET, HDEL, HEXISTS, HGETALL, HLEN |
| Expiry | EXPIRE, TTL |
| Server | PING, ECHO |

## Running

```bash
./mvnw exec:java                    # starts NioServer on port 6379
```

Then connect with any Redis client:

```bash
docker run -it --rm redis:7.0 redis-cli -h host.docker.internal -p 6379
```

## Testing

50 tests. The parser tests (10) cover RESP framing edge cases. The diff tests (20 per server) start a real Redis 7.0 with Testcontainers and run the same suite against each server, comparing its responses to Redis. Cross-type WRONGTYPE tests verify that type enforcement matches Redis behavior.

```bash
./mvnw clean test     # requires Docker
```

## Known limitations

Read buffer is 4 KB. A frame larger than that causes the event loop to spin. The parser accepts bulk strings up to 1 MB, but the transport can't deliver them.

Partial writes are unchecked in NioServer. `channel.write()` in non-blocking mode might not flush everything. Hasn't been triggered with the small responses this server produces, but production would need `OP_WRITE` registration and a pending-write queue. VirtualThreadServer uses blocking writes, which complete in one call, so this doesn't apply there.

`handler.handle()` still includes `channel.write()`, so every response write happens under the lock. At current throughput levels this doesn't matter (tested by removing the lock, throughput unchanged). The store mutation is fully serialized, same as Redis, but the I/O around it (read, parse, simulated downstream) runs concurrently across virtual threads.

Sampling sweep copies the full key list before shuffling. O(n) in the number of keys with TTLs.

Inline commands not supported. RESP only. Doesn't come up with redis-cli or Jedis.

INCR overflow, negative TTL, and sub-second TTL rounding don't exactly match Redis. Noted in the code.