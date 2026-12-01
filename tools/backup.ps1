<#
.SYNOPSIS
  A dated, checked backup of the application's database. Schedule it nightly (Task Scheduler or cron).

.DESCRIPTION
  Writes a compressed pg_dump to -OutDir, proves it can be read (pg_restore --list), optionally encrypts it with a
  passphrase (AES-256, from -Passphrase or the BACKUP_PASSPHRASE variable) and keeps the newest -Keep files.
  Connection settings come from the repository's .env (DB_HOST, DB_PORT, DB_NAME, DB_USERNAME, DB_PASSWORD).

  The backup holds personal data and the encrypted fields, which cannot be read without PII_ENCRYPTION_KEY. Keep that key
  somewhere else, not in the same place as the backups. Copy the files off the server too.
#>
param(
    [string] $OutDir = "D:\backups\medicore",
    [int] $Keep = 14,
    [string] $Passphrase = $env:BACKUP_PASSPHRASE
)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\db-common.ps1"

$settings = Read-DbSettings
New-Item -ItemType Directory -Force $OutDir | Out-Null
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$file = Join-Path $OutDir "$($settings.Name)-$stamp.dump"

$env:PGPASSWORD = $settings.Password
$watch = [Diagnostics.Stopwatch]::StartNew()
& (Get-PgTool pg_dump) -h $settings.Host -p $settings.Port -U $settings.User -d $settings.Name -Fc -f $file
if ($LASTEXITCODE -ne 0) { throw "pg_dump failed" }

# A backup that cannot be read is not a backup.
$entries = & (Get-PgTool pg_restore) --list $file | Measure-Object -Line
if ($LASTEXITCODE -ne 0 -or $entries.Lines -lt 50) { throw "The backup could not be read back" }

if ($Passphrase) {
    $encrypted = "$file.enc"
    $env:BACKUP_PASSPHRASE = $Passphrase
    & openssl enc -aes-256-cbc -pbkdf2 -salt -in $file -out $encrypted -pass env:BACKUP_PASSPHRASE
    if ($LASTEXITCODE -ne 0) { throw "Encryption failed" }
    Remove-Item $file
    $file = $encrypted
}
else {
    Write-Warning "No passphrase given: this backup is not encrypted. Keep it on an encrypted disk."
}

Get-ChildItem $OutDir -File | Where-Object { $_.Name -like "$($settings.Name)-*" } | Sort-Object LastWriteTime -Descending |
    Select-Object -Skip $Keep | Remove-Item -Force

$size = [math]::Round((Get-Item $file).Length / 1MB, 1)
Write-Output "Backup written: $file ($size MB, $($entries.Lines) objects, $([math]::Round($watch.Elapsed.TotalSeconds, 1)) s)"
