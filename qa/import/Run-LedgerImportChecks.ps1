$ErrorActionPreference = 'Stop'
$project = Resolve-Path (Join-Path $PSScriptRoot '../..')
$java = Join-Path $project '.android-toolchain/android-studio/jbr/bin/java.exe'
$library = Join-Path $project '.android-toolchain/gradle-8.9/lib'
$runtime = Join-Path $library 'kotlin-stdlib-1.9.23.jar'
$source = Join-Path $project 'app/src/main/java/com/smartledger/prototype/LedgerImport.kt'
$testDirectory = Join-Path $project '.android-toolchain/import-qa'
New-Item -ItemType Directory -Force $testDirectory | Out-Null
$testJar = Join-Path $testDirectory 'import-checks.jar'
& $java -cp (Join-Path $library '*') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -cp $runtime -d $testJar $source (Join-Path $PSScriptRoot 'LedgerImportChecks.kt')
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& $java -cp "$testJar;$runtime" com.smartledger.prototype.LedgerImportChecksKt
exit $LASTEXITCODE
