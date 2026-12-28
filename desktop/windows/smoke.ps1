# Runs only on the isolated Windows CI worker. Locate the JVM shipped with this exact package.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path 'desktop/build/windows/YouKach').Path
$runtime = Join-Path $root 'runtime\bin\javaw.exe'
$executable = Join-Path $root 'YouKach.exe'
$metadata = [System.Diagnostics.FileVersionInfo]::GetVersionInfo($executable)
if ($metadata.ProductName -cne 'YouKach' -or $metadata.FileDescription -cne 'YouKach' -or
    $metadata.FileVersion -ne '1.0.0.0' -or $metadata.ProductVersion -ne '1.0.0.0') {
    throw 'Unexpected Windows launcher name or version'
}
$launcher = Start-Process -FilePath $executable -PassThru
try {
    for ($i = 0; $i -lt 50; $i++) {
        $window = Get-Process -Name javaw -ErrorAction SilentlyContinue |
            Where-Object { $_.Path -eq $runtime } | Select-Object -First 1
        if ($i % 10 -eq 1) {
            Write-Output "JVM found $($null -ne $window) with visible window $($window.MainWindowHandle -ne 0)"
        }
        if ($null -ne $window -and $window.MainWindowTitle -ceq 'YouKach' -and $window.Responding) {
            Write-Output 'Windows launcher PASS'
            if (-not $window.CloseMainWindow()) { throw 'Close failed' }
            if (-not $launcher.WaitForExit(30000) -or $launcher.ExitCode -ne 0) { throw 'Shutdown failed' }
            exit 0
        }
        if ($launcher.HasExited) { throw "Early exit $($launcher.ExitCode)" }
        Start-Sleep -Seconds 1
    }
    throw 'Window startup failed'
} finally {
    if (-not $launcher.HasExited) { $launcher.Kill($true) }
}
