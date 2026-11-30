# ParkBack O1 室外校准

0.6.5 导出的 O1 `44e0a48d`，时长 218.85 秒。记录时使用固定 0.707 米/步、
硬件计步和 0° 航向修正。导出包含 GPS、时间对齐的 IMU 和 8 个手动标记。
218/218 个 GPS 点通过开发分析的质量筛选。GPS 报告的水平精度中位数为 3.79 米。

用 0.6.5 APK 同一批已编译的 `RecordingReader` 和 `GpsStepCalibration` 在 JVM 回放。
校准接受 6 段，使用 302 个硬件步中的 234 步和约 173.324 米的 GPS 位移。
步长估计为 **0.7407 米/步**，App 显示 **0.741 米/步**。记录元数据中的 0.707
是录制时使用的值。手机成功处理 O1 后，首页的走测配置才会显示新值。
JUnit 校准类的 4 项测试均已通过，包含这份录制的实际回放。

同样的 6 段上，用旧 Rotation Vector 和相同硬件步时间计算区段净位移方向，
再与对应 GPS 方向比较。向南的三段，IMU 顺时针方向角减 GPS 分别为
−9.07°、−10.37°、−9.47°。向北三段分别为 −2.54°、−0.79°、+2.24°。
这些是 O1 的开发期诊断。O2 留作独立路线评分。

复现时把 `PARKBACK_GPS_DEVELOPMENT_ZIPS` 设为该 ZIP 的绝对路径，运行
`GpsStepCalibrationTest`。原始 JVM 输出见 [gps-calibration-jvm.txt](gps-calibration-jvm.txt)。
以同一原始 ZIP 为参数运行 `python results/o1-44e0a48d/inspect_o1.py <ZIP>`，
可重建 [report.json](report.json) 的方向、标记和质量统计。
