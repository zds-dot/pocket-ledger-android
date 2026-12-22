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

## 0.2.0

- Gradle 调试包构建、LedgerSmoke 和 PaymentSmoke 本地通过。通知规则与微信／支付宝 CSV 使用测试样例覆盖，不代表第三方真实通知模板完整覆盖。
- 覆盖跨来源交易编号去重、含逗号的商品名、无效交易、旧编码、聊天通知排除与多金额拒绝。
- 尚未使用真实账户交易进行端到端通知或账单验收。

## 0.2.1

- Gradle 调试包构建、LedgerSmoke 和 PaymentSmoke 本地通过。
- 增加全年、整月、单日匹配以及闰日和月份切换边界测试。

## 0.2.5

- Gradle 调试包、LedgerSmoke 和 PaymentSmoke 通过，覆盖识屏结果中的转账、支付、金额歧义、待收款、单号去重和日期。
- 调试包清单不包含 INTERNET 权限。
- 真实支付页面的识别取决于系统共享范围和支付应用是否允许截图。需要授权后做真机验收。

## 0.2.6

- 调试包构建和两组本地测试通过。识屏样例覆盖商品、商户、付款方式、支付渠道、交易日期和时分秒，以及同时显示原价、优惠和实付的情况。
- 移除支付通知服务，历史 CSV 导入保留。

## 0.2.8

- Gradle 构建及两组冒烟测试已通过。新增美团实付和多菜品、支付宝货物与全角数字、微信正号实收、退款金额排除原价、待支付及缺金额的 OCR 文本样例。
- 样例覆盖解析层。具体设备和平台页面效果仍需在系统授权的共享会话内核对。

## 0.2.9

- 调试包构建和两组冒烟测试通过。增加无字段名的美团商品标题、同行平台和商品、平台与支付渠道分离、确认时更正标题，以及不把商户直接当成商品的回归用例。

## 0.2.10

- 调试包构建和两组冒烟测试通过。新增分类向上／向下移动、增删类别后应用已保存顺序，以及 OCR 排除「当前状态」界面标签的样例。

## 0.2.11

- 调试包构建和两组冒烟测试通过。确认记录只使用人工选择的分类；识屏样例覆盖付款、收款、已收转账与退款方向，以及平台、商品和交易时间映射。

## 0.2.13

- 调试包构建和两组冒烟测试通过。商品字段覆盖短标签和值粘连、标签被拆字或换行、商品与商家同名、同行门店与来源 App，以及排除商品金额字段。实际订单页面没有作为测试输入。
