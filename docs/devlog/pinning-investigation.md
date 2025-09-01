# pinning investigation

added 10ms Thread.sleep to dispatch() to simulate slow downstream, ran
redis-benchmark against both servers. 50 connections, 10ms latency, VT
should be able to overlap 50 sleeps in parallel.

VT came back at 92.64 req/s. tried c=5 too: 92.59. connection count
went up 10x, throughput didn't move. p50 at c=50 was 503ms. divide by
49 clients waiting ahead of you and you get 10.3ms per command. that's
a single-server queue.

ran with -Djdk.tracePinnedThreads=full:

```
VirtualThread[#41]/runnable@ForkJoinPool-1-worker-2 reason:MONITOR
    java.base/java.lang.VirtualThread.parkNanos(VirtualThread.java:635)
    java.base/java.lang.Thread.sleep(Thread.java:507)
    com.chendev.niostore.CommandDispatcher.dispatch(CommandDispatcher.java:83) <== monitors:1
```

reason:MONITOR, dispatch <== monitors:1. the synchronized i put on for
thread safety was pinning the virtual thread. sleep inside synchronized
can't unmount, carrier stuck for the full 10ms. only one stack for the
whole run. it can't have pinned just once though, the throughput is too
flat for that, so tracePinnedThreads must dedup identical stacks.

searched "java virtual thread pinning fix" and found it. every article
says replace synchronized with ReentrantLock. did that.

pinning trace gone. throughput: 92.44. p50 actually went up a bit,
540ms vs 503ms. nothing got better, maybe slightly worse.

this is the CHM thing again. i took the top search result without asking
whether it addressed the thing that was actually slow. ADR-002 all over.

first thought was maybe the logging. logger.debug(command) is inside the
lock and windows console writes can be slow. checked the old README
numbers though, 15625 req/s at 50 clients with the same debug line on.
so logging costs microseconds per call. not that.

went back and stared at dispatch(). the lock still covered the entire
method including the sleep. one thread at a time, each holds it for
10ms. ok so pinning wasn't the bottleneck. the lock is.

moved everything out of the lock except handler.handle(). sleep doesn't
touch the store, parsing and handler lookup read from final maps that
never change after construction. only the handler modifies shared state.

reran. 92.22. same number. again. i started thinking maybe virtual
threads just don't scale the way the docs say they do. maybe dispatch()
has some other bottleneck. went back and reread the Loom JEP trying to
figure out what i was misunderstanding.

came back to the terminal and scrolled up through the SET lines:

```
12:15:45.165 SET
12:15:45.176 SET
12:15:45.187 SET
```

11ms apart, perfectly even. if 50 threads were sleeping in parallel
they'd all wake up around the same time and the timestamps would
cluster. this was still serial.

hadn't recompiled. ten minutes of doubting the JEP because i was running
last commit's bytecode. ran mvn compile, reran:

```
VT:  4132 req/s   p50=11ms
NIO:   93 req/s   p50=525ms
```

VT p50 went from 503ms to 11ms. 1x the service time instead of 49x.
no more queue.

NIO didn't change. single thread, one sleep at a time, doesn't matter
where the lock is.

44x.

still don't know why NIO was 64 req/s the first time and 93 later with
no code change. same machine, same code. haven't tried latency=0 yet,
or scaling connection count beyond 50.