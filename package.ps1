$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $PSScriptRoot
if (-not $env:JAVA_HOME -or -not (Test-Path "$env:JAVA_HOME\bin\jpackage.exe") -or
    -not (Select-String -Path "$env:JAVA_HOME\release" -Pattern '^JAVA_VERSION="21\.')) {
    $jdk = Get-ChildItem "$env:USERPROFILE\.jdks" -Directory -Filter '*21*' | Select-Object -First 1
    if ($jdk) { $env:JAVA_HOME = $jdk.FullName }
}
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
& .\mvnw.cmd -B package
if ($LASTEXITCODE) { throw 'Build or tests failed' }
$repo = Join-Path $env:USERPROFILE '.m2\repository'
$lib = Join-Path $PSScriptRoot 'target\release-lib'
[void][IO.Directory]::CreateDirectory($lib)
[xml]$pom = Get-Content -Raw pom.xml
$version = $pom.project.properties.'sqlite.version'
Copy-Item "$repo\org\xerial\sqlite-jdbc\$version\sqlite-jdbc-$version.jar" $lib
foreach ($module in 'base','graphics','controls','fxml') {
    Copy-Item "$repo\org\openjfx\javafx-$module\21.0.6\javafx-$module-21.0.6-win.jar" $lib
}
Copy-Item 'target\OS-1.0-SNAPSHOT.jar' $lib
$dest = Join-Path $PSScriptRoot 'target\release'
if (Test-Path -LiteralPath "$dest\PageLab") {
    $dest = Join-Path $PSScriptRoot ('target\release-' + (Get-Date -Format 'yyyyMMdd-HHmmss'))
}
& jpackage --type app-image --name PageLab --dest $dest --input $lib --main-jar OS-1.0-SNAPSHOT.jar --main-class com.charging.os.Launcher --add-modules java.sql.rowset,java.desktop,java.scripting,java.xml,java.management,java.naming,jdk.unsupported,jdk.charsets,jdk.crypto.ec --java-options "-Dfile.encoding=UTF-8"
if ($LASTEXITCODE) { throw 'jpackage failed' }
Write-Output "$dest\PageLab\PageLab.exe"
