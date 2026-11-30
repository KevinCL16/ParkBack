package edu.utdallas.parkback

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ComponentName
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.util.Date
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

class MainActivity : Activity(), SensorRecorder.Listener {
    private enum class State { IDLE, PREPARING, STARTING, RECORDING, STOPPING, EXPORTING, RECONSTRUCTING }
    private var state = State.IDLE
    private var ready = false
    private var visible = false
    private var permissionPending = false
    private var historyLoading = false
    private var startNs = 0L
    private var lastZip: File? = null
    private var exportSource: File? = null
    private var fieldTest: FieldTestPreset? = null
    private var savedFieldTest: FieldTestPreset? = null
    private var activeFieldStepLength: Double? = null
    private var markedWalking = false
    private var advancedOpen = false
    private lateinit var fieldMenu: LinearLayout
    private lateinit var fieldGuide: TextView
    private lateinit var fieldStatus: TextView
    private lateinit var advancedToggle: Button
    private lateinit var captureMarks: LinearLayout
    private lateinit var advancedMarks: LinearLayout
    private lateinit var heightTitle: TextView
    private val presetButtons = mutableListOf<Button>()
    private lateinit var findCar: Button
    private var recordingService: RecordingService? = null
    private var bound = false
    private var notificationAsked = false
    private lateinit var gpsTest: CheckBox
    private lateinit var gpsStatus: TextView
    private var liveGpsStatus: String? = null
    private lateinit var gpsCalibrateButton: Button
    private lateinit var gpsCalibrationStatus: TextView
    private val recordingConnection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName, binder: IBinder) {
            val service = (binder as RecordingService.LocalBinder).service
            recordingService = service
            service.attach(this@MainActivity)
        }
        override fun onServiceDisconnected(name: ComponentName) {
            recordingService = null
            ready = false
            onError("Recording connection lost. Reopen ParkBack and check the last saved session.")
        }
    }
    private lateinit var duration: TextView
    private lateinit var message: TextView
    private lateinit var sensorStatus: TextView
    private lateinit var start: Button
    private lateinit var stop: Button
    private lateinit var export: Button
    private lateinit var history: Button
    private lateinit var exportOutbound: Button
    private lateinit var previewButton: Button
    private lateinit var learnedPreviewButton: Button
    private lateinit var stepLength: EditText
    private lateinit var headingOffset: EditText
    private lateinit var heightScale: EditText
    private lateinit var forceAccel: CheckBox
    private lateinit var autoLength: CheckBox
    private lateinit var calibrationDistance: EditText
    private lateinit var calibrateButton: Button
    private lateinit var lengthStatus: TextView
    private lateinit var navigationView: Navigation3DView
    private lateinit var navigationStatus: TextView
    private lateinit var replayButton: Button
    private var garageTracking: GarageReturnTracking? = null
    private var navigator: ReturnNavigator? = null
    private var coefficient = 0.4
    private var calibrationSessionId: String? = null
    private lateinit var returnMode: CheckBox
    private lateinit var heightView: HeightProfileView
    private lateinit var heightStatus: TextView
    private var heightReference: ReturnHeightReference? = null
    private var preparationToken = 0
    private lateinit var previewStatus: TextView
    private lateinit var trajectoryView: TrajectoryView
    private lateinit var previewSection: LinearLayout
    private lateinit var previewOptions: LinearLayout
    private lateinit var previewTitle: TextView
    private lateinit var scroll: ScrollView
    private val annotations = mutableListOf<Button>()
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        fieldTest = FieldTestPreset.fromCode(savedInstanceState?.getString("field_test"))
        activeFieldStepLength = savedInstanceState?.getString("field_active_length")?.toDoubleOrNull()
        markedWalking = savedInstanceState?.getBoolean("marked_walking") ?: false
        advancedOpen = savedInstanceState?.getBoolean("advanced_open") ?: false
        exportSource = savedInstanceState?.getString("export_file")?.let(::privateRecordingZip)
        if (exportSource != null) state = State.EXPORTING
        val preferences = getSharedPreferences("step_length", MODE_PRIVATE)
        coefficient = preferences.getString("coefficient", null)?.toDoubleOrNull()?.takeIf { it in 0.1..1.2 } ?: 0.4
        calibrationSessionId = preferences.getString("session_id", null)
        val content = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val root = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val padding = (16 * resources.displayMetrics.density).toInt()
        content.setPadding(padding, padding, padding, padding)
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= 30) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            insets
        }
        fun text(value: String, size: Float = 16f, parent: LinearLayout = content) = TextView(this).apply {
            text = value; textSize = size; setPadding(0, padding / 2, 0, padding / 2)
            parent.addView(this)
        }
        fun button(value: String, parent: LinearLayout = content, click: () -> Unit) = Button(this).apply {
            text = value; isAllCaps = false; setOnClickListener { click() }; parent.addView(this)
        }
        text("ParkBack", 32f).apply { setTextColor(android.graphics.Color.rgb(19, 74, 65)) }
        fieldMenu = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; content.addView(this) }
        fieldGuide = text("", 16f, fieldMenu)
        val recordParking = button("记录停车路线", fieldMenu) { startFieldTest(FieldTestPreset.GARAGE_OUTBOUND) }
        presetButtons += recordParking
        findCar = button("找车", fieldMenu) { startFieldTest(FieldTestPreset.GARAGE_RETURN) }
        presetButtons += findCar
        for (action in listOf(recordParking, findCar)) {
            action.minHeight = (54 * resources.displayMetrics.density).toInt()
            action.textSize = 18f
            action.setTextColor(android.graphics.Color.WHITE)
            action.backgroundTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(-android.R.attr.state_enabled), intArrayOf()),
                intArrayOf(android.graphics.Color.rgb(111, 125, 120), android.graphics.Color.rgb(21, 76, 68)))
        }
        message = text("正在检查传感器和录制…", 15f)
        export = button("导出本次 ZIP") { lastZip?.let { selectExportFile(it, savedFieldTest) } }
        history = button("路线历史") { showRecordingHistory() }
        advancedToggle = button("高级设置") {
            advancedOpen = !advancedOpen
            updateButtons()
        }
        previewOptions = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; content.addView(this) }
        for (preset in listOf(FieldTestPreset.OUTDOOR_CALIBRATION, FieldTestPreset.OUTDOOR_VALIDATION)) {
            presetButtons += button(preset.title, previewOptions) { startFieldTest(preset) }
        }
        start = button("按手动设置录制", previewOptions) {
            fieldTest = null
            activeFieldStepLength = null
            requestStart()
        }
        gpsTest = CheckBox(this).apply {
            text = "GPS test recording (includes precise location in exported ZIP)"
            isChecked = savedInstanceState?.getBoolean("gps_test") ?: false
            previewOptions.addView(this)
        }
        gpsCalibrateButton = Button(this).apply {
            text = "Calibrate step length from latest GPS walk"
            setOnClickListener { calibrateGpsStepLength() }
            previewOptions.addView(this)
        }
        gpsCalibrationStatus = TextView(this).apply {
            text = "After an outdoor GPS test, ParkBack uses GPS distance and Step Detector counts."
            previewOptions.addView(this)
        }
        previewOptions.addView(TextView(this).apply { text = "Step length (metres per step)" })
        stepLength = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            setSingleLine(true)
            setText(savedInstanceState?.getString("step_length") ?: preferences.getString("fixed_step_length", "0.7"))
            contentDescription = "Step length in metres per step"
            previewOptions.addView(this)
        }
        fun calibrationInput(label: String, key: String, default: String, signed: Boolean): EditText {
            previewOptions.addView(TextView(this).apply { text = label })
            return EditText(this).apply {
                inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
                    (if (signed) InputType.TYPE_NUMBER_FLAG_SIGNED else 0)
                setSingleLine(true)
                contentDescription = label
                setText(savedInstanceState?.getString(key) ?: preferences.getString(key, default))
                previewOptions.addView(this)
            }
        }
        headingOffset = calibrationInput("Heading correction (degrees clockwise)", "heading_offset_deg", "0", true)
        heightScale = calibrationInput("Barometric height multiplier", "height_scale", "1", false)
        forceAccel = CheckBox(this).apply {
            text = "Use accelerometer steps (override auto selection)"
            isChecked = savedInstanceState?.getBoolean("force_accel") ?: false
            previewOptions.addView(this)
        }
        autoLength = CheckBox(this).apply {
            text = "Estimate step length automatically (IMU heuristic)"
            isChecked = savedInstanceState?.getBoolean("auto_length") ?: preferences.getBoolean("automatic", false)
            setOnCheckedChangeListener { _, checked -> preferences.edit().putBoolean("automatic", checked).apply() }
            previewOptions.addView(this)
        }
        lengthStatus = TextView(this).apply {
            text = if (calibrationSessionId == null) "Auto scale is UNCALIBRATED. Manual value is the fallback. One step, not a two-step gait stride."
                else "Auto scale uses your saved distance calibration. Same phone pose required."
            previewOptions.addView(this)
        }
        calibrationDistance = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            hint = "Measured level calibration walk (metres)"
            setSingleLine(true); previewOptions.addView(this)
        }
        calibrateButton = Button(this).apply {
            text = "Calibrate auto scale from latest walk"
            setOnClickListener { calibrateStepLength() }; previewOptions.addView(this)
        }
        returnMode = CheckBox(this).apply {
            text = "Find car: reverse saved 3D route"
            isChecked = savedInstanceState?.getBoolean("return_height") ?: false
            setOnCheckedChangeListener { _, checked -> start.text = if (checked) "Start Find Car" else "Start Recording" }
            previewOptions.addView(this)
        }
        previewButton = Button(this).apply {
            text = "Rebuild latest path with current settings"
            setOnClickListener { rebuildPreview(useCurrentSettings = true) }
            previewOptions.addView(this)
        }
        learnedPreviewButton = button("ML 步长对照", previewOptions) { rebuildPreview(useLearnedModel = true) }
        exportOutbound = button("导出关联去程 ZIP", previewOptions) { exportLinkedOutbound() }
        previewSection = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; content.addView(this) }
        previewTitle = text("轨迹", 20f, previewSection)
        navigationStatus = TextView(this).apply {
            text = "Find car starts at the saved outbound endpoint. Keep the phone top edge forward. No floor height is needed."
            textSize = 15f; previewSection.addView(this)
        }
        navigationView = Navigation3DView(this).apply {
            val chartHeight = (resources.configuration.screenHeightDp * .52f).toInt().coerceIn(290, 420)
            previewSection.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                (chartHeight * resources.displayMetrics.density).toInt()))
        }
        replayButton = button("重播 3D 路线", previewSection) { navigationView.play() }
        trajectoryView = TrajectoryView(this).apply {
            previewSection.addView(this, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, (300 * resources.displayMetrics.density).toInt()))
        }
        previewStatus = TextView(this).apply {
            text = "Start recording to see live steps, heading and path. Stop rebuilds the complete saved recording."
            setPadding(0, padding / 2, 0, padding / 2)
            previewSection.addView(this)
        }
        heightTitle = text("相对高度", 18f, previewSection)
        heightView = HeightProfileView(this).apply {
            previewSection.addView(this, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
                (230 * resources.displayMetrics.density).toInt()))
        }
        heightStatus = TextView(this).apply {
            text = "Height needs a barometer. Orange is this recording; blue is the reversed outbound reference."
            previewSection.addView(this)
        }
        advancedMarks = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; content.addView(this) }
        sensorStatus = text("Sensor status loading…", 14f, advancedMarks)
        scroll = ScrollView(this).apply { addView(content) }
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        val pinned = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(padding, 0, padding, padding / 2)
            root.addView(this)
        }
        fieldStatus = text("", 15f, pinned)
        gpsStatus = TextView(this).apply {
            textSize = 16f
            pinned.addView(this)
        }
        duration = text("00:00", 15f, pinned)
        captureMarks = LinearLayout(this).apply { pinned.addView(this) }
        for ((title, label) in listOf("开走" to "walking", "路标" to "waypoint", "到点" to "stationary")) {
            annotations += Button(this).apply {
                text = title
                isAllCaps = false
                setOnClickListener { markFieldEvent(title, label) }
                captureMarks.addView(this, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            }
        }
        stop = button("停止并保存", pinned) { stopRecording("manual_stop") }
        gpsTest.setOnCheckedChangeListener { _, _ -> updateGpsStatus() }
        setContentView(root)
        updateButtons()
        bound = bindService(Intent(this, RecordingService::class.java), recordingConnection, BIND_AUTO_CREATE)
        if (!bound) onError("Could not connect to the recording service.")
    }

    private val fieldPreferences get() = getSharedPreferences(FieldTestPreset.PREFERENCES, MODE_PRIVATE)

    private fun startFieldTest(preset: FieldTestPreset) {
        if (!ready || state != State.IDLE || permissionPending) return
        if (preset.gps && getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) == null) {
            message.text = "室外步长标定需要硬件计步器。停车路线仍可用加速度估步。"
            return
        }
        if (preset.isReturn && garageOutbound() == null) {
            message.text = "请先从车旁记录一条到出口的路线。"
            return
        }
        fieldTest = preset
        activeFieldStepLength = if (preset.isReturn) null else savedFieldStepLength()
        advancedOpen = false
        message.text = preset.guidance
        updateButtons()
        requestStart()
    }

    private fun gpsRequested() = fieldTest?.gps ?: gpsTest.isChecked
    private fun returnRequested() = fieldTest?.isReturn ?: returnMode.isChecked

    private fun savedFieldStepLength(): Double {
        val manual = getSharedPreferences("step_length", MODE_PRIVATE).getString("fixed_step_length", null)
        return (fieldPreferences.getString("fixed_step_length", null) ?: manual)
            ?.toDoubleOrNull()?.takeIf { it in 0.35..1.4 } ?: 0.7
    }

    private fun garageOutbound(): File? {
        val fileName = fieldPreferences.getString(FieldTestPreset.OUTBOUND_FILE, null) ?: return null
        return privateRecordingZip(fileName)
    }

    private fun privateRecordingZip(fileName: String): File? {
        val id = fileName.removeSuffix(".zip")
        if (runCatching { UUID.fromString(id).toString() }.getOrNull() != id) return null
        return File(File(filesDir, "recordings"), "$id.zip").takeIf { it.isFile }
    }

    private fun markFieldEvent(title: String, label: String) {
        if (state != State.RECORDING) return
        recordingService?.annotate(label, SystemClock.elapsedRealtimeNanos())
        if (label == "walking") markedWalking = true
        if (fieldTest != null) {
            updateFieldStatus(if (label == "stationary") "到点已记，静止 5 秒后点停止" else "已记「$title」")
            updateGpsStatus()
        } else {
            message.text = "已记「$title」。"
        }
    }

    private fun requestStart() {
        if (!ready || state != State.IDLE || permissionPending) return
        if (fieldTest == null && !returnRequested() && (configuredStepLength() == null || configuredCalibration() == null)) return
        if (gpsRequested()) {
            if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                permissionPending = true
                updateButtons()
                requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
                    GPS_PERMISSION_REQUEST)
                return
            }
            if (!getSystemService(LocationManager::class.java).isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                message.text = "请打开 Android 定位，然后再点一次室外测试。"
                updateGpsStatus()
                return
            }
            if (Build.VERSION.SDK_INT >= 33 && !notificationAsked &&
                checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                notificationAsked = true
                permissionPending = true
                updateButtons()
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_PERMISSION_REQUEST)
                return
            }
        }
        if (getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) != null &&
            Build.VERSION.SDK_INT >= 29 &&
            checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
            permissionPending = true
            message.text = "请允许「身体活动」权限，让手机计步。"
            updateButtons()
            requestPermissions(arrayOf(Manifest.permission.ACTIVITY_RECOGNITION), PERMISSION_REQUEST)
        } else beginRecording()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == PERMISSION_REQUEST) {
            permissionPending = false
            if (fieldTest?.gps == true &&
                checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED) {
                message.text = "此功能使用手机硬件计步。请允许「身体活动」权限后再点一次。"
                updateButtons()
            } else if (visible && ready && state == State.IDLE) beginRecording() else updateButtons()
        } else if (requestCode == GPS_PERMISSION_REQUEST || requestCode == NOTIFICATION_PERMISSION_REQUEST) {
            permissionPending = false
            updateButtons()
            if (requestCode == GPS_PERMISSION_REQUEST &&
                checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
                message.text = "室外测试需要「精确位置」权限。请允许后再点一次。"
            } else if (visible && ready && state == State.IDLE) requestStart()
        }
    }

    private fun beginRecording() {
        val preset = fieldTest
        val force = preset == null && forceAccel.isChecked
        if (!returnRequested()) {
            val length = if (preset == null) configuredStepLength() ?: return else savedFieldStepLength()
            val calibration = if (preset == null) configuredCalibration() ?: return else ImuCalibration()
            heightReference = null; navigator = null; navigationView.reset(null)
            garageTracking = null
            if (preset == null) getSharedPreferences("step_length", MODE_PRIVATE).edit()
                .putString("fixed_step_length", length.toString())
                .putString("heading_offset_deg", calibration.headingOffsetDeg.toString())
                .putString("height_scale", calibration.heightScale.toString()).apply()
            launchRecording(length, force, if (preset == null) configuredLengthMode() else StepLengthConfig(), calibration)
            return
        }
        val source = (if (preset != null) garageOutbound() else lastZip)
        if (source == null) {
            message.text = "请先录制并保存去程。"
            return
        }
        state = State.PREPARING
        val token = ++preparationToken
        message.text = "正在载入已保存的车库去程…"
        updateButtons()
        io.execute {
            try {
                if (preset != null) require(RecordingReader.fieldTest(source) == FieldTestPreset.GARAGE_OUTBOUND) {
                    "请先从车旁记录一条到出口的路线"
                }
                val recording = readOutboundRecording(source)
                val tracking = if (preset == FieldTestPreset.GARAGE_RETURN) GarageReturnTracking.from(recording) else null
                val route = tracking?.route ?: ReturnRoute3D.from(recording)
                val reference = runCatching { heightReferenceFor(recording) }.getOrNull()
                ui {
                    if (token != preparationToken || !visible) return@ui
                    heightReference = reference
                    navigator = ReturnNavigator(route)
                    navigationView.reset(route)
                    garageTracking = tracking
                    navigationStatus.text = "在出口标记处面对来路，静止 5 秒。蓝线是原路线，橙线是你现在走的路线。"
                    val recordedForce = recording.recordedStepSource?.startsWith("accelerometer") ?: force
                    launchRecording(recording.recordedStepLengthM, recordedForce,
                        recording.recordedLengthConfig, recording.calibration)
                }
            } catch (error: Exception) {
                ui {
                    if (token != preparationToken) return@ui
                    state = State.IDLE
                    message.text = "无法开始返程。${error.message}"
                    updateButtons()
                }
            }
        }
    }

    private fun launchRecording(length: Double, force: Boolean, lengthConfig: StepLengthConfig,
                                calibration: ImuCalibration) {
        val service = recordingService ?: return onError("Recording service unavailable.")
        state = State.STARTING
        liveGpsStatus = null
        activeFieldStepLength = length
        markedWalking = false
        duration.text = "00:00"
        message.text = "正在开始录制…"
        trajectoryView.result = null
        trajectoryView.liveHeadingDeg = null
        trajectoryView.isLive = true
        trajectoryView.isReturn = navigator != null
        previewTitle.text = "实时轨迹"
        previewStatus.text = "Waiting for Rotation Vector and steps…"
        heightView.setData(null, emptyList(), heightReference)
        heightStatus.text = "Stand still for 3 seconds to set this recording's relative height zero."
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateButtons()
        service.begin(length, force, lengthConfig, gpsRequested(), navigator, heightReference, calibration, fieldTest,
            garageTracking?.relativeRoute)
    }

    private fun stopRecording(reason: String) {
        if (state != State.STARTING && state != State.RECORDING) return
        state = State.STOPPING
        message.text = "正在保存 ZIP…"
        main.removeCallbacks(timer)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateButtons()
        recordingService?.stop(reason)
    }

    private val timer = object : Runnable {
        override fun run() {
            if (state != State.RECORDING) return
            val seconds = (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000_000
            duration.text = String.format(Locale.US, "录制 %02d:%02d", seconds / 60, seconds % 60)
            main.postDelayed(this, 250)
        }
    }

    private fun updateButtons() {
        val capture = state in listOf(State.PREPARING, State.STARTING, State.RECORDING, State.STOPPING)
        val showRoute3D = if (capture) navigator != null else navigationView.hasRoute
        start.text = if (returnMode.isChecked) "按手动设置开始找车" else "按手动设置录制"
        start.isEnabled = ready && state == State.IDLE && !permissionPending && !historyLoading
        stop.isEnabled = state == State.RECORDING || state == State.STARTING
        stop.visibility = if (capture && state != State.PREPARING) View.VISIBLE else View.GONE
        stop.text = when {
            state == State.STOPPING -> "正在保存…"
            fieldTest == FieldTestPreset.GARAGE_OUTBOUND -> "到出口了，保存路线"
            fieldTest == FieldTestPreset.GARAGE_RETURN -> "结束找车并保存"
            else -> "停止并保存"
        }
        export.isEnabled = state == State.IDLE && lastZip != null && !permissionPending && !historyLoading
        export.visibility = if (export.isEnabled && advancedOpen) View.VISIBLE else View.GONE
        export.text = savedFieldTest?.let { "导出 ${it.code} ZIP" } ?: "导出本次 ZIP"
        history.visibility = if (!capture) View.VISIBLE else View.GONE
        history.isEnabled = state == State.IDLE && !permissionPending && !historyLoading
        history.text = if (historyLoading) "正在读取路线历史…" else "路线历史"
        exportOutbound.isEnabled = export.isEnabled
        previewButton.isEnabled = export.isEnabled
        learnedPreviewButton.isEnabled = export.isEnabled
        stepLength.isEnabled = state == State.IDLE && !permissionPending
        headingOffset.isEnabled = stepLength.isEnabled
        heightScale.isEnabled = stepLength.isEnabled
        forceAccel.isEnabled = stepLength.isEnabled
        gpsTest.isEnabled = stepLength.isEnabled
        autoLength.isEnabled = stepLength.isEnabled
        calibrationDistance.isEnabled = stepLength.isEnabled
        calibrateButton.isEnabled = export.isEnabled
        gpsCalibrateButton.isEnabled = export.isEnabled
        returnMode.isEnabled = stepLength.isEnabled && lastZip != null
        fieldMenu.visibility = if (capture) View.GONE else View.VISIBLE
        presetButtons.forEach { it.isEnabled = start.isEnabled }
        val hasParkingRoute = fieldPreferences.contains(FieldTestPreset.OUTBOUND_FILE)
        findCar.isEnabled = start.isEnabled && hasParkingRoute
        fieldGuide.text = if (hasParkingRoute) "已保存停车路线。回到同一出口，点「找车」。"
            else "在车旁点「记录停车路线」，走到出口后保存。"
        advancedToggle.text = if (advancedOpen) "收起高级设置" else "高级设置"
        advancedToggle.visibility = if (!capture) View.VISIBLE else View.GONE
        previewOptions.visibility = if (advancedOpen && !capture) View.VISIBLE else View.GONE
        advancedMarks.visibility = if (advancedOpen) View.VISIBLE else View.GONE
        previewSection.visibility = if (capture || lastZip != null) View.VISIBLE else View.GONE
        previewTitle.visibility = if (showRoute3D) View.GONE else View.VISIBLE
        navigationStatus.visibility = if (showRoute3D) View.VISIBLE else View.GONE
        navigationView.visibility = navigationStatus.visibility
        replayButton.visibility = if (!capture && state == State.IDLE && showRoute3D && navigationView.canReplay) View.VISIBLE else View.GONE
        trajectoryView.visibility = if (showRoute3D) View.GONE else View.VISIBLE
        previewStatus.visibility = if (advancedOpen) View.VISIBLE else View.GONE
        heightTitle.visibility = if (advancedOpen && !showRoute3D) View.VISIBLE else View.GONE
        heightView.visibility = heightTitle.visibility
        heightStatus.visibility = heightTitle.visibility
        duration.visibility = if (state == State.RECORDING) View.VISIBLE else View.GONE
        captureMarks.visibility = if (state == State.RECORDING && fieldTest?.usesGarageHeading != true) View.VISIBLE else View.GONE
        annotations.forEach { it.visibility = captureMarks.visibility }
        updateFieldStatus()
        updateGpsStatus()
    }

    private fun updateFieldStatus(event: String? = null) {
        val preset = fieldTest
        fieldStatus.visibility = if (preset != null && (permissionPending ||
                state in listOf(State.PREPARING, State.STARTING, State.RECORDING, State.STOPPING))) View.VISIBLE else View.GONE
        if (preset == null) return
        if (preset.usesGarageHeading) {
            fieldStatus.visibility = View.GONE
            return
        }
        val phase = event ?: when {
            permissionPending -> "设置已选好 · 等待权限"
            state == State.STOPPING -> "正在保存"
            state == State.RECORDING -> "录制中"
            else -> "设置已就绪"
        }
        val length = activeFieldStepLength?.let { String.format(Locale.US, " · %.3f 米/步", it) }.orEmpty()
        val starting = if (state == State.RECORDING && !preset.gps && !markedWalking && event == null)
            "\n手机放平、顶部朝前，静止 5 秒后点「开走」。" else ""
        fieldStatus.text = "${preset.title} · $phase · GPS ${if (preset.gps) "开" else "关"}$length$starting"
    }

    private fun updateGpsStatus() {
        val capturing = state in listOf(State.STARTING, State.RECORDING, State.STOPPING)
        gpsStatus.visibility = if (gpsRequested() && capturing) View.VISIBLE else View.GONE
        if (gpsStatus.visibility == View.GONE) return
        gpsStatus.text = when {
            state == State.STOPPING -> "GPS 录制结束"
            liveGpsStatus?.startsWith("GPS ready") == true ->
                liveGpsStatus!!.replace("GPS ready", "GPS 已就绪") +
                    if (markedWalking) "" else "\n手机放平，静止 5 秒后点「开走」。"
            liveGpsStatus?.startsWith("GPS weak") == true -> "GPS 信号弱，请等到定位就绪。"
            liveGpsStatus?.startsWith("GPS signal lost") == true -> "GPS 信号丢失，正在重新定位…"
            liveGpsStatus?.startsWith("GPS off") == true -> "GPS 已关闭，请检查 Android 定位和精确位置权限。"
            liveGpsStatus?.startsWith("GPS simulated") == true -> "GPS 模拟定位，无法用于校准。"
            liveGpsStatus?.startsWith("GPS provider") == true -> "GPS 不可用，请检查 Android 定位。"
            else -> "等待 GPS 定位，先站在原地…"
        }
    }

    private fun ui(action: () -> Unit) { runOnUiThread { if (!isDestroyed) action() } }

    override fun onReady(previousZip: File?) = ui {
        ready = true
        lastZip = previousZip
        if (state == State.EXPORTING) {
            updateButtons()
            return@ui
        }
        val service = recordingService
        if (service?.busy == true) {
            fieldTest = service.activeFieldTest
            activeFieldStepLength = service.activeStepLength
            navigator = service.navigator
            heightReference = service.heightReference
            gpsTest.isChecked = service.gpsTest
            returnMode.isChecked = navigator != null
            navigationView.reset(navigator?.route)
            garageTracking = if (fieldTest == FieldTestPreset.GARAGE_RETURN) {
                navigator?.route?.let { GarageReturnTracking(it, service.alternateReturnRoute) }
            } else null
            trajectoryView.isLive = true
            trajectoryView.isReturn = navigator != null
            previewTitle.text = "实时轨迹"
            state = if (service.stopping) State.STOPPING else State.STARTING
            message.text = if (service.stopping) "正在保存 ZIP…" else "正在恢复录制界面…"
            updateButtons()
            service.startedNs?.let(::onStarted)
            return@ui
        }
        if (previousZip == null) returnMode.isChecked = false
        message.text = if (previousZip == null) "准备好了。手机放平，屏幕朝上，顶部朝前。"
            else "上一条路线已保存。"
        updateButtons()
        if (previousZip != null) rebuildPreview()
    }

    override fun onStatus(text: String) = ui { sensorStatus.text = text }
    override fun onGpsStatus(text: String) = ui {
        liveGpsStatus = text
        updateGpsStatus()
    }

    override fun onStarted(startNs: Long) = ui {
        this.startNs = startNs
        if (state == State.STARTING) {
            state = State.RECORDING
            message.text = if (fieldTest?.usesGarageHeading == true) {
                val fallback = getSystemService(SensorManager::class.java).getDefaultSensor(Sensor.TYPE_STEP_DETECTOR) == null ||
                    (Build.VERSION.SDK_INT >= 29 && checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) != PackageManager.PERMISSION_GRANTED)
                (if (fallback) "当前使用加速度估步。" else "") + "手机放平、顶部朝前。起步前请静止约 5 秒。"
            } else fieldTest?.guidance ?: "录制中。请把手机放平、顶部朝前。"
            main.post(timer)
            updateButtons()
            scroll.post {
                if (!isDestroyed && state == State.RECORDING)
                    scroll.smoothScrollTo(0, message.top)
            }
        }
    }

    override fun onLiveUpdate(snapshot: LivePdrSnapshot) = ui {
        if (state != State.RECORDING) return@ui
        trajectoryView.result = snapshot.result
        trajectoryView.liveHeadingDeg = snapshot.headingDeg
        val heading = snapshot.headingDeg?.let {
            val frame = if (snapshot.result.headingCalibrated) "calibrated" else "magnetic"
            String.format(Locale.US, "%.1f° %s", it, frame)
        } ?: "unavailable/stale"
        val headingAge = snapshot.headingAgeS?.let { String.format(Locale.US, "%.2f s", it) } ?: "no sample"
        val stepAge = snapshot.lastStepAgeS?.let { String.format(Locale.US, "%.2f s", it) } ?: "no steps yet"
        previewStatus.text = String.format(Locale.US,
            "Detected %d steps | plotted %d | pending %d | skipped %d\n%.2f m estimated via %s\nHeading: %s (sample age %s, accuracy %s)\nLast step event age: %s\n%s",
            snapshot.detectedSteps, snapshot.result.stepCount, snapshot.pendingSteps, snapshot.skippedSteps,
            snapshot.result.distanceM, snapshot.result.stepSource, heading, headingAge,
            snapshot.headingAccuracy?.toString() ?: "unknown", stepAge, snapshot.result.warnings.joinToString("\n"))
        snapshot.accelerometerCheckSteps?.let { count ->
            val hardware = snapshot.detectedSteps - snapshot.recoveredStartupSteps
            previewStatus.append("\nAutomatic consistency check: hardware $hardware, causal acceleration $count. " +
                "Startup/gaps can change the count; agreement is not ground truth.")
        }
        if (navigator == null) showHeight(snapshot.height, snapshot.stepTimes)
        navigator?.let { navigation ->
            val compass = snapshot.compassPoints
            val frame = garageTracking?.update(compass ?: snapshot.result.points,
                snapshot.result.points.takeIf { compass != null }, snapshot.height)
            val end = (frame?.points ?: snapshot.result.points).last()
            val height = snapshot.height?.takeIf { it.calibrated && it.sampleAgeS != null && it.sampleAgeS <= 2 }
            val z = height?.currentM
            val breakNs = height?.points?.lastOrNull { it.breakBefore }?.timestampNs
            if (frame != null) navigationView.changeLiveRoute(frame.route, frame.points, snapshot.height)
            val cameraHeading = if (frame?.usesRelative == false && compass != null) snapshot.compassHeadingDeg else snapshot.headingDeg
            navigationView.showPosition(RouteNode(end.eastM, end.northM, z), breakNs, cameraHeading)
            navigationStatus.text = when {
                cameraHeading == null -> "正在等待朝向数据。"
                snapshot.skippedSteps > 0 -> "部分步数缺少朝向，橙线可能不完整。"
                navigation.route.hasHeight && z == null -> "正在等待可用的高度。3D 图暂不显示当前位置。"
                else -> "画面上方是你面向的方向。"
            }
        }
    }

    override fun onLiveError(message: String) = ui {
        if (state == State.RECORDING) {
            trajectoryView.isLive = false
            trajectoryView.liveHeadingDeg = null
            previewTitle.text = "Live preview paused — raw recording continues"
            previewStatus.text = message
            heightStatus.text = "Live height preview paused too. Raw pressure recording continues."
            navigationStatus.text = "实时位置已暂停。录制仍在继续。"
        }
    }

    override fun onFinished(zip: File) = ui {
        main.removeCallbacks(timer)
        state = State.IDLE
        lastZip = zip
        savedFieldTest = fieldTest
        fieldTest = null
        activeFieldStepLength = null
        message.text = "记录已保存，正在生成轨迹…"
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateButtons()
        rebuildPreview()
    }

    private fun rebuildPreview(useCurrentSettings: Boolean = false, useLearnedModel: Boolean = false,
                               historyFile: File? = null) {
        if (state != State.IDLE || permissionPending) return
        val source = historyFile ?: lastZip ?: return
        val lengthOverride = if (useCurrentSettings) configuredStepLength() ?: return else null
        val calibrationOverride = if (useCurrentSettings) configuredCalibration() ?: return else null
        val accelerationOverride = if (useCurrentSettings) forceAccel.isChecked else null
        val configOverride = if (useCurrentSettings) configuredLengthMode() else null
        state = State.RECONSTRUCTING
        trajectoryView.isLive = false
        trajectoryView.liveHeadingDeg = null
        previewTitle.text = if (useLearnedModel) "ML 步长对照" else "本次轨迹"
        trajectoryView.result = null
        navigationView.reset(null)
        previewStatus.text = "Reconstructing saved sensor data locally…"
        updateButtons()
        io.execute {
            try {
                val savedPreset = RecordingReader.fieldTest(source)
                val saved = RecordingReader.read(source, useLearnedModel || accelerationOverride == true || configOverride?.automatic == true,
                    recoverStartup = true.takeIf { useCurrentSettings }, weightStartup = true.takeIf { useCurrentSettings })
                val autoCalibration = if (historyFile == null && !useCurrentSettings && !useLearnedModel &&
                    savedPreset == FieldTestPreset.OUTDOOR_CALIBRATION &&
                    fieldPreferences.getString("calibrated_file", null) != source.name) runCatching {
                    GpsStepCalibration.estimate(saved, RecordingReader.readGps(source))
                } else null
                val recording = calibrationOverride?.let { saved.copy(calibration = it) } ?: saved
                val length = lengthOverride ?: recording.recordedStepLengthM
                val override = accelerationOverride ?: (recording.recordedStepSource?.startsWith("accelerometer") == true)
                val lengthConfig = configOverride ?: recording.recordedLengthConfig
                val result = runCatching {
                    val model = if (useLearnedModel) assets.open("parkback_step_model.json").bufferedReader().use {
                        LearnedStepModel.fromJson(it.readText())
                    } else null
                    PdrReconstructor.reconstruct(recording, length, override, lengthConfig, model)
                }
                val height = result.getOrNull()?.height ?: RelativeHeightTracker.reconstruct(
                    recording.startNs, recording.pressure, recording.endNs, recording.calibration.heightScale)
                val steps = runCatching { PdrReconstructor.stepTimes(recording, override) }.getOrDefault(emptyList())
                val reference = runCatching { if (recording.returnReferenceSessionId != null) readHeightReference(source) else null }
                val alignPlayback = !useLearnedModel &&
                    (recording.visualReturnAlignment || savedPreset == FieldTestPreset.GARAGE_RETURN)
                val outbound = runCatching {
                    if (recording.returnReferenceSessionId != null) readOutboundRecording(source) else null
                }.getOrNull()
                val tracking = runCatching { outbound?.takeIf { alignPlayback }?.let { GarageReturnTracking.from(it) } }.getOrNull()
                var savedNavigation = tracking?.route ?: runCatching { outbound?.let { ReturnRoute3D.from(it) } }.getOrNull()
                val recorded3d = result.getOrNull()?.let { traced ->
                    runCatching {
                        val displayed = if (tracking != null) {
                            val hasRelative = !override && recording.gameRotation.isNotEmpty()
                            val compass = if (hasRelative) PdrReconstructor.reconstruct(
                                recording.copy(gameRotation = emptyList()), length, override, lengthConfig) else traced
                            val frame = tracking.update(compass.points, traced.points.takeIf { hasRelative }, height)
                            savedNavigation = frame.route
                            compass.copy(points = frame.points)
                        } else traced
                        ReturnRoute3D.recorded(recording, displayed, steps)
                    }.getOrNull()
                }
                ui {
                    state = State.IDLE
                    if (historyFile == null) savedFieldTest = savedPreset
                    previewTitle.text = listOfNotNull(savedPreset?.code,
                        if (useLearnedModel) "ML 步长对照" else "记录轨迹").joinToString(" · ")
                    trajectoryView.isReturn = recording.returnReferenceSessionId != null
                    trajectoryView.result = result.getOrNull()
                    val route = result.getOrNull()
                    val end = route?.points?.last()
                    previewStatus.text = if (route != null && end != null) String.format(Locale.US,
                        "%d steps via %s\nStep length %.3f m; estimated path length %.2f m\nEndpoint: %.2f m east, %.2f m north\n%s",
                        route.stepCount, route.stepSource, route.stepLengthM, route.distanceM,
                        end.eastM, end.northM, route.warnings.joinToString("\n"))
                        else "Horizontal preview unavailable: ${result.exceptionOrNull()?.message}. Height is shown separately if available."
                    heightReference = reference.getOrNull()
                    showHeight(height, steps)
                    val savedRoute = savedNavigation
                    if (savedRoute != null) {
                        navigationView.showSaved(savedRoute, recorded3d, "出口", "停车点")
                        navigationStatus.text = if (recorded3d != null) "已保存的路线与返程轨迹" else "已保存的返程参考路线"
                    } else if (recorded3d != null) {
                        val garage = savedPreset == FieldTestPreset.GARAGE_OUTBOUND
                        navigationView.showSaved(recorded3d, null, if (garage) "停车点" else "起点", if (garage) "出口" else "终点")
                        navigationStatus.text = "录制轨迹"
                    }
                    reference.exceptionOrNull()?.let { heightStatus.append("\nOutbound reference unavailable: ${it.message}") }
                    val savedMessage = when (savedPreset) {
                        FieldTestPreset.GARAGE_OUTBOUND -> "停车路线已保存。稍后从同一出口开始找车。"
                        FieldTestPreset.GARAGE_RETURN -> "返程已保存，可在路线历史中回放。"
                        else -> "路线已保存。"
                    }
                    message.text = if (autoCalibration != null) {
                        val estimate = autoCalibration.getOrNull()
                        val edit = fieldPreferences.edit().putString("calibrated_file", source.name)
                        val feedback = if (estimate != null) {
                            val newLength = String.format(Locale.US, "%.3f", estimate.metresPerStep)
                            edit.putString("fixed_step_length", newLength)
                            "步长已自动校准为 $newLength 米/步，后续走测会自动使用。"
                        } else {
                            String.format(Locale.US, "GPS 或计步数据不足，后续仍用 %.3f 米/步。",
                                savedFieldStepLength())
                        }
                        edit.putString("calibration_feedback", feedback).apply()
                        "$feedback\n$savedMessage"
                    } else if (savedPreset == FieldTestPreset.OUTDOOR_CALIBRATION &&
                        fieldPreferences.getString("calibrated_file", null) == source.name) {
                        listOfNotNull(fieldPreferences.getString("calibration_feedback", null), savedMessage)
                            .joinToString("\n")
                    } else savedMessage
                    updateButtons()
                    scroll.post {
                        if (!isDestroyed) scroll.scrollTo(0,
                            if (useCurrentSettings || useLearnedModel || historyFile != null) previewSection.top else 0)
                    }
                }
            } catch (error: Exception) {
                ui {
                    state = State.IDLE
                    previewStatus.text = "Preview unavailable: ${error.message}"
                    message.text = "Raw ZIP is saved. Correct preview settings or export for offline analysis."
                    updateButtons()
                }
            }
        }
    }

    /** Only canonical UUID siblings in app-private storage can be linked as an outbound reference. */
    private fun readOutboundRecording(source: File): PdrRecording {
        val outbound = RecordingReader.linkedOutboundZip(source) ?: source
        val recording = RecordingReader.read(outbound, forceAccelerometer = true)
        val id = requireNotNull(recording.sessionId) { "Missing outbound session ID" }
        require(UUID.fromString(id).toString() == id) { "Invalid outbound session ID" }
        return recording
    }

    private fun readHeightReference(source: File): ReturnHeightReference = heightReferenceFor(readOutboundRecording(source))

    private fun heightReferenceFor(recording: PdrRecording): ReturnHeightReference {
        val id = requireNotNull(recording.sessionId)
        val trace = RelativeHeightTracker.reconstruct(recording.startNs, recording.pressure, recording.endNs,
            recording.calibration.heightScale)
        require(trace.calibrated && trace.points.isNotEmpty()) { "Outbound recording needs at least 3 seconds of usable barometer data" }
        require(trace.sampleAgeS != null && trace.sampleAgeS <= 2) { "Outbound endpoint pressure is stale; cannot establish its return height zero" }
        val force = recording.recordedStepSource?.startsWith("accelerometer") == true
        val steps = runCatching { PdrReconstructor.stepTimes(recording, force) }.getOrDefault(emptyList())
        return ReturnHeightReference(id, trace, steps)
    }

    private fun showHeight(trace: HeightTrace?, steps: List<Long>) {
        heightView.setData(trace, steps, heightReference)
        if (trace == null) { heightStatus.text = "Height unavailable."; return }
        val lines = mutableListOf<String>()
        trace.currentM?.let { lines += String.format(Locale.US, "Relative height: %+.2f m", it) }
        trace.sampleAgeS?.let { lines += String.format(Locale.US, "Latest pressure sample age: %.2f s", it) }
        heightReference?.let { ref ->
            lines += "Blue: outbound route reversed and re-zeroed at its end. Orange: this recording starts at zero."
            val range = ref.expectedRange(steps.size)
            if (range != null) lines += String.format(Locale.US, "Reference height range at step %d: %+.2f to %+.2f m", steps.size, range.start, range.endInclusive)
            else lines += "Reference progress is unavailable/outside its step range; compare curves manually."
            lines += if (ref.usesSteps) "Step progress is an estimate. Vertical-only segments/step errors make progress ambiguous."
                else "Reference has no walking steps: time overlay only; different speeds do not imply a wrong route."
            lines += ref.trace.warnings.map { "Outbound reference: $it" }
        }
        lines += trace.warnings
        lines += "No floor height/number required. Height similarity alone does not verify location; planar distance remains approximate on stairs."
        heightStatus.text = lines.joinToString("\n")
    }

    private fun configuredStepLength(): Double? {
        val length = stepLength.text.toString().trim().replace(',', '.').toDoubleOrNull()
        if (length == null || !length.isFinite() || length <= 0) {
            trajectoryView.result = null
            stepLength.error = "Enter a positive step length in metres, for example 0.7"
            return null
        }
        return length
    }

    private fun configuredLengthMode() = StepLengthConfig(autoLength.isChecked, coefficient, calibrationSessionId)

    private fun configuredCalibration(): ImuCalibration? {
        val offset = headingOffset.text.toString().trim().replace(',', '.').toDoubleOrNull()
        val scale = heightScale.text.toString().trim().replace(',', '.').toDoubleOrNull()
        if (offset == null || offset !in -180.0..180.0) {
            headingOffset.error = "Enter a heading offset from -180 to +180 degrees"
            return null
        }
        if (scale == null || scale !in 0.5..2.0) {
            heightScale.error = "Enter a height multiplier from 0.5 to 2.0"
            return null
        }
        return ImuCalibration(offset, scale)
    }

    private fun calibrateStepLength() {
        if (state != State.IDLE || permissionPending) return
        val source = lastZip ?: return
        val distance = calibrationDistance.text.toString().trim().replace(',', '.').toDoubleOrNull()
        if (distance == null || !distance.isFinite() || distance !in 3.0..200.0) {
            calibrationDistance.error = "Enter the independently measured level walk distance, 3–200 m"
            return
        }
        val force = forceAccel.isChecked
        state = State.RECONSTRUCTING
        message.text = "Calibrating from the latest walk. Use a separate level walk with the same phone pose."
        updateButtons()
        io.execute {
            try {
                val recording = RecordingReader.read(source, forceAccelerometer = true)
                val calibration = StepLengthEstimator.calibrate(recording, distance, force)
                ui {
                    coefficient = calibration.coefficient
                    calibrationSessionId = recording.sessionId
                    getSharedPreferences("step_length", MODE_PRIVATE).edit()
                        .putString("coefficient", coefficient.toString())
                        .putString("session_id", calibrationSessionId).putBoolean("automatic", true).apply()
                    autoLength.isChecked = true
                    state = State.IDLE
                    lengthStatus.text = String.format(Locale.US,
                        "Scale calibrated from %.2f m / %d detected steps (K=%.4f). Apply to separate walks; not an accuracy test.",
                        distance, calibration.steps, coefficient)
                    message.text = "Calibration saved. Raw ZIP unchanged."
                    updateButtons()
                }
            } catch (error: Exception) {
                ui {
                    state = State.IDLE
                    message.text = "Calibration unavailable: " + error.message
                    updateButtons()
                }
            }
        }
    }

    private fun calibrateGpsStepLength() {
        if (state != State.IDLE || permissionPending) return
        val source = lastZip ?: return
        state = State.RECONSTRUCTING
        gpsCalibrationStatus.text = "Matching GPS distance to hardware steps…"
        updateButtons()
        io.execute {
            val result = runCatching {
                val fixes = RecordingReader.readGps(source)
                GpsStepCalibration.estimate(RecordingReader.read(source), fixes)
            }
            ui {
                state = State.IDLE
                val estimate = result.getOrNull()
                if (estimate == null) {
                    gpsCalibrationStatus.text = "GPS calibration unavailable: " + result.exceptionOrNull()?.message
                } else {
                    val length = String.format(Locale.US, "%.3f", estimate.metresPerStep)
                    stepLength.setText(length)
                    stepLength.error = null
                    forceAccel.isChecked = false
                    autoLength.isChecked = false
                    getSharedPreferences("step_length", MODE_PRIVATE).edit()
                        .putString("fixed_step_length", length).putBoolean("automatic", false).apply()
                    gpsCalibrationStatus.text = String.format(Locale.US,
                        "Saved %s m/step for new walks (%.1f m / %d steps, %d GPS segments). You can turn GPS test off.",
                        length, estimate.metres, estimate.steps, estimate.spans.size)
                }
                updateButtons()
            }
        }
    }

    override fun onError(message: String) = ui {
        state = State.IDLE
        this.message.text = message
        trajectoryView.isLive = false
        trajectoryView.liveHeadingDeg = null
        main.removeCallbacks(timer)
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        updateButtons()
    }

    private fun exportLinkedOutbound() {
        val source = lastZip ?: return
        state = State.EXPORTING
        message.text = "Looking for the outbound ZIP linked to this return…"
        updateButtons()
        io.execute {
            val outbound = runCatching { RecordingReader.linkedOutboundZip(source) }
            ui {
                val file = outbound.getOrNull()
                if (file != null && visible) {
                    selectExportFile(file, if (savedFieldTest == FieldTestPreset.GARAGE_RETURN)
                        FieldTestPreset.GARAGE_OUTBOUND else null)
                } else {
                    state = State.IDLE
                    message.text = when {
                        !visible -> "Outbound export canceled. Try again when ParkBack is open."
                        outbound.isFailure -> "Outbound export unavailable: " + outbound.exceptionOrNull()?.message
                        else -> "The latest recording has no linked outbound ZIP."
                    }
                    updateButtons()
                }
            }
        }
    }

    private fun selectExportFile(file: File, preset: FieldTestPreset? = null) {
        exportSource = file
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/zip"
            putExtra(Intent.EXTRA_TITLE, preset?.exportName(file.name) ?: "parkback-${file.name}")
        }
        state = State.EXPORTING
        updateButtons()
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, EXPORT_REQUEST)
        } catch (error: Exception) {
            onError("Cannot open file picker: ${error.message}. Private ZIP is retained.")
        }
    }

    private fun showRecordingHistory() {
        if (!history.isEnabled) return
        historyLoading = true
        updateButtons()
        io.execute {
            val result = runCatching { RecordingReader.history(File(filesDir, "recordings")) }
            ui {
                historyLoading = false
                updateButtons()
                if (!visible || state != State.IDLE || permissionPending) return@ui
                val recordings = result.getOrNull()
                if (recordings.isNullOrEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("路线历史")
                        .setMessage(if (recordings == null) "无法读取录制文件夹。" else "目前没有已保存的录制。")
                        .setPositiveButton("关闭", null)
                        .show()
                    return@ui
                }
                val dateFormat = android.text.format.DateFormat.getDateFormat(this)
                val timeFormat = android.text.format.DateFormat.getTimeFormat(this)
                val rows = recordings.map { entry ->
                    val date = Date(entry.startedAtMillis)
                    val title = entry.preset?.title ?: "路线"
                    val duration = entry.durationSeconds?.let { String.format(Locale.US, "%02d:%02d", it / 60, it % 60) }
                    val details = listOfNotNull(dateFormat.format(date), timeFormat.format(date), duration,
                        entry.file.nameWithoutExtension.take(8)).joinToString(" · ")
                    "$title\n$details" + if (entry.metadataAvailable) "" else " · ZIP 信息无法读取"
                }.toTypedArray()
                AlertDialog.Builder(this)
                    .setTitle("路线历史")
                    .setItems(rows) { _, index ->
                        val entry = recordings[index]
                        AlertDialog.Builder(this)
                            .setTitle(entry.preset?.title ?: "路线")
                            .setItems(buildList {
                                add("查看 3D 轨迹")
                                add("导出路线文件")
                                if (entry.preset == FieldTestPreset.GARAGE_OUTBOUND) add("从这条路线找车")
                                if (advancedOpen) add("ML 步长对照")
                            }.toTypedArray()) { _, action ->
                                when (action) {
                                    0 -> rebuildPreview(historyFile = entry.file)
                                    1 -> selectExportFile(entry.file, entry.preset)
                                    2 -> if (entry.preset == FieldTestPreset.GARAGE_OUTBOUND) {
                                        fieldPreferences.edit().putString(FieldTestPreset.OUTBOUND_FILE, entry.file.name).apply()
                                        startFieldTest(FieldTestPreset.GARAGE_RETURN)
                                    } else rebuildPreview(useLearnedModel = true, historyFile = entry.file)
                                    3 -> rebuildPreview(useLearnedModel = true, historyFile = entry.file)
                                }
                            }
                            .setNegativeButton("关闭", null)
                            .show()
                    }
                    .setNegativeButton("关闭", null)
                    .show()
            }
        }
    }

    @Deprecated("Native Activity result API retained to avoid a UI framework dependency")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != EXPORT_REQUEST) return
        val uri = data?.data
        val source = exportSource
        exportSource = null
        if (resultCode != RESULT_OK || uri == null || source == null) {
            state = State.IDLE
            message.text = "Export canceled. Private ZIP is retained."
            updateButtons()
            return
        }
        message.text = "Exporting ZIP…"
        io.execute {
            try {
                val output = contentResolver.openOutputStream(uri, "wt")
                    ?: error("File provider returned no output stream")
                output.use { destination -> source.inputStream().use { it.copyTo(destination) } }
                ui {
                    state = State.IDLE
                    message.text = "ZIP 已导出。"
                    updateButtons()
                }
            } catch (error: Exception) {
                onError("Export failed: ${error.message}. Destination may be partial; retry. Private ZIP is retained.")
            }
        }
    }

    override fun onStart() { super.onStart(); visible = true; updateGpsStatus() }

    override fun onStop() {
        visible = false
        if (state == State.PREPARING) {
            preparationToken++
            state = State.IDLE
            message.text = "Return setup canceled before recording started."
            updateButtons()
        }
        if (recordingService?.gpsTest != true) stopRecording("app_backgrounded")
        super.onStop()
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        recordingService?.detach(this)
        if (bound) unbindService(recordingConnection)
        io.shutdown()
        super.onDestroy()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("step_length", stepLength.text.toString())
        outState.putString("heading_offset_deg", headingOffset.text.toString())
        outState.putString("height_scale", heightScale.text.toString())
        outState.putBoolean("force_accel", forceAccel.isChecked)
        outState.putBoolean("auto_length", autoLength.isChecked)
        outState.putBoolean("return_height", returnMode.isChecked)
        outState.putBoolean("gps_test", gpsTest.isChecked)
        outState.putString("field_test", fieldTest?.code)
        outState.putString("field_active_length", activeFieldStepLength?.toString())
        outState.putBoolean("marked_walking", markedWalking)
        outState.putBoolean("advanced_open", advancedOpen)
        outState.putString("export_file", exportSource?.name)
        super.onSaveInstanceState(outState)
    }

    companion object {
        private const val PERMISSION_REQUEST = 10
        private const val EXPORT_REQUEST = 11
        private const val GPS_PERMISSION_REQUEST = 12
        private const val NOTIFICATION_PERMISSION_REQUEST = 13
    }
}
