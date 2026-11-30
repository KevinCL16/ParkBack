package edu.utdallas.parkback

/** Shared contract with analysis/pdr.py; bump the schema version if columns change. */
object CsvSchema {
    const val VERSION = 1
    val columns = listOf(
        "timestamp_ns", "sensor_type", "accuracy", "value_count",
        "value_0", "value_1", "value_2", "value_3", "value_4", "annotation"
    )
    val header: String = columns.joinToString(",")

    fun row(timestampNs: Long, type: String, accuracy: Int, values: FloatArray,
            annotation: String = ""): String {
        require(timestampNs >= 0)
        require(values.size <= 5 && values.all { it.isFinite() })
        return (listOf(timestampNs.toString(), type, accuracy.toString(), values.size.toString()) +
            (0..4).map { values.getOrNull(it)?.toString() ?: "" } + escape(annotation))
            .joinToString(",") + "\n"
    }

    private fun escape(value: String): String =
        if (value.any { it == ',' || it == '"' || it == '\n' || it == '\r' })
            "\"${value.replace("\"", "\"\"")}\"" else value
}
