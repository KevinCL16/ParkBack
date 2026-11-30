# 转向分类评测和走测标签

原计划要求 `直走 / 左转 / 右转` 三类各至少 8 个训练事件和 4 个独立留出事件。
评测前用两条短路线做训练、另一条完整路线做留出。每条安排至少四段连续直走、
四次左转和四次右转。同一地点或同一走法的去返使用同一个 `route_group`。用
ParkBack 的现有走测预设开始录制即可，车库可以全程关闭 GPS。

## 录制和标注

- 起步先点 **开走**，由同行观察者同时记下视频或计时器上的时刻。录制回头查看
  `sensors.csv` 中 `walking` 的时间戳，减掉 `metadata.json` 的
  `start_elapsed_realtime_ns`，再除以 `1e9`，得到相对录制开始的秒数。视频或计时器
  的各个转弯时间用这个共同事件换算。
- 视频或观察者记下每段直走或转弯真正开始、结束的时刻。应用的 **路标**、**标记左转**、
  **标记右转**可辅助定位片段，转向边界用观察或视频确认。留空有疑问的片段。
- 用 [空白 CSV 模板](../analysis/fixtures/turn_labels_template.csv) 录入。`session_id`
  取记录里的完整 UUID，`partition` 为 `train` 或 `holdout`，`label` 为 `straight`、
  `left` 或 `right`。`start_s`、`end_s` 是录制开始后的秒数，`source` 填 `video` 或
  `observer`，`evidence` 填视频位置、观察记录编号等本地证据。每个现场事件只标一次。

## 运行评测

把现场 ZIP 放到 `field-recordings`，把已确认的标注保存为 `turn-labels.csv`。

```powershell
$files = @(Get-ChildItem field-recordings -File -Filter 'parkback-*.zip' | ForEach-Object FullName)
python -m analysis.evaluate_turns @files --labels turn-labels.csv --output results/turn-evaluation.json
```

特征使用同一时钟下的尾随 0.6 秒加速度计和陀螺仪。用窗口平均加速度估计局部竖直
方向，生成四个因果特征。固定规则用竖直角速度 ±0.35 rad/s 做对照。逻辑回归只
用训练组的传感器窗口和标签拟合，按类与事件加权。每个已标注区间取分类多数值，
报告以真实类别为行的混淆矩阵和 macro-F1。连续检测的同向事件另做一对一匹配，
输出匹配数及开始时刻平均绝对误差。GPS 和手机的磁航向不进入特征和标签。

样本门槛未通过时，输出各类缺口和 IMU 特征窗口数。现有 12 份 ZIP 的实测汇总
有 GPS 方向候选，独立观察的事件仍缺。没有用它们拟合转向分类器。要把分类器接入
航向校正，还需要在同一留出路线上做轨迹 A/B。 [标签覆盖检查](../results/turn-label-audit/README.md)
