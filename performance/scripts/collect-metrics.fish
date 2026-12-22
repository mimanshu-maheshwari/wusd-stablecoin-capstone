#!/usr/bin/env fish

if test (count $argv) -lt 1
    echo 'Usage: fish performance/scripts/collect-metrics.fish <output-directory> [samples] [interval-seconds]' >&2
    exit 1
end

set -l output_dir $argv[1]
set -l samples 60
set -l interval 5

if test (count $argv) -ge 2
    set samples $argv[2]
end

if test (count $argv) -ge 3
    set interval $argv[3]
end

if not string match -qr '^[1-9][0-9]*$' -- $samples
    echo 'Samples must be a positive integer' >&2
    exit 1
end

if not string match -qr '^[1-9][0-9]*$' -- $interval
    echo 'Interval must be a positive integer' >&2
    exit 1
end

if not set -q BRIDGE_URL
    set -gx BRIDGE_URL http://localhost:8080
end

mkdir -p "$output_dir"; or exit 1

set -l metrics \
    process.cpu.usage \
    system.cpu.usage \
    jvm.memory.used \
    jvm.gc.pause \
    jvm.gc.memory.allocated \
    jvm.threads.live \
    hikaricp.connections.active \
    hikaricp.connections.idle \
    hikaricp.connections.pending \
    hikaricp.connections.acquire \
    hikaricp.connections.timeout \
    http.server.requests \
    resilience4j.circuitbreaker.state \
    resilience4j.circuitbreaker.calls \
    resilience4j.circuitbreaker.failure.rate \
    resilience4j.circuitbreaker.slow.call.rate \
    resilience4j.bulkhead.available.concurrent.calls \
    resilience4j.retry.calls \
    resilience4j.ratelimiter.available.permissions

for i in (seq $samples)
    set -l stamp (date -u +%Y%m%dT%H%M%SZ)
    set -l sample_dir "$output_dir/$stamp"

    mkdir -p "$sample_dir"

    for metric in $metrics
        if not curl -fsS --max-time 3 \
                "$BRIDGE_URL/actuator/metrics/$metric" >"$sample_dir/$metric.json" 2>"$sample_dir/$metric.error"

            rm -f "$sample_dir/$metric.json"
        end
    end

    echo "Collected sample $i/$samples at $stamp"

    if test $i -lt $samples
        sleep $interval
    end
end
