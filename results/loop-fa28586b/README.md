# ParkBack 第二条同点闭环回放

录制 `fa28586b` 长 181.10 秒，APK 为 0.6.2，起终点据用户说明在同一个物理位置。
这条路线在前一次 0.6.3 开发回放中没有使用。两组均保留录制配置的固定步长 0.707 米、
硬件计步和 0° 航向偏移。只切换 0.6.3 的起步补计。

| 同一录制的 Android 回放 | 硬件步 / 补步 | 估计路程 | IMU 首尾差 | GPS 水平 RMSE | 最后 GPS 点偏差 |
|---|---:|---:|---:|---:|---:|
| 原版 | 327 / 0 | 231.19 米 | 13.26 米 | 5.35 米 | 8.74 米 |
| 起步补计 | 327 / 8 | 236.84 米 | 11.63 米 | 6.77 米 | 10.90 米 |

第一条路线中，单开起步补计让首尾差从 13.73 降到 6.51 米，同时降低了 GPS RMSE。
第二条路线的首尾差也缩短了，但沿途 GPS RMSE 上升了 1.42 米。
[第一条路线的报告](../loop-6b8f2843/README.md)

第二条路线的硬件第一步在 9.00 秒，补步从 4.70 秒开始。这段启动序列给 IMU 增加 5.58 米的
净位移，GPS 的同段位移约 2.63 米。GPS 报告的水平精度中位数为 3.79 米，GPS 自身首尾差
8.04 米。这些读数无法确定新增 8 步中有多少是实际步行。

两组都使用已构建的 0.6.3 Kotlin 实现，实时与停录回放逐点一致，实时各跳过 0 步。
首尾差使用用户报告的物理闭环。GPS 沿用 ≤8 米、模拟点和跳点筛选，180/180 个定位通过。
以首个合格 GPS 平移对齐，余下 179 个点用于评分。GPS 仅用于评分。本轮是电脑回放，
保留现有 App 和算法参数。

[轨迹图](loop.png) · [指标 JSON](report.json) · [Kotlin 逐点输出](replay.txt)

复现时使用 JDK 17，类路径包含 0.6.3 Gradle 生成的
`android/app/build/intermediates/runtime_app_classes_jar/debug/bundleDebugClassesToRuntimeJar/classes.jar`、
`kotlin-stdlib-2.0.21.jar` 和 `json-20240303.jar`。从项目根目录运行
`java -cp <classpath> results/loop-fa28586b/Replay.java <ZIP>`，将标准输出保存为
`results/loop-fa28586b/replay.txt`。再运行
`python results/loop-fa28586b/score.py <ZIP> --classes-jar <classes.jar>`。
指标 JSON 包含原 ZIP 和 Kotlin 类归档的 SHA-256。
