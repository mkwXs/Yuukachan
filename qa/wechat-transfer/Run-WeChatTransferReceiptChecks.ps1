$ErrorActionPreference = 'Stop'
$project = Resolve-Path (Join-Path $PSScriptRoot '../..')
$java = Join-Path $project '.android-toolchain/android-studio/jbr/bin/java.exe'
$library = Join-Path $project '.android-toolchain/gradle-8.9/lib'
$runtime = Join-Path $library 'kotlin-stdlib-1.9.23.jar'
$sourceDirectory = Join-Path $project 'app/src/main/java/com/smartledger/prototype'
$sources = @('CheckoutScreenRecognition.kt','WeChatTransferReceipt.kt','CheckoutVisit.kt','PaymentRecognition.kt','PaymentNotificationContent.kt','PaymentHeuristics.kt','PaymentSources.kt') | ForEach-Object { Join-Path $sourceDirectory $_ }
$testJar = Join-Path $project '.android-toolchain/checkout-parser-qa/wechat-receipt-checks.jar'
& $java -cp (Join-Path $library '*') org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -jvm-target 17 -cp $runtime -d $testJar @sources (Join-Path $PSScriptRoot 'WeChatTransferReceiptChecks.kt') (Join-Path $PSScriptRoot 'PaymentReceiptChecks.kt')
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& $java -cp "$testJar;$runtime" com.smartledger.prototype.WeChatTransferReceiptChecksKt
if ($LASTEXITCODE -ne 0) { exit $LASTEXITCODE }
& $java -cp "$testJar;$runtime" com.smartledger.prototype.PaymentReceiptChecksKt
exit $LASTEXITCODE
