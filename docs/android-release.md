# Yuukachan Android 发布与更新

## 工程与发布仓库

当前工程位于本地 `D:\bill`，分支为 `main`，`origin` 指向 `mkwXs/Yuukachan`。GitHub 目前将该仓库标记为 Public，因此工作流和安装包共用现有仓库。发布仓库只在根目录 `gradle.properties` 的 `yuukachanReleaseRepository` 配置一次，出包脚本和应用都读取这一项。

如需以后把开发和发布分开，由仓库管理员自行准备一个已初始化默认分支的公开发布仓库。在 `yuukachanReleaseRepository` 填入实际的 `OWNER/REPO`，然后在开发仓库新增 `RELEASE_REPOSITORY_TOKEN` Secret。令牌使用只授权该发布仓库的 fine-grained PAT，Repository permissions 只需 `Contents: Read and write`。跨仓库 Release 的 Tag 指向发布仓库自身的默认分支，开发源代码由开发仓库的同名 Tag 保持可追溯。更换发布仓库前要安排旧客户端的过渡，因为旧 APK 仍读取编译时的仓库地址。

## 历史签名与 GitHub 配置

Yuukachan 1.0.0、1.0.9 和 1.1.0-local 使用同一张历史证书。Release 继续使用这套 PKCS12 密钥库中的 `androiddebugkey`，包名保持 `com.smartledger.prototype`。这是旧安装保留数据、继续覆盖更新的签名基础。历史证书的公开指纹固定在 `gradle.properties`，本地安全目录中的原始文件继续作为备份。

在 GitHub 仓库 **Settings → Secrets and variables → Actions** 核对已经配置的四个 Secrets 和一个 Variable。

| 配置 | 用途 |
|---|---|
| Secret `ANDROID_KEYSTORE_BASE64` | 历史密钥库的 Base64，Runner 仅在签名步骤恢复到临时文件 |
| Secret `ANDROID_KEY_ALIAS` | 历史别名 `androiddebugkey` |
| Secret `ANDROID_KEY_PASSWORD` | 私钥密码 |
| Secret `ANDROID_STORE_PASSWORD` | 密钥库密码 |
| Variable `ANDROID_CERT_SHA256` | `3BA898586311F70D927E5F472A7D9D0CCE1FF822D2DFE29A6486F24D00D82EBD` |

维护签名时继续使用已备份的原件。需要补设 Base64 Secret 时，可在已登录的 GitHub CLI 中通过标准输入传入，密钥库本身留在本地安全目录。流水线只打包已签名 APK、更新元数据和校验文件。Runner 签名步骤退出时清理临时密钥库。

```powershell
[Convert]::ToBase64String([IO.File]::ReadAllBytes('D:\secure\yuukachan-signing.keystore')) | gh secret set ANDROID_KEYSTORE_BASE64 --repo mkwXs/Yuukachan
```

Gradle Release 从 `ANDROID_KEYSTORE_PATH`、`ANDROID_STORE_PASSWORD`、`ANDROID_KEY_ALIAS` 和 `ANDROID_KEY_PASSWORD` 读入签名配置。CI 先用 Java 验证实际文件类型、私钥条目能否解密及证书指纹，再用 Gradle 生成签名 APK。任一签名配置缺失或证书不符都会停止 Release 构建或发布。Debug 编译沿用 Android 的开发签名路径。

[Android 应用签名](https://developer.android.com/studio/publish/app-signing) · [apksigner](https://developer.android.com/tools/apksigner) · [GitHub Actions Secrets](https://docs.github.com/en/actions/how-tos/write-workflows/choose-what-workflows-do/use-secrets)

## 从提交代码到 APK 发布

每个正式版本在 `app/build.gradle.kts` 设置新的 `versionName`，并增加 `versionCode`。当前工作树使用 `1.2.3` 和 `41`。版本 Tag 只接受 `vMAJOR.MINOR.PATCH`，必须与 APK 实际版本一致。先审查并提交工作树中的改动，再执行以下发布流程。

```powershell
Set-Location -LiteralPath 'D:\bill'
git -c safe.directory=D:/bill status --short
git -c safe.directory=D:/bill add --all
git -c safe.directory=D:/bill diff --cached --stat
git -c safe.directory=D:/bill commit -m "Release Yuukachan 1.2.3"
if ($LASTEXITCODE -ne 0) { throw 'Git 提交失败，请先检查错误输出。' }
git -c safe.directory=D:/bill push origin main
if ($LASTEXITCODE -ne 0) { throw 'main 推送失败，请先检查错误输出。' }
gh run list --repo mkwXs/Yuukachan --workflow android-ci.yml --branch main --limit 1
```

确认 Android CI 已通过后，在同一项目目录执行第二组命令。

```powershell
Set-Location -LiteralPath 'D:\bill'
git -c safe.directory=D:/bill tag -a v1.2.3 -m "Yuukachan 1.2.3"
if ($LASTEXITCODE -ne 0) { throw '版本 Tag 创建失败，请先检查错误输出。' }
git -c safe.directory=D:/bill push origin refs/tags/v1.2.3
if ($LASTEXITCODE -ne 0) { throw '版本 Tag 推送失败，请先检查错误输出。' }
gh run list --repo mkwXs/Yuukachan --workflow android-release.yml --limit 1
```

`android-ci.yml` 在推送 `main`、任何 PR 或手动触发时执行 lint、单测、Debug 编译并上传 Debug 构建产物。该工作流使用只读权限，只有 `android-release.yml` 读取签名 Secrets 和发布 Release 的令牌。Release 接受符合规则的 Tag Push，也支持手动输入一个已存在、尚未发布的版本 Tag。手动补跑时可以使用 `gh workflow run android-release.yml --ref main -f version=v1.1.0`，已有正常 Tag 工作流运行时只需等待该次运行。

签名验证从 Gradle 读版本，再从最终 APK 读取并复核。已发布的稳定版本有元数据时比较元数据，没有元数据时从历史签名 APK 读取实际 `versionCode`、包名及证书，再决定是否可以发布。当前远程 `v1.0.0` 的实际 `versionCode` 为 27。

发布任务从已签名的 APK 读取版本及字节，生成以下产物。

- `Yuukachan-<version>.apk`
- `update.json`，包括版本名、版本号、包名、APK 名称、大小、SHA-256、证书指纹、更新日志、打包时间、Release 地址以及 GitHub 返回的 `browser_download_url`
- `SHA256SUMS.txt`

Release 描述来自上一个可达版本 Tag 到当前版本 Tag 的 Git 提交标题，最多 50 条。独立公开发布仓库同样会公开这些标题，应在打 Tag 前检查。工作流先创建草稿并上传 APK。若 GitHub 返回含 `untagged-*` 临时标识的草稿附件地址，脚本核对该标识确实属于当前草稿，再用草稿记录中的版本 Tag 生成正式地址。三个附件的上传状态、长度和 SHA-256 均匹配后，才将草稿发布为 latest，并核对公开 API 返回的实际 APK 地址与元数据一致。若上传阶段失败，草稿只对有权限的人可见。对于只上传了 APK 的失败草稿，维护者可下载原附件，复核签名、版本和文件摘要并运行 `prepare`，随后向 `publish` 传入 `--resume-draft-id` 和该草稿的数字 ID。该命令核对草稿中的 APK 与本地已验证的 APK 完全一致，再上传缺失的两个附件。已经发布的 Release 不可由本工作流覆盖。

## 在工作目录留存正式 APK

每次发布时，将同一版本的正式签名包留存为 `D:\bill\releases\Yuukachan-<version>.apk`。正式 Release 可下载后，取 GitHub 上的 APK 和 `update.json`，比对版本、APK 文件名、大小和 SHA-256，再将 APK 放入 `releases`。已有同名文件时先核对摘要。发布交付同时给出 GitHub Release 链接和已核验的本地 APK 路径。

## 应用中的更新检测

启动进入主界面后，应用在后台每天自动查询一次公开仓库的正式 Release。自动结果会等当前记账或编辑结束后再展示。「我的 → 检查更新」可随时手动查询。版本以 `versionCode` 比较。网络、API 或元数据故障在检查入口显示具体状态，应用其他页面照常使用。当前公开的历史 Release 尚无自动更新所需的元数据，首个具备完整资产的正式版本发布后，才能验证真实更新链路。

选择「立即更新」后通过 GitHub 提供的资产 URL 下载。单连接持续偏慢且服务端支持字节范围时，较大的 APK 会切换到最多六条连接分段下载。并行下载遇到持续网络故障时，可回退到单连接并继续使用已保存的连续数据。取消时断开下载连接并保留本地已下载的字节，重试时按服务端能力续传。APK 在应用私有缓存中保存，进系统安装程序前校验长度、SHA-256、包名、版本及签名。未授权安装时先解释用途并打开系统设置。最终由用户在系统安装程序里确认。应用更新模块只写下载缓存和独立的更新检测日期，没有调用账本或钱包的数据写入。

[GitHub 正式版 API](https://docs.github.com/en/rest/releases/releases#get-the-latest-release) · [Android FileProvider](https://developer.android.com/reference/androidx/core/content/FileProvider)

## 本次文件清单

| 类型 | 文件 |
|---|---|
| 工作流 | `.github/workflows/android-ci.yml`、`.github/workflows/android-release.yml`，替换上一版未提交的组合工作流 |
| 签名配置和预检 | `app/build.gradle.kts`、`gradle.properties`、`scripts/VerifySigningKey.java` |
| 发布工具与单测 | `scripts/release_android.py`、`scripts/test_release_android.py` |
| 兼容性单测 | `app/src/test/java/com/smartledger/prototype/update/UpdateRepositoryTest.kt` |
| 发布文档 | `docs/android-release.md` |

## 验收

本地可以按 CI 相同任务运行。Windows 执行 `gradlew.bat`，Linux 执行 `bash gradlew`。

```powershell
.\gradlew.bat :app:lintDebug :app:testDebugUnitTest :app:assembleDebug
# 使用安全方式配置签名环境变量后执行 Release 构建
java scripts/VerifySigningKey.java
.\gradlew.bat --no-configuration-cache :app:lintRelease :app:assembleRelease
python -m unittest discover -s scripts -p 'test_release_android.py' -v
.\qa\wechat-transfer\Run-WeChatTransferReceiptChecks.ps1
.\qa\wechat-transfer\service\Run-CheckoutServiceChecks.ps1
```

GitHub 端需实际验证主分支 Push、PR、手动运行和版本 Tag，并检查正式签名、草稿资产和发布。Android 真机需验证启动和手动检查、长更新日志、取消下载、断网重试、签名不符、安装权限以及同签名覆盖升级后账单、分类和钱包数据完整。应先用测试账本验收覆盖升级。没有配置正式签名、没有运行 GitHub Actions 或没有连接真机时，对应验收项保持待验证。

当前公开版 `v1.0.0` 只有 APK 资产，签名和实际版本号可由其已发布 APK 验证。首个自动化版本发布前，远程不会有可用于完整更新链路的 `update.json`。GitHub 实际执行、正式发布、手机端整条更新和覆盖后的数据保留尚待验证。

2026-12-05 在本地通过 Debug 和签名 Release 编译、两套 Lint、6 项更新 JVM 单测、11 项发布脚本单测、92 项微信解析及 54 项窗口流程检查。使用归档 APK 和真实 GitHub 公开附件数据验证了 1.0.0 的历史签名与版本。实际构建的 1.1.0 签名 APK 使用相同证书，v2 与 v3 均通过校验。用本地草稿模拟验证了三个附件齐备才能发布及生成的更新元数据能被现有 Android 解析器读取。GitHub Secrets 和正式上传仍需在实际工作流中验收。
