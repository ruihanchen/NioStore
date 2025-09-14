# sweep.ps1

.\mvnw.cmd test-compile dependency:copy-dependencies -q

foreach ($server in "nio", "vt") {
    foreach ($latency in 0, 10) {
        $proc = Start-Process java `
            -ArgumentList "-cp", "target\classes;target\test-classes;target\dependency\*", `
            "com.chendev.niostore.BenchmarkRunner", $server, $latency `
            -PassThru -WindowStyle Hidden
        Start-Sleep -Seconds 3

        foreach ($c in 1, 10, 50, 100, 500, 1000) {
            Write-Host "--- $server latency=${latency}ms c=$c ---"
            docker run --rm redis:7.0 redis-benchmark `
                -h host.docker.internal -p 6379 `
                -t set,get -n 5000 -c $c -q
        }

        Stop-Process -Id $proc.Id -Force
        Start-Sleep -Seconds 2
    }
}