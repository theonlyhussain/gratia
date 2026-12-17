package com.gratia.music.player

import android.Manifest
import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.mediarouter.media.MediaControlIntent
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.gratia.music.player.transition.GratiaPlayerEngine
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class AudioRoute(
    val id: String,
    val name: String,
    val type: RouteType,
    val isSelected: Boolean,
    val mediaRoute: MediaRouter.RouteInfo? = null,
    val deviceId: Int? = null,
) {
    enum class RouteType {
        PHONE, BLUETOOTH, WIRED, USB, CAST, UNKNOWN
    }
}

/**
 * Pure descriptor for connected audio outputs so classification, deduplication,
 * and active selection remain unit-testable without platform AudioDeviceInfo construction.
 */
data class AudioHardwareDescriptor(
    val deviceId: Int,
    val name: String,
    val deviceType: Int,
    val address: String = "",
)

/**
 * Coordinates live Android audio output discovery and ExoPlayer preferred-device routing.
 *
 * Uses `AudioManager.getDevices(GET_DEVICES_OUTPUTS)` plus `AudioDeviceCallback`, noisy/plug/BT ACL
 * broadcasts, and coalesced settle re-reads (`120ms`, `450ms`, `1200ms`) so Bluetooth profiles
 * settling or disconnecting appear accurately, while deduplicating multi-profile hardware entries
 * and syncing `ExoPlayer.setPreferredAudioDevice(...)` with UI state.
 */
class MediaOutputManager(private val context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mediaRouter by lazy { MediaRouter.getInstance(context) }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val settleToken = Any()

    private var preferredHardwareDeviceId: Int? = null
    private var tracking = false

    private val _availableRoutes = MutableStateFlow<List<AudioRoute>>(emptyList())
    val availableRoutes: StateFlow<List<AudioRoute>> = _availableRoutes.asStateFlow()

    private val _activeRoute = MutableStateFlow(createFallbackPhoneRoute())
    val activeRoute: StateFlow<AudioRoute> = _activeRoute.asStateFlow()

    private val _bluetoothPermissionMissing = MutableStateFlow(false)
    val bluetoothPermissionMissing: StateFlow<Boolean> = _bluetoothPermissionMissing.asStateFlow()

    private val selector = MediaRouteSelector.Builder()
        .addControlCategory(MediaControlIntent.CATEGORY_LIVE_AUDIO)
        .addControlCategory(MediaControlIntent.CATEGORY_REMOTE_PLAYBACK)
        .build()

    private val mediaRouterCallback = object : MediaRouter.Callback() {
        override fun onRouteSelected(router: MediaRouter, route: MediaRouter.RouteInfo, reason: Int) =
            scheduleSettledRefresh()

        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) =
            scheduleSettledRefresh()

        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) =
            scheduleSettledRefresh()

        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) =
            scheduleSettledRefresh()
    }

    private val audioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) =
            scheduleSettledRefresh()

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) =
            scheduleSettledRefresh()
    }

    private val systemOutputReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            scheduleSettledRefresh()
        }
    }

    fun startTracking() {
        if (tracking) return
        tracking = true
        mediaRouter.addCallback(
            selector,
            mediaRouterCallback,
            MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY,
        )
        audioManager.registerAudioDeviceCallback(audioDeviceCallback, mainHandler)
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(AudioManager.ACTION_HEADSET_PLUG)
            addAction(AudioManager.ACTION_HDMI_AUDIO_PLUG)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(systemOutputReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            context.registerReceiver(systemOutputReceiver, filter)
        }
        updateState()
    }

    fun stopTracking() {
        if (!tracking) return
        tracking = false
        mainHandler.removeCallbacksAndMessages(settleToken)
        runCatching { mediaRouter.removeCallback(mediaRouterCallback) }
        runCatching { audioManager.unregisterAudioDeviceCallback(audioDeviceCallback) }
        runCatching { context.unregisterReceiver(systemOutputReceiver) }
    }

    fun refreshNow() {
        scheduleSettledRefresh()
    }

    /** Opens Android's system media output switcher (or Bluetooth/Sound settings fallback). */
    fun openSystemOutputSwitcher(): Boolean = openSystemOutputSwitcher(context)

    private fun scheduleSettledRefresh() {
        mainHandler.removeCallbacksAndMessages(settleToken)
        updateState()
        for (delayMs in SETTLE_DELAYS_MS) {
            mainHandler.postAtTime({ if (tracking) updateState() }, settleToken, android.os.SystemClock.uptimeMillis() + delayMs)
        }
    }

    fun selectRoute(route: AudioRoute) {
        if (route.type == AudioRoute.RouteType.CAST && route.mediaRoute != null) {
            preferredHardwareDeviceId = null
            GratiaPlayerEngine.hook?.setPreferredAudioDevice(null)
            mediaRouter.selectRoute(route.mediaRoute)
            updateState()
            return
        }

        val targetId = route.deviceId
        if (targetId != null) {
            val deviceInfo = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                .firstOrNull { it.id == targetId }
            if (deviceInfo != null) {
                preferredHardwareDeviceId = deviceInfo.id
                GratiaPlayerEngine.hook?.setPreferredAudioDevice(deviceInfo)
                if (mediaRouter.selectedRoute.playbackType == MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE) {
                    mediaRouter.selectRoute(mediaRouter.defaultRoute)
                }
                updateState()
                return
            }
        }

        // Phone fallback or unrecognized ID: reset preferred device to OS default speaker routing.
        preferredHardwareDeviceId = null
        GratiaPlayerEngine.hook?.setPreferredAudioDevice(null)
        if (mediaRouter.selectedRoute.playbackType == MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE) {
            mediaRouter.selectRoute(mediaRouter.defaultRoute)
        }
        updateState()
    }

    private fun updateState() {
        val rawDevices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val btNamesAllowed = isBluetoothPermissionGranted(context)

        val descriptors = rawDevices.map { info ->
            AudioHardwareDescriptor(
                deviceId = info.id,
                name = info.productName?.toString().orEmpty(),
                deviceType = info.type,
                address = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    runCatching { info.address }.getOrDefault("")
                } else {
                    ""
                },
            )
        }

        val hasAnyBt = descriptors.any { isBluetoothHardwareType(it.deviceType) }
        _bluetoothPermissionMissing.value = hasAnyBt && !btNamesAllowed

        // If user previously pinned a hardware device that has since disconnected, clear override cleanly.
        val currentPreferred = preferredHardwareDeviceId
        if (currentPreferred != null && rawDevices.none { it.id == currentPreferred }) {
            preferredHardwareDeviceId = null
            GratiaPlayerEngine.hook?.setPreferredAudioDevice(null)
        }

        val remoteCastRoutes = mediaRouter.routes
            .filter { it.playbackType == MediaRouter.RouteInfo.PLAYBACK_TYPE_REMOTE }
            .map { mr ->
                AudioRoute(
                    id = mr.id,
                    name = mr.name?.toString().orEmpty().ifBlank { "Cast device" },
                    type = AudioRoute.RouteType.CAST,
                    isSelected = mr.isSelected,
                    mediaRoute = mr,
                    deviceId = null,
                )
            }

        val mediaRouterSelectedCastId = remoteCastRoutes.firstOrNull { it.isSelected }?.id
        val hardwareClassification = classifyHardwareRoutes(
            descriptors = descriptors,
            preferredDeviceId = preferredHardwareDeviceId,
            activeCastRouteId = mediaRouterSelectedCastId,
            bluetoothNamesAllowed = btNamesAllowed,
        )

        val allRoutes = (hardwareClassification.routes + remoteCastRoutes)
            .distinctBy { it.id }

        val active = allRoutes.firstOrNull { it.isSelected } ?: createFallbackPhoneRoute()
        _availableRoutes.value = allRoutes
        _activeRoute.value = active

        Log.d(
            TAG,
            "OUTPUT_DEVICE device=${active.name} type=${active.type} deviceId=${active.deviceId} " +
                "routes=${allRoutes.size} volume=${audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)} " +
                "max=${audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)}",
        )
    }

    private fun createFallbackPhoneRoute() = AudioRoute(
        id = "phone_speaker",
        name = "This phone",
        type = AudioRoute.RouteType.PHONE,
        isSelected = true,
        deviceId = null,
    )

    companion object {
        private const val TAG = "MediaOutput"
        private val SETTLE_DELAYS_MS = longArrayOf(120L, 450L, 1_200L)

        fun openSystemOutputSwitcher(context: Context): Boolean {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                val switched = runCatching {
                    android.media.MediaRouter2.getInstance(context).showSystemOutputSwitcher()
                }.getOrDefault(false)
                if (switched) return true
            }
            val fallbacks = listOf(
                Intent("com.android.settings.panel.action.MEDIA_OUTPUT")
                    .putExtra("com.android.settings.panel.extra.PACKAGE_NAME", context.packageName),
                Intent(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS),
                Intent(android.provider.Settings.ACTION_SOUND_SETTINGS),
            )
            for (intent in fallbacks) {
                val launchIntent = Intent(intent).apply {
                    if (context !is android.app.Activity) {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                }
                val launched = runCatching {
                    context.startActivity(launchIntent)
                    true
                }.getOrDefault(false)
                if (launched) return true
            }
            return false
        }

        fun isBluetoothPermissionGranted(context: Context): Boolean =
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
                PackageManager.PERMISSION_GRANTED

        internal data class ClassificationResult(
            val routes: List<AudioRoute>,
            val activeRouteId: String?,
        )

        internal fun isBluetoothHardwareType(deviceType: Int): Boolean =
            deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                deviceType == AudioDeviceInfo.TYPE_BLE_BROADCAST ||
                deviceType == AudioDeviceInfo.TYPE_HEARING_AID

        internal fun isWiredHardwareType(deviceType: Int): Boolean =
            deviceType == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                deviceType == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                deviceType == AudioDeviceInfo.TYPE_LINE_ANALOG ||
                deviceType == AudioDeviceInfo.TYPE_LINE_DIGITAL

        internal fun isUsbHardwareType(deviceType: Int): Boolean =
            deviceType == AudioDeviceInfo.TYPE_USB_HEADSET ||
                deviceType == AudioDeviceInfo.TYPE_USB_ACCESSORY ||
                deviceType == AudioDeviceInfo.TYPE_USB_DEVICE

        /**
         * Pure, unit-testable route classifier and deduplicator.
         *
         * Collapses phone built-in speaker/earpiece into a single Phone route, deduplicates
         * multi-profile Bluetooth entries (BLE/A2DP/SCO) for the same physical device, and chooses
         * one consistent active output without ghost/disconnected entries.
         */
        internal fun classifyHardwareRoutes(
            descriptors: List<AudioHardwareDescriptor>,
            preferredDeviceId: Int? = null,
            activeCastRouteId: String? = null,
            bluetoothNamesAllowed: Boolean = true,
        ): ClassificationResult {
            val routes = mutableListOf<AudioRoute>()

            val phoneSpeaker = descriptors.firstOrNull { it.deviceType == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            val phoneRoute = AudioRoute(
                id = "phone_speaker",
                name = "This phone",
                type = AudioRoute.RouteType.PHONE,
                isSelected = false,
                deviceId = phoneSpeaker?.deviceId,
            )
            routes.add(phoneRoute)

            // Bluetooth deduplication: prefer A2DP / BLE / HearingAid over SCO for identical hardware.
            val btGroups = LinkedHashMap<String, AudioHardwareDescriptor>()
            val btPriority = descriptors.filter { isBluetoothHardwareType(it.deviceType) }
                .sortedBy { descriptor ->
                    when (descriptor.deviceType) {
                        AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLE_SPEAKER -> 0
                        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_HEARING_AID -> 1
                        AudioDeviceInfo.TYPE_BLE_BROADCAST -> 2
                        else -> 3 // SCO
                    }
                }
            for (bt in btPriority) {
                val physicalKey = bt.address.takeIf { it.isNotBlank() }?.lowercase()
                    ?: bt.name.trim().lowercase().takeIf { it.isNotBlank() }
                    ?: "bt_${bt.deviceId}"
                btGroups.putIfAbsent(physicalKey, bt)
            }
            for ((key, bt) in btGroups) {
                val displayName = if (bluetoothNamesAllowed) {
                    bt.name.trim().ifBlank { "Bluetooth Audio" }
                } else {
                    "Bluetooth Audio"
                }
                routes.add(
                    AudioRoute(
                        id = "bt_$key",
                        name = displayName,
                        type = AudioRoute.RouteType.BLUETOOTH,
                        isSelected = false,
                        deviceId = bt.deviceId,
                    )
                )
            }

            // Wired headphones / line out
            val wiredSeen = HashSet<String>()
            for (wired in descriptors.filter { isWiredHardwareType(it.deviceType) }) {
                val label = wired.name.trim().ifBlank { "Wired Headphones" }
                val dedupeKey = label.lowercase()
                if (wiredSeen.add(dedupeKey)) {
                    routes.add(
                        AudioRoute(
                            id = "wired_${wired.deviceId}",
                            name = label,
                            type = AudioRoute.RouteType.WIRED,
                            isSelected = false,
                            deviceId = wired.deviceId,
                        )
                    )
                }
            }

            // USB audio / DAC
            val usbSeen = HashSet<String>()
            for (usb in descriptors.filter {
                isUsbHardwareType(it.deviceType) && !it.name.contains("Debug", ignoreCase = true)
            }) {
                val label = usb.name.trim().ifBlank { "USB Audio" }
                val dedupeKey = label.lowercase()
                if (usbSeen.add(dedupeKey)) {
                    routes.add(
                        AudioRoute(
                            id = "usb_${usb.deviceId}",
                            name = label,
                            type = AudioRoute.RouteType.USB,
                            isSelected = false,
                            deviceId = usb.deviceId,
                        )
                    )
                }
            }

            val selectedRoute = when {
                activeCastRouteId != null -> null // Handled by caller's cast list
                preferredDeviceId != null -> routes.firstOrNull { it.deviceId == preferredDeviceId }
                else -> null
            } ?: when {
                activeCastRouteId != null -> null
                routes.any { it.type == AudioRoute.RouteType.WIRED } ->
                    routes.first { it.type == AudioRoute.RouteType.WIRED }
                routes.any { it.type == AudioRoute.RouteType.USB } ->
                    routes.first { it.type == AudioRoute.RouteType.USB }
                routes.any { it.type == AudioRoute.RouteType.BLUETOOTH } ->
                    routes.first { it.type == AudioRoute.RouteType.BLUETOOTH }
                else -> phoneRoute
            }

            val marked = routes.map { route ->
                route.copy(isSelected = selectedRoute != null && route.id == selectedRoute.id)
            }
            return ClassificationResult(marked, activeCastRouteId ?: selectedRoute?.id)
        }
    }
}
