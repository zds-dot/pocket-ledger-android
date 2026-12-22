# 0.1.0 构建和测试

- Windows，JDK 17，Gradle 8.9，Android Platform 35、Build Tools 35.0.0。
- `gradlew.bat --offline :app:assembleDebug` 成功。生成调试签名 APK 和 Room v1 数据库结构。
- `tests/LedgerSmoke.java` 已通过。覆盖三笔口语拆分、餐饮/交通/购物分类、日期推断、整数分计算、退款、转账和无效输入。
- 完整数据库迁移、备份恢复、权限、模型、兼容性等验收属于后续阶段。

## 复跑规则测试

先构建 APK，再在仓库根目录用 PowerShell 执行。Java 17 的可执行文件需在 PATH 中。

```powershell
$cache = Join-Path $env:USERPROFILE '.gradle/caches/modules-2/files-2.1'
$stdlib = Get-ChildItem (Join-Path $cache 'org.jetbrains.kotlin/kotlin-stdlib/2.0.21') -Recurse -Filter kotlin-stdlib-2.0.21.jar | Select-Object -First 1
java '-Dfile.encoding=UTF-8' -cp "app/build/tmp/kotlin-classes/debug;$($stdlib.FullName)" tests/LedgerSmoke.java
```

## 0.1.1

- 调试包重建并覆盖安装到 Android 16 平板（24018RPACC）。启动后核对首页备注栏、十个数字键、确认键和同页分类统计。
- 在平板输入 12.34 元并确认入账。覆盖升级后仍可查看该笔支出。
