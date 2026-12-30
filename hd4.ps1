# Local HD4 only. Keep Gradle, Android and gomobile settings process-local.
$ErrorActionPreference = 'Stop'
$python = (Get-Command python.exe -CommandType Application -ErrorAction SilentlyContinue |
    Where-Object Source -NotLike '*\WindowsApps\*' | Select-Object -First 1).Source
if (!$python) {
    $python = "$HOME\.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe"
}
if (!(Test-Path -LiteralPath $python)) { throw 'Python 3.11+ required' }
& $python -B "$PSScriptRoot\tools\hd4\local.py" @args
exit $LASTEXITCODE
