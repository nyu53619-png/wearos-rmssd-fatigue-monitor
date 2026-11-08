package com.example.rmssdwatch.phone

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

class PhoneMainActivity : Activity() {
    private lateinit var store: PhoneMeasurementStore
    private lateinit var measurementsContainer: LinearLayout
    private lateinit var emptyMessage: TextView
    private lateinit var backendAddress: EditText
    private lateinit var backendStatus: TextView
    private var receiverRegistered = false

    private val updateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshMeasurements()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        store = PhoneMeasurementStore(this)
        EventForwarder.flushAsync(this)
        buildScreen()
        refreshMeasurements()
    }

    override fun onStart() {
        super.onStart()
        val filter = IntentFilter(MeasurementListenerService.ACTION_MEASUREMENTS_UPDATED)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(updateReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("DEPRECATION", "UnspecifiedRegisterReceiverFlag")
            registerReceiver(updateReceiver, filter)
        }
        receiverRegistered = true
        refreshMeasurements()
    }

    override fun onStop() {
        if (receiverRegistered) {
            unregisterReceiver(updateReceiver)
            receiverRegistered = false
        }
        super.onStop()
    }

    private fun buildScreen() {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(20))
        }
        val title = TextView(this).apply {
            text = "RMSSD Watch"
            textSize = 26f
            setTextColor(0xFF172554.toInt())
            gravity = Gravity.CENTER_VERTICAL
        }
        val subtitle = TextView(this).apply {
            text = "Measurements received from your watch"
            textSize = 15f
            setPadding(0, dp(6), 0, dp(14))
        }
        val exportButton = Button(this).apply {
            text = "Export measurements CSV"
            setOnClickListener { chooseCsvDestination() }
        }
        val exportEventsButton = Button(this).apply {
            text = "Export research events CSV"
            setOnClickListener { chooseEventCsvDestination() }
        }
        backendAddress = EditText(this).apply {
            hint = "PC private Wi-Fi address, e.g. http://192.168.1.20:8000"
            setSingleLine(true)
            setText(LocalBackend.savedUrl(this@PhoneMainActivity))
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
        }
        val saveBackendButton = Button(this).apply {
            text = "Save local demo backend"
            setOnClickListener {
                runCatching { LocalBackend.saveUrl(this@PhoneMainActivity, backendAddress.text.toString()) }
                    .onSuccess {
                        backendStatus.text = "Backend saved. No cloud; private Wi-Fi only."
                        EventForwarder.flushAsync(this@PhoneMainActivity)
                    }
                    .onFailure { backendStatus.text = it.message ?: "Invalid backend address" }
            }
        }
        val baselineButton = Button(this).apply {
            text = "Calibrate on the watch"
            setOnClickListener {
                backendStatus.text = "Open RMSSDWatch on the watch and tap Start resting baseline."
            }
        }
        backendStatus = TextView(this).apply {
            text = "Watch warnings work without the phone or PC. The private backend is optional for research logs. Prototype only; not diagnosis."
            textSize = 13f
            setPadding(0, dp(4), 0, dp(8))
        }
        emptyMessage = TextView(this).apply {
            text = "No measurements yet. Complete a reading on the watch."
            textSize = 16f
            setPadding(0, dp(18), 0, dp(12))
        }
        measurementsContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        val scrollView = ScrollView(this).apply { addView(measurementsContainer) }

        root.addView(title)
        root.addView(subtitle)
        root.addView(exportButton)
        root.addView(exportEventsButton)
        root.addView(backendAddress)
        root.addView(saveBackendButton)
        root.addView(baselineButton)
        root.addView(backendStatus)
        root.addView(emptyMessage)
        root.addView(
            scrollView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f),
        )
        setContentView(root)
    }

    private fun refreshMeasurements() {
        val measurements = store.load()
        measurementsContainer.removeAllViews()
        if (measurements == null) {
            emptyMessage.text = "Saved measurements cannot be read. Existing data was preserved."
            emptyMessage.visibility = TextView.VISIBLE
            return
        }
        emptyMessage.text = "No measurements yet. Complete a reading on the watch."
        emptyMessage.visibility = if (measurements.isEmpty()) TextView.VISIBLE else TextView.GONE
        measurements.forEach { measurement ->
            val row = TextView(this).apply {
                text = "${formatTimestamp(measurement.timestamp)}\n" +
                    "${measurement.participantId}   ${measurement.heartRateBpm} bpm   ·   RMSSD ${"%.1f".format(Locale.US, measurement.rmssdMs)} ms"
                textSize = 16f
                setTextColor(0xFF111827.toInt())
                setPadding(dp(14), dp(12), dp(14), dp(12))
                setBackgroundColor(0xFFF1F5F9.toInt())
            }
            measurementsContainer.addView(
                row,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(8)
                },
            )
        }
    }

    private fun chooseCsvDestination() {
        val measurements = store.load()
        if (measurements == null) {
            Toast.makeText(this, "Saved measurements cannot be read; no data was changed", Toast.LENGTH_LONG).show()
            return
        }
        if (measurements.isEmpty()) {
            Toast.makeText(this, "No measurements to export yet", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, "rmssd-measurements.csv")
        }
        startActivityForResult(intent, REQUEST_CREATE_CSV)
    }

    private fun chooseEventCsvDestination() {
        val events = PhoneEventStore(this).allEvents()
        if (events == null) {
            Toast.makeText(this, "Event store cannot be read; no data was changed", Toast.LENGTH_LONG).show()
            return
        }
        if (events.isEmpty()) {
            Toast.makeText(this, "No research events to export yet", Toast.LENGTH_SHORT).show()
            return
        }
        val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "text/csv"
            putExtra(Intent.EXTRA_TITLE, "rmssd-watch-events.csv")
        }
        startActivityForResult(intent, REQUEST_CREATE_EVENTS_CSV)
    }

    @Deprecated("Uses the platform document picker result callback")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode !in setOf(REQUEST_CREATE_CSV, REQUEST_CREATE_EVENTS_CSV) || resultCode != RESULT_OK) return
        val uri: Uri = data?.data ?: return
        runCatching {
            contentResolver.openOutputStream(uri)?.bufferedWriter(Charsets.UTF_8)?.use { writer ->
                if (requestCode == REQUEST_CREATE_CSV) {
                    writer.write(csvText(store.load() ?: error("Saved measurements cannot be read")))
                } else {
                    val events = PhoneEventStore(this).allEvents() ?: error("Event store cannot be read")
                    writer.write(PhoneEventCsvExporter.toCsv(events))
                }
            } ?: error("Could not open the selected file")
        }.onSuccess {
            Toast.makeText(this, "CSV saved", Toast.LENGTH_SHORT).show()
        }.onFailure { error ->
            Toast.makeText(this, "Could not save CSV: ${error.localizedMessage}", Toast.LENGTH_LONG).show()
        }
    }

    private fun csvText(measurements: List<PhoneMeasurement>): String = buildString {
        appendLine("participant_id,session_id,timestamp,heart_rate_bpm,rmssd_ms")
        measurements.asReversed().forEach { item ->
            appendLine("${item.participantId},${item.sessionId},${formatIsoUtc(item.timestamp)},${item.heartRateBpm},${"%.1f".format(Locale.US, item.rmssdMs)}")
        }
    }

    private fun formatTimestamp(timestamp: Long): String =
        SimpleDateFormat("EEE, d MMM yyyy · HH:mm:ss", Locale.getDefault()).format(Date(timestamp))

    private fun formatIsoUtc(timestamp: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }.format(Date(timestamp))

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val REQUEST_CREATE_CSV = 4102
        private const val REQUEST_CREATE_EVENTS_CSV = 4103
    }
}
