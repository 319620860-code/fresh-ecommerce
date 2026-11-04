param([Parameter(Mandatory = $true)][string]$Target)

# sql\*.sql hard-code "USE fresh_ecommerce" and drop all 51 tables, so importing them while
# config.txt points at another DB_NAME would wipe that other database. This writes a copy of
# every script under sql_runtime with the database name swapped. Keep this file ASCII-only:
# Windows PowerShell decodes a BOM-less .ps1 with the ANSI codepage, which mangles CJK text.
# Read/write UTF-8 without BOM, otherwise mysql treats the Chinese comments as syntax errors.
$base = if ($PSScriptRoot) { $PSScriptRoot } else { (Get-Location).Path }
$src = Join-Path $base 'sql'
$dst = Join-Path $base 'sql_runtime'
if (Test-Path $dst) { Remove-Item -Recurse -Force $dst }
New-Item -ItemType Directory $dst | Out-Null

$utf8NoBom = New-Object System.Text.UTF8Encoding($false)
$files = @(Get-ChildItem -Path (Join-Path $src '*.sql'))
foreach ($f in $files) {
    $text = [System.IO.File]::ReadAllText($f.FullName, [System.Text.Encoding]::UTF8)
    $text = $text -replace 'fresh_ecommerce', $Target
    [System.IO.File]::WriteAllText((Join-Path $dst $f.Name), $text, $utf8NoBom)
}
Write-Output ("rewrote " + $files.Count + " sql files for database " + $Target)
