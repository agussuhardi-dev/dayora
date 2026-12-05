$ErrorActionPreference = 'Stop'
Push-Location (Join-Path $PSScriptRoot '../..')
try {
    cargo build --release --locked
    if ($LASTEXITCODE -ne 0) { throw 'Rust build failed.' }
    if (-not (Get-Command ISCC.exe -ErrorAction SilentlyContinue)) { throw 'Add Inno Setup ISCC.exe to PATH.' }
    ISCC.exe (Join-Path $PSScriptRoot 'DayoraAgent.iss')
    if ($LASTEXITCODE -ne 0) { throw 'Installer build failed.' }
} finally {
    Pop-Location
}
