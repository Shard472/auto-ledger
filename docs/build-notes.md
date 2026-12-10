# 构建踩坑记录（下次直接复用，别重踩）

## 工具链位置

| 组件 | 路径 |
|---|---|
| JDK 17 | `E:\AndroidBuild\jdk-17` |
| Android SDK | `E:\AndroidBuild\sdk` |
| platform 34 | `E:\AndroidBuild\sdk\platforms\android-34\android.jar` |
| build-tools 34.0.0 | `E:\AndroidBuild\sdk\build-tools\34.0.0`（aapt2 / d8 / zipalign / apksigner） |
| platform-tools | `E:\AndroidBuild\sdk\platform-tools\adb.exe` |
| 模拟器 AVD | `E:\AndroidBuild\avd`（ANDROID_AVD_HOME），名称 `dsh34` |
| 构建暂存目录 | `E:\AndroidBuild\stage\auto-ledger` |

## 坑 1：aapt2 不支持非 ASCII 路径

工作区路径里带中文时，`aapt2 compile --dir` 直接报
`failed to open directory`（同一份文件放到纯 ASCII 路径下 exit=0）。

**解法**：`build.ps1` 先把 `src/ res/ AndroidManifest.xml` 复制到纯 ASCII 的
`E:\AndroidBuild\stage\auto-ledger` 再构建，产物拷回工作区。

## 坑 2：PowerShell 5.1 按 ANSI 读 .ps1

脚本里写中文注释 + 反引号续行 → 解析崩坏。**解法**：`build.ps1` 全 ASCII。

## 坑 3：`$ErrorActionPreference='Stop'` 会把原生命令的 stderr 当致命错误

keytool / apksigner 往 stderr 打进度，直接中断构建。
**解法**：脚本用 `'Continue'`，靠 `$LASTEXITCODE` 显式判断；末尾 `exit 0` 保证退出码干净。

## 坑 4：`adb shell` 会二次拆分命令，引号丢字

`adb shell cmd notification post -t "微信支付" tag "支付成功 付款金额 19.90 元"` 只会把第一个词当正文。

**解法**：整条命令作为一个字符串传：

```powershell
adb shell "cmd notification post -t '微信支付' tag '支付成功 付款金额 19.90 元 收款方 瑞幸咖啡'"
```

## 坑 5：别用截图估算坐标点按

按预览图比例换算的坐标会偏（点 SAVE 点空两次）。
**解法**：`adb shell uiautomator dump /sdcard/ui.xml` + 解析 `bounds="[x1,y1][x2,y2]"` 取中心点。

## 坑 6：`pm clear` 会重置通知读取权限

测试里清空数据后，`Settings.Secure.enabled_notification_listeners` 变空，需要重新授权：

```powershell
adb shell cmd notification allow_listener com.dsh.autoledger/com.dsh.autoledger.LedgerService
adb shell pm grant com.dsh.autoledger android.permission.POST_NOTIFICATIONS
```

真实用户卸载重装后也要重新开一次权限 —— 已写进 README。

## 模拟器操作速查

```powershell
$env:ANDROID_AVD_HOME='E:\AndroidBuild\avd'
E:\AndroidBuild\sdk\emulator\emulator.exe -avd dsh34 -no-window -no-audio -gpu swiftshader_indirect -accel auto
# 等待启动
E:\AndroidBuild\sdk\platform-tools\adb.exe shell getprop sys.boot_completed
```

WHPX 加速在支持 Windows Hypervisor Platform 的机器上可用，冷启动约 20 秒。
