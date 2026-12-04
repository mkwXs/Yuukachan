$ErrorActionPreference = 'Stop'
$project = Resolve-Path (Join-Path $PSScriptRoot '../../..')
$java = Join-Path $project '.android-toolchain/android-studio/jbr/bin/java.exe'
$library = Join-Path $project '.android-toolchain/gradle-8.9/lib'
$cacheHome = if ($env:GRADLE_USER_HOME) { $env:GRADLE_USER_HOME } else { Join-Path $env:USERPROFILE '.gradle' }
$cache = Join-Path $cacheHome 'caches/modules-2/files-2.1/org.jetbrains.kotlinx'
$runtime = @((Join-Path $library 'kotlin-stdlib-1.9.23.jar'))
foreach ($dependency in @('kotlinx-coroutines-core-jvm', 'kotlinx-coroutines-android')) {
    $lib = Get-ChildItem -LiteralPath (Join-Path $cache "$dependency/1.7.3") -Filter "$dependency-1.7.3.jar" -Recurse | Select-Object -First 1
    if (-not $lib) { throw "Cached $dependency 1.7.3 not found. Build the app to populate the Gradle cache." }
    $runtime += $lib.FullName
}
$sourceDirectory = Join-Path $project 'app/src/main/java/com/smartledger/prototype'
$sources = @('CheckoutScreenService.kt', 'CheckoutScreenRecognition.kt', 'CheckoutRideGate.kt', 'CheckoutVisit.kt', 'WeChatTransferReceipt.kt', 'WeChatWindowGate.kt', 'WeChatPacketPrompts.kt', 'PaymentRecognition.kt', 'PaymentHeuristics.kt', 'PaymentSources.kt') |
    ForEach-Object { Join-Path $sourceDirectory $_ } | Where-Object { Test-Path -LiteralPath $_ }
$fixtures = @(Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*.kt' | ForEach-Object FullName)
$testJar = Join-Path ([IO.Path]::GetTempPath()) "yuukachan-checkout-$([Guid]::NewGuid()).jar"
$classpath = $runtime -join [IO.Path]::PathSeparator
try {
    & $java -cp (Join-Path $library '*') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -nowarn -no-stdlib -no-reflect -jvm-target 17 -cp $classpath -d $testJar @sources @fixtures
    if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
    & $java -cp "$testJar$([IO.Path]::PathSeparator)$classpath" com.smartledger.prototype.CheckoutServiceChecksKt
    exit $LASTEXITCODE
} finally {
    if (Test-Path -LiteralPath $testJar) { Remove-Item -LiteralPath $testJar }
}
