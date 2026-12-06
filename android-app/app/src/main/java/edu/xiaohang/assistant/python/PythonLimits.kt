package edu.xiaohang.assistant.python

/** Limits for one local run, shared by both execution entry points. */
data class PythonLimits(val timeoutSeconds: Int = 8, val outputChars: Int = 8192) {
    init {
        require(timeoutSeconds in TIME_RANGE && outputChars in OUTPUT_RANGE)
    }

    companion object {
        val TIME_RANGE = 1..30
        val OUTPUT_RANGE = 256..32768
    }
}
