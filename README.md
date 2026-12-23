# BandHR · 手环心率

读取华为手环 8「心率广播」的 Android 小工具：订阅标准 BLE 心率服务（0x180D / 0x2A37），界面与悬浮窗实时显示 BPM，并在 `127.0.0.1:8765` 提供 HTTP 接口。

## 使用

安装：把 `BandHR.apk` 拷到手机点开安装（或在文件管理器里点它）。部分手机 `adb install` 会额外要求密码验证，点开 APK 安装更省事。

1. 手环上开启「心率广播」并停留在该界面（离开或退出会停止广播）。
2. 打开 App「手环心率」，首次启动允许蓝牙、通知权限；App 会自动扫描并连接（名称含 HUAWEI Band/Watch 或广播含 0x180D）。没连上可点「连接手环」或「选择设备」。
3. 点「显示悬浮窗」，按提示允许「显示在其他应用上层」。悬浮窗可拖动，单击切换紧凑，长按关闭；也可在通知栏点「隐藏悬浮窗」。
4. 断线后自动重连；手环停止广播时显示「--」，不显示旧值冒充实时。

## 本地接口

| 接口 | 说明 |
|---|---|
| `GET /hr` | 当前心率 JSON：`bpm` 无数据时为 `null`，含 `ts`/`age_ms`/`connected`/`device`/`status`/`overlay` |
| `GET /hr/stream` | SSE，每次新样本推送一条 `data: {...}`，15 秒无数据发 `: ping` |
| `GET /hr/history` | 最近 300 个样本 `[{"bpm":72,"ts":...}]` |
| `GET /status` | 连接状态 + 扫描到的设备列表 |

示例：

```bash
python3 -c "import urllib.request;print(urllib.request.urlopen('http://127.0.0.1:8765/hr').read().decode())"
sh tools/watch.sh /sdcard/Download/DSH-Go/hr.csv 1   # 每秒轮询记录 CSV
```

## 构建

```bash
./build.sh    # 默认输出 /sdcard/Download/DSH-Go/BandHR.apk，可用 APK_OUT=... 覆盖
```

不依赖 Gradle / Android Studio，只需要：

| 工具 | 用途 | 可用环境变量覆盖 |
|---|---|---|
| `android.jar`（API 35 平台包） | 编译与资源链接 | `ANDROID_JAR` |
| `aapt2`、`zipalign`（aarch64 静态构建） | 资源编译、对齐 | `AAPT2` |
| `r8.jar`（内含 d8） | 生成 dex | — |
| `uber-apk-signer.jar` | 签名 | — |
| JDK 17 | 编译与运行上述工具 | — |

脚本默认从 `/root/opt/tools` 找工具（可用 `BANDHR_TOOLS` 改根目录）；换环境时改这几个变量即可：`TOOLS`、`AAPT2`、`ANDROID_JAR`。

解析逻辑自测：

```bash
javac -encoding UTF-8 -d build/test src/com/dsh/bandhr/HrParser.java test/com/dsh/bandhr/HrParserTest.java
java -cp build/test com.dsh.bandhr.HrParserTest
```

## 代码结构

- `HrService`：前台服务（connectedDevice），BLE 扫描/连接/订阅、自动重连、HTTP 服务、通知。
- `HrOverlay`：`TYPE_APPLICATION_OVERLAY` 悬浮窗（拖动 / 单击紧凑 / 长按关闭）。
- `HrParser`：解析 0x2A37（8/16 位心率、能量消耗、RR 间期）。
- `HrState`：进程内状态与样本历史。
- `MainActivity`：单页界面、权限申请、设备选择。

## 注意

- 只用标准 BLE 心率协议，不需要华为账号或运动健康 App。
- 手动安装来源需允许「安装未知应用」；用 adb 安装则不用。
- 部分系统省电策略会杀后台，建议把 App 设为「允许后台运行」。
- 心率数据仅供参考，不构成医疗建议。
