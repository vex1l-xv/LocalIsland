package com.local.island

import android.accessibilityservice.AccessibilityService
import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.app.Notification
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.*
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.media.MediaMetadata
import android.media.session.*
import android.net.*
import android.os.*
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.*
import android.view.accessibility.AccessibilityEvent
import android.view.WindowManager.LayoutParams as LP
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.*
import androidx.savedstate.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.abs
import kotlin.math.sign

class Owner : LifecycleOwner, ViewModelStoreOwner, SavedStateRegistryOwner {
    private val registry = LifecycleRegistry(this)
    private val saved = SavedStateRegistryController.create(this)
    override val lifecycle: Lifecycle get() = registry
    override val viewModelStore = ViewModelStore()
    override val savedStateRegistry get() = saved.savedStateRegistry
    init { saved.performRestore(null); registry.currentState = Lifecycle.State.RESUMED }
    fun destroy() { registry.currentState = Lifecycle.State.DESTROYED; viewModelStore.clear() }
}

class IslandService : NotificationListenerService() {
    private val wm by lazy { getSystemService(WindowManager::class.java) }
    private val sessions by lazy { getSystemService(MediaSessionManager::class.java) }
    private val net by lazy { getSystemService(ConnectivityManager::class.java) }
    private var scope: CoroutineScope? = null
    private var owner: Owner? = null
    private var visual: ComposeView? = null
    private var proxy: View? = null
    private var wifiUp = false
    private val watched = mutableMapOf<MediaController, MediaController.Callback>()

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun btAllowed() = Build.VERSION.SDK_INT < 31 ||
        checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    private fun params(w: Int, h: Int, flags: Int) = LP(
        dp(w), dp(h), LP.TYPE_APPLICATION_OVERLAY, LP.FLAG_NOT_FOCUSABLE or flags, PixelFormat.TRANSLUCENT
    ).apply { gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL; y = dp(4) }

    private val sessionListener = MediaSessionManager.OnActiveSessionsChangedListener { watch(it.orEmpty()) }

    private val receiver = object : BroadcastReceiver() {
        @Suppress("DEPRECATION")
        @SuppressLint("MissingPermission")
        override fun onReceive(c: Context, i: Intent) {
            val level = getSystemService(BatteryManager::class.java)
                .getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            when (i.action) {
                Intent.ACTION_POWER_CONNECTED -> Island.show(Item.Msg("Charging", "$level%"))
                Intent.ACTION_POWER_DISCONNECTED -> Island.show(Item.Msg("Unplugged", "$level%"))
                Intent.ACTION_BATTERY_LOW -> Island.show(Item.Msg("Battery low", "$level%"))
                BluetoothAdapter.ACTION_STATE_CHANGED -> {
                    if (!btAllowed()) return
                    when (i.getIntExtra(BluetoothAdapter.EXTRA_STATE, -1)) {
                        BluetoothAdapter.STATE_ON -> Island.show(Item.Msg("Bluetooth", "On"))
                        BluetoothAdapter.STATE_OFF -> Island.show(Item.Msg("Bluetooth", "Off"))
                    }
                }
                BluetoothDevice.ACTION_ACL_CONNECTED, BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    if (!btAllowed()) return
                    val d = if (Build.VERSION.SDK_INT >= 33)
                        i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
                    else i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE)
                    val on = i.action == BluetoothDevice.ACTION_ACL_CONNECTED
                    Island.show(Item.Msg(if (on) "Bluetooth connected" else "Bluetooth disconnected",
                        d?.name ?: "Device"))
                }
            }
        }
    }

    private fun setWifi(up: Boolean) {
        if (up == wifiUp) return
        wifiUp = up
        Island.show(Item.Msg(if (up) "Wi-Fi connected" else "Wi-Fi lost", "Tap for settings", true))
    }

    private val wifi = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: Network) = setWifi(true)
        override fun onLost(n: Network) = setWifi(false)
    }

    @SuppressLint("MissingPermission")
    private fun showInitialStatus() {
        wifiUp = net.getNetworkCapabilities(net.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        val bt = if (adapter == null || !btAllowed()) null else when {
            !adapter.isEnabled -> "off"
            listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET).any {
                adapter.getProfileConnectionState(it) == BluetoothProfile.STATE_CONNECTED
            } -> "connected"
            else -> "on"
        }
        val text = "Wi-Fi " + (if (wifiUp) "connected" else "off") + (bt?.let { " · BT $it" } ?: "")
        Island.show(Item.Msg("Status", text, true))
    }

    override fun onListenerConnected() {
        if (scope != null) return
        val s = CoroutineScope(SupervisorJob() + Dispatchers.Main).also { scope = it }
        s.launch {
            while (!Settings.canDrawOverlays(this@IslandService)) delay(1000)
            attach(s)
        }
    }

    private fun attach(s: CoroutineScope) {
        val o = Owner().also { owner = it }
        val view = ComposeView(this).apply {
            setViewTreeLifecycleOwner(o)
            setViewTreeViewModelStoreOwner(o)
            setViewTreeSavedStateRegistryOwner(o)
            setContent { Pill() }
            setOnTouchListener { _, e ->
                if (e.action == MotionEvent.ACTION_OUTSIDE) Island.expanded = false
                false
            }
        }
        val main = params(360, 176, LP.FLAG_NOT_TOUCHABLE or LP.FLAG_WATCH_OUTSIDE_TOUCH)
        val touch = params(1, 1, 0)
        val p = View(this).apply { setOnTouchListener(gestures()) }
        wm.addView(view, main)
        wm.addView(p, touch)
        visual = view
        proxy = p

        s.launch {
            snapshotFlow { Triple(Island.item, Island.expanded, Island.hidden) }.collect { (item, open, hidden) ->
                val expanded = open && item is Item.Media
                view.visibility = if (hidden) View.GONE else View.VISIBLE
                p.visibility = if (hidden || expanded || item == null) View.GONE else View.VISIBLE
                main.flags = if (expanded) main.flags and LP.FLAG_NOT_TOUCHABLE.inv()
                    else main.flags or LP.FLAG_NOT_TOUCHABLE
                // Android 12+ only passes touches through overlays at or below this opacity
                main.alpha = if (expanded) 1f else 0.8f
                wm.updateViewLayout(view, main)
                touch.width = dp(item?.w ?: 1)
                touch.height = dp(item?.h ?: 1)
                wm.updateViewLayout(p, touch)
            }
        }
        s.launch {
            snapshotFlow { Island.expanded }.collectLatest { if (it) { delay(8000); Island.expanded = false } }
        }

        showInitialStatus()
        val filter = IntentFilter().apply {
            listOf(Intent.ACTION_POWER_CONNECTED, Intent.ACTION_POWER_DISCONNECTED, Intent.ACTION_BATTERY_LOW,
                BluetoothAdapter.ACTION_STATE_CHANGED, BluetoothDevice.ACTION_ACL_CONNECTED,
                BluetoothDevice.ACTION_ACL_DISCONNECTED).forEach(::addAction)
        }
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(receiver, filter, RECEIVER_EXPORTED)
        else registerReceiver(receiver, filter)
        net.registerNetworkCallback(
            NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
            wifi, Handler(Looper.getMainLooper()))
        val me = ComponentName(this, IslandService::class.java)
        sessions.addOnActiveSessionsChangedListener(sessionListener, me)
        watch(sessions.getActiveSessions(me))
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun gestures(): View.OnTouchListener {
        var start = 0f
        var dragging = false
        var tracker: VelocityTracker? = null
        return View.OnTouchListener { v, e ->
            val raw = MotionEvent.obtain(e).apply { setLocation(e.rawX, e.rawY) }
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    start = e.rawX; dragging = false
                    tracker = VelocityTracker.obtain()
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - start
                    if (abs(dx) > dp(8)) dragging = true
                    if (dragging) Island.scope.launch { Island.swipe.snapTo(dx) }
                }
            }
            tracker?.addMovement(raw)
            raw.recycle()
            if (e.actionMasked == MotionEvent.ACTION_UP || e.actionMasked == MotionEvent.ACTION_CANCEL) {
                tracker?.computeCurrentVelocity(1000)
                val speed = tracker?.xVelocity ?: 0f
                tracker?.recycle(); tracker = null
                if (dragging) release(e.rawX - start, speed, v.width)
                else if (e.actionMasked == MotionEvent.ACTION_UP) tap()
            }
            true
        }
    }

    private fun release(dx: Float, speed: Float, width: Int) {
        val item = Island.item
        val dismiss = item !is Item.Media && (abs(dx) > width / 3 || abs(speed) > dp(800))
        Island.scope.launch {
            val target = if (dismiss) sign(dx) * dp(360) else 0f
            Island.swipe.animateTo(target, Island.spatial, speed)
            if (dismiss) {
                when (item) {
                    is Item.Note -> { cancelNotification(item.id); Island.transient = null }
                    is Item.Timer -> Island.timer = null
                    else -> Island.transient = null
                }
                Island.swipe.snapTo(0f)
            }
        }
    }

    private fun tap() {
        when (val i = Island.item) {
            is Item.Media -> Island.expanded = true
            is Item.Note -> { i.open(); Island.transient = null }
            is Item.Msg -> if (i.wifi) startActivity(
                Intent(Settings.ACTION_WIFI_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            else -> Unit
        }
    }

    private fun watch(list: List<MediaController>) {
        watched.forEach { (c, cb) -> c.unregisterCallback(cb) }
        watched.clear()
        list.forEach { c ->
            val cb = object : MediaController.Callback() {
                override fun onPlaybackStateChanged(state: PlaybackState?) = publish()
                override fun onMetadataChanged(metadata: MediaMetadata?) = publish()
            }
            c.registerCallback(cb)
            watched[c] = cb
        }
        publish()
    }

    private fun publish() {
        fun state(c: MediaController) = c.playbackState?.state
        val c = watched.keys.firstOrNull { state(it) == PlaybackState.STATE_PLAYING }
            ?: watched.keys.firstOrNull { state(it) == PlaybackState.STATE_PAUSED }
        val m = c?.metadata
        Island.media = if (c == null || m == null) null else Item.Media(
            m.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "Unknown",
            m.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: "",
            m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART) ?: m.getBitmap(MediaMetadata.METADATA_KEY_ART),
            state(c) == PlaybackState.STATE_PLAYING, c)
        if (Island.media == null) Island.expanded = false
    }

    @Suppress("DEPRECATION")
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val n = sbn.notification
        if (sbn.isOngoing || sbn.packageName == packageName ||
            n.flags and Notification.FLAG_GROUP_SUMMARY != 0 ||
            n.category == Notification.CATEGORY_TRANSPORT) return
        val title = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val body = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: ""
        Island.show(Item.Note(sbn.key, title, body) {
            runCatching {
                if (Build.VERSION.SDK_INT >= 34) n.contentIntent?.send(ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED).toBundle())
                else n.contentIntent?.send()
            }
        })
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        if ((Island.transient as? Item.Note)?.id == sbn.key) Island.transient = null
    }

    override fun onListenerDisconnected() = detach()
    override fun onDestroy() { detach(); super.onDestroy() }

    private fun detach() {
        scope?.cancel(); scope = null
        if (visual == null) return
        unregisterReceiver(receiver)
        net.unregisterNetworkCallback(wifi)
        sessions.removeOnActiveSessionsChangedListener(sessionListener)
        watched.forEach { (c, cb) -> c.unregisterCallback(cb) }
        watched.clear()
        wm.removeView(visual); wm.removeView(proxy)
        visual = null; proxy = null
        owner?.destroy(); owner = null
    }
}

class GuardService : AccessibilityService() {
    private val blocked = setOf(
        "com.google.android.apps.nbu.paisa.user", "com.phonepe.app", "net.one97.paytm",
        "in.org.npci.upiapp", "com.dreamplug.androidapp", "com.sbi.lotusintouch", "com.sbi.upi",
        "com.snapwork.hdfc", "com.csam.icici.bank.imobile", "com.axis.mobile",
        "com.msf.kbank.mobile", "com.bankofbaroda.mconnect")

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val p = event.packageName?.toString() ?: return
        if (p == "com.android.systemui" || "inputmethod" in p || p == packageName) return
        Island.hidden = p in blocked
        if (Island.hidden) Island.expanded = false
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() { Island.hidden = false; super.onDestroy() }
}
