package com.karoopoc

import android.Manifest
import android.app.Activity
import android.app.ActivityOptions
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.transition.Slide
import android.transition.TransitionManager
import android.view.View
import android.widget.Button
import android.widget.TextView
import com.karoopoc.dji.CameraConnectionState
import com.karoopoc.dji.DjiCameraController
import com.karoopoc.dji.DjiCameraState
import com.karoopoc.dji.DjiSettings

/** Replays setup without resetting pairing, defaults, or any saved setting. */
class SetupActivity : DetailActivity() {
    private enum class Page { CONNECT, CAMERA, RIDE, AUTOMATION, WIDGETS }
    private var page = Page.CONNECT
    private var cancelObservation: (() -> Unit)? = null
    private val handler = Handler(Looper.getMainLooper())
    private var searchingUntil = 0L
    private lateinit var search: Button
    private lateinit var summary: TextView
    private var permissionGranted = false
    private var pendingSearch = false
    private var connectionRequested = false
    private var waitingForForget = false
    private var retryAvailable = false
    private var searchAfterForget = false
    private val forgetTimeout = Runnable {
        if (waitingForForget && !isFinishing) {
            retryAvailable = true
            renderConnection(DjiCameraController.state())
        }
    }
    private var permissionDenied = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        page = savedInstanceState?.getString("page")?.let { name -> Page.entries.find { it.name == name } } ?: Page.CONNECT
        searchingUntil = savedInstanceState?.getLong("searchingUntil") ?: 0L
        connectionRequested = savedInstanceState?.getBoolean("connectionRequested") ?: false
        pendingSearch = savedInstanceState?.getBoolean("pendingSearch") ?: false
        waitingForForget = savedInstanceState?.getBoolean("waitingForForget")
            ?: intent.getBooleanExtra(EXTRA_AFTER_FORGET, false)
        searchAfterForget = savedInstanceState?.getBoolean("searchAfterForget") ?: false
        retryAvailable = savedInstanceState?.getBoolean("retryAvailable") ?: false
        permissionDenied = savedInstanceState?.getBoolean("permissionDenied") ?: false
        showPage()
        if (waitingForForget || stalePairing(DjiCameraController.state())) {
            waitingForForget = true
            if (!retryAvailable) handler.postDelayed(forgetTimeout, FORGET_TIMEOUT_MS)
            renderConnection(DjiCameraController.state())
        }
        if (hasPermissions()) observeCamera()
    }

    override fun onResume() {
        super.onResume()
        if (hasPermissions()) observeCamera()
        ui.refresh()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        currentFocus?.clearFocus()
        outState.putString("page", page.name)
        outState.putLong("searchingUntil", searchingUntil)
        outState.putBoolean("connectionRequested", connectionRequested)
        outState.putBoolean("pendingSearch", pendingSearch)
        outState.putBoolean("waitingForForget", waitingForForget)
        outState.putBoolean("searchAfterForget", searchAfterForget)
        outState.putBoolean("retryAvailable", retryAvailable)
        outState.putBoolean("permissionDenied", permissionDenied)
        super.onSaveInstanceState(outState)
    }

    override fun onDestroy() {
        cancelObservation?.invoke()
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBackPressed() {
        if (page == Page.CONNECT) super.onBackPressed()
        else { currentFocus?.clearFocus(); page = Page.entries[page.ordinal - 1]; showPage(back = true) }
    }

    private fun next() {
        currentFocus?.clearFocus()
        page = Page.entries[page.ordinal + 1]
        showPage()
    }

    private fun button(label: Int, action: () -> Unit) = Button(this).apply {
        text = getString(label)
        isAllCaps = false
        textSize = 19f
        minHeight = ui.dp(53)
        setOnClickListener { action() }
    }

    private fun showPage(back: Boolean = false) {
        if (body.isLaidOut) TransitionManager.beginDelayedTransition(body, Slide(if (back) Gravity.START else Gravity.END))
        body.removeAllViews()
        // A fresh binding set prevents listeners retaining removed setup pages.
        ui = SettingsViews(this)
        findViewById<android.widget.ScrollView>(R.id.article_scroll)?.scrollTo(0, 0)
        when (page) {
            Page.CONNECT -> {
                body.addView(android.widget.ImageView(this).apply {
                    setImageResource(R.drawable.aerocam_pairing)
                    imageTintList = android.content.res.ColorStateList.valueOf(ui.palette.textPrimary)
                    scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, android.widget.LinearLayout.LayoutParams(ui.dp(100), ui.dp(80)).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                    bottomMargin = ui.dp(12)
                })
                body.addView(ui.text(getString(R.string.app_name), 24f, true).apply {
                    gravity = Gravity.CENTER
                }, ui.fullWidthParams(bottomMargin = ui.dp(12)))
                body.addView(ui.secondaryText(getString(R.string.pairing_subtitle)).apply {
                    textSize = 17f
                    gravity = Gravity.CENTER
                }, ui.fullWidthParams(bottomMargin = ui.dp(20)))
                body.addView(ui.secondaryText(getString(R.string.setup_care)).apply {
                    gravity = Gravity.CENTER
                    setTypeface(typeface, android.graphics.Typeface.ITALIC)
                }, ui.fullWidthParams(bottomMargin = ui.dp(14)))
                search = button(R.string.pairing_search) { requestSearch() }.apply {
                    setTextColor(getColor(R.color.white))
                    backgroundTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.dji_surface_selector))
                }
                body.addView(search, ui.fullWidthParams(bottomMargin = ui.dp(12)))
                summary = ui.secondaryText("").apply { visibility = View.GONE }
                body.addView(summary, ui.fullWidthParams(bottomMargin = ui.dp(12)))
                val instructions = ui.group(body, getString(R.string.pairing_connect_camera))
                listOf(R.string.pairing_step_1, R.string.pairing_step_2, R.string.pairing_step_3, R.string.pairing_step_4).forEach {
                    instructions.addView(ui.secondaryText(getString(it)), ui.fullWidthParams(bottomMargin = ui.dp(10)))
                }
                body.addView(ui.secondaryText(getString(R.string.dji_independence_notice)).apply { textSize = 11f }, ui.fullWidthParams(topMargin = ui.dp(12)))
                renderConnection(DjiCameraController.state())
            }
            Page.CAMERA -> {
                body.addView(HelpContent.render(this, HelpContent.load(this, "recommended-camera-setup.md"), ui.palette, ui::dp))
                ui.standby(body)
                body.addView(button(R.string.continue_setup) { next() }, ui.fullWidthParams())
            }
            Page.RIDE -> {
                body.addView(HelpContent.render(this, HelpContent.load(this, "get-ready-for-a-ride.md"), ui.palette, ui::dp))
                body.addView(button(R.string.continue_setup) { next() }, ui.fullWidthParams())
            }
            Page.AUTOMATION -> {
                ui.automation(body)
                body.addView(button(R.string.continue_setup) { next() }, ui.fullWidthParams())
            }
            Page.WIDGETS -> {
                body.addView(ui.text(getString(R.string.setup_ready), 24f, true), ui.fullWidthParams(bottomMargin = ui.dp(12)))
                body.addView(ui.text(getString(R.string.setup_ready_summary)), ui.fullWidthParams(bottomMargin = ui.dp(16)))
                body.addView(ui.action(getString(R.string.help_widgets)) { HelpActivity.open(this, "different-widgets.md") }, ui.fullWidthParams())
                body.addView(button(R.string.finish_setup) { finishAfterTransition() }, ui.fullWidthParams())
            }
        }
    }

    private fun observeCamera() {
        permissionGranted = true
        if (cancelObservation == null) cancelObservation = DjiCameraController.observe(this, ::renderConnection)
    }

    private fun requestSearch() {
        if (!hasPermissions()) {
            pendingSearch = true
            requestPermissions(requiredPermissions(), PERMISSION_REQUEST)
            return
        }
        val state = DjiCameraController.state()
        if (waitingForForget || stalePairing(state)) {
            // A timeout enables a retry, never permission to use the old connection.
            waitingForForget = true
            searchAfterForget = true
            retryAvailable = false
            connectionRequested = false
            search.isEnabled = false
            summary.visibility = View.GONE
            handler.removeCallbacks(forgetTimeout)
            handler.postDelayed(forgetTimeout, FORGET_TIMEOUT_MS)
            DjiCameraController.forget(this)
            observeCamera()
            return
        }
        observeCamera()
        connectionRequested = true
        permissionDenied = false
        searchingUntil = SystemClock.elapsedRealtime() + 10_000L
        search.text = getString(R.string.pairing_searching)
        search.isEnabled = false
        if (state.configured && paired()) DjiCameraController.connect(this)
        else {
            OnboardingActivity.prepare(this)
            DjiCameraController.discover(this)
        }
        handler.postDelayed({ renderConnection(DjiCameraController.state()) }, 10_000L)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != PERMISSION_REQUEST) return
        permissionGranted = grantResults.isNotEmpty() && grantResults.all { it == PackageManager.PERMISSION_GRANTED }
        permissionDenied = !permissionGranted
        if (permissionGranted) {
            observeCamera()
            if (pendingSearch) requestSearch()
        } else if (::summary.isInitialized) {
            summary.text = getString(R.string.ble_permissions_denied)
            summary.visibility = View.VISIBLE
        }
        pendingSearch = false
    }

    private fun paired() = DjiSettings.hasPairedCamera(DjiSettings.preferences(this))

    private fun stalePairing(state: DjiCameraState) =
        (state.configured || state.connection == CameraConnectionState.CONNECTED) && !paired()

    private fun renderConnection(snapshot: DjiCameraState) {
        if (page != Page.CONNECT || !::search.isInitialized || isFinishing) return
        // Queued observer snapshots can predate the service's latest publication.
        val state = DjiCameraController.state()
        if (!waitingForForget && snapshot != state) return
        if (!waitingForForget && stalePairing(state)) {
            connectionRequested = false
            waitingForForget = true
            retryAvailable = true
        }
        if (waitingForForget) {
            if (state.configured || state.connection != CameraConnectionState.NOT_CONFIGURED || paired()) {
                search.text = getString(R.string.pairing_search)
                search.isEnabled = retryAvailable
                summary.setText(R.string.setup_search_timeout)
                summary.visibility = if (retryAvailable) View.VISIBLE else View.GONE
                if (retryAvailable) searchAfterForget = false
                return
            }
            handler.removeCallbacks(forgetTimeout)
            waitingForForget = false
            retryAvailable = false
            summary.visibility = View.GONE
            if (searchAfterForget) {
                searchAfterForget = false
                requestSearch()
                return
            }
        }
        val connecting = state.connection == CameraConnectionState.CONNECTING
        val searching = state.connection == CameraConnectionState.SEARCHING
        val latched = SystemClock.elapsedRealtime() < searchingUntil && !state.configured
        val connected = state.connection == CameraConnectionState.CONNECTED
        if (connecting || connected) searchingUntil = 0L
        // A stale connected snapshot during Forget must not bypass the Search screen.
        if (connected && connectionRequested && !isFinishing) {
            startActivity(Intent(this, OnboardingActivity::class.java)
                .putExtra("replay", true).putExtra("paired", true))
            finish()
            return
        }
        search.text = getString(when {
            connecting -> R.string.pairing_accept
            searching && state.lastMessage.contains("found", ignoreCase = true) -> R.string.pairing_found
            searching || latched -> R.string.pairing_searching
            state.configured -> R.string.connect_known_dji
            else -> R.string.pairing_search
        })
        search.isEnabled = !connecting && !searching && !latched && !connected && !state.diagnosticConnectionPaused
        val message = when {
            permissionDenied -> R.string.ble_permissions_denied
            connecting -> R.string.pairing_accept
            searching && state.lastMessage.contains("found", ignoreCase = true) -> R.string.pairing_accept
            else -> 0
        }
        summary.text = if (message == 0) "" else getString(message)
        summary.visibility = if (message == 0) View.GONE else View.VISIBLE
    }

    private fun requiredPermissions() = if (Build.VERSION.SDK_INT >= 31) arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        else arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun hasPermissions(): Boolean = requiredPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }.also { permissionGranted = it }

    companion object {
        private const val FORGET_TIMEOUT_MS = 2_000L
        private const val PERMISSION_REQUEST = 1002
        private const val EXTRA_AFTER_FORGET = "afterForget"
        fun open(activity: Activity, afterForget: Boolean = false) {
            activity.currentFocus?.clearFocus()
            val intent = Intent(activity, SetupActivity::class.java).putExtra(EXTRA_AFTER_FORGET, afterForget)
            activity.startActivity(intent, ActivityOptions.makeSceneTransitionAnimation(activity).toBundle())
        }
    }
}
