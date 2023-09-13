# ADR-002: Key expiry — lazy deletion and periodic sweep

## Status

Accepted

## Context

After adding EXPIRE and TTL, expired keys need to be actually removed from memory. Recording a deadline alone doesn't help if nothing enforces it.

I started with lazy deletion: every read command checks the key's deadline and removes it if expired. This handles keys that clients keep accessing, but during testing I noticed a key was still in memory long after its TTL because nothing ever read it again. Lazy deletion only cleans up keys that someone actually touches.

## Decision

Use both mechanisms. Lazy deletion handles the immediate case: a client reads an expired key and gets nil. A periodic sweep handles the rest: on every event loop iteration, walk the expiry table and remove anything past its deadline. Between the two, expired keys don't stick around for long.

## Consequences

The two mechanisms cover different cases. Lazy gives clients immediate feedback on read. The sweep catches keys that expire and are never read, which would otherwise stay in memory indefinitely.

The sweep currently checks every entry in the expiry table on each loop iteration. With the few keys I'm testing with that's fine, but it would probably need some kind of bounded approach if the table gets large.

The sweep also runs on the event loop thread, so a large cleanup blocks client I/O for its duration. This is a consequence of the single-threaded design from ADR-001. Hasn't been a problem yet with my test workload.