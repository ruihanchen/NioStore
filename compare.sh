#!/bin/bash
CLI="docker run --rm redis:7.0 redis-cli -h host.docker.internal"

check() {
    nio=$($CLI -p 6379 "$@" 2>&1)
    real=$($CLI -p 6380 "$@" 2>&1)
    if [ "$nio" != "$real" ]; then
        echo "DIFF: $@"
        echo "  niostore: $nio"
        echo "  redis:    $real"
    fi
}

check PING
check SET testkey hello
check GET testkey
check DEL testkey
check GET testkey
check SET counter 10
check INCR counter
check GET counter

echo "done"