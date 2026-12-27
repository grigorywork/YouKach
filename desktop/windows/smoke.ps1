# Runs only on the isolated Windows CI worker. Close only the child of this test launcher.
$ErrorActionPreference = 'Stop'
$root = (Resolve-Path 'desktop/build/windows/YouKach').Path
$launcher = Start-Process -FilePath (Join-Path $root 'YouKach.exe') -PassThru
try {
    for ($i = 0; $i -lt 50; $i++) {
        $child = Get-CimInstance Win32_Process -Filter "ParentProcessId = $($launcher.Id) AND Name = 'javaw.exe'" |
            Select-Object -First 1
        if ($null -ne $child) {
            $window = Get-Process -Id $child.ProcessId
            if ($window.MainWindowTitle -eq 'YouKach' -and $window.Responding) {
                Write-Output 'Windows launcher PASS'
                if (-not $window.CloseMainWindow()) { throw 'Close failed' }
                if (-not $launcher.WaitForExit(30000) -or $launcher.ExitCode -ne 0) { throw 'Shutdown failed' }
                exit 0
            }
        }
        Start-Sleep -Seconds 1
    }
    throw 'Window startup failed'
} finally {
    if (-not $launcher.HasExited) { $launcher.Kill($true) }
}
