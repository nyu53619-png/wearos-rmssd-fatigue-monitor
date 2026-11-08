package com.example.rmssdwatch.health

import kotlin.math.pow
import kotlin.math.sqrt

/** Calculates the root mean square of successive differences between IBI values. */
object RmssdCalculator {
    fun fromIbiMilliseconds(ibiMilliseconds: List<Int>): Double? {
        if (ibiMilliseconds.size < 2) return null
        val squaredDifferences = ibiMilliseconds
            .zipWithNext { first, second -> (second - first).toDouble().pow(2) }
        return sqrt(squaredDifferences.average())
    }
}
