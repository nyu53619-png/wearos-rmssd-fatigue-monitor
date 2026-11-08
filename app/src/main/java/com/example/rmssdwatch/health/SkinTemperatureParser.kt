package com.example.rmssdwatch.health

import com.samsung.android.service.health.tracking.data.DataPoint
import com.samsung.android.service.health.tracking.data.ValueKey

/** Samsung reports contacted-object and ambient temperatures in Celsius; object temperature is not core body temperature. */
data class SkinTemperatureSnapshot(val skinCelsius: Double?, val ambientCelsius: Double?)

object SkinTemperatureParser {
    fun parse(point: DataPoint): SkinTemperatureSnapshot? {
        val status = point.getValue(ValueKey.SkinTemperatureSet.STATUS) ?: return null
        if (status != 0) return null
        val skin = point.getValue(ValueKey.SkinTemperatureSet.OBJECT_TEMPERATURE)?.toDouble()
            ?.takeIf { it.isFinite() }
        val ambient = point.getValue(ValueKey.SkinTemperatureSet.AMBIENT_TEMPERATURE)?.toDouble()
            ?.takeIf { it.isFinite() }
        return if (skin != null || ambient != null) SkinTemperatureSnapshot(skin, ambient) else null
    }
}
