# Shared by backup.ps1 and restore-drill.ps1.

function Read-DbSettings {
    $env = @{}
    foreach ($line in Get-Content (Join-Path $PSScriptRoot "..\.env")) {
        if ($line -match '^\s*([A-Z_]+)\s*=\s*([^#]*?)\s*(#.*)?$') { $env[$Matches[1]] = $Matches[2] }
    }
    [pscustomobject]@{
        Host     = if ($env.DB_HOST) { $env.DB_HOST } else { "localhost" }
        Port     = if ($env.DB_PORT) { $env.DB_PORT } else { "5433" }
        Name     = if ($env.DB_NAME) { $env.DB_NAME } else { "medicore_hms" }
        User     = if ($env.DB_USERNAME) { $env.DB_USERNAME } else { "postgres" }
        Password = $env.DB_PASSWORD
    }
}

function Get-PgTool([string] $name) {
    $found = Get-Command $name -ErrorAction SilentlyContinue
    if ($found) { return $found.Source }
    $path = Get-ChildItem "C:\Program Files\PostgreSQL\*\bin\$name.exe" -ErrorAction SilentlyContinue | Sort-Object FullName -Descending | Select-Object -First 1
    if (-not $path) { throw "$name was not found. Install the PostgreSQL client tools or add them to PATH." }
    $path.FullName
}

# Exact row counts of every table the application owns, as "schema.table count" lines.
$script:CountSql = @"
select table_schema || '.' || table_name || ' ' ||
       (xpath('/row/c/text()', query_to_xml(format('select count(*) as c from %I.%I', table_schema, table_name), false, true, '')))[1]::text
from information_schema.tables
where table_type = 'BASE TABLE' and table_schema not in ('pg_catalog', 'information_schema', 'flyway')
order by 1
"@
