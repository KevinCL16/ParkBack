package edu.utdallas.parkback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class LearnedStepModelTest {
    private val profile = """
        {"algorithm":"supervised_ridge_v1","features":["cadence_hz","amplitude_quarter_power"],
        "defaults":[2,1.5],"scales":[0.5,0.25],"weights":[0.7,0.1,0.05],"bounds_m":[0.35,1.10]}
    """.trimIndent()

    @Test fun predictsFromBothFeaturesAndUsesFixedFallbackForGaps() {
        val model = LearnedStepModel.fromJson(profile)
        assertEquals(.75, model.predict(.5, 1.75, .741), 1e-12)
        assertEquals(.85, model.predict(.4, 1.75, .741), 1e-12)
        assertEquals(.741, model.predict(1.4, 1.75, .741), 1e-12)
        assertEquals(.741, model.predict(.5, null, .741), 1e-12)
        assertEquals(1.10, model.predict(.5, 12.0, .741), 1e-12)
    }

    @Test fun checksFeatureScalesDuringProfileLoad() {
        assertThrows(IllegalArgumentException::class.java) {
            LearnedStepModel.fromJson(profile.replace("\"scales\":[0.5,0.25]", "\"scales\":[0,0.25]"))
        }
    }
}
