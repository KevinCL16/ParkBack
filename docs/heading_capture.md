# 0.6.9 航向对照走测

这版给原冲刺计划补上 `Game Rotation Vector` 的采集。O1、O2、G-out、G-return
四个走测按钮会在手机支持时自动请求这条流，无需改高级设置，也没有新的权限弹窗。
`G-out` 和 `G-return` 的 GPS 设置仍为关闭。界面的高级传感器状态会显示
`game_rotation_vector` 是否注册及收到的样本数。

## 一次走完的操作

1. 用 0.6.9 APK 覆盖安装。如果系统拒绝更新，先从旧版历史导出想留的录制。
2. 关闭 Android 定位，在一个能踏回同点的标记处点 **G-out 车库去程**。手机保持
   放平、屏幕向上、顶边指向行走方向。按屏幕提示静止，然后点 **开走**。
3. 选一段有明确左转和右转的短路线。分别记下左右及先后顺序。到出口标记点
   **到点**，按提示静止后点 **停止并保存**。
4. 在出口同一标记朝向来路，点 **G-return 车库返程**。按相同步骤原路走回，
   记录左右提示有没有反向以及到车前有无提前提示。保存后在 **录制历史**分别导出
   去程和返程。导出后也可以再开下一条短录制，回到历史确认前两条仍在。

## 查看航向对照

```powershell
python -m analysis.compare_headings parkback-G-return-example.zip --output results/heading-return
```

命令在可比较时输出 `heading_comparison.csv` 和 `summary.json`。CSV 的两个航向都以
第一处有效重合时刻为零，顺时针为正。跳过间隔过大的区域并报告有效对照点数和覆盖。
用中位数、95 分位数和末点差查找两条流什么时候开始分歧。这个差值测量两个传感器
输出之间的一致性。实地绝对方向或转角需要独立的地面标记和观察。参考方向来自陀螺仪
与加速度融合，允许随时间漂移。 [Android sensor specification](https://source.android.com/docs/core/interaction/sensors/sensor-types#game_rotation_vector)

旧 ZIP 可以直接给 0.6.9 或现有 Python PDR 使用。`optional_stream_absent` 表示
该旧录制没有这条流。`unavailable` 表示当前手机不提供这条可选传感器，`not_requested`
表示录制时用了普通 Start。0.6.9 的新格式可用更新后的 Python 工具和 APK 读取；
0.6.8 的预览器只识别原六类传感器描述。课程提交包仍对应已签名的 0.6.8。
