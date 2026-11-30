# ParkBack 0.6.3 同点闭环回放

`6b8f2843` 是一条 157.31 秒的 0.6.2 室外录制。据走路者报告，起点和终点在同一位置。
录制使用硬件 Step Detector、未校准的加速度步长（系数 0.4）和 0° 航向偏移。
硬件录到 269 步，第一步在开始后 16.54 秒。加速度检测到有连续步态的第一步在 9.54 秒，
新版在前两次硬件步事件确认节奏后，补回这段开头的 13 步。

| Android 回放 | 步数 | IMU 估计路程 | 首尾差 | GPS 水平 RMSE |
|---|---:|---:|---:|---:|
| 原录制参数 | 269 | 164.12 m | 13.73 m | 15.83 m |
| 仅补开头 | 282 | 172.09 m | 6.51 m | 10.29 m |
| 仅改为 0.6836 m 固定步长 | 269 | 183.89 m | 14.36 m | 13.70 m |
| 补开头并使用 0.6836 m 固定步长 | 282 | 192.78 m | 6.95 m | 9.90 m |

0.6836 m 来自此前不同会话的[去程开发估计](../gps-step-calibration-062/README.md)。
四组都用相同的原始传感器和航向，只变更起步检测和步长两项。Kotlin 单测同时执行实时
和停录重建，确认采用同一组步时间。首尾差是 IMU 终点到自身起点的平面距离。
156 个 GPS 点通过现有跳点、模拟定位和 ≤8 m 精度筛选。以首个合格点平移对齐，在余下
155 个时间点计算水平距离的均方根。GPS 没有输入任何一组 IMU 重建。

GPS 首尾也相差 5.57 m，报告精度中位数 3.79 m，并在起步前 4.54 秒处跳动 10.52 m。
敏感性检查改用起步前 6 个后续定位的坐标中位数作为对齐参考，按 147 个起步后定位评分。
四组 RMSE 依次为 20.48、13.01、16.41 和 8.11 m。
这条路线用于诊断和回放，有无恢复的横向差异仍需在其他路线实测。

[对比图](loop.png) · [指标 JSON](report.json) · [Kotlin 输出](replay.txt)

Android 0.6.3 的 80 项 JVM 测试全部通过，包含这次回放。Debug APK 构建、签名检查和
lint 通过（0 errors）。此次验证在电脑上完成。

将 `PARKBACK_STARTUP_LOOP_ZIP` 设为原始 ZIP 的绝对路径，在 `android/` 下运行
`./gradlew.bat --offline :app:testDebugUnitTest --tests '*LivePdrTrackerTest.startupRecoveryReplaysDevelopmentLoopWhenProvided'`。
从项目根目录运行 `python results/loop-6b8f2843/compare.py <ZIP> results/loop-6b8f2843/replay.txt`。
末尾参数也可以替换为 Gradle 生成的 `TEST-edu.utdallas.parkback.LivePdrTrackerTest.xml`。
