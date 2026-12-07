# Yuukachan 发布

- Android 工程以 `D:\bill` 为工作目录。发布流程见 `docs/android-release.md`。
- 每次受用户委托发布 GitHub Release，都要在同一次发布中将该版本的正式签名 APK 留存到 `D:\bill\releases\Yuukachan-<version>.apk`。优先取 GitHub Release 的实际附件，按 `update.json` 校验版本与 SHA-256。
- 已有同名文件时先核对校验值。对外报告发布结果时，同时提供 GitHub Release 和已核验的本地 APK 路径。若本地留存受阻，说明具体原因。
