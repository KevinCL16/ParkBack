# 首次实测记录检查（单次、定性）

检查日期：2026-10-17。用户说明：沿小区道路走了一段曲线，手机上重建的
路径形状目测大体符合实际。**这次不是已确认的车库实验，也没有独立测量的
路线、长度、手数步数或时间对齐真值。** 用户的目测反馈保留为定性观察。

## 原始数据与处理方式

- 原始 ZIP：`../parkback-d75055ef-cf95-47b5-b058-d2458b948921.zip`，只读检查，未修改。
- SHA-256：`92c0d768a9306c7c1a783cd61d7a1b3843c6895a045ad490bd9639ceb2af5d30`。
- 记录 App：0.2.0；设备按元数据报告为 Samsung SM-S936U。
- 一个 session，66.938963672 秒，26,552 行；完整标记、时间边界、原始数值、
  注册状态与各传感器数量均通过现有 schema-version-1 校验。
- 唯一一次离线重建使用原有 `analysis/reconstruct.py` / `analysis/pdr.py`：
  `--step-length 0.7`，默认 auto（实际为 step_detector），航向间隔上限 0.5 秒。
  没有改变阈值或步长来拟合这条路线，没有比较或训练新的算法。

复现命令（仓库根目录）：

```powershell
python analysis/reconstruct.py results/parkback-d75055ef-cf95-47b5-b058-d2458b948921.zip --step-length 0.7 --output results/first-field/baseline
```

## 直接观测

| 数据流 | 数量 | 中位采样率 / 特性 |
|---|---:|---|
| Accelerometer | 7,991 | 119.43 Hz |
| Gyroscope | 7,990 | 119.43 Hz |
| Magnetometer | 3,344 | 50 Hz |
| Rotation Vector | 6,688 | 100 Hz，最大相邻间隔约 10.0001 ms |
| Step Detector | 107 | 事件驱动；中位步间隔 0.56399 s |
| Pressure | 430 | 6.25 Hz |
| Annotations | 2 | 仅 session_start / session_stop |

全部传感器行的 Android accuracy 标记为 3。该标记**不是经过独立测量的准确率**。
Rotation Vector 没有提供可用的角度误差估计（原始样例第五分量为 -1）。
手机顶边的水平投影最小为 0.9519；没有触发现有基线的竖直姿态拒绝条件。
这只支持姿态可用于计算，无法验证顶边始终等于行走方向。

首个计步事件在开始后约 6.98 秒，最后一个在 66.22 秒。由于没有 Walking
标注或观察者时间线，无法判断最初几秒是在站立还是有漏步。没有据此修补数据。

## 重建输出（不是误差指标）

- 107 个 Step Detector 事件被用于积分；轨迹 CSV 共 108 点（含原点）。
- 估计路径长度：**74.9 m = 107 × 0.7 m**，不是测得的实际长度。
- 估计终点：**东 26.32 m、北 26.07 m**，坐标在磁北参考系。
- 图中有连续弯曲的路线；用户手机目测形状大体符合实际。
- 未计算步数误差、终点误差、距离误差、RMSE 或准确率：缺少相应真值。

输出：`baseline/trajectory.csv`、`baseline/trajectory.png`、`baseline/summary.json`。
原始流质量统计：`data_quality.json`。
检查脚本与运行日志：仓库 `.tooling/inspect-first-field.py`、
`.tooling/first-field-inspection.log`、`.tooling/first-field-baseline.log`。

## 新实时实现的兼容性检查

新版 JVM 测试可通过 `-PfieldRecording=<此 ZIP 的绝对路径>` 读取此记录，按事件
时间戳顺序输入实时 tracker，并与既有停止后重建逐步对比。这是**软件时间戳回放**，
不是手机上的实时运行：原始 ZIP 没有回调接收时间，无法恢复传感器实际交付延迟、
线程调度或 UI 帧时间。回放结果及测试状态见 `docs/validation.md`。

后续若要量化误差，需要独立测量的路线/距离、手数步数和时间标注。本次没有自行
开展这些新实验，也没有把这份单次记录用于 ML 训练或参数拟合。

## 0.4.0 自动一致性与相对高度检查

同一份原始 ZIP 使用固定默认规则检查一次；没有新增采集、阈值搜索或训练。
运行路径为 analysis/check_recording.py，输出 automatic-check/。
计步对照调用既有离线零相位加速度检测（prominence 0.8 m/s²）；
方向对照使用时间同步的 RV 与陀螺仪（插值间隔上限 0.1 秒）。
高度使用连续 3 秒气压中位数归零、1 秒因果滤波、2 秒缺口限制，无层高输入。

| 观测 / 处理方式 | 结果 |
|---|---:|
| 硬件 Step Detector | 107 步 |
| 离线零相位加速度检测 | 115 步 |
| Kotlin 实时因果算法的时间戳回放 | 116 步 |
| 66.870 秒重叠区间内 RV 净方向变化 | -102.646° |
| 同区间陀螺仪预测净方向变化 | -88.912° |
| RV 减陀螺仪的净变化差 | -13.734° |
| 逐秒一致性残差 RMS | 0.965° |
| 气压样本 / 高度输出点 | 430 / 411 |
| 估计终点相对高度 | -0.475 m |

离线多出的 8 个峰、实时回放多出的 9 个峰说明算法存在分歧，不能据此判定
实际多计了多少步。RV 本身融合 IMU，所以陀螺仪对照也不是独立方向真值。
-0.475 m 不代表确认下降或换层。报告明确标记 ground_truth_accuracy=NOT MEASURED。
原始 ZIP 的 SHA-256 不变；未删除或排除样本。

产物：automatic-check/check_report.json、height_profile.csv、
reverse_height_reference.csv、height_profile.png。图中去程高度倒序后以终点归零，
只检查了软件计算及展示，尚无真实返程配对可验证。运行日志：
仓库 .tooling/first-field-automatic-check.log；Kotlin 回放见 LivePdrTrackerTest XML。
