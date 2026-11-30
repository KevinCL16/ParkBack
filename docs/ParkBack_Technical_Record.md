# ParkBack 技术记录与实验总账

**交付版本 1.0.0 · CS 6301 Mobile Computing · The University of Texas at Dallas · Zhiyu Yang**

## 1. 最终交付与使用边界

车主在车旁点「记录停车路线」，手机屏幕朝上、顶部朝向步行方向，静止约五秒后步行到出口，点「到出口了，保存路线」。再从同一出口点「找车」，跟随蓝色原路线；橙色箭头表示当前估计位置，绿色标记表示车位。当前位置与车位的相对高度同时显示在一张朝向朝上的图中。路线历史支持回放、导出和重新选择早先的去程。日常操作无需输入层高、标路点或打开 GPS。高级设置保留室外标定和开发工具。

1.0.0 是面向车主的界面交付。导航采用 0.6.16 选出的默认组合。实际目标是让人回到正确楼层和车道，距离车辆约五米时可以凭视线或车钥匙完成寻找。下文的四组室内指标测量两条独立惯导估计的一致性，未采集测绘坐标或独立楼层真值。

## 2. 系统与实时算法

**记录。** SensorManager 在工作线程记录加速度、角速度、磁场、Rotation Vector、硬件 Step Detector，以及可用的气压和 Game Rotation Vector。保留事件的单调纳秒时间、原值和 accuracy。算法使用事件时间对齐步与姿态，UI 每 250 ms 刷新。ZIP 包含 sensors.csv、metadata.json；明确选择室外测试才会增加 gps.csv。每段录制独立存入应用私有空间，可通过 Android 文件选择器导出。返程 metadata 存去程 UUID。重启后可以按历史文件重建。

**水平积分。** 取手机顶部轴在水平面的投影，令航向 θ 从北向东顺时针增加。第 i 步更新 Eᵢ = Eᵢ₋₁ + Lᵢ sin θᵢ、Nᵢ = Nᵢ₋₁ + Lᵢ cos θᵢ。跨越正北时对角度作圆周插值。使用硬件步事件，单独的因果加速度峰检测提供后备与诊断。手机相对人体转动也会改变顶部方向。固定持姿是本项目实际使用条件。

**高度和反向路线。** 气压计以起步约三秒建立本地零点，使用约一秒的低通滤波；长间断分开处理。去程点逆序，再减去出口在三个坐标轴上的值，得到以出口为原点的参考路线。返程以同一物理出口开始。高度样本本身不会创造水平步伐，因此同一平面位置可以保留多个高度。

**航向。** 普通 Rotation Vector 有磁北参照。Game Rotation Vector 给相对转角，初始方位任意，随时间可能漂移。行走出现三个连续合理步间隔后可以对齐两套读数，过期或差异过大的读数回退。在有两套有效航向的去返记录中，分别计算两条反向参考和两条实时估计。默认先显示普通航向。从 15 m 起每隔 5 m 比较已经走过的路径前缀，以 2 m 网格采样。优胜方案的 RMS 须 ≤2.8 m，领先至少 0.55 m 且误差不高于另一方案的 78%。连续两次有同一优胜者才锁定，最晚检查至 50 m，并预留参考路线的最后 8 m。输入不足时沿用普通航向。实时摄像机跟随当前采用的航向，历史回放沿行进方向。

**局部修正。** 连续相符的 5 m 直行段可小幅调整未来步伐方向，最多 12°。另一层比较过去 24 m 内的转向与相对高度，允许局部距离倍率在 0.9–1.1 之间变化。连续两个无歧义且向前推进的匹配成立后，每步最多平移显示位置 0.35 m，总平移最多 7 m。原始时间序列仍可独立重算。匹配点和停车终点都来源于去程估计。

**有监督学习。** 以前序硬件步间隔估计步频，以过去 0.8 s 加速度模长的第 95 与第 5 百分位之差的四次方根估计步态幅度。室外约 20 s 的近直线 GPS 弦长除以匹配硬件步数，提供窗口平均步长标签。岭回归含截距和两个标准化特征，正则系数 0.05，预测范围 0.35–1.10 m。五段 GPS 录制贡献 32 个开发窗口，按四个路线组划分；相连的去返同组。O2 另作评估。模型权重随应用提供，可做已存路线对照；实验也将同一模型接入实时追踪器。特征缺失或步间隔无效时回退。默认用已记录/标定步长，无个人标定时使用应用的默认步长。详见 [训练记录](../results/final-corpus/README.md)。

## 3. 版本和决定

| 版本或阶段 | 交付与工程决定 |
|---|---|
| 0.1–0.2 | 建立传感器日志、离线重建、ZIP 数据契约，再把停止后的绘图搬到手机。合成 L 形检查坐标与时间，第一条小区曲线路线检查真机数据可读性。 |
| 0.3–0.4 | 边走边画；对照加速度峰、硬件步和陀螺转角。引入气压相对高度、断点和反向高度曲线。 |
| 0.5.0–0.5.2 | 探索四次方根步长、标定、3D 返程和去返 UUID 关联；增加关联去程导出。修复 Canvas 投影左右镜像，并用陀螺仪与现场配对记录核对出口。 |
| 0.6.0–0.6.2 | 实现可选的后台 GPS 开发记录和离线水平校正；分别研究距离、航向与海拔标定。增加 GPS 独立就绪提示、手机端 GPS 步长标定。 |
| 0.6.3–0.6.4 | 从有连续节奏的加速度峰补回硬件计步启动前的步；在固定步长模式按峰突出度保守加权。两条室外闭环暴露了闭环指标与沿途误差之间的差异。 |
| 0.6.5–0.6.6 | 加入 O1/O2、车库去返实验预设；独立保存每份 ZIP，加入历史、导出和旧会话访问。 |
| 0.6.7–0.6.8 | 研究陀螺优先的航向融合；解决路线进度冻结。完成 12 份录制的统计与分组 GPS 步长学习，保存轨迹可在手机比较 ML 输出。 |
| 0.6.9–0.6.10 | 增加 Game Rotation Vector 诊断采集与航向差检查。核对真实 APK 的历史回放和 UI 提示证据；测试转向标签覆盖、GPS 高度参考与区段位移。 |
| 0.6.11 | 改用纯视觉 3D 回溯，加入局部直行校正。单独评估全程统一校准、短时航向平均、转弯估距、人工地标假设及磁场窗口识别。 |
| 0.6.12 | 方向变化与高度联合匹配，使用近期连续证据渐进修正。 |
| 0.6.13–0.6.14 | 同窗显示不同高度的重叠车道。真实楼梯末段揭示固定相机的投影抵消，改用朝向跟随、即时高差标注和回放视角。 |
| 0.6.15 | 普通与相对航向分开重建；把 GPS 训练的步长模型接到实时追踪器并测试两项叠加效果。 |
| 0.6.16 | 新路线暴露持续采用相对航向的退步。以两组双航向、两组后备数据对照三种航向和两种步长；引入只查看已走路线的自动选择。 |
| 1.0.0 | 车主首页改为记录停车路线、找车和历史，自动应用车库设置。研究预设移入高级设置；旧 APK、原始 ZIP 与历史实验仍可独立追溯。 |

## 4. 实验口径与主要结果

工作区共有 16 份去重的真实录制，同一部 Samsung SM-S936U，32.94 分钟，798,406 行传感器/标注事件，3,154 个硬件步事件。6 份含开发 GPS。早期冻结的 12 份占 27.6 分钟、655,995 行和 2,678 个硬件步事件。最后的六组合对照只使用四组已确认关联、无 GPS 的去返，去程和返程共八份。历史里含 GPS 的困难去返也有单独记录。

**评分。** 室外沿途指标使用共同时间戳的 GPS 水平位置；GPS 有测量噪声。室内沿途指标在两条轨迹共同覆盖的估计路程上从 10 m 起逐米采样，按实际首次显示的位置计算 RMS。终点差是返程最后位置到去程保存车位的水平距离。路线进度剩余米数、全程 RMS、终点差和相对高度差分别计量。以下平均值按四组路线等权计算。

| Heading | Step length | Mean route RMS (m) | Mean end gap (m) | Worst end gap (m) | Within 5 m |
|---|---|---:|---:|---:|---:|
| Ordinary | Recorded | 3.68 | 3.18 | 7.18 | 3/4 |
| Relative | Recorded | 3.37 | 3.89 | 6.21 | 3/4 |
| Adaptive | Recorded | 3.32 | 2.60 | 4.85 | 4/4 |
| Ordinary | Learned | 3.66 | 2.88 | 5.97 | 3/4 |
| Relative | Learned | 3.34 | 3.18 | 5.60 | 3/4 |
| Adaptive | Learned | 3.18 | 2.79 | 5.60 | 3/4 |

其中“Recorded”复用每份录制的步长设置；早期 f0d6213c 关联组原始设置是未标定的幅度模型。常规车主预设用固定步长。因此“Recorded”比把所有历史原始轨迹统称为同一固定步长更准确。逐对终点差为 1.05、4.85、2.11、2.39 m。两组有双航向数据，其余两组使用后备。最新路线 20 m 确认普通航向，前一条 30 m 切换相对航向。前一条沿途差因等待决策从 1.39 变为 2.04 m。12 个互换去返的负对照分别运行两种步长，均未切换到相对航向；其中仅两种错配具备完整双航向输入。四组曾用于开发，不能据此推断新车库的成功率。[六组合原始指标](../results/route-generalization/report.json)

## 5. 早期实验、未采用方案与验证记录

| 问题 | 数据与结果 | 工程决定及证据 |
|---|---|---|
| 传感器同步与坐标 | 合成 L 路线 20 步、14 m、终点东 7 m 北 7 m；因果加速度后备找到 19 步。首条实录画出 107 步，0.7 m 设定给出 74.9 m。 | 合成检验软件；实录检查可用性。见 [验证](validation.md)、[首测](../results/first-field/README.md)。 |
| 去返是否配对、左右是否反 | 67bd8d26 引用的去程缺失。77e0f62b/f0d6213c 是另一对，自动、固定 0.70、按各趟均值固定的水平差分别 10.70、10.81、11.01 m。 | 保留关联 UUID，修复投影手性，区分实际转角和屏幕镜像。[关联诊断](../results/return-67bd8d26/README.md)、[出口航向审计](../results/paired-77e0f62b-f0d6213c/exit_heading.md)。 |
| 开发期 GPS 能解释什么 | fab6dbb0 去程净方向比 GPS 偏 −35.74°，返程 +2.43°。固定 0.70 m 把返程 GPS 终点残差从 39.58 降到 21.31 m，去程仍很差。7/6 个 GPS 窗口分别推得 0.6836/0.6788 m 每步。O1 另有 6 段、234 步和 173.324 m，得 0.7407 m 每步。 | GPS 就绪、尺度、航向与气压高度分开处理。[GPS 配对](../results/paired-fab6dbb0-8d9d551c/README.md)、[手机标定](../results/gps-step-calibration-062/README.md)、[O1](../results/o1-44e0a48d/README.md)。 |
| 起步漏计 | 第一条闭环补 13 步，终点 13.73→6.51 m、GPS RMS 15.83→10.29 m；第二条补 8 步，终点 13.26→11.63 m、GPS RMS 5.35→6.77 m。固定步长的弱峰加权使第二条的补计位移从 5.66 降至 3.40 m，RMS 到 5.77 m。 | 步数与位移分别处理。详见 [闭环一](../results/loop-6b8f2843/README.md)、[闭环二](../results/loop-fa28586b/README.md)、[加权对照](../results/startup-weight-064/README.md)。 |
| 进度冻结与过早对齐 | 387 个车库帧中，进度恢复使最后剩余距离 34.46→2.66 m，恢复 8 次，水平终点差仍 6.02 m。把出口前 5 m 的方向偏差用于整条路，反使终点差 6.02→13.17 m。 | 用匹配进度解释界面，放弃全程统一出口转角。[进度恢复](../results/return-recovery-067/README.md)、[出口实验](../results/exit-alignment/README.md)。 |
| 航向与步长的室外验证 | O2 的 162 次 GPS 配对中，陀螺优先融合 RMS 4.60→4.65 m，8 个 20 s 窗口的中位绝对方向差 5.72°→5.40°。训练的岭回归对 O2 得到 5.48 m 全程 RMS 和 1.70 m 末点残差，已标定固定步长为 4.60 m 和 3.48 m。 | 保留两个对照，依据全程及终点做取舍。[航向](../results/heading-067/README.md)、[冻结数据与训练](../results/final-corpus/README.md)。 |
| 哪些证据可以复现 | 从签名 APK 中提取类，在 12 份录制上核对 2,717 个时间戳与水平坐标。三个去返共 1,388 帧用于进度回归。早期车库档没有新版 UI 提示追踪字段。 | 界面事件未观测时明确记录。见 [APK 基线](../results/apk-baseline-064/README.md)、[导航回放](../results/apk-navigation/README.md)、[现场 UI 记录](../results/field-return-ui/legacy-garage-readiness.json)。 |
| 能否训练转向分类或从 GPS 校准层高 | 12 份录制无已确认方向标签。GPS 产生直/左/右候选 23/9/4，五个分组划分均未满足各类训练与留出覆盖。6 次 GPS 实验的气压跨度约 0.97–5.60 m，均未达到 8 m 的高度标定要求。 | 没有训练转向分类器；车主版保留相对高度。[标签审计](../results/turn-label-audit/README.md)、[高度](../results/height-reference-audit/README.md)。 |
| 不同路段的偏差能否复用 | 跨路线使用统一旋转/倍率使 O2 RMS 4.60→13.74 m；短时平均仅到 4.56 m。局部直行修正使两个无 GPS 组的实时终点差 6.02→4.86、6.58→3.62 m。 | 路段证据优先。[逐步航向与误差分解](../results/step-heading/README.md)。 |
| 无 GPS 的重定位 | 三个去返各只识别一个可对应的弯，距离倍率调整 0 次。假设人已确认同一地标，三组条件模拟分别为 4.86→0.88、3.62→3.56、87.10→89.25 m。另一项试验用沿重力和水平的磁场窗口，真实配对 0/124、错配 0/248 达到提交条件。 | 人工地标未进入产品；磁场识别未达到采用条件。[步长与地标](../results/route-scale/README.md)、[磁场](../results/magnetic-return/README.md)。 |
| 方向加相对高度 | 24 m 窗口使三个去返终点差 4.86→2.11、3.62→2.39、87.10→86.58 m；6 个错配测试无平移。 | 两个近距离案例改善，严重偏差仍存在。[联合匹配](../results/shape-return/README.md)。 |
| 楼梯在图上是否看得见 | 合成的重叠车道相差 3.2 m，在 330×360 dp 视窗内分开 32 dp。真实返程 83.25–88.50 s 气压高度 +2.865→+4.478 m，两点在固定视角仅差 1.624 dp，朝向跟随后相差 39.447 dp。 | 采用单一 3D 画布与朝向跟随。[真实视图回放](../results/garage-stairs-ui/README.md)。 |
| 切换航向是否总有帮助 | edbf8064 的普通/相对终点差 7.18/4.85 m。两套航向在该返程稳步段的增量差第 95 百分位为 20.19°。较温和的个性化步长对 O2 得 4.42 m GPS RMS，但五个窗口的距离 MAE 从 0.80 增至 1.01 m。新采集的 61bbe2ef 使两套航向排名逆转。 | 将判断延迟到已走前缀有证据时；详见 [实时消融](../results/live-stride/README.md) 和第 4 节。 |

## 6. 复现与后续验收

完整算法实现位于 android/app/src/main/java/edu/utdallas/parkback。PdrReconstructor 与 LivePdrTracker 分别处理保存后和实时输入；GarageRelativeHeading、GarageReturnTracking、ReturnPathAlignment 与 ReturnShapeAlignment 对应上面的四类航向/路线处理。analysis/final_corpus.py、analysis/evaluate_live_stride.py、analysis/evaluate_route_generalization.py 分别复现模型、步长航向消融、六组合计分。各实验目录保留输入约定和结果。实验用的真实原始 GPS 坐标保存在本机。

离线软件检验可执行 `python -m pytest -q`，再用 `python analysis/reconstruct.py analysis/fixtures/synthetic_l.zip --output results/demo` 检查一条完整合成路线。Android 使用 JDK 17、SDK 35 和仓库内 Gradle wrapper。最终工程验收包括 release 构建、JVM 单测、lint、包名/版本/签名核验及最终 APK 的算法重放。最终 release 构建的 104 个 JVM 测试中 100 个通过、4 个依赖可选现场输入的测试跳过，Python 82 个通过。release lint 为 0 错误。1.0.0 的签名与 0.6.16 相同，APK 内提取的算法类准确复现了已归档的六组合结果和错配对照。此次没有在实体手机运行 1.0.0 的交互流程。下一项独立实地验证应预先冻结 APK，在另一座车库记下停止寻找时的实际车位距离、楼层与车道；该记录可区分“走回同一估计终点”和“确实找到车辆”。

## 附录 A · 真实录制索引

版本列抄录自原始 metadata。部分旧版本曾沿用同一版本字符串，因此只用于溯源。

| 会话 | 记录版本 | 预设 | 秒 | 硬件步 | GPS | 关联去程 |
|---|---|---|---:|---:|---|---|
| 0bcad911 | 0.6.5 | G-return | 96.70 | 135 | 无 | 385f1fd4 |
| 3557cbc0 | 0.6.15 | G-out | 66.05 | 100 | 无 | — |
| 385f1fd4 | 0.6.5 | G-out | 99.62 | 138 | 无 | — |
| 44e0a48d | 0.6.5 | O1 | 218.85 | 302 | 有 | — |
| 61bbe2ef | 0.6.15 | G-return | 73.79 | 102 | 无 | 3557cbc0 |
| 67bd8d26 | 0.5.0 | — | 167.86 | 280 | 无 | 6fa2af4b |
| 6b8f2843 | 0.6.2 | — | 157.31 | 269 | 有 | — |
| 77e0f62b | 0.5.0 | — | 71.23 | 122 | 无 | — |
| 8d9d551c | 0.6.1 | — | 171.67 | 289 | 有 | fab6dbb0 |
| ce155291 | 0.6.5 | O2 | 180.76 | 306 | 有 | — |
| d75055ef | 0.2.0 | — | 66.94 | 107 | 无 | — |
| edbf8064 | 0.6.11 | G-return | 96.14 | 139 | 无 | fc15f9fd |
| f0d6213c | 0.5.0 | — | 78.41 | 127 | 无 | 77e0f62b |
| fa28586b | 0.6.2 | — | 181.10 | 327 | 有 | — |
| fab6dbb0 | 0.6.1 | — | 164.87 | 276 | 有 | — |
| fc15f9fd | 0.6.11 | G-out | 84.94 | 135 | 无 | — |

## 附录 B · 历史实验表与证据索引

下列为各实验归档中的对照表。各表沿用当时的版本、评分区间和指标；同组录制在不同版本的回放不增加样本量。正文第 4 节给出最终统一口径。

### ParkBack 0.6.4 APK baseline audit

[完整实验记录](../results/apk-baseline-064/README.md)

| O2 held-out measure | 0.6.4 APK baseline | Gyroscope-first candidate |
|---|---:|---:|
| Time-matched GPS path RMSE | 4.5972 m | 4.6543 m |
| Median absolute direction error | 5.72° | 5.40° |
| IMU start-to-end gap | 4.91 m | 4.36 m |
| Last scored GPS residual | 3.48 m | 4.34 m |

| Route | Matched 20 s windows | Vector RMSE, baseline → candidate | Chord length MAE, baseline → candidate |
|---|---:|---:|---:|
| O1 development | 10 | 5.836 → 5.822 m | 3.503 → 3.501 m |
| O2 holdout | 8 | 3.209 → 3.161 m | 1.119 → 1.168 m |

### Archived Android return-navigation replay

[完整实验记录](../results/apk-navigation/README.md)

| Field pair | Matched ticks | Remaining route, 0.6.4 → 0.6.9 | Progress recoveries | Final live IMU gap from stored car | Near-car ticks, 0.6.4 → 0.6.9 |
|---|---:|---:|---:|---:|---:|
| `385f1fd4 / 0bcad911` recent garage test, GPS off | 387 | 34.46 → 2.66 m | 0 → 8 | 6.02 m | 0 → 0 |
| `77e0f62b / f0d6213c` early IMU pair, GPS off | 314 | 56.84 → 3.38 m | 0 → 11 | 6.58 m | 0 → 0 |
| `fab6dbb0 / 8d9d551c` outdoor development pair, GPS in the archives | 687 | 142.69 → 137.07 m | 0 → 3 | 88.32 m | 0 → 0 |

### 返程出口航向对齐实验

[完整实验记录](../results/exit-alignment/README.md)

| 去程 / 返程 | 对齐处理 | 采样点 | 沿程分离 RMSE | 终点差 |
|---|---|---:|---:|---:|
| `385f1fd4` / `0bcad911`，车库无 GPS | 逆时针 14.18° | 94 | 4.09 → 11.44 m | 6.02 → 13.17 m |
| `77e0f62b` / `f0d6213c`，旧无 GPS | 出口窗口弯曲，保留基线 | 69 | 10.15 → 10.15 m | 10.70 → 10.70 m |
| `fab6dbb0` / `8d9d551c`，室外 GPS | 重启间隔 29.09 s，保留基线 | 159 | 43.85 → 43.85 m | 89.92 → 89.92 m |

### Final field evaluation · ParkBack 0.6.8

[完整实验记录](../results/final-corpus/README.md)

| O2 holdout measure | O1-calibrated fixed length | Supervised model |
|---|---:|---:|
| Window distance MAE over five GPS windows | 0.80 m | 1.13 m |
| Time-matched path RMSE over 162 GPS fixes | 4.60 m | 5.48 m |
| GPS residual at the last scored fix | 3.48 m | 1.70 m |
| Estimated IMU start-to-end gap | 4.91 m | 3.41 m |

### 首次实测记录检查（单次、定性）

[完整实验记录](../results/first-field/README.md)

| 数据流 | 数量 | 中位采样率 / 特性 |
|---|---:|---|
| Accelerometer | 7,991 | 119.43 Hz |
| Gyroscope | 7,990 | 119.43 Hz |
| Magnetometer | 3,344 | 50 Hz |
| Rotation Vector | 6,688 | 100 Hz，最大相邻间隔约 10.0001 ms |
| Step Detector | 107 | 事件驱动；中位步间隔 0.56399 s |
| Pressure | 430 | 6.25 Hz |
| Annotations | 2 | 仅 session_start / session_stop |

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

### ParkBack 0.6.5 GPS 关闭车库去返

[完整实验记录](../results/garage-385f1fd4/README.md)

| 0.6.5 原配置回放 | 去程 | 返程 |
|---|---:|---:|
| 录制时长 | 99.62 s | 96.70 s |
| 硬件步 / 起步补回 / 重建总步数 | 138 / 6 / 144 | 135 / 7 / 142 |
| 估计平面路径长度 | 106.67 m | 103.04 m |
| 相对气压高差 | −4.52 m | +4.75 m |

### Heading-up replay of the recorded garage climb

[完整实验记录](../results/garage-stairs-ui/README.md)

### ParkBack 0.6.2 GPS step-length replay

[完整实验记录](../results/gps-step-calibration-062/README.md)

| Metric | Outbound `fab6dbb0` | Return `8d9d551c` |
|---|---:|---:|
| First reported GPS fix after Start | 0.73 s (±8.54 m) | 1.03 s (±6.37 m) |
| First GPS fix passing the app's 8 m gate | 2.40 s | 1.03 s |
| First recorded hardware step after Start | 12.86 s | 11.66 s |
| Fixes with ≤8 m reported horizontal accuracy and no mock flag | 163 / 164 | 171 / 171 |
| Accepted windows | 7 | 6 |
| Summed GPS displacement in those windows | 180.472 m | 150.690 m |
| Matched hardware steps / recorded hardware steps | 264 / 276 | 222 / 289 |
| GPS estimate | 0.6836 m/step | 0.6788 m/step |
| Original uncalibrated IMU amplitude estimate | 0.610 m/step | 0.607 m/step |

### ParkBack O2 基线与航向候选

[完整实验记录](../results/heading-067/README.md)

| 录制 | 算法 | 沿途 GPS RMSE | IMU 平面首尾差 | 末次评分点相对 GPS 的误差 |
|---|---|---:|---:|---:|
| O1 开发，202 点 | Android 原版 | 19.04 m | 15.68 m | 15.54 m |
| O1 开发，202 点 | 航向候选 | 18.29 m | 14.37 m | 14.02 m |
| O2 留出，162 点 | Android 原版 | 4.60 m | 4.91 m | 3.48 m |
| O2 留出，162 点 | 航向候选 | 4.65 m | 4.36 m | 4.34 m |

### 高度标定的现场数据覆盖

[完整实验记录](../results/height-reference-audit/README.md)

| 带 GPS 的实测 | 导出 GPS 点 | 质量合格且与气压重叠 | 气压相对高度跨度 | GPS 高度跨度 |
|---|---:|---:|---:|---:|
| `44e0a48d` O1 | 218 | 216 | 0.97 m | 10.50 m |
| `ce155291` O2 | 180 | 170 | 1.11 m | 25.02 m |
| `6b8f2843` 闭环 1 | 156 | 149 | 1.01 m | 19.28 m |
| `fa28586b` 闭环 2 | 180 | 178 | 1.19 m | 10.95 m |
| `fab6dbb0` 开发去程 | 164 | 161 | 5.60 m | 5.47 m |
| `8d9d551c` 开发返程 | 171 | 167 | 4.63 m | 14.17 m |
| 合计 | 1,069 | 1,041 | | |

### Live step-length and heading investigation

[完整实验记录](../results/live-stride/README.md)

| Latest garage pair | Along-route horizontal RMS difference | Final horizontal gap |
|---|---:|---:|
| 0.6.14 | 3.95 m | 7.18 m |
| Frozen GPS-trained step length only | 3.47 m | 5.97 m |
| 0.6.15 with relative heading and recorded step length | **1.60 m** | **4.85 m** |
| 0.6.15 with the GPS-trained step model also enabled for the replay | 1.34 m | 5.60 m |

### ParkBack 0.6.3 同点闭环回放

[完整实验记录](../results/loop-6b8f2843/README.md)

| Android 回放 | 步数 | IMU 估计路程 | 首尾差 | GPS 水平 RMSE |
|---|---:|---:|---:|---:|
| 原录制参数 | 269 | 164.12 m | 13.73 m | 15.83 m |
| 仅补开头 | 282 | 172.09 m | 6.51 m | 10.29 m |
| 仅改为 0.6836 m 固定步长 | 269 | 183.89 m | 14.36 m | 13.70 m |
| 补开头并使用 0.6836 m 固定步长 | 282 | 192.78 m | 6.95 m | 9.90 m |

### ParkBack 第二条同点闭环回放

[完整实验记录](../results/loop-fa28586b/README.md)

| 同一录制的 Android 回放 | 硬件步 / 补步 | 估计路程 | IMU 首尾差 | GPS 水平 RMSE | 最后 GPS 点偏差 |
|---|---:|---:|---:|---:|---:|
| 原版 | 327 / 0 | 231.19 米 | 13.26 米 | 5.35 米 | 8.74 米 |
| 起步补计 | 327 / 8 | 236.84 米 | 11.63 米 | 6.77 米 | 10.90 米 |

### Phone-only return matching trial

[完整实验记录](../results/magnetic-return/README.md)

| Linked recordings | Queries | Unique windows / committed | Endpoint disagreement before → after |
|---|---:|---:|---:|
| `385f1fd4` / `0bcad911`, recent GPS-off garage | 36 | 0 / 0 | 4.86 → 4.86 m |
| `77e0f62b` / `f0d6213c`, earlier GPS-off pair | 24 | 0 / 0 | 3.62 → 3.62 m |
| `fab6dbb0` / `8d9d551c`, older development pair | 64 | 0 / 0 | 87.10 → 87.10 m |

### ParkBack O1 室外校准

[完整实验记录](../results/o1-44e0a48d/README.md)

### ParkBack 出口航向与 3D 左右反转排查

[完整实验记录](../results/paired-77e0f62b-f0d6213c/exit_heading.md)

| 窗口 | 融合航向变化 | 陀螺仪积分变化 | 差 |
|---|---:|---:|---:|
| 去程最后约 15 秒 | −96.3° | −99.4° | +3.1° |
| 去程最后 10 步，第一个至最后一个步事件 | −27.9° | −34.2° | +6.3° |
| 返程最初约 15 秒 | +80.9° | +82.5° | −1.5° |
| 返程最初 10 步，第一个至最后一个步事件 | +65.0° | +65.8° | −0.8° |

### ParkBack 0.5.0 去返配对排查

[完整实验记录](../results/paired-77e0f62b-f0d6213c/README.md)

| 观测 | 去程 | 返程 |
|---|---:|---:|
| 时长（秒） | 71.227 | 78.406 |
| 硬件步事件 / 画出 / 跳过 | 122 / 122 / 0 | 127 / 127 / 0 |
| 加速度计步（实时因果 / 离线零相位） | 132 / 131 | 138 / 137 |
| 平均自动步长（米） | 0.643 | 0.622 |
| 步长回退 / 截断 | 0 / 0 | 0 / 0 |
| 自动步长估算路径长（米） | 78.47 | 78.95 |
| 固定 0.70 m 路径长（米） | 85.40 | 88.90 |
| 气压估算净高度变化（米） | −4.92 | +4.13 |

| 重建设置 | 车位水平闭合差 | 三维闭合差 |
|---|---:|---:|
| 录制的自动步长 | 10.70 m | 10.73 m |
| 固定 0.70 m | 10.81 m | 10.84 m |
| 固定为各趟自动步长均值 | 11.01 m | 11.04 m |

### ParkBack 0.6.1 往返诊断

[完整实验记录](../results/paired-fab6dbb0-8d9d551c/README.md)

| 指标 | 去程 | 返程 |
|---|---:|---:|
| GPS 总数 / 通过筛选 / 实际评分 | 164 / 163 / 162 | 171 / 171 / 170 |
| 可用 GPS 报告的水平精度中位数 | 3.79 m | 3.79 m |
| 硬件步数 / 实时绘制 / 跳过 | 276 / 276 / 0 | 289 / 289 / 0 |
| 自动步长均值 | 0.610 m | 0.607 m |
| 录制设置下，相对 GPS 的水平 RMSE | 59.74 m | 26.76 m |
| 录制设置下，相对 GPS 的终点差 | 83.08 m | 39.58 m |
| 固定 0.70 m 对照的水平 RMSE | 61.31 m | 19.96 m |
| 固定 0.70 m 对照的终点差 | 86.84 m | 21.31 m |
| GPS 首末点净位移 | 141.82 m | 163.47 m |
| 录制设置下的对应 IMU 净位移 | 121.40 m | 124.36 m |
| IMU 净位移方向角减 GPS | −35.74° | +2.43° |

| 末端高差（按同一批垂直点对齐） | 去程 | 返程 |
|---|---:|---:|
| 满足垂直精度且与气压重叠的定位点 | 161 | 167 |
| GPS 报告垂直精度中位数 | 2.50 m | 2.50 m |
| 气压计 | +5.38 m | −3.94 m |
| GPS 椭球高 | −1.81 m | −13.90 m |
| 气压计相对高度跨度 | 5.60 m | 4.63 m |

### ParkBack 同路往返排查 · 2026-11-17

[完整实验记录](../results/return-67bd8d26/README.md)

| 返程观察 | 数值 |
|---|---:|
| 录制时长 | 167.864 s |
| 硬件事件 / 实时绘制 / 跳过 | 280 / 280 / 0 |
| 加速度计步，录制时因果 / 离线零相位 | 297 / 297 |
| 固定步长的估算路径长度 | 196.00 m |
| 重建终点，从出口算起 | 向东 94.34 m，向南 127.14 m |
| Rotation Vector / 陀螺仪推算净航向变化 | 262.63° / 270.80° |
| 航向变化差、逐秒残差 RMS | −8.17°、0.91° |
| RV / 气压最大采样间隔 | 0.035 s / 0.160 s |
| 气压估算终点相对出口高度 | −5.60 m |

### ParkBack 0.6.7 返程路线进度恢复

[完整实验记录](../results/return-recovery-067/README.md)

| 同一车库返程记录 | 旧版 | 0.6.7 |
|---|---:|---:|
| 4 Hz 导航点 | 387 | 387 |
| 恢复进度次数 | 0 | 8 |
| 最后显示剩余路线距离 | 34.46 m | 2.66 m |
| 最后相对所匹配进度的水平偏差 | 25.33 m | 6.01 m |
| 到车提示次数 | 0 | 0 |
| 原始 IMU 终点与保存车辆的平面差 | 6.02 m | 6.02 m |

### Distance calibration from the saved 3D route

[完整实验记录](../results/route-scale/README.md)

| Field replay | Unique bend correspondences | Steps with a new distance scale | 0.6.11 endpoint gap | Endpoint gap if a person had confirmed that bend as the same landmark |
|---|---:|---:|---:|---:|
| `0bcad911`, recent GPS-off garage | 1 | 0 | 4.86 m | 0.88 m |
| `f0d6213c`, earlier GPS-off pair | 1 | 0 | 3.62 m | 3.56 m |
| `8d9d551c`, older outdoor development pair | 1 | 0 | 87.10 m | 89.25 m |

### Automatic direction and relative-height matching

[完整实验记录](../results/shape-return/README.md)

| Chronological recording replay | Along-route RMS disagreement | End-of-walk disagreement | Scored distance samples |
|---|---:|---:|---:|
| `0bcad911`, recent GPS-off garage | 3.77 → 3.51 m | 4.86 → 2.11 m | 94 |
| `f0d6213c`, earlier GPS-off pair | 5.13 → 5.13 m | 3.62 → 2.39 m | 69 |
| `8d9d551c`, older development pair, GPS excluded | 40.45 → 40.06 m | 87.10 → 86.58 m | 159 |

### ParkBack 0.6.4 起步位移回放

[完整实验记录](../results/startup-weight-064/README.md)

| 录制和步长配置 | 组别 | 计入步数 / 补步 | 补步贡献路程 | IMU 首尾差 | GPS 沿途 RMSE |
|---|---|---:|---:|---:|---:|
| 第一条 `6b8f2843`，原录制自动模式 | 仅硬件 | 269 / 0 | 0.00 m | 13.73 m | 15.83 m |
| 同上 | 0.6.3 全量补步 | 282 / 13 | 7.97 m | 6.51 m | 10.29 m |
| 同上 | 0.6.4 | 282 / 13 | 7.97 m | 6.51 m | 10.29 m |
| 第一条，固定 0.6836 m | 仅硬件 | 269 / 0 | 0.00 m | 14.36 m | 13.70 m |
| 同上 | 0.6.3 全量补步 | 282 / 13 | 8.89 m | 6.95 m | 9.90 m |
| 同上 | 0.6.4 | 282 / 13 | 7.15 m | 8.08 m | 10.07 m |
| 第二条 `fa28586b`，原录制固定 0.707 m | 仅硬件 | 327 / 0 | 0.00 m | 13.26 m | 5.35 m |
| 同上 | 0.6.3 全量补步 | 335 / 8 | 5.66 m | 11.63 m | 6.77 m |
| 同上 | 0.6.4 | 335 / 8 | 3.40 m | 12.15 m | 5.77 m |

| 录制 | 计分 GPS / 总 GPS | 仅硬件 GPS RMSE | 0.6.3 GPS RMSE | 0.6.4 GPS RMSE |
|---|---:|---:|---:|---:|
| 去程 `fab6dbb0` | 162 / 164 | 60.87 m | 63.59 m | 63.31 m |
| 返程 `8d9d551c` | 170 / 171 | 21.10 m | 23.67 m | 23.18 m |

### 3D visual return accuracy changes

[完整实验记录](../results/step-heading/README.md)

| Paired archive | Actual live-replay IMU endpoint gap to the saved car node |
|---|---:|
| Recent GPS-off garage pair | 6.02 → 4.86 m |
| Earlier GPS-off return pair | 6.58 → 3.62 m |
| Older GPS development pair, GPS excluded during inference | 88.32 → 87.10 m |

### 转向标签覆盖检查

[完整实验记录](../results/turn-label-audit/README.md)

| GPS 录制 | 合格 GPS 点 | 直行 | 左转 | 右转 |
|---|---:|---:|---:|---:|
| `fa28586b` | 179 | 2 | 6 | 0 |
| `44e0a48d` (O1) | 217 | 8 | 0 | 0 |
| `fab6dbb0` | 163 | 3 | 1 | 0 |
| `8d9d551c`（同上一组） | 169 | 3 | 0 | 0 |
| `6b8f2843` | 152 | 4 | 2 | 0 |
| `ce155291` (O2) | 175 | 3 | 0 | 4 |
| 合计 | 1,055 | 23 | 9 | 4 |

### 单独留存的软件检查

合成端到端样例见 [summary.json](../results/synthetic/summary.json)。历史验证次数、兼容性检查和传感器缺失条件见 [验证记录](validation.md)。3D 同坐标叠层的运行结果见 [投影图](../results/unified-3d/overlapping-levels.png)。
