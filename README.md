# NioStore

A Redis-compatible in-memory key-value server I built from scratch in Java 17 to understand how a single-threaded server handles many connections and how Redis expires keys without scanning everything.

No production dependencies.

I tested it against real Redis 7.0 with Testcontainers. I didn't trust my own reading of the RESP spec, and it turned out I was right not to.

## Supported Commands

| Category | Commands |
|----------|----------|
| Strings  | SET (EX/PX), GET, DEL, INCR, MGET, MSET |
| Hashes   | HSET, HGET, HDEL, HEXISTS, HGETALL, HLEN |
| Expiry   | EXPIRE, TTL |
| Server   | PING, ECHO |

## Running

```
./mvnw exec:java
```

Then in another terminal:

```
docker run -it --rm redis:7.0 redis-cli -h host.docker.internal -p 6379
host.docker.internal:6379> SET hello world
OK
host.docker.internal:6379> GET hello
"world"
host.docker.internal:6379> INCR counter
(integer) 1
```

## Architecture

Single-threaded NIO selector event loop. One thread handles all connections through non-blocking I/O.

```mermaid
flowchart LR
    A[Clients] -->|TCP| B[Selector]
    B -->|read| C[RespParser]
    C -->|command| D[CommandDispatcher]
    D --> E[Store]
    C -.->|partial frame| C
    B -->|every cycle| F[sweep 20 keys]
    F --> E
```

Incoming bytes go into a per-connection ByteBuffer (4 KB). The RESP parser reads one complete command at a time. If the buffer holds only part of a frame, `buffer.get()` throws `BufferUnderflowException` and the read loop resets the position to wait for more data.

Malformed RESP (bad length, negative bulk count) returns an error and closes the connection. Command errors like wrong arity or a non-integer value return `-ERR` and keep the connection open.

Expired keys get cleaned up two ways. Lazy deletion checks the deadline on every read. A periodic sweep samples 20 random keys each loop iteration and removes expired ones. This is a simplified version of what Redis does (Redis re-runs the sweep if more than 25% of sampled keys are expired).

## Design Decisions

The commit history shows the full journey including dead ends. These two ADRs capture the decisions that shaped the final design:

**[ADR-001: Concurrency model](docs/adr/ADR-001-concurrency-model.md).** Started with a blocking `ServerSocket`, one client at a time. Adding a thread per connection fixed that. But then I read that Redis handles thousands of clients on one thread and couldn't figure out how. Spent a while assuming I needed a thread pool of some kind before I understood the event loop was the actual design, not a workaround. A teammate pointed me to Doug Lea's "Scalable IO in Java" paper and I rewrote the server around `java.nio.Selector`. All three stages are in the commit history.

**[ADR-002: Key expiry](docs/adr/ADR-002-key-expiry.md).** Lazy deletion alone leaks memory for keys nobody reads again. Added a sweep, but the first version scanned all keys and hit a `ConcurrentModificationException` removing entries during iteration. I reached for `ConcurrentHashMap` because that's what the top Stack Overflow answer said, without thinking about what "concurrent" actually meant. Benchmarked it, 27% slower. The CME was about iterator invalidation, not thread contention. Reverted to `HashMap` with collect-then-remove. Benchmark numbers are in the ADR.

## Performance

Measured with `redis-benchmark -t set,get -n 10000 -c <N> -q` against Redis 7.0 (Windows 11, Docker Desktop). NioStore ran on the host JVM, Redis ran inside a container, so the network paths aren't equal.

|  | NioStore | Redis 7.0 |
|---|---|---|
| SET (1 client) | 3,459 req/s | 2,247 req/s |
| GET (1 client) | 3,744 req/s | 2,323 req/s |
| SET (50 clients) | 15,625 req/s | 33,113 req/s |
| GET (50 clients) | 17,825 req/s | 39,370 req/s |

The single-client row surprised me since there's no way I should be faster than Redis. I think `-c 1` just doesn't exercise Redis's event loop, and my client hits loopback while Redis's goes through Docker's NAT.

At 50 clients Redis is about 2x faster. We're both single-threaded, so the difference isn't the threading model. From what I can tell, the main cost on my side is allocating a fresh `ByteBuffer` and `byte[]` for every response. Redis presumably reuses output buffers.

## Known Limitations

- **No type system.** String and hash keys live in separate maps. A key can be both types at once, which Redis doesn't allow (`WRONGTYPE`). Would need a type registry checked at every command entry point.

- **Partial writes.** `channel.write()` might not flush everything for a big response. I tried to trigger this with a 200-field HGETALL, but each `writeBulkString` call is small enough that the socket buffer drains before it fills up. Couldn't reproduce it. Production would need `OP_WRITE` registration and a pending-write queue.

- **Read buffer is 4 KB.** Can't store values bigger than that.

- **Sampling sweep is O(n)** because it copies the full key list before shuffling.

- **Inline commands not supported.** Only RESP protocol. Doesn't come up with redis-cli or Jedis.

- **Minor edge cases.** INCR overflow, negative TTL, and sub-second TTL rounding don't exactly match Redis. Noted in the code.

## Testing

24 tests across two files.

**RespParserTest** (9 tests) covers happy path and error boundaries: malformed prefixes, invalid lengths, negative counts, and incomplete frames. The incomplete-frame test checks that the parser throws `BufferUnderflowException`, which is what the read loop catches to do mark/reset.

**RedisDiffTest** (15 tests) starts a real Redis 7.0 with Testcontainers and runs the same operations against both servers. Covers strings, hashes, expiry, arity errors, value-parsing errors, SET atomicity (a failed `SET ... EX abc` shouldn't overwrite the existing value), and whether malformed frames close the connection while command errors don't.

```
./mvnw clean test     # requires Docker
```