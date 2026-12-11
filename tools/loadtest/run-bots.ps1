# Runs the Online Play load-test bots (tools/loadtest/OnlineLoadBots.java) with the application's classes and
# dependencies on the class path. Run it from the repository root:
#   .\tools\loadtest\run-bots.ps1 setup <source campaign id>
#   .\tools\loadtest\run-bots.ps1 run --url http://localhost:8080 --minutes 3
$ErrorActionPreference = 'Stop'
$root = Resolve-Path (Join-Path $PSScriptRoot '..\..')
Set-Location $root
$classpathFile = 'target\loadtest\classpath.txt'
if (-not (Test-Path 'target\classes\dmmt\online\PasswordHasher.class')) {
    mvn -q -Dskip.web compile
    if ($LASTEXITCODE -ne 0) { throw 'Compiling the application failed.' }
}
if (-not (Test-Path $classpathFile)) {
    New-Item -ItemType Directory -Force 'target\loadtest' | Out-Null
    mvn -q dependency:build-classpath "-Dmdep.outputFile=$classpathFile"
    if ($LASTEXITCODE -ne 0) { throw 'Resolving the dependency class path failed.' }
}
$classpath = 'target\classes;' + (Get-Content $classpathFile -Raw).Trim()
& java -cp $classpath tools\loadtest\OnlineLoadBots.java @args
exit $LASTEXITCODE
