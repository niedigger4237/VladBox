<#
.SYNOPSIS
Local HD4 builds and artifact retention. See docs/hd4/local.md.
.EXAMPLE
./hd4.ps1 storage
.EXAMPLE
./hd4.ps1 clean --dry-run
.EXAMPLE
./hd4.ps1 prune --dry-run
.DESCRIPTION
storage reports sizes and the full plan. clean removes disposable outputs.
prune also rotates signed Previews, old private Core caches and finished logs.
The build lock covers compilation, verification and automatic pruning.
#>
$ErrorActionPreference = 'Stop'
$python = (Get-Command python.exe -CommandType Application -ErrorAction SilentlyContinue |
    Where-Object Source -NotLike '*\WindowsApps\*' | Select-Object -First 1).Source
if (!$python) {
    $python = "$HOME\.cache\codex-runtimes\codex-primary-runtime\dependencies\python\python.exe"
}
if (!(Test-Path -LiteralPath $python)) { throw 'Python 3.11+ required' }
$hd4Arguments = @($args | ForEach-Object { if ($_ -eq '-WhatIf') { '--dry-run' } else { $_ } })
& $python -B "$PSScriptRoot\tools\hd4\local.py" @hd4Arguments
exit $LASTEXITCODE
