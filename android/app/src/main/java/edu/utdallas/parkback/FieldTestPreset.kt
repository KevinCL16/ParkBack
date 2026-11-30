package edu.utdallas.parkback

enum class FieldTestPreset(val code: String, val title: String, val gps: Boolean, val guidance: String) {
    OUTDOOR_CALIBRATION("O1", "室外校准", true, "走一两分钟，至少两段直走各 20 秒。保存后自动算步长。"),
    OUTDOOR_VALIDATION("O2", "室外验证", true, "换条路线，走两三分钟，回到同一个起点。"),
    GARAGE_OUTBOUND("G-out", "车库去程", false, "从停车点走到出口，记住出口的地面标记。"),
    GARAGE_RETURN("G-return", "车库返程", false, "在同一个出口标记处面对来路，沿去程走回车。");

    val isReturn get() = this == GARAGE_RETURN
    val usesGarageHeading get() = this == GARAGE_OUTBOUND || this == GARAGE_RETURN

    fun exportName(fileName: String) = "parkback-$code-$fileName"

    companion object {
        fun fromCode(code: String?) = entries.firstOrNull { it.code == code }
        const val PREFERENCES = "field_test"
        const val OUTBOUND_FILE = "garage_outbound_file"
    }
}
