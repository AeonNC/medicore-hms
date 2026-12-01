<#
.SYNOPSIS
  Proves a backup can be restored: restores it into a scratch database, compares every table's row count with the live
  database, checks the audit hash chain and reports how long it took. Run it regularly, and after changing the backup.

.DESCRIPTION
  The live database is only read. Take a fresh backup first (tools\backup.ps1) so the counts can match.
  Use -Keep to leave the scratch database in place, for example to run the load test against it.
#>
param(
    [string] $Backup,
    [string] $BackupDir = "D:\backups\medicore",
    [string] $Scratch = "medicore_restore_drill",
    [string] $Passphrase = $env:BACKUP_PASSPHRASE,
    [switch] $Keep
)
$ErrorActionPreference = "Stop"
. "$PSScriptRoot\db-common.ps1"

$settings = Read-DbSettings
if (-not $Backup) {
    $Backup = (Get-ChildItem $BackupDir -File | Where-Object { $_.Name -like "$($settings.Name)-*" } | Sort-Object LastWriteTime -Descending | Select-Object -First 1).FullName
}
if (-not $Backup) { throw "No backup found in $BackupDir" }
$env:PGPASSWORD = $settings.Password
$psql = Get-PgTool psql
$connection = @("-h", $settings.Host, "-p", $settings.Port, "-U", $settings.User)

$dump = $Backup
if ($Backup.EndsWith(".enc")) {
    if (-not $Passphrase) { throw "The backup is encrypted: give -Passphrase or set BACKUP_PASSPHRASE" }
    $dump = "$Backup.drill.dump"   # next to the backup, not in the system temp folder
    $env:BACKUP_PASSPHRASE = $Passphrase
    & openssl enc -d -aes-256-cbc -pbkdf2 -in $Backup -out $dump -pass env:BACKUP_PASSPHRASE
    if ($LASTEXITCODE -ne 0) { throw "The backup could not be decrypted (wrong passphrase?)" }
}

& $psql @connection -d postgres -v ON_ERROR_STOP=1 -q -c "drop database if exists $Scratch" -c "create database $Scratch"
$watch = [Diagnostics.Stopwatch]::StartNew()
& (Get-PgTool pg_restore) @connection -d $Scratch --no-owner --exit-on-error $dump
if ($LASTEXITCODE -ne 0) { throw "pg_restore failed" }
$seconds = [math]::Round($watch.Elapsed.TotalSeconds, 1)
if ($dump -ne $Backup) { Remove-Item $dump }

$live = & $psql @connection -d $settings.Name -At -c $script:CountSql
$restored = & $psql @connection -d $Scratch -At -c $script:CountSql
$different = Compare-Object $live $restored | ForEach-Object { "$($_.SideIndicator) $($_.InputObject)" }

$chain = (& $psql @connection -d $Scratch -At -F "," -c "select ok, checked from audit.verify()").Split(",")
$tables = ($restored | Measure-Object).Count
$rows = ($restored | ForEach-Object { [long]($_ -split " ")[-1] } | Measure-Object -Sum).Sum

Write-Output "Restore drill"
Write-Output "  Backup:        $Backup ($([math]::Round((Get-Item $Backup).Length / 1MB, 1)) MB)"
Write-Output "  Restore time:  $seconds s"
Write-Output "  Tables:        $tables, $rows rows"
Write-Output "  Row counts:    $(if ($different) { 'DIFFER' } else { 'identical to the live database' })"
$different | ForEach-Object { Write-Output "    $_" }
Write-Output "  Audit chain:   ok=$($chain[0]), $($chain[1]) entries checked"

if (-not $Keep) { & $psql @connection -d postgres -q -c "drop database $Scratch" }
if ($different -or $chain[0] -ne "t") { exit 1 }
