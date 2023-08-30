# ADR-001: Single-threaded NIO event loop

## Status

Accepted

## Context

The server originally used a thread-per-connection model: each client got its own thread, all sharing a HashMap for the key-value store. This worked fine for testing with a couple of redis-cli sessions, but it doesn't match how Redis actually works. A senior on my team pointed out that Redis uses a single-threaded event loop, not threads, and suggested I look into Java NIO selectors.

Thread-per-connection also has a scalability problem. Every connection spawns a new thread, and past a few hundred clients the context-switching overhead starts to dominate.

## Decision

Use a single-threaded NIO Selector event loop. One thread handles all connections by multiplexing I/O events through a Selector: accepting new clients, reading commands, writing responses. A teammate mentioned that Redis uses epoll underneath for this, and NIO's Selector does something similar on the Java side.

## Consequences

Going single-threaded eliminated the threading concerns entirely. There is no concurrent access to the data store, so a plain HashMap is correct and no synchronization is needed. I actually didn't think about this until after the rewrite — looking back, the old thread-per-connection version was sharing a HashMap across threads without any locking. It never blew up in testing, but it wasn't correct.

The trade-off is that NIO introduces complexity that doesn't exist in the blocking model. A disconnected client leaves a dead channel registered with the Selector, which makes select() return immediately in a tight loop and spikes CPU. I had to close channels explicitly on EOF to clean that up. On top of that, TCP doesn't guarantee a full command arrives in a single read. With the old BufferedReader, readLine() blocked until a complete line showed up. With non-blocking NIO, channel.read() returns whatever is available, which can be half a command. I ended up building a per-connection buffer that accumulates data across reads, with the parser backing off when it hits incomplete data. That was the hardest bug to find — it only showed up when I tested with a larger value, well after the initial rewrite.

Single-threaded also means the event loop must never block. Any slow operation on the loop thread stalls all clients. This hasn't been a problem yet since all commands are fast key lookups, but it's something to watch if the server takes on heavier work.