# First controlled garage field-test plan (not executed)

提交前用 [Final project sprint plan](#final-project-sprint-plan) 安排从 0.6.4 开始的
四到五天冲刺。本文保留历史协议供追溯。

A user-supplied residential-road curved walk has been inspected; its phone plot
looked roughly correct to the user. It has no measured ground truth and is not
an execution of the controlled garage protocol below. Evidence is preserved in
`results/first-field/`; no accuracy score or new collection is inferred from it.

## Question and baseline

How accurately can the fixed-pose, fixed-step-length Rotation Vector PDR baseline
reconstruct short single-floor garage walks? There is one baseline and no ML
treatment in this first collection. No scored controlled-garage results exist yet. Synthetic
software checks must never be pooled with field measurements.

Freeze this protocol and record deviations before collecting. Controls that
materially affect reconstruction: Android sampling requests in SensorRecorder.kt,
schema version 1, analysis/pdr.py, step source, step length, maximum heading gap
(default 0.5 s) and fallback peak prominence (default 0.8 m/s²). Preserve the
software revision/archive alongside results. Do not change parameters after
looking at test-route errors without reporting that as a separate analysis.
For on-phone preview also record app version, PdrReconstructor.kt/LivePdrTracker.kt defaults and
the displayed step length/source override. Use identical settings if comparing
the mobile preview with Python; the phone UI fixes gap=0.5 s and prominence=0.8.

## Gate before entering the garage

1. Build/install the debug app following README. Run automated tests and the
   synthetic command. Verify its known 20-step, (7,7) endpoint, 14 m path length.
2. On the physical phone, allow Physical activity, start recording and stand
   still for three seconds. Check that accelerometer/gyro/magnetometer/rotation
   counts increase; Step Detector can remain zero while standing. Missing
   Rotation Vector blocks the baseline; do not collect the main trial on that
   device. Missing Step Detector is acceptable only with usable accelerometer.
3. Walk several steps, Stop, wait for Saved and the automatic local trajectory
   preview. Inspect steps, distance, endpoint and warnings in the garage. Try
   changing step length and Rebuild; route scale should change without a new
   recording. Reopen the app and verify the latest session can be rebuilt.
   Also export with the Android file picker, transfer ZIP and reconstruct with
   Python once to validate that optional research/backup path. Inspect metadata
   counts and summary warnings. A mobile preview alone does not verify export.
   In 0.3.0 also verify the plot updates while walking, heading/arrow changes in
   place without adding distance, detected/plotted counts and ages update, and
   Stop remains reachable. Check that the stopped result is labeled separately;
   causal fallback can differ from the saved-recording reconstruction.
   This is a real smoke check, not a scored trial.
4. Separately check permission denial (other IMU streams still log), export
   cancellation/retry, pressing Home or locking while recording (automatic clean
   stop), and relaunch/re-export. The app must report failures clearly. Re-enable
   permission before the main protocol if the hardware supports Step Detector.
5. Charge the phone; ensure storage; choose a safe pedestrian route with an
   observer. Follow garage access rules and avoid moving vehicles. No driving
   while operating the phone.

## Pose and session procedure

- Hold in portrait, approximately horizontal, screen up. Point the **physical
  top edge** in the walking direction. Turn phone and torso together at corners.
  Maintain the same grip; do not swing an arm, pocket the phone, look around by
  rotating it, or walk sideways/backward.
- Record phone model/OS, available sensors, participant pseudonym, garage/floor,
  route ID, trial number, measured segment lengths, and visible nearby metal
  structures. Keep identifying details out of public exports.
- Mark the car/start point. Stand still, Start, wait 3–5 seconds for orientation
  samples and status, then mark Walking and begin. An observer counts actual
  steps. Mark turns/waypoints at known corners when practical; button presses
  are approximate event labels, not precise ground truth.
- At the endpoint mark Stationary, remain still 3 seconds, Stop, wait for Saved,
  Export latest recording ZIP. Name the exported file with route/trial ID. Record
  any interruption, missed annotation, change in grip, sensor warning or pause.
- Inspect the on-phone preview before leaving: expected rough route shape, step
  count, source and warnings. A missing/invalid preview is a logged failure;
  preserve/export the raw ZIP. Do not retune stride to make each scored path fit.
- Transfer and inspect each ZIP before the next trial. Retain failures and
  interrupted trials in the ledger; do not silently drop them or overwrite raw
  files. Stop and investigate if the sensor counts stop advancing.

## Suggested initial route set

These are **planned field routes**, not autonomously executed experiments.

| Route | Suggested geometry | Purpose |
|---|---|---|
| S | Straight, measured 10–15 m | Step count/scale and lateral drift |
| L | Two measured 7–10 m legs, one approximately 90° turn | Turn heading and corner placement |
| R | Measured rectangle, return to marked start | Closure error and accumulating orientation error |

Use one floor, ordinary walking speed, no stairs/ramps/lifts. Plan three repeats
per route on the same phone with the fixed pose (9 intended scored sessions),
but log the actual attempted/completed/failed counts. Do not combine phone
positions, devices, floors or algorithms as hidden treatments. Further questions
such as pocket carrying or gyro fusion comparisons need a separate plan.

## Ground truth and calibration

Use a tape measure or measuring wheel for each straight segment and corner
position in a local 2D frame; do not rely on parking-space dimensions or indoor
GPS. Mark start/corners/end, record segment lengths and nominal turn angles. An
observer logs step count, waypoint order and pauses. If permitted, a separate
observer video can label exact turns and motion transitions; align its start
cue to an annotation and record timing uncertainty (video is not recorded by app).

Optionally measure a separate straight calibration walk before scored routes:
`step_length = measured_distance / manually_counted_steps`. Keep this calibration
record separate. Freeze the value for all scored trials. If not calibrated, use
0.7 m and report that assumption. Never fit step length to a scored route's
endpoint and then present the same route as independent evaluation.

Ground-truth axes can be arbitrary. For route-shape evaluation, translate start
to (0,0) and apply one documented rigid rotation aligning the first measured leg
to its estimated initial direction; no rescaling or per-segment fitting. Report
this alignment. Absolute magnetic-heading accuracy needs an independently known
heading and cannot be inferred from a tape-measured route alone.

## Evaluation and artifacts

Run the frozen CLI once per valid export. Keep raw ZIPs read-only and save:

```text
recordings/<route>_<trial>.zip
recordings/trial_ledger.csv   # attempted/completed/failed, pose, phone, parameters, deviations
recordings/ground_truth.csv  # route/trial, waypoint index, local east/north metres, measured distance/count
results/<route>_<trial>/trajectory.csv, trajectory.png, summary.json
```

Use manual calculation or a later explicitly scoped evaluator; an automated
field-accuracy scoring tool is not implemented here. Report per trial before
aggregating:

- Step count error: detected minus observer count; relative absolute error =
  abs(detected-count)/count for count>0.
- Path-length error: abs(detected_steps × frozen_step_length − measured_length),
  in metres and percentage of measured_length.
- Endpoint error: Euclidean distance between estimated and measured endpoint
  after the documented start/heading alignment.
- Waypoint error: distance at independently matched waypoint/step timestamps;
  report matching uncertainty. Do not infer time-matched RMSE from endpoints only.
- Closed-loop error: distance from estimated final point to origin; also divide
  by measured loop length. A small closure error alone does not prove shape accuracy.
- Turn error: estimated change in stable heading before/after the turn versus
  measured angle; exclude rotating-in-place intervals using independent labels.
- Data completeness: duration, counts/observed rates per sensor, gaps, unreliable
  accuracy codes, missing sensors/permissions, failed reconstructions and reasons.

Report denominator, attempted/completed/excluded trials and exclusions explicitly.
These few repeats are a pilot, not a generalization claim.

## Relative-height return smoke procedure (0.4.0, not yet executed)

This functional check needs no floor heights or floor numbers. It is separate
from the single-floor 2D accuracy protocol above; do not pool their results.
Follow docs/relative_height_and_checks.md for controls and algorithm settings.

1. Verify that pressure is available. At the car, ordinary recording, stand
   still three seconds at a consistent phone height, then walk a short known
   route and Stop at the exit. Retain/export the outbound ZIP.
2. At that same physical exit point, enable return-height comparison, Start and
   stand still three seconds. Blue reference and orange return should start
   near zero. Retrace the route, including the actual stair/ramp/elevator
   segment if present. Height can change while the step count stays unchanged.
3. Inspect rise/descent order and broad height changes, not floor labels.
   Step progress can misalign; elevator segments show an expected range.
   Stop at the same marked car point and preserve/export the return ZIP.
4. Record warnings, pressure gaps, pauses and changes in phone height.
   Verify comparison survives relaunch and follows the original outbound ID.
   No automatic location, arrival or reliable floor-change claim is made.

Matched physical endpoints provide useful constraints without measuring layer
height: compare outward end-minus-start height with the negative return
end-minus-start height. Report their signed sum in metres as a consistency
residual, and keep both curves and elapsed times. This can reveal disagreement
but cannot prove either curve correct. An elevator's zero steps are expected,
not a step detector failure. Any scored vertical accuracy would still need
independent reference measurements; no such score is available here.

The automated checker can inspect each saved ZIP for gaps, count disagreement
and gyro/RV residuals. A known closed route also permits endpoint closure
checks, provided its physical start/end equality is independently established.
Do not assume an arbitrary walk is closed or interpret internal agreement as
true directional/counting accuracy.

## 0.5.0 automatic length and navigation phone gate (not executed)

Before a scored return study, verify a separate known-distance calibration
walk and ordinary car-to-exit recording on the phone. Preserve measured
distance, selected source, app version, coefficient/source ID and raw ZIPs.
Calibration uses the whole recorded walk, at least 10 detected steps and a
3–200 m level path. Use the same flat phone grip; do not fit the scored route.
Fixed 0.7 m remains the default control; auto length is an optional heuristic.

At the saved exit, Find Car must load the original outbound route/scale and
zero the current session independently. Check blue/orange projected routes,
left/right and vertical prompts, disagreement warnings, and pinned Stop.
Verify elevator height changes without walking steps or invented XY motion.
Missing reference height must show 2D only; stale/invalid current inputs must
pause 3D cues. The near-car estimate must still require visual confirmation.
Check reopen/original-reference linking and export of the new metadata.

These are pending functional acceptance steps, not a launched accuracy
experiment. Actual stride, turn guidance, vertical matching, loop ambiguity,
drift and arrival accuracy remain unmeasured. A scored comparison of fixed
versus automatic length would require its own frozen paired protocol and
independent measurements; none was autonomously executed.

## Turn and motion recognition: data needed

Release 0.6.8 implements a supervised step-length comparison using real, outdoor
GPS distance labels. See the [final field evaluation](../results/final-corpus/README.md).
The labeling plan below covers a separate future turn or motion recognition model.

The course's ML requirement remains future work. A suitable target is supervised
left/right/straight turn recognition or walking/stationary classification from
real IMU windows. Collect timestamped event intervals with independent observer
or video labels, label definitions, uncertain boundaries, participant/session/site
IDs, device/pose information, and class coverage including non-turn motion.
Manual button annotations are weak labels and need review.

Train only after sufficient real labeled sessions exist. Split by participant,
session and ideally garage/device; adjacent windows must remain in one split.
Compare against a simple fixed rule baseline using per-class precision/recall/F1,
confusion counts, event timing error and held-out sessions. A correction model
would additionally require measured trajectories/waypoints, not PDR's own output
as ground truth. Synthetic fixtures are excluded from model training/evaluation.

## Known limits

Magnetic interference, variable stride, phone misalignment, missed/false steps,
orientation delay and drift remain unsolved. Relative barometric height and
reverse height monitoring, amplitude step-length estimates and prototype return
prompts are implemented, with pressure/phone-height drift and progress ambiguity.
Floor identification, absolute
position guarantees, map matching, online ML and landmark/VLM support remain
unimplemented. Inspect a plot as an estimate, not a safe navigation instruction.

## Final project sprint plan

冲刺基线锁在已构建的 Android 0.6.4。室外 GPS 作为开发与评分参照。车库去程、重建和
Find Car 只使用手机传感器。以提交日前四到五天为窗口，优先交付一个可独立开关、
可与 0.6.4 同 ZIP 回放对照的航向改进和一组 GPS 关闭的真实车库记录。

### 依据和优先级

| 已观察到的误差 | 本轮动作 | 证据 |
|---|---|---|
| 早期配对去程相对 GPS 的方向差约 −36°，第一个可比较路段已经出现。固定步长让去程净位移接近 GPS，终点差仍约 87 m。 | 优先区分起始朝向偏差和行走时的磁扰，再比较航向算法。 | [0.6.1 配对诊断](../results/paired-fab6dbb0-8d9d551c/README.md) |
| 第二条闭环全长补计增加 5.66 m，0.6.4 加权后为 3.40 m。GPS 路径 RMSE 从 6.77 降到 5.77 m，首尾差从 11.63 变为 12.15 m。 | 冻结 0.6.4 起步策略，第一轮只换航向。另收有时间标记的静止与启动段，以便对准漏步与多计步。 | [0.6.4 四录制回放](../results/startup-weight-064/README.md) |
| 旧关联录制的出口侧 GPS 点相隔约 22 m，中间有约 29 秒未录制。 | 在车库把真实出入口锚点做成去返共同检查点，并记录返程面对方向。 | [0.6.1 配对诊断](../results/paired-fab6dbb0-8d9d551c/README.md) |

### 算法实现顺序

1. **航向第一。** 用旧 ZIP 的原始陀螺仪、Rotation Vector、加速度和磁力计做因果回放。
   保持现有步事件、步长和起步补计。检测有合格静止开头时的陀螺仪偏置，使用实际
   单调时间间隔。用倾角把角速度转到水平参考系，用设备顶部向量的水平投影更新航向，
   保留东、北坐标约定。短时用陀螺仪传递角度，磁场模长和磁航向残差稳定时才缓慢接受
   磁航向的长期校正。首窗持续偏差、手机转动、磁扰、输入中断分别打日志。长时间无
   可靠参照时显示航向置信度低，保留 0.6.4 作为缺流或功能回退选项。首个可信绝对锚
   仍可能带固定偏差，所以单独比较每段首条直线的绝对方向和之后转角的相对误差。
   固定航向偏移只在多条开发直线给出一致的偏差时纳入冻结配置。车库去返可以以
   起步直线为本地前向，单列相对方向分数；有绝对参照的室外分数则用同一绝对坐标。
   ([Ettlinger 等，2024][mag-paper]；
   [x-io Fusion 的磁扰拒绝与偏置实现][fusion])
2. **Android 接入。** 先在 Python 用现有 ZIP 比较原 Rotation Vector 与上述候选；再把
   过关的同一套角度更新接到 `LivePdrTracker.kt` 和 `PdrReconstructor.kt`，检查实时和
   停录逐步一致。若时间允许且设备支持，可在下一 APK 同步记录
   `TYPE_GAME_ROTATION_VECTOR` 作为无磁的相对航向对照，缺流时仍可读取旧 ZIP。
   它的初始方向需要独立锚点，长时间仍会漂移。现有 ZIP 能测试原始陀螺仪方案，
   新传感器的对照要等有相应流的录制。([Android 传感器文档][android-rv])
3. **把返程初始方向锁到同一个物理锚点。** 在同一个出口标记处启动 Find Car，按
   去程最后稳定直线的反向摆正手机。作为独立开关，使用它把返程的第一条稳定航向
   和保存路线对齐，使用带符号角度差，处理 180° 与 0°/360°。只有满足同点、确实
   反向起步且传感器健康才启用。记录启动锚的证据和角度，提示左右转和路径进度沿
   用既有路由。将此开关与航向候选分别评分，避免把出口对齐的效果归给滤波器。
4. **步长第二。** 同一手机、姿势和鞋速下，先用 O1 的合格 GPS 窗口与硬件步数估计
   冻结固定步长。O2 同时回放基线和候选时使用同一固定步长。若快速/慢速的已知
   直线都显示系统偏差，可在开发组上比较固定步长与有限幅度的节奏分档。没有独立
   长度参照时保留固定模型。首尾误差使用原始积分终点与物理终点，统一保留原始
   轨迹。已知闭环只用于评分。

取舍：短期采用小型、可回放的航向更新。Fusion 可做离线对照和读实现。RoNIN 提供真实
运动真值、按人区分的评测和开源代码，适合引用或作后续基准；它的模型、传感器约定、
设备姿态和迁移验证会占用本轮的交付时间。手持手机稳定站立时可用于估计静止陀螺仪
偏置；步行时手机没有脚着地的零速度条件。([RoNIN 论文和数据][ronin]；
[RoNIN 源代码][ronin-code]；[Hostettler 等手持 IMU 研究][handheld])

### 走测清单

**用 0.6.5 首页的四个走测按钮。最小包是两个室外 ZIP 加一对车库 ZIP。** 每个按钮
自动设定 GPS、使用固定步长和硬件计步，然后开始录制。O1 保存后自动尝试校准步长；
成功时后续走测沿用，GPS 或计步数据不足时提示当前保留值。G-return 自动读取最后
一次 G-out 的去程。首页在停录后提供带类别前缀的 ZIP 导出。从 0.6.6 起也可以点
**录制历史**，按日期、时长和类别找到任何已保存的 ZIP，点选即可导出。

净走路约 12–18 分钟，
加等待、标记和导出大约 20–30 分钟。先选唯一、可复站的物理标记，例如地面线交点、
柱号旁地面接缝或固定地砖角。保持屏幕向上、手机顶部朝行进方向，手势尽量一致。
室外等待 **GPS 已就绪**，然后静止约 5 秒，点底部 **开走** 再走。
到达实际结束点后点 **到点**，静止约 5 秒，再点 **停止并保存**，回到首页导出。
站立段尽量让手机保持原朝向。把每条的 ZIP、路线形状和实物标记一起保存。

| ZIP 名称前缀 | 走法 | 这份数据回答什么 |
|---|---|---|
| O1 开发，GPS 开 | 开阔处选有明显直线边的 U 形或矩形路线。每边尽量能连续走 20–30 秒，含至少两个直角。在第一个拐角以及最后结束点标记。可在一个标记处站 3 秒再起步，留出一段可辨认的重新启动。 | GPS/步数估计固定步长，第一条直线检查起始朝向，后续直线和直角检查航向漂移和转角。 |
| O2 留出，GPS 开 | 换一条路线，至少几段朝向不同的直线，约 2–3 分钟，以另一方向或 L 形加闭环走回**同一个地面标记**。按正常步速连续走，记下拐点顺序。整条仅用于最后评分。 | 检查算法离开开发路线后是否同时改善沿途与首尾。若有时间，再在不同路线采一条独立留出，增强证据。 |
| G-out / G-return，GPS 关 | 同层从停车点 A 到出口 B，经过明显拐角 C，约 1–2 分钟。到 B 点停录并导出去程。在完全相同的 B 点面对来路启动 **Find Car**，静止约 5 秒，再按 B→C→A 走，回到同一地面标记。导出返程，也保留 **Export linked outbound ZIP** 对应的去程。 | 真实检查返程坐标衔接、路口左右转、是否在真正回到 A 前误报到车。 |

优先点 **路标**：在已经停稳的检查点按一下，备注它是第几个标记和对应实体
位置。车库 C 可用这个方式标。若一路都想自然走，可用同伴视频标出经过 C 和转向的
时刻，并用一次明显的拍手或开场口述对齐，记下与 ZIP 的开走时间。无需手量直线或手
数步数。若已有可靠尺寸的场地标线，可备注已知尺度和出处；车位号只作为地标。
可补一张手画示意图，画 A/B/C、方向、拐角顺序就够。手机定位弱到无法当参考时仍保留
IMU，标注哪段弱。此包以同层为主。若要补高度，在 GPS 关闭时另做已知上、下坡回同点
的方向和顺序检查，沿用相对气压变化，不要求层高。

```text
ZIP 文件名：
路线编号：O1 / O2 / G-out / G-return
同一个起终点吗：是 / 否
开始和结束实物标记：
按键或经过顺序：第 1 个 C，左转；第 2 个 B，右转……
B 点返程开录时面对哪边（仅车库）：
特殊情况：停过、挪过起点、转过手机、GPS 变弱
```

### 评分、时间和发布

- **评分固定。** 同一录制运行 0.6.4 与候选，用同一单调时间轴、步时刻、步长、标注
  和 GPS 评分点。沿用 8 m 的 GPS 水平精度门槛、模拟点和跳点筛选，记录通过与计分
  数量。用 **Mark walking** 前最后至少 3 个通过门槛的 GPS 坐标的中位数做唯一平移锚。
  起始点仍跳动时标注参考不足。偶发失去定位的区段单列。
  评分轨迹不允许靠整条 GPS 路径拟合旋转、尺度或终点。报告逐条 GPS 水平 RMSE、
  10–20 秒相对位移误差、标记直线的方向误差、L/R 转角与事件时差、真正闭环的
  首尾距离。只有检查点几何独立已知时，报告车库沿途米级误差。仅有地标时，报告顺序、
  左右转、伪到达、已知终点偏差和走完时间。较少的验证路线用逐条结果呈现。
- **采用门槛。** 室外留出路线上以较低的沿途误差为主，工程目标为 RMSE 降低至少
  10%。或在 RMSE 相当的情况下，可靠直线路段中位方向误差降低至少 5°。首尾差不能
  明显退化，以大于 2 m 作为本次短路线的复核线。车库实测须通过共同出口锚点、已知
  路口方向和无提前到达三项。只有两种模式的缺流回退、左/右、跨 0°、0.6.4 旧 ZIP
  兼容以及 GPS 关闭的真机链路都过关，候选才成为演示默认。若仅一条闭环首尾指标好看、
  沿途退化，演示使用表现更稳的版本并保存对照。
- **ML 的交付线。** 课程需要真实 ML。优先做有实测标签的 `直走/左转/右转` 小型
  逻辑回归，作为抑制转弯期间磁航向校正的辅助输入。额外约 6–8 分钟可用三段短路线
  录像标转向区间，一段留出，覆盖左、右和直走。每类以训练至少 8 个、留出至少 4 个
  独立运动事件为最小工程检查，记录每类实际数量。保留按钮的原始弱标签，优先用视频或
  观察人复核边界。使用同一手机的加速度和陀螺仪特征，按完整线路分组，禁止同一次
  转弯或相邻窗口跨训练和评测。对照固定垂直角速度规则，报告每类计数、混淆矩阵、
  macro-F1 和事件时间误差。若各类在训练/留出覆盖不足或模型无法可靠复现，演示用
  规则门限，课程报告只声明实际做到的模型和评估程度。此交付线以独立分类指标评分，
  路径指标的贡献须另外用同一留出轨迹切换模型做对照。([同类直走/转向方法][handheld-pdr])

| 日程 | 开发和验收 | 现场任务 |
|---|---|---|
| 今天 | 冻结 0.6.4 基线，记录回放脚本、输入 UUID 和参数。用旧 ZIP 写航向回放，先核实磁航向偏离和采样间隙。 | 用现有 APK 收 O1；能同趟出门时收 O2 和 G，对 O2/G 打上留出标记。 |
| 明天 | 在开发记录上完成航向 A/B，挑战首窗偏差、直线与角度跃变。锁定候选和评分口径。并行整理 ML 标签，确认至少一条整路可留出。 | 缺哪种参照补哪一种；若 ML 样本不足，补有明确标签的短转弯段。 |
| 第 3 天 | 在留出 O2 与 G 上评一次，记录失败组。通过才接成 APK 的实时/停录路径；验证左/右、缺流、时间戳、导出及 GPS 关闭。 | 在车库同一 B 点走一次候选 APK 的 smoke test，保留两个 ZIP 和结果。 |
| 第 4 天 | 锁提交版，签名及 Gradle 测试，导出路线叠图、每条误差表、报告和演示备用录屏。 | 用最终设置走一遍短演示路线。 |
| 第 5 天（如有） | 只修会影响交付或演示的回归，保留前一 APK。 | 核对演示流程和最终留出结果。 |

### 冲刺计划当前状态

- **当前返程界面。** 按最新要求以 3D 保存路线和实时轨迹为交互，历史可以重播。早期
  的转向提示、分类和对应验收保留为开发记录；它们从当前找车界面和验收流程中移除。
  [当前操作](visual_route.md)
- **0.6.4 冻结基线。** 已从验签的 0.6.4 和 0.6.9 APK 提取并重放重建类。12 份
  实录的 2,717 个坐标、时间戳和步长无损对照一致，并与现有 JVM 基线相同。用
  旧 APK 实际输出重新评分 O1/O2 得到相同结果。O2 的 8 个 20 秒区段位移向量
  RMSE 为 3.21 → 3.16 m，沿途位置评分仍以旧航向较低。 [基线审核](../results/apk-baseline-064/README.md)
- **无磁航向记录。** 0.6.9 的四个走测预设自动尝试记录 Game Rotation Vector。
  现有实录没有这一流；下次导出的 ZIP 可在同一时钟上比较磁参考和相对航向。
  正常导航继续使用 Rotation Vector。 [操作与离线命令](heading_capture.md)
- **GPS 高度标定。** 六条带 GPS 的实录共有 1,041 个通过精度与时间重叠筛选的高度点，
  但各条气压变化跨度均低于原标定门槛，未发布新倍率。两对无 GPS 去返的相对气压
  高度闭合差是 +0.22 m 和 −0.79 m。 [高度审核](../results/height-reference-audit/README.md)
- **初始出口航向。** 三对录制已完成独立对照。最近的无 GPS 车库样本中，固定
  初始偏角让 94 个等行程点的轨迹分离 RMSE 从 4.09 m 升到 11.44 m，终点差从
  6.02 m 升到 13.17 m。候选留在离线回放。 [对齐实验](../results/exit-alignment/README.md)
- **返程导航跨版本回放。** 0.6.4 和 0.6.9 APK 的导航器在三组成对实录上使用相同的
  1,388 帧位置、朝向、高度和参考路线。0.6.9 三组均出现了进度恢复，两版均无到车提示；有
  实际到点标记的只有最近的无 GPS 车库去返。 [完整回放结果](../results/apk-navigation/README.md)
- **转向分类。** 已筛全部 12 份 ZIP。六份有 GPS，候选直走/左转/右转共
  23/9/4 个。五组路线没有可满足原最低样本要求的独立拆分。
  再采时可用三段短路线，两条用于开发、一条留出，每条安排 4 次左转、4 次右转和
  4 段连续直走。独立标注入口和逻辑回归/竖直角速度规则对照已实现。现有确认标签为零，
  对照还待现场输入。 [覆盖检查](../results/turn-label-audit/README.md) · [标注与评测命令](turn_evaluation.md)
- **最终真机。** 0.6.8 的构建、签名和本地回放已验证。还需在 GPS 关闭下用同一出口
  标记实走至少一组去返，逐个核对已知左右转、到车前有无提示，以及开始下一条录制后
  是否仍可从历史导出上一条。备用材料已有现场实测图，真机录屏仍待采集。
  [验证记录](validation.md)
- **真机提示记录。** 0.6.10 的 G-return 会将屏幕提示变更写入导出，能对照 **到点**
  和左右转标记检查真实界面的时序。实走和独立观察仍待完成。 [真机验收与分析命令](live_return_check.md)
- **备用演示。** 实测车库去返已生成约 30 秒的无 GPS 回放视频，显示同轨迹上的
  新旧剩余路程估计、最终位置差和到车提示次数。
  [演示视频](../output/ParkBack_Garage_Replay.mp4)

[mag-paper]: https://repositum.tuwien.at/handle/20.500.12708/194971
[fusion]: https://github.com/xioTechnologies/Fusion
[android-rv]: https://developer.android.com/develop/sensors-and-location/sensors/sensors_position
[ronin]: https://ronin.cs.sfu.ca/
[ronin-code]: https://github.com/Sachini/ronin
[handheld]: https://research.aalto.fi/en/publications/imu-and-magnetometer-modeling-for-smartphone-based-pdr/
[handheld-pdr]: https://doi.org/10.1017/S0373463321000631
