package edu.utdallas.parkback

import org.junit.Assert.*
import org.junit.Test

class CsvSchemaTest {
    @Test fun preservesNanosecondIntegerAndMissingComponents() {
        assertEquals("9876543210123456,step_detector,3,1,1.0,,,,,\n",
            CsvSchema.row(9876543210123456L, "step_detector", 3, floatArrayOf(1f)))
        assertEquals(10, CsvSchema.header.split(',').size)
    }

    @Test fun quotesAnnotations() {
        assertEquals("1,annotation,-1,0,,,,,,\"turn, \"\"left\"\"\"\n",
            CsvSchema.row(1, "annotation", -1, floatArrayOf(), "turn, \"left\""))
    }

    @Test(expected = IllegalArgumentException::class)
    fun refusesNonFiniteValues() { CsvSchema.row(0, "accelerometer", 0, floatArrayOf(Float.NaN)) }
}
