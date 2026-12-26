# 构建小账 2.2.1（43）

使用 Windows、PowerShell、JDK 17、Android SDK Platform 34 和 Build Tools 34.0.0。项目直接调用 aapt2、javac、d8、zipalign 和 apksigner。

在当前 PowerShell 设置 JAVA_HOME、ANDROID_SDK_ROOT 和 MLKIT_ROOT，分别指向 JDK、SDK 和独立的模型目录。使用纯英文临时目录，确保 TEMP 下有可用空间。将 JDK 的 bin 放入 PATH。

1. 首次运行 `powershell -NoProfile -ExecutionPolicy Bypass -File tools/fetch_mlkit.ps1`，需要联网下载 Google Maven 依赖。检查 MLKIT_ROOT 下的 ext 目录包含 merged.jar、jni、assets 和 res。不要提交下载产物。
2. 设置 LEDGER_SIGN_KEY 指向仓库外自己的单密钥签名库，LEDGER_APK 指向一个尚不存在的 APK 输出文件。可用 JDK keytool 交互创建签名库。不要把密码写进脚本。
3. 在仓库根目录运行 `.\build.bat -Abis "arm64-v8a,armeabi-v7a,x86_64"`，按提示输入签名口令。默认不传 Abis 时只打包两种 ARM 架构。
4. 用 Android Build Tools 的 apksigner verify --verbose --print-certs 检查产物。自签名构建通常无法覆盖安装其他签名版本。

## 回归检查

构建时可传 -Stage 指定尚不存在的英文路径。编译后以该目录的 build/classes 为类路径，用 javac -encoding UTF-8 编译 tools 中的测试类及 ReconcileTestKit.java，再用 java 运行相应测试类（留意文件头的包名）。

XlsxTest 可传入样例目录，用安装了 openpyxl 的 Python 运行 tools/make_test_xlsx.py 并传入该目录生成。ReconcileFixtureTest 和 ReconcilePerfTest 依赖额外的虚构 CSV 测试集，仓库未附带。测试和问题复现只使用虚构数据。

### 自动记账引导

运行 com.dsh.autoledger.GuidePolicyTest 检查首次展示条件和厂商匹配。设备上分别检查首次进入、关闭后再次点击、设置页回看和深浅主题。从系统设置返回后要按真实授权状态显示，不能把未授权显示为已连接。厂商菜单提示只作参考。
