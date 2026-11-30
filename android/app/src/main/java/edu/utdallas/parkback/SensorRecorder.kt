package edu.utdallas.parkback

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedWriter
import java.io.File
import java.io.FileOutputStream
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** All mutable session state, callbacks, disk writes and ZIP creation live on one worker. */
class SensorRecorder(context: Context, private val listener: Listener) : SensorEventListener {
    interface Listener {
        fun onReady(previousZip: File?)
        fun onStarted(startNs: Long)
        fun onStatus(text: String)
        fun onGpsStatus(text: String)
        fun onLiveUpdate(snapshot: LivePdrSnapshot)
        fun onLiveError(message: String)
        fun onFinished(zip: File)
        fun onError(message: String)
    }

    private data class Spec(val type: Int, val name: String, val periodUs: Int, val unit: String)
    private val specs = listOf(
        Spec(Sensor.TYPE_ACCELEROMETER, "accelerometer", 10_000, "m/s^2 including gravity"),
        Spec(Sensor.TYPE_GYROSCOPE, "gyroscope", 10_000, "rad/s"),
        Spec(Sensor.TYPE_MAGNETIC_FIELD, "magnetometer", 20_000, "microtesla"),
        Spec(Sensor.TYPE_ROTATION_VECTOR, "rotation_vector", 10_000, "quaternion xyzw; optional heading accuracy rad"),
        Spec(Sensor.TYPE_GAME_ROTATION_VECTOR, "game_rotation_vector", 20_000, "quaternion xyzw in a relative frame"),
        Spec(Sensor.TYPE_STEP_DETECTOR, "step_detector", 0, "1 per step"),
        Spec(Sensor.TYPE_PRESSURE, "pressure", 200_000, "hPa")
    )
    private val app = context.applicationContext
    private val manager = app.getSystemService(Context.SENSOR_SERVICE) as SensorManager
    private val locationManager = app.getSystemService(LocationManager::class.java)
    private val thread = HandlerThread("ParkBack-sensors").apply { start() }
    private val worker = Handler(thread.looper)
    private val root = File(app.filesDir, "recordings")
    private var writer: BufferedWriter? = null
    private var gpsWriter: BufferedWriter? = null
    private var gpsInfo: JSONObject? = null
    private var gpsLastNs = 0L
    private var gpsLastMock = false
    private var gpsHasFreshFix = false
    private var directory: File? = null
    private var metadata = JSONObject()
    private val sensorInfo = mutableMapOf<Int, JSONObject>()
    private var startNs = 0L
    private var lastFlushNs = 0L
    private var active = false
    private var ignoredBeforeStart = 0L
    private var live: LivePdrTracker? = null
    private var liveError: String? = null
    private var statusTicks = 0

    init {
        worker.post {
            try {
                check(root.isDirectory || root.mkdirs()) { "Cannot create private recording directory" }
                listener.onReady(root.listFiles()?.filter { it.extension == "zip" }
                    ?.maxByOrNull { it.lastModified() })
                listener.onStatus(availability())
            } catch (error: Exception) { listener.onError("Storage unavailable: ${error.message}") }
        }
    }

    private fun stepPermission() = Build.VERSION.SDK_INT < 29 ||
        app.checkSelfPermission(Manifest.permission.ACTIVITY_RECOGNITION) == PackageManager.PERMISSION_GRANTED

    private fun availability() = specs.joinToString("\n") { spec ->
        "${spec.name}: " + when {
            manager.getDefaultSensor(spec.type) == null -> "UNAVAILABLE"
            spec.type == Sensor.TYPE_STEP_DETECTOR && !stepPermission() -> "permission denied; accelerometer fallback"
            else -> "available"
        }
    }

    fun start(stepLengthM: Double = 0.7, forceAccelerometer: Boolean = false,
              returnReferenceSessionId: String? = null,
              lengthConfig: StepLengthConfig = StepLengthConfig(), captureGps: Boolean = false,
              calibration: ImuCalibration = ImuCalibration(), fieldTest: FieldTestPreset? = null) { worker.post {
        if (active) return@post
        try {
            val id = UUID.randomUUID().toString()
            directory = File(root, id).apply { check(mkdir()) { "Cannot create session directory" } }
            writer = File(directory, "sensors.csv").bufferedWriter(Charsets.UTF_8)
            writer!!.write(CsvSchema.header + "\n")
            startNs = SystemClock.elapsedRealtimeNanos()
            lastFlushNs = startNs
            ignoredBeforeStart = 0
            liveError = null
            statusTicks = 0
            gpsInfo = null
            sensorInfo.clear()
            metadata = JSONObject()
                .put("schema_version", CsvSchema.VERSION)
                .put("synthetic", false)
                .put("session_id", id)
                .put("started_at_utc", Instant.now().toString())
                .put("start_elapsed_realtime_ns", startNs)
                .put("time_base", "elapsed_realtime_ns")
                .put("phone_pose", "flat_screen_up_top_edge_forward")
                .put("coordinate_frame", "east_north_up_magnetic")
                .put("app_version", "1.0.0")
                .put("device", JSONObject().put("manufacturer", Build.MANUFACTURER)
                    .put("model", Build.MODEL).put("android_release", Build.VERSION.RELEASE)
                    .put("sdk_int", Build.VERSION.SDK_INT))
                .put("activity_recognition_granted", stepPermission())
                .put("csv_schema", JSONObject().put("columns", JSONArray(CsvSchema.columns))
                    .put("timestamp_unit", "nanoseconds").put("empty_values", "unused components")
                    .put("accuracy", "-1 no contact/not applicable; 0 unreliable; 1 low; 2 medium; 3 high")
                    .put("rotation_vector", "x,y,z,w[,heading_accuracy_rad]; w may be absent")
                    .put("game_rotation_vector", "x,y,z,w[,reserved]; w may be absent; no magnetic north reference"))
            active = true
            val sensors = JSONArray()
            for (spec in specs) {
                val sensor = manager.getDefaultSensor(spec.type)
                val info = JSONObject().put("sensor_type", spec.name).put("android_type", spec.type)
                    .put("available", sensor != null).put("registered", false)
                    .put("sampling_period_us", spec.periodUs).put("max_report_latency_us", 0)
                    .put("units", spec.unit).put("event_count", 0L)
                sensorInfo[spec.type] = info
                sensors.put(info)
                if (sensor == null) info.put("status", "unavailable")
                else {
                    info.put("name", sensor.name).put("vendor", sensor.vendor).put("version", sensor.version)
                        .put("min_delay_us", sensor.minDelay).put("resolution", sensor.resolution.toDouble())
                    if (spec.type == Sensor.TYPE_GAME_ROTATION_VECTOR && fieldTest == null) {
                        info.put("status", "not_requested")
                    } else if (spec.type == Sensor.TYPE_STEP_DETECTOR && !stepPermission()) {
                        info.put("status", "permission_denied")
                    } else {
                        val registered = try {
                            manager.registerListener(this, sensor, spec.periodUs, 0, worker)
                        } catch (_: SecurityException) { false }
                        info.put("registered", registered)
                            .put("status", if (registered) "registered" else "registration_failed")
                    }
                }
            }
            metadata.put("sensors", sensors)
            check(sensorInfo.values.any { it.optBoolean("registered") }) { "No sensor could be registered" }
            val detectorRegistered = sensorInfo.getValue(Sensor.TYPE_STEP_DETECTOR).optBoolean("registered")
            val recoverStartup = detectorRegistered && !forceAccelerometer
            val garageHeading = fieldTest?.usesGarageHeading == true && detectorRegistered && !forceAccelerometer &&
                sensorInfo.getValue(Sensor.TYPE_GAME_ROTATION_VECTOR).optBoolean("registered")
            live = LivePdrTracker(startNs, stepLengthM, detectorRegistered, forceAccelerometer, lengthConfig, calibration,
                recoverStartup = recoverStartup, weightStartup = recoverStartup, garageHeading = garageHeading)
            metadata.put("imu_calibration", JSONObject().put("heading_offset_deg", calibration.headingOffsetDeg)
                .put("height_scale", calibration.heightScale))
            metadata.put("step_length", JSONObject().put("algorithm", if (lengthConfig.automatic) "amplitude_v1" else "fixed")
                .put("coefficient", lengthConfig.coefficient).put("fallback_m", stepLengthM)
                .put("calibration_session_id", lengthConfig.calibrationSessionId ?: JSONObject.NULL)
                .put("window_s", 0.8).put("limits_m", JSONArray(listOf(0.25, 1.2)))
                .put("ground_truth_accuracy", "NOT MEASURED"))
            if (returnReferenceSessionId != null) metadata.put("return_navigation", JSONObject()
                .put("algorithm", "visual_route_3d").put("origin", "outbound_endpoint")
                .put("floor_height_required", false)
                .put("display_alignment", if (fieldTest == FieldTestPreset.GARAGE_RETURN) GarageReturnTracking.MODE else "none"))
            metadata.put("live_preview", JSONObject().put("algorithm", "causal_pdr_v1")
                .put("heading_algorithm", if (garageHeading) GarageRelativeHeading.MODE else "rotation_vector")
                .put("step_length_m", stepLengthM)
                .put("step_source", if (detectorRegistered && !forceAccelerometer) "step_detector" else "accelerometer_causal")
                .put("startup_recovery", if (recoverStartup) StartupStepRecovery.WEIGHTED_MODE else "disabled")
                .put("ui_update_period_ms", 250).put("heading_wait_ms", 250)
                .put("max_heading_gap_ms", 500).put("heading_history_seconds", 10))
            metadata.put("relative_height", JSONObject().put("algorithm", "baro_delta_v1")
                .put("baseline_window_s", 3).put("smoothing_tau_s", 1).put("max_pressure_gap_s", 2)
                .put("requires_floor_height", false))
            if (returnReferenceSessionId != null) metadata.put("return_reference_session_id", returnReferenceSessionId)
            fieldTest?.let { metadata.put("field_test", it.code) }
            writeAnnotation(startNs, "session_start")
            if (captureGps) startGps(requireNotNull(directory))
            listener.onStarted(startNs)
            worker.post(tick)
        } catch (error: Exception) { fail(error) }
    } }

    @Suppress("DEPRECATION")
    private val gpsListener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            val output = gpsWriter ?: return
            val info = gpsInfo ?: return
            val timestamp = location.elapsedRealtimeNanos
            if (!active || location.provider != LocationManager.GPS_PROVIDER || timestamp < startNs ||
                timestamp <= gpsLastNs || timestamp > SystemClock.elapsedRealtimeNanos() ||
                !location.hasAccuracy() || !location.accuracy.isFinite() || location.accuracy <= 0 ||
                location.latitude !in -90.0..90.0 || location.longitude !in -180.0..180.0) return
            val mock = if (Build.VERSION.SDK_INT >= 31) location.isMock else location.isFromMockProvider
            val altitude = location.altitude.takeIf { location.hasAltitude() && it.isFinite() }
            val verticalAccuracy = location.verticalAccuracyMeters.takeIf {
                altitude != null && location.hasVerticalAccuracy() && it.isFinite() && it > 0
            }
            try {
                output.write("$timestamp,${location.latitude},${location.longitude},${location.accuracy},$mock," +
                    "${altitude ?: ""},${verticalAccuracy ?: ""}\n")
                output.flush()
                gpsLastNs = timestamp
                gpsLastMock = mock
                gpsHasFreshFix = true
                info.put("fix_count", info.getLong("fix_count") + 1L).put("last_accuracy_m", location.accuracy)
            } catch (error: Exception) { fail(error) }
        }
        override fun onProviderDisabled(provider: String) {
            gpsHasFreshFix = false
            gpsInfo?.put("status", "provider_disabled")
        }
        override fun onProviderEnabled(provider: String) { gpsInfo?.put("status", "listening") }
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
    }

    @Suppress("MissingPermission")
    private fun startGps(sessionDir: File) {
        val info = JSONObject().put("provider", LocationManager.GPS_PROVIDER).put("requested_interval_ms", 1000)
            .put("fix_count", 0L).put("status", "listening").put("altitude_datum", "wgs84_ellipsoid")
        gpsInfo = info
        gpsLastNs = 0L
        gpsLastMock = false
        gpsHasFreshFix = false
        metadata.put("gps", info)
        gpsWriter = File(sessionDir, "gps.csv").bufferedWriter(Charsets.UTF_8)
        gpsWriter!!.write("timestamp_ns,latitude_deg,longitude_deg,horizontal_accuracy_m,is_mock,altitude_wgs84_m,vertical_accuracy_m\n")
        try {
            locationManager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, gpsListener, worker.looper)
        } catch (_: SecurityException) {
            info.put("status", "permission_denied")
        } catch (_: IllegalArgumentException) {
            info.put("status", "provider_unavailable")
        }
    }

    private fun closeGps() {
        val output = gpsWriter ?: return
        gpsWriter = null
        try { locationManager.removeUpdates(gpsListener) }
        finally { output.close() }
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (!active) return
        // SensorEvent objects/values are reused by Android; consume them synchronously here.
        if (event.timestamp < startNs) { ignoredBeforeStart++; return }
        val spec = specs.firstOrNull { it.type == event.sensor.type } ?: return
        if (spec.type == Sensor.TYPE_GAME_ROTATION_VECTOR &&
            (event.values.size !in 3..5 || event.values.any { !it.isFinite() })) {
            sensorInfo[spec.type]?.let { info ->
                info.put("discarded_invalid_events", info.optLong("discarded_invalid_events") + 1)
            }
            return
        }
        try {
            writer!!.write(CsvSchema.row(event.timestamp, spec.name, event.accuracy, event.values))
            sensorInfo[event.sensor.type]?.let { info ->
                info.put("event_count", info.getLong("event_count") + 1)
                info.put("last_accuracy", event.accuracy).put("last_timestamp_ns", event.timestamp)
            }
            // Preview errors must never stop raw sensor logging.
            if (liveError == null) try {
                when (spec.name) {
                    "rotation_vector", "game_rotation_vector", "step_detector", "accelerometer", "pressure" -> {
                        live?.accept(spec.name, event.timestamp, DoubleArray(event.values.size) { event.values[it].toDouble() },
                            event.accuracy, SystemClock.elapsedRealtimeNanos())
                    }
                }
            } catch (error: Exception) { disableLive(error) }
            if (SystemClock.elapsedRealtimeNanos() - lastFlushNs >= 1_000_000_000L) {
                writer!!.flush()
                lastFlushNs = SystemClock.elapsedRealtimeNanos()
            }
        } catch (error: Exception) { fail(error) }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        sensor?.let { sensorInfo[it.type]?.put("last_accuracy", accuracy) }
    }

    fun annotate(label: String, timestampNs: Long) { worker.post {
        if (active) try { writeAnnotation(timestampNs, label) } catch (error: Exception) { fail(error) }
    } }

    private fun writeAnnotation(timestampNs: Long, label: String) {
        writer!!.write(CsvSchema.row(timestampNs, "annotation", -1, floatArrayOf(), label))
    }

    private val tick = object : Runnable {
        override fun run() {
            if (!active) return
            val now = SystemClock.elapsedRealtimeNanos()
            if (liveError == null) try { live?.snapshot(now)?.let { listener.onLiveUpdate(it) } }
            catch (error: Exception) { disableLive(error) }
            if (statusTicks++ % 4 == 0) listener.onStatus(specs.joinToString("\n") { spec ->
                val info = sensorInfo.getValue(spec.type)
                val count = info.optLong("event_count")
                val stale = info.optBoolean("registered") && spec.periodUs > 0 &&
                    now - info.optLong("last_timestamp_ns", startNs) > 3_000_000_000L
                "${spec.name}: ${info.optString("status")} ($count samples" +
                    (if (info.has("last_accuracy")) ", accuracy ${info.getInt("last_accuracy")}" else "") +
                    (if (stale) ", NO RECENT EVENTS" else "") + ")"
            })
            gpsInfo?.let { info ->
                val providerStatus =
                    if (app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED)
                        "permission_denied" else info.getString("status")
                listener.onGpsStatus(GpsStepCalibration.fixStatus(providerStatus,
                    (now - gpsLastNs).takeIf { gpsHasFreshFix },
                    info.optDouble("last_accuracy_m").takeIf { it.isFinite() }, gpsLastMock))
            }
            worker.postDelayed(this, 250)
        }
    }

    private fun disableLive(error: Exception) {
        liveError = "Live preview stopped: ${error.message}. Raw recording continues; Stop still saves the ZIP."
        listener.onLiveError(liveError!!)
    }

    fun stop(reason: String) { worker.post { finish(reason) } }

    private fun finish(reason: String) {
        if (!active) return
        active = false
        manager.unregisterListener(this)
        worker.removeCallbacks(tick)
        try {
            val endNs = SystemClock.elapsedRealtimeNanos()
            writeAnnotation(endNs, "session_stop")
            writer!!.close()
            writer = null
            closeGps()
            metadata.put("end_elapsed_realtime_ns", endNs)
                .put("duration_ns", endNs - startNs).put("stop_reason", reason)
                .put("ignored_pre_start_events", ignoredBeforeStart).put("complete", true)
            runCatching { live?.snapshot(endNs, finishing = true) }.getOrNull()?.let { snapshot ->
                metadata.put("live_diagnostics", JSONObject().put("detected_steps", snapshot.detectedSteps)
                    .put("plotted_steps", snapshot.result.stepCount).put("skipped_steps", snapshot.skippedSteps)
                    .put("pending_steps", snapshot.pendingSteps)
                    .put("startup_recovered_steps", snapshot.recoveredStartupSteps)
                    .put("accelerometer_causal_check_steps", snapshot.accelerometerCheckSteps ?: JSONObject.NULL)
                    .put("accelerometer_check_had_gap", snapshot.accelerometerCheckReset)
                    .put("ground_truth_accuracy", "not_measured"))
            }
            if (liveError != null) metadata.put("live_preview_error", liveError)
            live = null
            val sessionDir = requireNotNull(directory)
            File(sessionDir, "metadata.json").writeText(metadata.toString(2), Charsets.UTF_8)
            val temporary = File(root, "${sessionDir.name}.zip.partial")
            FileOutputStream(temporary).use { file ->
                // Keep the file descriptor open until the ZIP footer has been flushed.
                ZipOutputStream(file).use { zip ->
                    val files = listOf("sensors.csv", "metadata.json") + if (gpsInfo != null) listOf("gps.csv") else emptyList()
                    for (name in files) {
                        zip.putNextEntry(ZipEntry(name))
                        File(sessionDir, name).inputStream().use { it.copyTo(zip) }
                        zip.closeEntry()
                    }
                    zip.finish()
                    zip.flush()
                    file.fd.sync()
                }
            }
            val destination = File(root, "${sessionDir.name}.zip")
            check(temporary.renameTo(destination)) { "Cannot finalize recording ZIP" }
            listener.onFinished(destination)
        } catch (error: Exception) { fail(error) }
    }

    private fun fail(error: Exception) {
        active = false
        live = null
        manager.unregisterListener(this)
        worker.removeCallbacks(tick)
        runCatching { writer?.close() }
        runCatching { closeGps() }
        writer = null
        listener.onError("Recording failed: ${error.message}. Partial files retained privately; this session is not exportable.")
    }

    /** FIFO shutdown finishes an in-flight start/recording before releasing its looper. */
    fun close() { worker.post { finish("activity_destroyed"); thread.quitSafely() } }
}
