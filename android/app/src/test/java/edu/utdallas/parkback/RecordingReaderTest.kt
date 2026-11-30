package edu.utdallas.parkback

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.nio.file.Files
import java.io.File
import java.io.PushbackReader
import java.io.StringReader
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

class RecordingReaderTest {
    @get:Rule val temporary = TemporaryFolder()
    private val base = 9_876_543_210_123_456L

    private fun fixture(): File = temporary.newFile().apply {
        outputStream().use { output ->
            requireNotNull(RecordingReaderTest::class.java.getResourceAsStream("/synthetic_l.zip")).use { it.copyTo(output) }
        }
    }

    private fun rewrite(source: File, extra: Pair<String, String>? = null,
                        transform: (String, String) -> String): File {
        val destination = temporary.newFile()
        ZipOutputStream(destination.outputStream()).use { output ->
            ZipFile(source).use { zip ->
                for (entry in zip.entries().asSequence()) {
                    output.putNextEntry(ZipEntry(entry.name))
                    val text = zip.getInputStream(entry).bufferedReader().use { it.readText() }
                    output.write(transform(entry.name, text).toByteArray(Charsets.UTF_8))
                    output.closeEntry()
                }
            }
            extra?.let { (name, content) ->
                output.putNextEntry(ZipEntry(name))
                output.write(content.toByteArray(Charsets.UTF_8))
                output.closeEntry()
            }
        }
        return destination
    }

    @Test fun gpsTestZipRetainsOrdinaryImuPreview() {
        val gpsHeader = "timestamp_ns,latitude_deg,longitude_deg,horizontal_accuracy_m,is_mock\n"
        val file = rewrite(fixture(), "gps.csv" to gpsHeader) { name, text ->
            if (name != "metadata.json") text else JSONObject(text)
                .put("gps", JSONObject().put("provider", "gps").put("fix_count", 0)).toString()
        }
        assertLRoute(PdrReconstructor.reconstruct(RecordingReader.read(file)))
        val inconsistent = rewrite(fixture(), "gps.csv" to gpsHeader) { _, text -> text }
        assertThrows(IllegalArgumentException::class.java) { RecordingReader.read(inconsistent) }
    }

    @Test fun optionalGameRotationStreamSupportsSavedPreviewWithoutChangingItsHeading() {
        val file = rewrite(fixture()) { name, text ->
            if (name == "metadata.json") JSONObject(text).apply {
                getJSONArray("sensors").put(JSONObject().put("sensor_type", "game_rotation_vector")
                    .put("available", true).put("registered", true).put("event_count", 1L))
            }.toString() else text + CsvSchema.row(base, "game_rotation_vector", 3,
                floatArrayOf(0f, 0f, 0.70710677f, 0.70710677f))
        }
        assertLRoute(PdrReconstructor.reconstruct(RecordingReader.read(file)))
    }

    @Test fun historyReplayKeepsTheRecordedDirectionWhileFindingCarReversesIt() {
        val recording = RecordingReader.read(fixture())
        val result = PdrReconstructor.reconstruct(recording)
        val playback = ReturnRoute3D.recorded(recording, result, PdrReconstructor.stepTimes(recording))
        val reverse = ReturnRoute3D.from(recording)
        assertEquals(7.0, playback.nodes.last().eastM, 1e-6)
        assertEquals(7.0, playback.nodes.last().northM, 1e-6)
        assertEquals(-7.0, reverse.nodes.last().eastM, 1e-6)
        assertEquals(-7.0, reverse.nodes.last().northM, 1e-6)
    }

    @Test fun gameRotationEventsNeedMatchingMetadata() {
        val file = rewrite(fixture()) { name, text ->
            if (name == "metadata.json") text else text + CsvSchema.row(base, "game_rotation_vector", 3,
                floatArrayOf(0f, 0f, 0f, 1f))
        }
        assertThrows(IllegalArgumentException::class.java) { RecordingReader.read(file) }
    }

    @Test fun fieldTestsTagExportsAndRetainTheRawRecordingContract() {
        assertNull(RecordingReader.fieldTest(fixture()))
        assertEquals(listOf("O1", "O2"), FieldTestPreset.entries.filter { it.gps }.map { it.code })
        assertEquals(listOf("G-return"), FieldTestPreset.entries.filter { it.isReturn }.map { it.code })
        for (preset in FieldTestPreset.entries) {
            val tagged = rewrite(fixture()) { name, text ->
                if (name == "metadata.json") JSONObject(text).put("field_test", preset.code).toString() else text
            }
            assertEquals(preset, RecordingReader.fieldTest(tagged))
            assertEquals("parkback-${preset.code}-id.zip", preset.exportName("id.zip"))
            assertLRoute(PdrReconstructor.reconstruct(RecordingReader.read(tagged)))
        }
    }

    @Test fun historyKeepsAnOlderUnexportedRecordingAvailableAfterANewSave() {
        val library = temporary.newFolder()
        val older = fixture().copyTo(File(library, "older.zip"))
        val original = older.readBytes()
        assertTrue(older.setLastModified(1_700_000_000_000))
        assertEquals(listOf(older), RecordingReader.history(library).map { it.file })

        val newer = rewrite(fixture()) { name, text ->
            if (name == "metadata.json") JSONObject(text).put("field_test", "O2").toString() else text
        }.copyTo(File(library, "newer.zip"))
        assertTrue(newer.setLastModified(1_700_000_200_000))
        File(library, "interrupted.zip.partial").writeText("incomplete write")
        val damaged = File(library, "damaged.zip").apply { writeText("unreadable metadata") }
        assertTrue(damaged.setLastModified(1_700_000_100_000))

        val history = RecordingReader.history(library)
        assertEquals(listOf(newer, damaged, older), history.map { it.file })
        assertEquals(FieldTestPreset.OUTDOOR_VALIDATION, history.first().preset)
        assertFalse(history[1].metadataAvailable)
        assertTrue(history.last().metadataAvailable)
        assertTrue(history.last().durationSeconds!! > 0)
        assertArrayEquals(original, history.last().file.readBytes())
        assertLRoute(PdrReconstructor.reconstruct(RecordingReader.read(history.last().file)))
    }

    @Test fun gpsCalibrationReadsBothHeadersAndRejectsMisalignedFixes() {
        val header = "timestamp_ns,latitude_deg,longitude_deg,horizontal_accuracy_m,is_mock"
        fun withGps(csv: String, count: Int) = rewrite(fixture(), "gps.csv" to csv) { name, text ->
            if (name != "metadata.json") text else JSONObject(text)
                .put("gps", JSONObject().put("provider", "gps").put("fix_count", count)).toString()
        }
        val line = "${base + 1},32.0,-96.0,4.5,false"
        val expected = listOf(GpsFix(base + 1, 32.0, -96.0, 4.5, false))
        assertEquals(expected, RecordingReader.readGps(withGps("$header\n$line\n", 1)))
        assertEquals(expected, RecordingReader.readGps(
            withGps("$header,altitude_wgs84_m,vertical_accuracy_m\n$line,175.0,6.0\n", 1)))
        for (invalid in listOf(withGps("$header\n$line\n$line\n", 2), withGps("$header\n$line\n", 2),
            withGps("$header\n${base - 1},32.0,-96.0,4.5,false\n", 1), fixture())) {
            assertThrows(IllegalArgumentException::class.java) { RecordingReader.readGps(invalid) }
        }
    }

    @Test fun automaticLengthMetadataRetainsAccelerationAndProvenance() {
        val file = rewrite(fixture()) { name, text ->
            if (name != "metadata.json") text else JSONObject(text).put("step_length", JSONObject()
                .put("algorithm", "amplitude_v1").put("coefficient", 0.5).put("fallback_m", 0.72)
                .put("calibration_session_id", "separate-calibration")).toString()
        }
        val recording = RecordingReader.read(file)
        assertEquals(701, recording.accelerometer.size)
        assertEquals(StepLengthConfig(true,0.5,"separate-calibration"),recording.recordedLengthConfig)
        assertEquals(0.72,recording.recordedStepLengthM,0.0)
        val route = ReturnRoute3D.from(recording)
        assertTrue(route.hasHeight)
        val nav = ReturnNavigator(route)
        var update = nav.update(route.nodes.first(),0.0)
        for ((a,b) in route.nodes.zipWithNext()) {
            val increments = kotlin.math.ceil(ReturnRoute3D.distance(a,b)/0.2).toInt().coerceAtLeast(1)
            for (i in 1..increments) {
                val f=i.toDouble()/increments
                update=nav.update(RouteNode(a.eastM+f*(b.eastM-a.eastM),a.northM+f*(b.northM-a.northM),
                    a.upM!!+f*(b.upM!!-a.upM)),0.0)
            }
        }
        assertTrue(update.nearCar)
        assertEquals(0.0,update.remainingM,1e-7)
    }

    @Test fun syntheticZipPressureRampRetainsVerticalRouteInReversal() {
        val file=rewrite(fixture()) { name,text ->
            if(name!="sensors.csv") text else text.lineSequence().joinToString("\n") { line ->
                val fields=line.split(',').toMutableList()
                if(fields.getOrNull(1)=="pressure") {
                    val seconds=(fields[0].toLong()-base)/1e9
                    val up=((seconds-5)*0.6).coerceIn(0.0,3.0)
                    val altitude=RelativeHeightTracker.altitude(1000.0)+up
                    fields[4]=(1013.25*Math.pow(1-altitude/44330,5.255)).toString()
                    fields.joinToString(",")
                } else line
            }
        }
        val recording=RecordingReader.read(file)
        assertTrue(recording.synthetic)
        val route=ReturnRoute3D.from(recording)
        assertTrue(route.hasHeight)
        assertEquals(0.0,route.nodes.first().upM!!,1e-8)
        assertTrue(route.nodes.last().upM!!< -2.9)
        assertEquals(-7.0,route.nodes.last().eastM,1e-8)
        assertEquals(-7.0,route.nodes.last().northM,1e-8)
    }

    private fun assertLRoute(result: PdrResult) {
        assertTrue(result.synthetic)
        assertEquals(20, result.stepCount)
        assertEquals(14.0, result.distanceM, 1e-10)
        assertEquals(0.0, result.points[10].eastM, 1e-8)
        assertEquals(7.0, result.points[10].northM, 1e-8)
        assertEquals(7.0, result.points.last().eastM, 1e-8)
        assertEquals(7.0, result.points.last().northM, 1e-8)
        for (i in 0 until 20) assertEquals(base + 1_000_000_000L + i * 600_000_000L, result.points[i + 1].timestampNs)
    }

    @Test fun sharedPythonFixtureReconstructsOnJvm() {
        val recording = RecordingReader.read(fixture())
        assertEquals(base, recording.startNs)
        assertEquals(701, recording.rotation.size)
        assertTrue(recording.accelerometer.isEmpty()) // Avoid retaining unused high-rate streams on phone.
        val result = PdrReconstructor.reconstruct(recording)
        assertEquals("step_detector", result.stepSource)
        assertLRoute(result)
    }

    @Test fun sameFixtureAlsoReconstructsUsingAccelerometerOverride() {
        val recording = RecordingReader.read(fixture(), forceAccelerometer = true)
        assertEquals(701, recording.accelerometer.size)
        val result = PdrReconstructor.reconstruct(recording, forceAccelerometer = true)
        assertEquals("accelerometer", result.stepSource)
        assertLRoute(result)
    }

    @Test fun missingDetectorAutomaticallyUsesAcceleration() {
        val file = rewrite(fixture()) { name, text ->
            if (name == "sensors.csv") text.lineSequence().filterNot { it.contains(",step_detector,") }.joinToString("\n")
            else JSONObject(text).apply {
                val sensors = getJSONArray("sensors")
                for (i in 0 until sensors.length()) sensors.getJSONObject(i).let { sensor ->
                    if (sensor.getString("sensor_type") == "step_detector") {
                        sensor.put("available", false).put("registered", false).put("event_count", 0)
                    }
                }
            }.toString()
        }
        val result = PdrReconstructor.reconstruct(RecordingReader.read(file))
        assertEquals("accelerometer", result.stepSource)
        assertLRoute(result)
    }

    @Test fun changedStepLengthScalesPreviewWithoutModifyingZip() {
        val file = fixture()
        val original = file.readBytes()
        val result = PdrReconstructor.reconstruct(RecordingReader.read(file), 1.0)
        assertEquals(10.0, result.points.last().eastM, 1e-8)
        assertEquals(10.0, result.points.last().northM, 1e-8)
        assertArrayEquals(original, file.readBytes())
    }

    @Test fun rejectsTruncatedCountsAndIncompleteSessions() {
        val source = fixture()
        val truncated = rewrite(source) { name, text ->
            if (name == "sensors.csv") text.lineSequence().filterNot { it.contains(",step_detector,") }.joinToString("\n") else text
        }
        assertThrows(IllegalArgumentException::class.java) { RecordingReader.read(truncated) }
        val incomplete = rewrite(source) { name, text ->
            if (name == "metadata.json") JSONObject(text).put("complete", false).toString() else text
        }
        assertThrows(IllegalArgumentException::class.java) { RecordingReader.read(incomplete) }
    }

    @Test fun rejectsFloatMetadataTimestampsBeforePrecisionCanBeLost() {
        val file = rewrite(fixture()) { name, text ->
            if (name == "metadata.json") JSONObject(text).put("start_elapsed_realtime_ns", base.toDouble()).toString() else text
        }
        assertThrows(IllegalArgumentException::class.java) { RecordingReader.read(file) }
    }

    @Test fun rejectsInvalidEventValuesAndMissingRotation() {
        val source = fixture()
        val invalid = rewrite(source) { name, text ->
            if (name == "sensors.csv") text.replace(",accelerometer,3,3,0.0,", ",accelerometer,3,3,NaN,") else text
        }
        assertThrows(IllegalArgumentException::class.java) { RecordingReader.read(invalid) }
        val original = RecordingReader.read(source)
        assertThrows(IllegalArgumentException::class.java) { PdrReconstructor.reconstruct(original.copy(rotation = emptyList())) }
    }

    @Test fun readsQuotedMultilineAnnotationsAndEmptyColumns() {
        val csv = CsvSchema.row(base, "annotation", -1, floatArrayOf(), "turn, \"left\"\nnow")
        val row = RecordingReader.readRow(PushbackReader(StringReader(csv), 1))!!
        assertEquals(10, row.size)
        assertEquals(base.toString(), row[0])
        assertEquals("", row[8])
        assertEquals("turn, \"left\"\nnow", row[9])
    }

    @Test fun optionalHeightAndReturnMetadataKeepVersionOneAndPressureSamples() {
        val id = "12345678-1234-1234-1234-123456789abc"
        val source = rewrite(fixture()) { name, text ->
            if (name == "metadata.json") JSONObject(text).put("return_reference_session_id", id)
                .put("relative_height", JSONObject().put("algorithm", "baro_delta_v1").put("requires_floor_height", false)).toString()
            else text
        }
        val recording = RecordingReader.read(source)
        assertEquals(id, recording.returnReferenceSessionId)
        assertEquals(71, recording.pressure.size)
        assertEquals(base + 14_000_000_000L, recording.endNs!!)
        assertTrue(PdrReconstructor.reconstruct(recording).height!!.calibrated)
    }

    @Test fun resolvesOriginalPrivateZipFromExistingReturnMetadata() {
        val id = "6fa2af4b-16cd-4ee3-a4b6-0d6656e624d9"
        val original = rewrite(fixture()) { name, text ->
            if (name == "metadata.json") JSONObject(text).put("session_id", id).toString() else text
        }
        val linked = File(original.parentFile, "$id.zip")
        Files.move(original.toPath(), linked.toPath())
        val returning = rewrite(fixture()) { name, text ->
            if (name == "metadata.json") JSONObject(text).put("return_reference_session_id", id).toString() else text
        }
        assertEquals(linked, RecordingReader.linkedOutboundZip(returning))
        assertNull(RecordingReader.linkedOutboundZip(linked))
    }

    @Test fun rejectsMissingAndMalformedOutboundReferences() {
        for (id in listOf("6fa2af4b-16cd-4ee3-a4b6-0d6656e624d9", "../unrelated")) {
            val returning = rewrite(fixture()) { name, text ->
                if (name == "metadata.json") JSONObject(text).put("return_reference_session_id", id).toString() else text
            }
            assertThrows(IllegalArgumentException::class.java) { RecordingReader.linkedOutboundZip(returning) }
        }
    }
}
