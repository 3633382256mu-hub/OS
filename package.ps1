$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
$candidates = @($env:JAVA_HOME)
$candidates += Get-Command jpackage.exe -All -ErrorAction SilentlyContinue | ForEach-Object {
    Split-Path (Split-Path $_.Source)
}
foreach ($root in "$env:USERPROFILE\.jdks","$env:ProgramFiles\Java","$env:ProgramFiles\Eclipse Adoptium") {
    if (Test-Path -LiteralPath $root) {
        $candidates += (Get-ChildItem -LiteralPath $root -Directory -Filter '*21*').FullName
    }
}
$jdk = $candidates | Where-Object {
    $_ -and (Test-Path -LiteralPath "$_\bin\jpackage.exe") -and
        (Select-String -LiteralPath "$_\release" -Pattern '^JAVA_VERSION="21(\.|")')
} | Select-Object -First 1
if (-not $jdk) { throw 'Set JAVA_HOME to a JDK 21 installation including jpackage.' }
$env:JAVA_HOME = $jdk
$env:Path = "$jdk\bin;$env:Path"
& .\mvnw.cmd -B package
if ($LASTEXITCODE) { throw 'Build or tests failed' }

$repo = Join-Path $env:USERPROFILE '.m2\repository'
[xml]$pom = Get-Content -Raw pom.xml
$version = $pom.project.properties.'sqlite.version'
$fx = $pom.project.properties.'javafx.version'
$modules = @("$jdk\jmods", "$PSScriptRoot\target\OS-1.0-SNAPSHOT.jar",
    "$repo\org\xerial\sqlite-jdbc\$version\sqlite-jdbc-$version.jar")
foreach ($module in 'base','graphics','controls','fxml') {
    $modules += "$repo\org\openjfx\javafx-$module\$fx\javafx-$module-$fx-win.jar"
}
$dest = Join-Path $PSScriptRoot 'target\release'
if (Test-Path -LiteralPath "$dest\PageLab") {
    $dest = Join-Path $PSScriptRoot ('target\release-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
}
& "$jdk\bin\jpackage.exe" --type app-image --app-version 1.0.0 --name PageLab --dest $dest --module-path ($modules -join ';') --module com.charging.os/com.charging.os.Launcher --add-modules jdk.charsets,jdk.crypto.ec --java-options "-Dfile.encoding=UTF-8" --java-options '-Dorg.sqlite.lib.path=$APPDIR' --java-options '-Dorg.sqlite.tmpdir=$APPDIR'
if ($LASTEXITCODE) { throw 'jpackage failed' }

# The Maven graphics jar carries native DLLs as resources. A linked runtime loads them from bin.
Add-Type -AssemblyName System.IO.Compression.FileSystem
$graphics = [IO.Compression.ZipFile]::OpenRead(($modules | Where-Object { $_ -like '*javafx-graphics-*-win.jar' }))
try {
    foreach ($entry in $graphics.Entries) {
        if ($entry.Name -like '*.dll') {
            [IO.Compression.ZipFileExtensions]::ExtractToFile($entry, "$dest\PageLab\runtime\bin\$($entry.Name)", $true)
        }
    }
} finally { $graphics.Dispose() }
# Avoid extracting SQLite into a potentially restricted temporary directory.
$sqlite = [IO.Compression.ZipFile]::OpenRead(($modules | Where-Object { $_ -like '*sqlite-jdbc-*.jar' }))
try {
    $driver = $sqlite.GetEntry('org/sqlite/native/Windows/x86_64/sqlitejdbc.dll')
    [IO.Compression.ZipFileExtensions]::ExtractToFile($driver, "$dest\PageLab\app\sqlitejdbc.dll", $true)
} finally { $sqlite.Dispose() }
Write-Output "$dest\PageLab\PageLab.exe"
