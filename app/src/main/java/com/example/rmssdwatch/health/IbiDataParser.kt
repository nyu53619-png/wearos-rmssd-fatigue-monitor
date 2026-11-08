package com.example.rmssdwatch.health

object IbiDataParser {
    fun validValues(values: List<Int>?, statuses: List<Int>?): List<Int> {
        if (values == null || statuses == null) return emptyList()
        return values.zip(statuses)
            .filter { (value, status) -> status == 0 && value > 0 }
            .map { (value, _) -> value }
    }
}
