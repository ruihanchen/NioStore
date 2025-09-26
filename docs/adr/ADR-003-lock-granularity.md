# ADR-003: Lock granularity for the virtual-thread server

## Status

Accepted

## Context

The virtual-thread server has multiple threads calling dispatch() at the same time. The store is a plain HashMap, which isn't thread-safe, so I needed a lock.

I went back and reread ADR-002. I rejected ConcurrentHashMap last time because "the server is single-threaded, there's no contention to protect against." That's not true anymore. But CHM still doesn't work here: DEL removes from store, hashes, and expires. SET writes to store and expires. Those need to happen atomically, and CHM only protects individual map operations. Store exposes its raw maps, so there's no layer below the dispatcher where a finer lock could go.

## Decision

ReentrantLock around handler.handle() only. Parsing, handler lookup, arity checks, and the sleep all stay outside the lock. handlers and minArgs are final maps filled in the constructor, so they don't need protection.

I didn't start here. I started with synchronized on the whole dispatch() method, which was correct but caused pinning. Virtual threads can't unmount while holding a monitor, so the carrier was stuck for the full duration of each command. Switching to ReentrantLock fixed the pinning but throughput stayed the same, because the lock still covered everything including a 10ms sleep. Throughput only went from 93 to 4433 req/s after I narrowed the lock to just handler.handle().

## Consequences

Under I/O load, VT throughput scales roughly linearly with connections (87 at c=1, 4433 at c=50, 8726 at c=100). Under the same load NioServer stays at ~95 req/s no matter how many connections, because the single event loop thread sleeps once per command and everyone else waits. NioServer is unaffected by the lock since it's single-threaded and never contends.

handler.handle() still includes channel.write(). The lat=0 sweep shows both servers topping out around 40-50K, so I suspected the write syscall inside the lock. I removed the lock and re-ran at c=50: throughput didn't move (35K vs 37K). The lock isn't the ceiling. It's somewhere outside the server, but I didn't chase it further.