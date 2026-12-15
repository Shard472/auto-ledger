# 小账 · 项目交接文档

> 给接手的 AI / 开发者：读完这一份就能继续开发、构建、测试、发版。
> 最后更新：2026-12-15

## 0. 现状一眼

| 项 | 值 |
|---|---|
| 项目 | 安卓自动记账 App「小账」 |
| 仓库 | https://github.com/Shard472/auto-ledger （公开，MIT） |
| 版本 | **1.8.3**（versionCode 30） |
| 最新提交 | 以 `git log -1` 为准；1.8.3 改动位于 main（含 `v1.8.3` tag） |
| Release | 已发布 `v1.3.2` / `v1.5.1`；`v1.8.2` 未发；当前源码 **1.8.3**，APK 12,501,864 字节，SHA-256 `D29685F8…1EE91106` |
| 代码量 | 14 个源文件 / 6,316 行 Java；7 个测试文件 / 1,071 行 |
| 测试 | 310 条断言全过（Rules 69 / CSV 32 / Excel 23 / 读屏 19 / OCR 92 / 商户纠错 23 / 导入配对 52）；无障碍通知、截图识别为历史模拟器实测，1.8.3 新增逻辑以纯 Java 单测覆盖 |
| 打包 | 纯 Java，**不用 Gradle**，脚本直接调 Android SDK 工具链 |

## 1. 硬约束（不要擅自改）

1. **不用 Gradle、不引第三方库、不用 AndroidX** —— UI 全部用代码构建（LinearLayout/GridLayout），换构建方式会导致整个工程重写。
2. **没有 INTERNET 权限** —— 这是核心卖点，别为了"加个统计服务"把网络权限加回来。
3. `minSdk 26`（Android 8.0）/ `targetSdk 34`。
4. 主流程是「四条腿」：通知监听（主）、无障碍读屏（补商户）、账单导入（对账）、手动记账（兜底）。改动要照顾四者的联动。
5. **版本规则**（用户明确要求过）：只修 bug → 补丁位（1.3.x）；加功能 → 次版本（1.4.0）；大改 → 2.0.0。**不要一天跳好几个大版本**。

## 2. 目录结构

```
auto-ledger/
├─ AndroidManifest.xml            组件与权限（通知、电池优化 + 两个系统绑定服务）
├─ build.bat / build.ps1          一键构建（无 Gradle）
├─ app-release.apk                产物（gitignore，不进仓库）
├─ debug.keystore                 签名（gitignore）
├─ res/
│  ├─ values/{colors,strings,styles}.xml
│  └─ xml/accessibility_service_config.xml   无障碍服务配置（写死微信/支付宝包名）
├─ src/com/dsh/autoledger/
│  ├─ MainActivity.java      1932 行  三屏 UI（账单/统计/设置）+ 记一笔弹窗
│  ├─ Db.java                 432 行  SQLite 存储、去重查询、商户记忆、重新分类
│  ├─ Csv.java                342 行  CSV 导入导出 + 表头识别（纯 Java）
│  ├─ Rules.java              287 行  通知解析：金额/方向/商户/分类（纯 Java）
│  ├─ Xlsx.java               210 行  xlsx 读取（解 zip + OOXML，纯 Java）
│  ├─ LedgerService.java      161 行  通知监听服务（NotificationListenerService）
│  ├─ ScreenReaderService.java 159 行 无障碍读屏服务（只读微信/支付宝成功页）
│  ├─ ScreenParser.java       140 行  读屏页面文本解析（纯 Java）
│  ├─ Notify.java             153 行  预算提醒通知 + 记账确认通知
│  ├─ Ui.java                  85 行  配色常量、圆角/控件工具
│  └─ Txn.java                 22 行  数据结构
├─ tools/                         单元测试 + 辅助脚本（不参与打包）
│  ├─ RulesTest.java / CsvTest.java / XlsxTest.java / ScreenParserTest.java
│  ├─ make_icon.py               生成启动图标（仓库不提交生成的 PNG）
│  └─ make_test_xlsx.py          生成测试用 xlsx（需要 openpyxl）
└─ docs/
   ├─ HANDOVER.md                 本文档
   └─ screenshots/                9 张界面图（README 引用）
```

## 3. 构建

### 3.1 工具链（本机固定路径）

```
E:\AndroidBuild\jdk-17                       JDK 17
E:\AndroidBuild\sdk\platforms\android-34     android.jar
E:\AndroidBuild\sdk\build-tools\34.0.0       aapt2 / d8 / zipalign / apksigner
E:\AndroidBuild\sdk\platform-tools           adb
E:\AndroidBuild\avd                          AVD（dsh34，Android 14）
```

### 3.2 命令

`````powershell
python tools\make_icon.py      # 首次：生成图标（res/mipmap-* 是 gitignore 的）
powershell -File tools\fetch_mlkit.ps1   # 首次：下载离线 OCR 引擎到 E:\AndroidBuild\mlkit（约 25 MB）
.\build.bat                    # 或 powershell -File .\build.ps1
```

> 截图识别分两种输入：**支付成功页**（单笔 → 确认弹窗）和**账单列表**（多笔 → 逐行识别、逐笔勾选；点任意一行可在导入前改商户/金额/收支/分类，然后逐笔入账；顶部「支出/收入」汇总行丢弃）。

> **截图识别（1.8.2 起，改前先看）**：① 顶部「支出/收入合计」只跳过，**绝不入账、也绝不当校验/回填依据**（截图可能没截全，用户明确要求过）；② 商户名调 `MerchantFix.fix(ocr, memory, history)` 对齐账本，只做高置信匹配（相同/截断前缀/包含/编辑距离≤1）；③ 金额做「右列放大 2 倍二次识别」，`OcrParser.recheckAmounts` 两次不一致才标 `altCents`；OCR 行置信度对数字 3/5 不敏感，别指望它兜底；④ 改完跑 `OcrParserTest`(92) + `MerchantFixTest`(23)；⑤ 账单列表支持支付宝的「今天 / 昨天 / 前天」和 `12-13 17:58` 日期，分类/状态行不能当商户，测试只用编造数据。
> **导入配对规则（1.8.3 起，改前先看）**：统一由 `ImportPlanner` 生成一份计划，预览和写入共用。顺序：稳定交易号（`trade_no`）→ 同秒+同额+同向且商户不冲突（占用 ID 并安全补全）→ 同文件完全重复行跳过 → ±3 分钟同额同向但只与自动/手动/截图来源配对（**文件导入记录绝不互配**）→ 新增。商户冲突不自动合并、不覆盖原商户；来源不明的记录不参与时间窗配对；精确命中也占用 ID。`Db.enrichImport` 只补空商户，不覆盖已有不同商户。账单解析依赖 ML Kit 每行的 boundingBox 聚合行，不能按文字块顺序配对，改 `OcrParser.parseBill` 时务必保留坐标逻辑。

> 截图识别依赖 Google ML Kit 的离线中文模型（打包进 APK，无需 Gradle/Play 服务/联网）。默认只打 rm64-v8a + rmeabi-v7a；装 x86_64 模拟器调试时：powershell -File .\build.ps1 -Abis 'arm64-v8a,armeabi-v7a,x86_64'（APK 约 16.6 MB）。

`build.ps1` 做的事：

1. 源码/资源复制到 **ASCII 暂存目录** `E:\AndroidBuild\stage\auto-ledger`（aapt2 不支持中文路径，工作区路径含「工作区」三个中文字）；
2. `aapt2 compile` → `aapt2 link` → `javac -source 8 -target 8 -bootclasspath android.jar` → `d8` → `jar uf` → `zipalign` → `apksigner`；
3. 用 `debug.keystore` 自签名（首次自动生成），输出 `app-release.apk`。

签名证书 SHA-256：`f3b26072f4a1e838d8c8aaaf77b54a80a636bd2cb66f968a6e97839467e39aff`

### 3.3 构建踩坑（都踩过）

| 坑 | 现象 | 对策 |
|---|---|---|
| aapt2 中文路径 | `failed to open directory` | 先复制到 ASCII 暂存目录再构建 |
| PowerShell 5.1 读 .ps1 按 ANSI | 脚本里中文注释导致语法错误 | 构建脚本保持 **纯 ASCII** |
| `Set-Content -Encoding UTF8` 写 BOM | javac 报「非法字符 '\ufeff'」 | 用 `UTF8Encoding($false)` 写文件 |
| apksigner 往 stderr 输出 | `$ErrorActionPreference='Stop'` 时误判失败 | 改 `'Continue'` + 检查 `$LASTEXITCODE` |
| 改版本号漏一处 | 关于页和 badging 不一致 | 同时改 `build.ps1`（versionCode/versionName）和 `MainActivity` 页脚「小账 vX.Y.Z」 |

## 4. 测试

纯 Java，不需要设备：

```powershell
# 解析规则
javac -encoding UTF-8 -d E:\t1 src\com\dsh\autoledger\Rules.java tools\RulesTest.java
java -Dfile.encoding=UTF-8 -cp E:\t1 RulesTest

# CSV
javac -encoding UTF-8 -d E:\t2 src\com\dsh\autoledger\Rules.java src\com\dsh\autoledger\Txn.java src\com\dsh\autoledger\Csv.java tools\CsvTest.java
java -Dfile.encoding=UTF-8 -cp E:\t2 CsvTest

# Excel（先用 python + openpyxl 生成样本）
python tools\make_test_xlsx.py E:\xlsxtest
javac -encoding UTF-8 -d E:\t3 src\com\dsh\autoledger\Rules.java src\com\dsh\autoledger\Txn.java src\com\dsh\autoledger\Csv.java src\com\dsh\autoledger\Xlsx.java tools\XlsxTest.java
java -Dfile.encoding=UTF-8 -cp E:\t3 XlsxTest E:\xlsxtest

# 读屏解析
javac -encoding UTF-8 -d E:\t4 src\com\dsh\autoledger\Rules.java src\com\dsh\autoledger\ScreenParser.java tools\ScreenParserTest.java
java -Dfile.encoding=UTF-8 -cp E:\t4 ScreenParserTest

# 导入配对（纯 Java）
javac -encoding UTF-8 -d E:\t5 src\com\dsh\autoledger\Txn.java src\com\dsh\autoledger\ImportPlanner.java tools\ImportPlannerTest.java
java -Dfile.encoding=UTF-8 -cp E:\t5 ImportPlannerTest
```

当前基线：**Rules 69 / CSV 32 / Excel 23 / 读屏 19 / OCR 92 / 商户纠错 23 / 导入配对 52 = 310 条，全过**。改规则必须同步跑，且**只允许增加断言，不要为了过测试改断言期望值**（除非规则本身是有意变更）。

## 5. 运行与手工验收

### 5.1 启动模拟器

```powershell
$env:ANDROID_AVD_HOME='E:\AndroidBuild\avd'
& 'E:\AndroidBuild\sdk\emulator\emulator.exe' -avd dsh34 -no-window -no-audio -no-boot-anim -gpu swiftshader_indirect -accel auto
```

### 5.2 装包与开权限

```powershell
$adb='E:\AndroidBuild\sdk\platform-tools\adb.exe'
& $adb install -r app-release.apk
& $adb shell pm grant com.dsh.autoledger android.permission.POST_NOTIFICATIONS
& $adb shell cmd notification allow_listener com.dsh.autoledger/com.dsh.autoledger.LedgerService
& $adb shell settings put secure enabled_accessibility_services com.dsh.autoledger/com.dsh.autoledger.ScreenReaderService
& $adb shell settings put secure accessibility_enabled 1
& $adb shell cmd deviceidle whitelist +com.dsh.autoledger
```

> `pm clear` 会把以上**全部重置**（通知监听、无障碍、电池白名单），清数据后必须重新执行这四行。

### 5.3 造一次"支付通知"

```powershell
& $adb shell "cmd notification post -t '微信支付' tag1 '支付成功 付款金额 12.00 元 收款方 示例超市'"
& $adb logcat -d -s AutoLedger         # 看解析日志
```

### 5.4 测无障碍读屏

真实微信/支付宝不在模拟器上。本地有一个**假微信 App**（包名 `com.tencent.mm`，源码在 `E:\fakewx`，未入库），装上去会显示一个「支付成功」页，用来跑通「读屏抓商户 → 补全通知记录」链路：

```powershell
& $adb install -r E:\fakewx\fake-release.apk
& $adb shell am start -n com.tencent.mm/.FakePay --es amt "66.00" --es mer "示例超市"
```

### 5.5 看界面/截图

```powershell
& $adb shell uiautomator dump /sdcard/ui.xml; & $adb pull /sdcard/ui.xml .
& $adb shell screencap -p /sdcard/s.png; & $adb pull /sdcard/s.png .
```

点按钮时**用 dump 出来的 bounds 算中心点**，凭截图目测坐标会点偏（弹窗/键盘弹出后布局会变）。

## 6. 架构与数据流

```
                   ┌─ ① 通知监听（LedgerService）：金额 / 时间 / 方向
你付款 ────────────┼─ ② 无障碍读屏（ScreenReaderService）：商户名
                   └─ ③ 账单导入（Csv / Xlsx）：商户 / 分类 / 漏掉的
```

**① 通知监听**：`onNotificationPosted` → 拼 title/text/bigText/subText/lines → `Rules.parse()`（噪声过滤 → 金额 → 方向 → 商户 → 分类）→ 去重 → 入库 → 广播刷新 UI → 记账确认通知 → 预算检查。

**② 读屏**：只在微信 / 支付宝 / 淘宝 / 天猫 / 京东 / 拼多多 / 闲鱼 / 美团 / 抖音 / 唯品会 / 苏宁 / 飞猪，且页面含「支付成功/付款成功」时读文本树（包名清单在 `ScreenReaderService.WATCH` 与 `accessibility_service_config.xml` 两处，改一处必须同步另一处） → `ScreenParser.parse()` 抽金额+商户 → 找 3 分钟内同额同向的自动记录**补全**（不新增），找不到就新记一笔。

**③ 导入**：xlsx（解 zip 读 OOXML）或 csv（GBK/UTF-8 自动识别）→ 表头识别 → 跳过不计收支/交易关闭/全额退款/无金额 → 去重 → 入库；已存在的自动记录会被「补全」商户与分类。

### 6.1 去重三层

| 层 | 判据 | 解决 |
|---|---|---|
| 同 App 指纹 | 包名+分钟+金额+方向 的 `fp` | 同一条通知重复投递 |
| 跨应用 | 3 分钟内 同额+同向（设置可关） | 微信+银行双通知 |
| 导入 | 时间+金额+方向+商户 完全一致 | 同一份账单导两次 |
| 通知 vs 读屏 | 同额同向 ±3 分钟，后到的只补全不新增 | 两个服务同时抓同一笔 |

**注意**：导入**不能**用「几分钟内同金额」判重 —— 真实账单里 2 分钟内两笔同额转账很常见（曾误杀 3 笔）。

### 6.2 分类规则

优先级：**商户记忆 > 商户名关键词 > 备注/正文关键词 > 兜底**。
支出 8 类：餐饮 交通 购物 居家 医疗 娱乐 学习 其他。
收入 8 类：工资 转账 红包 退款 报销 理财 收入 其他。
词表在 `Rules.CATEGORY_WORDS` / `Rules.INCOME_WORDS`；商户记忆表 `merchant_rule` 由用户手动改分类时写入，重算（重新分类）时优先使用。

## 7. 数据库（DB version 4）

文件：`/data/data/com.dsh.autoledger/databases/ledger.db`

```
txn(id, ts, cents, kind, category, merchant, note, source, raw, src_cat, trade_no, fp)
    kind: 0=支出 1=收入;  source: 0=自动 1=手动 2=导入
    金额一律整数分（cents），避免浮点误差
    src_cat: 支付宝/微信账单自带的原始分类（重算时参与、只做加法不降级）
    trade_no: 稳定交易号（微信交易单号 / 支付宝交易订单号）
    raw: csv:=文件导入；ocr:=截图；screen:=读屏
    fp: 去重指纹
rawlog(id, ts, pkg, title, body, matched, reason)     抓取日志，最多 500 条
merchant_rule(id, merchant, category, updated)        商户记忆
```

## 8. 发版流程

1. 改 `build.ps1` 的 `--version-code / --version-name`，改 `MainActivity` 页脚版本号；
2. `.\build.bat` 构建，确认 `aapt2 dump badging` 的版本对；
3. 跑 §4 四套测试；
4. `git commit`（消息写清改了什么）→ `git tag -a vX.Y.Z -F 说明` → `git push origin main && git push origin vX.Y.Z`；
5. 在 GitHub 网页建 Release（标题 `vX.Y.Z`，说明可用 tag 内容，附件上传 `app-release.apk`）。
   - 当前账号没有 `gh` CLI、也没有 token，API 建 Release 需要一次性 fine-grained token（Contents: write）；
   - Release 说明也要过一遍 §9 的自查。

## 9. 隐私红线（**最重要的一条**）

这是一个**公开仓库** + 一个会记录真实消费的 App，两者很容易串味。规则：

1. **任何会公开的内容只用编造的数据**：README、截图、测试用例、Release 说明、commit/tag 说明、issue。真实商户名、姓名、学校、订单号、手机号、真实金额一律不进。
2. **截图 = 数据副本**：截图来自真实账单时，一旦提交，删除要重写全部历史 + force push，代价极高。宁可不传。
3. **提交前自查**：
   ```powershell
   git log -p | Select-String '真实标识'       # 或用 git grep 扫全部提交
   ```
   再加上逐张看截图、检查 commit/tag/Release 说明、仓库 About 描述。
4. 曾经发生过一次事故：把真实账单截图和商户名写进 README/测试用例并公开，后来通过重写历史清洗（仓库现已干净，`git grep` 全部提交 0 命中）。**不要重蹈覆辙。**

## 10. 已知限制与候选待办

**限制**

- 通知被关闭/折叠/改文案、App 被系统强杀时会漏记；
- 读屏依赖微信/支付宝「支付成功」页的文本结构，App 改版可能失效（需要真机页面文字来校准 `ScreenParser`）；
- 导入配对时商户冲突不自动合并（保留为两笔），来源不明的记录不参与时间窗配对；稳定交易号只有新导入的数据才有，老数据仍靠时间/金额/商户精确匹配；
- 无障碍服务被某些系统杀掉后要手动重开；「强行停止」本应用会让监听失效直到重开；
- 全额退款/交易关闭的单据不入账，账本合计与官方账单有差（这是有意设计，可用 `src_cat` 与 `status` 调整）；
- 无云同步、无备份恢复入口（只有导出 CSV）；未上架商店；只有 Android。

**候选待办**（按价值排序，接手者可自选）

1. 真机校准读屏：抓微信/支付宝真实页面文本，补 `ScreenParser` 的规则与单测；
2. 数据备份/恢复（导出 zip 含 db + 设置）；
3. 分类批量编辑 / 按商户批量改；
4. 预算按分类、按周；
5. 账单支持的更多格式（招行、云闪付等）；
6. ~~深色/浅色主题切换~~（1.4.0 已实现：设置 → 外观 → 夜间模式）

## 11. 接手检查清单

- [ ] `git clone https://github.com/Shard472/auto-ledger`，确认 HEAD = `3012499` 或更新
- [ ] 装工具链（§3.1），`python tools\make_icon.py`，`.\build.bat` 出包
- [ ] 跑全部测试，确认 310 条全过
- [ ] 模拟器装包、开三权限、发一条假通知，看到列表里出现记录
- [ ] 装假微信 App 验证读屏链路
- [ ] 做**一处**小改动 → 构建 → 装机验证 → 提交（先小步，别一次改多处）
- [ ] 发版前过一遍 §9 隐私自查

## 12. 版本历史（语义）

```
8a9a11d 清理：删掉无引用的调试脚本与内部笔记
d8d8f2d 重写 README：按当前 1.3.2 重排结构与截图
6348e60 1.3.2: 全应用统一配色（支出红 / 收入绿 / 结余白）
7616867 1.3.1: 修展开/折叠导致整页闪一下
d25a9f3 1.3.0: 每周支出分类 + 周行配色统一 + 收入分类细分
cde1bc2 1.2.1: 加「忽略电池优化」入口 + 后台存活说明
a1e5f88 1.2.0: 无障碍读屏补商户（微信 + 支付宝）
6c28a7b 1.1.3: 导入时补全自动记录 + 分类以商户为准
4a448f0 1.1.1: 补小店/饮料类分类词，修「副食店」被判成餐饮
d018349 1.1.0: 账单按周分组、周趋势柱状图、预算按净额、跨来源防重复
139ea3d 1.0.6：通知监听自动记账初版
```

## 13. 仓库外的东西（不在 git 里）

| 路径 | 说明 |
|---|---|
| `D:\DeepSeek Harness 工作区\auto-ledger-backup-20261210.bundle` | 历史备份（清洗前），仅本机 |
| `D:\DeepSeek Harness 工作区\sessions\小账\app-release-v1.8.2.apk` | 旧版 1.8.2 APK（构建 1.8.3 前另存） |
| `D:\DeepSeek Harness 工作区\sessions\20261215-小账复查\auto-ledger-backup-125650` | 1.8.3 改动前完整仓库备份 |
| `E:\fakewx` | 假微信测试 App 源码与 APK，仅本机 |
| `E:\AndroidBuild` | 工具链 + 模拟器 AVD |

这些不影响接手；新环境按 §3 重装工具链即可。
