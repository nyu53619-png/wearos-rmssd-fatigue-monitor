package com.example.rmssdwatch.phone

import android.content.Context
import android.net.Network
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Optional HTTP link to the user's numeric private-LAN PC address; no cloud host is accepted. */
object LocalBackend {
    private const val PREFS = "local_backend"
    private const val KEY_URL = "base_url"

    fun savedUrl(context: Context): String = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString(KEY_URL, "").orEmpty()

    fun saveUrl(context: Context, value: String) {
        val normalized = value.trim().trimEnd('/')
        require(PrivateBackendUrl.isAllowed(normalized)) {
            "Use the PC's numeric private Wi-Fi IPv4 address, for example http://192.168.1.20:8000"
        }
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY_URL, normalized).apply()
    }

    fun post(context: Context, path: String, body: JSONObject, network: Network? = null): JSONObject {
        val base = savedUrl(context)
        require(PrivateBackendUrl.isAllowed(base)) { "Backend disabled. Save your PC's private Wi-Fi URL first." }
        val target = URL(base + path)
        val connection = ((network?.openConnection(target) ?: target.openConnection()) as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 4_000
            readTimeout = 4_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
        }
        try {
            connection.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val stream = if (code in 200..299) connection.inputStream else connection.errorStream
            val text = stream?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code !in 200..299) error("Backend returned HTTP $code: $text")
            return JSONObject(text)
        } finally {
            connection.disconnect()
        }
    }

}
