$ErrorActionPreference = 'Stop'

$cloudRoot = (Resolve-Path (Join-Path $PSScriptRoot '..')).Path
$projectRoot = (Resolve-Path (Join-Path $cloudRoot '..')).Path
$pythonRoot = Join-Path $projectRoot 'python-ai'
$python = Join-Path $pythonRoot '.venv\Scripts\python.exe'
$maven = (Get-Command mvn -ErrorAction Stop).Source

if (-not (Test-Path $python)) {
    throw "Python virtual environment not found: $python. Create it and install python-ai/requirements-dev.txt first."
}

Write-Host 'Running FastAPI assistant tests...'
Push-Location $pythonRoot
try {
    & $python -m pytest -q
    if ($LASTEXITCODE -ne 0) {
        throw "Python tests failed with exit code $LASTEXITCODE."
    }
} finally {
    Pop-Location
}

Write-Host 'Running pet-order unit tests. Live order integration tests remain skipped by default.'
Push-Location $cloudRoot
try {
    & $maven -pl pet-order -DskipTests=false test
    if ($LASTEXITCODE -ne 0) {
        throw "Java tests failed with exit code $LASTEXITCODE."
    }
} finally {
    Pop-Location
}

Write-Host 'All non-destructive test suites passed.'
