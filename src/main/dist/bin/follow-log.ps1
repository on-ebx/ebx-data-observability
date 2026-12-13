# Shows the service log live while EBX Data Observability starts and runs (start.bat --logs).
# Prints the log from its first line, says when the dashboard answers, and keeps following new lines.
# Ctrl+C stops showing the log only: the service runs on in the background.
param(
    [Parameter(Mandatory = $true)][string]$Log,
    [string]$ErrLog = '',
    [int]$ProcessId = 0,
    [string]$Url = '',
    [switch]$OpenBrowser,
    [int]$TimeoutSeconds = 120,
    # the service already runs: start near the end of the log instead of its first line
    [switch]$Recent
)

$ProgressPreference = 'SilentlyContinue'   # no progress bar on each health check
# self-signed HTTPS certificates are fine for a local health check (Windows PowerShell 5.1)
try { [System.Net.ServicePointManager]::ServerCertificateValidationCallback = { $true } } catch { }

function Test-Up {
    if (-not $Url) { return $false }
    try {
        $r = Invoke-WebRequest -Uri ($Url + 'actuator/health') -UseBasicParsing -TimeoutSec 2
        return $r.StatusCode -eq 200
    } catch { return $false }
}

function Test-Alive {
    if ($ProcessId -le 0) { return $true }
    return [bool](Get-Process -Id $ProcessId -ErrorAction SilentlyContinue)
}

# wait for the log file (Java creates it a moment after it starts)
$waited = 0
while (-not (Test-Path -LiteralPath $Log)) {
    if (-not (Test-Alive)) { break }
    Start-Sleep -Milliseconds 250
    $waited += 250
    if ($waited -gt 15000) { break }
}

$stream = $null
$reader = $null
if (Test-Path -LiteralPath $Log) {
    # read while Java keeps writing: share the file for reading and writing
    $stream = [System.IO.File]::Open($Log, 'Open', 'Read', 'ReadWrite')
    if ($Recent -and $stream.Length -gt 16384) {
        [void]$stream.Seek(-16384, 'End')
        $reader = New-Object System.IO.StreamReader($stream)
        [void]$reader.ReadLine()   # skip the partial first line
    } else {
        $reader = New-Object System.IO.StreamReader($stream)
    }
}

Write-Host "Showing the log: $Log   (Ctrl+C stops showing it; the service keeps running)" -ForegroundColor DarkGray
$up = $false
$started = Get-Date
$lastCheck = [datetime]::MinValue
while ($true) {
    $any = $false
    if (-not $reader -and (Test-Path -LiteralPath $Log)) {
        $stream = [System.IO.File]::Open($Log, 'Open', 'Read', 'ReadWrite')
        $reader = New-Object System.IO.StreamReader($stream)
    }
    if ($reader) {
        while ($null -ne ($line = $reader.ReadLine())) { Write-Host $line; $any = $true }
    }
    if (((Get-Date) - $lastCheck).TotalSeconds -ge 2) {
        $lastCheck = Get-Date
        if (-not (Test-Alive)) {
            if ($reader) { while ($null -ne ($line = $reader.ReadLine())) { Write-Host $line } }
            Write-Host ''
            Write-Host 'The service stopped.' -ForegroundColor Red
            if ($ErrLog -and (Test-Path -LiteralPath $ErrLog) -and (Get-Item -LiteralPath $ErrLog).Length -gt 0) {
                Write-Host "Errors ($ErrLog):" -ForegroundColor Red
                Get-Content -LiteralPath $ErrLog -Tail 30
            }
            exit 1
        }
        if (-not $up -and $Url) {
            if (Test-Up) {
                $up = $true
                Write-Host ''
                Write-Host "Running: $Url" -ForegroundColor Green
                if ($OpenBrowser) { Start-Process $Url }
            } elseif (((Get-Date) - $started).TotalSeconds -gt $TimeoutSeconds) {
                Write-Host "EBX Observability has not answered for $TimeoutSeconds seconds; still showing the log." -ForegroundColor Yellow
                $started = [datetime]::MaxValue.AddYears(-1)
            }
        }
    }
    if (-not $any) { Start-Sleep -Milliseconds 300 }
}
