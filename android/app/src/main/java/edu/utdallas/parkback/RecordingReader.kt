package edu.utdallas.parkback

import org.json.JSONObject
import java.io.File
import java.io.PushbackReader
import java.time.Instant
import java.util.UUID
import java.util.zip.ZipFile

/** Reads only completed private ZIPs, on the Activity's I/O worker. Never changes raw data. */
object RecordingReader {
    private const val MAX_CSV_BYTES = 64L * 1024 * 1024
    private const val MAX_SAMPLES = 200_000
    private const val GAME_VECTOR = "game_rotation_vector"
    private val arities = mapOf("accelerometer" to setOf(3), "gyroscope" to setOf(3),
        "magnetometer" to setOf(3), "rotation_vector" to setOf(3, 4, 5),
        GAME_VECTOR to setOf(3, 4, 5),
        "step_detector" to setOf(1), "pressure" to setOf(1), "annotation" to setOf(0))

    private fun metadata(zip: ZipFile): JSONObject {
        val entries = zip.entries().asSequence().map { it.name }.sorted().toList()
        val imuEntries = listOf("metadata.json", "sensors.csv")
        val withGps = entries == listOf("gps.csv", "metadata.json", "sensors.csv")
        require(entries == imuEntries || withGps) {
            "Invalid recording ZIP members."
        }
        val meta = requireNotNull(zip.getEntry("metadata.json"))
        require(meta.size in 1..1_048_576L) { "Invalid recording metadata size." }
        val metadata = zip.getInputStream(meta).bufferedReader(Charsets.UTF_8).use { JSONObject(it.readText()) }
        require(longField(metadata, "schema_version") == CsvSchema.VERSION.toLong()) { "Unsupported recording schema." }
        require(booleanField(metadata, "complete")) { "Recording is incomplete." }
        require(metadata.has("gps") == withGps && (!withGps || metadata.optJSONObject("gps") != null)) {
            "GPS metadata and ZIP members disagree."
        }
        return metadata
    }

    internal fun fieldTest(file: File): FieldTestPreset? = ZipFile(file).use {
        FieldTestPreset.fromCode(metadata(it).optString("field_test"))
    }

    internal data class HistoryEntry(
        val file: File,
        val preset: FieldTestPreset?,
        val startedAtMillis: Long,
        val durationSeconds: Long?,
        val metadataAvailable: Boolean,
    )

    /** Enumerate finalized archives without reading sensor rows or changing any files. */
    internal fun history(directory: File): List<HistoryEntry> {
        if (!directory.exists()) return emptyList()
        val archives = requireNotNull(directory.listFiles { file -> file.isFile && file.extension == "zip" }) {
            "无法读取录制文件夹"
        }
        return archives.sortedWith(compareByDescending<File> { it.lastModified() }.thenBy { it.name }).map { file ->
            // A damaged metadata entry should not make the underlying ZIP inaccessible.
            val info = runCatching { ZipFile(file).use(::metadata) }.getOrNull()
            val startedAt = info?.optString("started_at_utc")?.let {
                runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
            } ?: file.lastModified()
            val duration = info?.optLong("duration_ns", -1)?.takeIf { it >= 0 }?.div(1_000_000_000)
            HistoryEntry(file, FieldTestPreset.fromCode(info?.optString("field_test")), startedAt, duration, info != null)
        }
    }

    /** Resolve the linked private sibling without reconstructing or reading sensor rows. */
    fun linkedOutboundZip(returnZip: File): File? {
        val source = ZipFile(returnZip).use(::metadata)
        val id = source.optString("return_reference_session_id", "").takeIf { it.isNotEmpty() } ?: return null
        require(runCatching { UUID.fromString(id).toString() }.getOrNull() == id &&
            id != source.optString("session_id")) { "Invalid outbound reference ID." }
        val outbound = File(returnZip.parentFile, "$id.zip")
        require(outbound.isFile) { "The linked outbound ZIP is missing from this phone." }
        val original = ZipFile(outbound).use(::metadata)
        require(original.optString("session_id") == id &&
            original.optString("return_reference_session_id", "").isEmpty()) { "Invalid outbound reference chain." }
        return outbound
    }

    internal fun readGps(file: File): List<GpsFix> = ZipFile(file).use { zip ->
        val metadata = metadata(zip)
        val entry = requireNotNull(zip.getEntry("gps.csv")) {
            "Latest recording has no GPS. Enable GPS test recording for a new outdoor walk."
        }
        require(entry.size in 1..MAX_CSV_BYTES && metadata.getString("time_base") == "elapsed_realtime_ns") {
            "Invalid GPS file size or clock."
        }
        val start = longField(metadata, "start_elapsed_realtime_ns")
        val end = longField(metadata, "end_elapsed_realtime_ns")
        val basic = listOf("timestamp_ns", "latitude_deg", "longitude_deg", "horizontal_accuracy_m", "is_mock")
        val extended = basic + listOf("altitude_wgs84_m", "vertical_accuracy_m")
        val fixes = mutableListOf<GpsFix>()
        zip.getInputStream(entry).bufferedReader(Charsets.UTF_8).use { buffered ->
            val reader = PushbackReader(buffered, 1)
            val header = readRow(reader) ?: error("Missing GPS CSV header.")
            require(header == basic || header == extended) { "Invalid GPS CSV header." }
            while (true) {
                val row = readRow(reader) ?: break
                require(row.size == header.size) { "Invalid GPS row width." }
                val time = row[0].toLongOrNull()
                val latitude = row[1].toDoubleOrNull()
                val longitude = row[2].toDoubleOrNull()
                val accuracy = row[3].toDoubleOrNull()
                val mock = row[4].toBooleanStrictOrNull()
                require(time != null && time in start..end && time > (fixes.lastOrNull()?.timeNs ?: -1L) &&
                    latitude != null && latitude in -90.0..90.0 && longitude != null && longitude in -180.0..180.0 &&
                    accuracy != null && accuracy.isFinite() && accuracy > 0 && mock != null) {
                    "Invalid GPS timestamp, coordinate, accuracy or mock flag."
                }
                fixes += GpsFix(time, latitude, longitude, accuracy, mock)
                require(fixes.size <= MAX_SAMPLES) { "Too many GPS fixes for phone calibration." }
            }
        }
        require(fixes.size.toLong() == longField(metadata.getJSONObject("gps"), "fix_count")) {
            "GPS fix count disagrees with metadata."
        }
        fixes
    }

    fun read(file: File, forceAccelerometer: Boolean = false,
             recoverStartup: Boolean? = null, weightStartup: Boolean? = null): PdrRecording = ZipFile(file).use { zip ->
        val metadata = metadata(zip)
        val csv = requireNotNull(zip.getEntry("sensors.csv"))
        require(csv.size in 1..MAX_CSV_BYTES) {
            "Recording exceeds the phone preview size limit (64 MiB CSV). Export for offline analysis."
        }
        val synthetic = booleanField(metadata, "synthetic")
        require(metadata.getString("time_base") == "elapsed_realtime_ns" &&
            metadata.getString("phone_pose") == "flat_screen_up_top_edge_forward" &&
            metadata.getString("coordinate_frame") == "east_north_up_magnetic") { "Unsupported clock or phone pose." }
        val columns = metadata.getJSONObject("csv_schema").getJSONArray("columns")
        require((0 until columns.length()).map { columns.getString(it) } == CsvSchema.columns) { "CSV schema mismatch." }
        val start = longField(metadata, "start_elapsed_realtime_ns")
        val end = longField(metadata, "end_elapsed_realtime_ns")
        require(start >= 0 && end > start && longField(metadata, "duration_ns") == end - start) { "Invalid session time bounds." }
        val sensors = metadata.getJSONArray("sensors")
        val info = (0 until sensors.length()).map { sensors.getJSONObject(it) }
        val names = info.map { it.getString("sensor_type") }.toSet()
        require(names.size == info.size && names - GAME_VECTOR == arities.keys - setOf("annotation", GAME_VECTOR)) {
            "Missing or duplicate sensor descriptions."
        }
        val detector = info.single { it.getString("sensor_type") == "step_detector" }
        val registered = booleanField(detector, "registered")
        val lengthInfo = metadata.optJSONObject("step_length")
        val lengthConfig = StepLengthConfig(lengthInfo?.optString("algorithm") == "amplitude_v1",
            lengthInfo?.optDouble("coefficient", 0.4) ?: 0.4,
            lengthInfo?.optString("calibration_session_id", "")?.takeIf { it.isNotEmpty() && it != "null" })
        val preview = metadata.optJSONObject("live_preview")
        val recordedStepSource = preview?.optString("step_source")
        val needAccel = !registered || forceAccelerometer || lengthConfig.automatic ||
            recordedStepSource?.startsWith("accelerometer") == true
        val recordedRecovery = preview?.optString("startup_recovery")
        val weighted = recordedRecovery == StartupStepRecovery.WEIGHTED_MODE
        val useRecovery = registered && (recoverStartup ?: (weighted || recordedRecovery == StartupStepRecovery.MODE))
        val startup = if (useRecovery) StartupStepRecovery(weightStartup ?: weighted) else null
        val startupDetector = if (useRecovery) CausalStepDetector() else null
        var recovered = emptyList<RecoveredStartupStep>()
        val rotation = mutableListOf<ImuSample>()
        val game = mutableListOf<ImuSample>()
        val garageHeading = FieldTestPreset.fromCode(metadata.optString("field_test"))?.usesGarageHeading == true
        val accelerometer = mutableListOf<ImuSample>()
        val steps = mutableListOf<Long>()
        val pressure = mutableListOf<ImuSample>()
        val counts = arities.keys.associateWith { 0L }.toMutableMap()
        zip.getInputStream(csv).bufferedReader(Charsets.UTF_8).use { buffered ->
            val reader = PushbackReader(buffered, 1)
            require(readRow(reader) == CsvSchema.columns) { "CSV header mismatch." }
            while (true) {
                val row = readRow(reader) ?: break
                require(row.size == CsvSchema.columns.size) { "Invalid CSV row width." }
                val time = row[0].toLongOrNull() ?: error("Invalid integer event timestamp.")
                val type = row[1]
                val accuracy = row[2].toIntOrNull() ?: error("Invalid accuracy.")
                val size = row[3].toIntOrNull() ?: error("Invalid value count.")
                require(time in start..end && accuracy in -1..3 && size in (arities[type] ?: emptySet())) {
                    "Invalid sensor type, timing, accuracy or value count."
                }
                val values = DoubleArray(size) { index ->
                    val value = row[4 + index].toDoubleOrNull()
                    require(value != null && value.isFinite()) { "Missing or invalid sensor value." }
                    value
                }
                require((size until 5).all { row[4 + it].isEmpty() }) { "Unused sensor values must be empty." }
                require(if (type == "annotation") row[9].isNotEmpty() && accuracy == -1 else row[9].isEmpty()) {
                    "Invalid annotation field."
                }
                counts[type] = counts.getValue(type) + 1
                when (type) {
                    "rotation_vector" -> rotation += ImuSample(time, values, accuracy)
                    GAME_VECTOR -> if (garageHeading) game += ImuSample(time, values, accuracy)
                    "accelerometer" -> {
                        if (needAccel) accelerometer += ImuSample(time, values, accuracy)
                        if (startupDetector != null && startup != null && steps.size < 2) {
                            val peak = startupDetector.accept(time, values)
                            if (startupDetector.resetOnLastSample) startup.reset()
                            if (peak != null) startup.accept(peak)
                        }
                    }
                    "step_detector" -> {
                        require(values[0] == 1.0) { "Invalid step event." }
                        steps += time
                        if (steps.size == 2 && startup != null) recovered = startup.before(steps[0], steps[1])
                    }
                    "pressure" -> pressure += ImuSample(time, values, accuracy)
                }
                require(rotation.size + game.size + accelerometer.size + steps.size + pressure.size <= MAX_SAMPLES) {
                    "Recording exceeds the phone preview sample limit. Raw ZIP is saved; export for offline analysis."
                }
            }
        }
        require(counts.values.sum() > 0) { "Empty recording." }
        require(GAME_VECTOR in names || counts.getValue(GAME_VECTOR) == 0L) {
            "Game Rotation Vector events need a sensor description."
        }
        for (sensor in info) {
            val count = counts.getValue(sensor.getString("sensor_type"))
            val available = booleanField(sensor, "available")
            val enabled = booleanField(sensor, "registered")
            require(longField(sensor, "event_count") == count && (!enabled || available) && (count == 0L || enabled)) {
                "Sensor counts or registration disagree with metadata."
            }
        }
        val calibration = metadata.optJSONObject("imu_calibration")?.let {
            ImuCalibration(it.getDouble("heading_offset_deg"), it.getDouble("height_scale"))
        } ?: ImuCalibration()
        val displayAlignment = metadata.optJSONObject("return_navigation")?.optString("display_alignment")
        PdrRecording(start, rotation, accelerometer, steps, registered, synthetic, pressure,
            metadata.optString("session_id", "").takeIf { it.isNotEmpty() },
            metadata.optString("return_reference_session_id", "").takeIf { it.isNotEmpty() },
            recordedStepSource, end, lengthConfig,
            lengthInfo?.optDouble("fallback_m", 0.7) ?: metadata.optJSONObject("live_preview")?.optDouble("step_length_m", 0.7) ?: 0.7,
            calibration, recovered, displayAlignment == ReturnPathAlignment.MODE ||
                displayAlignment == ReturnPathAlignment.HEIGHT_MODE || displayAlignment == GarageReturnTracking.MODE, game)
    }

    private fun longField(json: JSONObject, key: String): Long {
        val value = json.get(key)
        require(value is Long || value is Int) { "Metadata $key must be an integer." }
        return (value as Number).toLong()
    }

    private fun booleanField(json: JSONObject, key: String): Boolean {
        val value = json.get(key)
        require(value is Boolean) { "Metadata $key must be boolean." }
        return value
    }

    /** RFC-style escaped quotes/newlines, including annotations written by CsvSchema. */
    internal fun readRow(reader: PushbackReader): List<String>? {
        val fields = mutableListOf<String>()
        val field = StringBuilder()
        var quoted = false
        var closedQuote = false
        var started = false
        while (true) {
            val code = reader.read()
            if (code == -1) {
                require(!quoted) { "Unterminated CSV quote." }
                return if (!started) null else fields + field.toString()
            }
            started = true
            val char = code.toChar()
            if (quoted) {
                if (char == '"') {
                    val next = reader.read()
                    if (next == '"'.code) field.append('"')
                    else { quoted = false; closedQuote = true; if (next >= 0) reader.unread(next) }
                } else field.append(char)
            } else when (char) {
                ',' -> { fields += field.toString(); field.setLength(0); closedQuote = false }
                '\n', '\r' -> {
                    if (char == '\r') { val next = reader.read(); if (next >= 0 && next != '\n'.code) reader.unread(next) }
                    return fields + field.toString()
                }
                '"' -> { require(field.isEmpty() && !closedQuote) { "Invalid CSV quote." }; quoted = true }
                else -> { require(!closedQuote) { "Unexpected character after CSV quote." }; field.append(char) }
            }
            require(fields.size < 10 && field.length <= 65_536) { "CSV row exceeds schema limits." }
        }
    }
}
