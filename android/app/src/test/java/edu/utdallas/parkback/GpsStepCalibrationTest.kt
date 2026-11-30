package edu.utdallas.parkback

import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Locale

class GpsStepCalibrationTest {
    private val second = 1_000_000_000L
    private val base = 9_876_543_210_123_456L

    private fun fix(time: Int, east: Double, north: Double) = GpsFix(base + time * second,
        Math.toDegrees(north / 6_371_000), Math.toDegrees(east / 6_371_000), 3.0, false)

    private fun steps() = PdrRecording(base, emptyList(), emptyList(),
        (0..160).map { base + it * second / 2 }, true, endNs = base + 80 * second)

    @Test fun recalibratesOnBothSidesOfATurnAndCountsEachStepOnce() {
        val fixes = (0..80).map { t ->
            fix(t, 1.4 * t.coerceAtMost(30), 1.4 * (t - 30).coerceAtLeast(0))
        }
        val result = GpsStepCalibration.estimate(steps(), fixes)
        assertEquals(3, result.spans.size)
        assertEquals(120, result.steps)
        assertEquals(0.7, result.metresPerStep, 0.000001)
        assertTrue(result.spans.any { it.endNs <= base + 30 * second })
        assertTrue(result.spans.any { it.startNs >= base + 30 * second })
        assertTrue(result.spans.zipWithNext().all { (a, b) -> a.endNs <= b.startNs })
    }

    @Test fun rejectsUnreliableOrInterruptedReference() {
        val fixes = (0..80).map { t -> fix(t, 1.4 * t, 0.0) }
        for (track in listOf(fixes.map { it.copy(accuracyM = 12.0) }, fixes.map { it.copy(mock = true) },
            fixes.filterIndexed { index, _ -> index % 4 == 0 }, fixes.map { it.copy(longitude = 0.0) })) {
            assertThrows(IllegalArgumentException::class.java) { GpsStepCalibration.estimate(steps(), track) }
        }
        val interrupted = steps().let { recording -> recording.copy(steps = recording.steps.filter {
            (it - base) % (10 * second) < 6 * second
        }) }
        assertThrows(IllegalArgumentException::class.java) { GpsStepCalibration.estimate(interrupted, fixes) }
        assertThrows(IllegalArgumentException::class.java) {
            GpsStepCalibration.estimate(steps().copy(detectorRegistered = false), fixes)
        }
    }

    @Test fun reportsMissingWeakAndStaleFixesDistinctly() {
        fun status(age: Long?, accuracy: Double?, mock: Boolean = false, provider: String = "listening") =
            GpsStepCalibration.fixStatus(provider, age, accuracy, mock)
        assertTrue(status(null, null).startsWith("GPS waiting"))
        assertTrue(status(second, 8.0).startsWith("GPS ready"))
        assertTrue(status(second, 8.1).startsWith("GPS weak"))
        assertTrue(status(3 * second + 1, 4.0).startsWith("GPS signal lost"))
        assertTrue(status(second, 4.0, true).startsWith("GPS simulated"))
        assertTrue(status(second, 4.0, provider = "provider_disabled").startsWith("GPS off"))
        assertTrue(status(second, 4.0, provider = "permission_denied").contains("Precise location"))
    }

    @Test fun replaysLocalDevelopmentZipsWhenProvided() {
        val recordings = System.getenv("PARKBACK_GPS_DEVELOPMENT_ZIPS").orEmpty()
            .split(File.pathSeparatorChar).filter { it.isNotBlank() }
        assumeTrue(recordings.isNotEmpty())
        for (path in recordings) {
            val file = File(path)
            val imu = RecordingReader.read(file)
            val fixes = RecordingReader.readGps(file)
            val result = GpsStepCalibration.estimate(imu, fixes)
            val usable = fixes.count { !it.mock && it.accuracyM <= GpsStepCalibration.MAX_ACCURACY_M }
            println(String.format(Locale.US,
                "GPS_STEP %s %d/%d fixes; %d/%d steps; %.3f m; %d segments; %.4f m/step",
                imu.sessionId, usable, fixes.size, result.steps, imu.steps.size, result.metres,
                result.spans.size, result.metresPerStep))
            for (span in result.spans) {
                println(String.format(Locale.US, "GPS_SPAN %.2f–%.2f s, %.3f m, %d steps, %.4f m/step",
                    (span.startNs - imu.startNs) / 1e9, (span.endNs - imu.startNs) / 1e9,
                    span.metres, span.steps, span.metresPerStep))
            }
        }
    }
}
