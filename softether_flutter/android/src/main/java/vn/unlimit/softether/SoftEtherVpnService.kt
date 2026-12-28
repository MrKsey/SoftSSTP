package vn.unlimit.softether

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import vn.unlimit.softether.controller.ConnectionController
import vn.unlimit.softether.model.ConnectionConfig
import vn.unlimit.softether.model.ConnectionState

import java.util.Collections

/**
 * SoftEther VPN Service - Main VPN service implementation for Android
 */
class SoftEtherVpnService : VpnService() {
    /** Listener interface — same pattern as OpenVPN's VpnStatus.StateListener */
    interface StateListener {
        fun onSoftEtherStateChanged(state: String, assignedIp: String, errorMessage: String)
    }

    interface TrafficListener {
        fun onSoftEtherTrafficUpdated(snapshot: SoftEtherTrafficSnapshot)
    }

    companion object {
        private const val TAG = "SoftEtherVpnService"
        private const val NOTIFICATION_CHANNEL_ID = "SoftEtherVPN"
        private const val NOTIFICATION_CHANNEL_ERROR_ID = "SoftEtherVPN_Error"
        private const val NOTIFICATION_ID = 1001
        private const val TRAFFIC_PREFS_SUFFIX = "_preferences"
        private const val DOWNLOADED_DATA_KEY = "downloaded_data"
        private const val UPLOADED_DATA_KEY = "uploaded_data"
        private const val KEY_ULA_V6 = "ula_v6"

        // How often the accumulated traffic totals are written to
        // SharedPreferences. They used to be written on every per-second
        // snapshot, which is a disk write per second for the whole session.
        private const val TRAFFIC_PERSIST_INTERVAL_MS = 30_000L

        // Android keeps a single active VPN: whoever establishes last owns the
        // default route, and the other tunnel keeps running but carries nothing.
        // An ad blocker with its own watchdog (AdGuard) re-establishes itself a
        // few seconds after a network change and takes the slot that way. The
        // system does not call onRevoke() for it, so nothing else notices: the
        // session stays up, the TUN stays open, and only the default route
        // moves away. This watchdog asks ConnectivityManager which session owns
        // the active VPN network and rebuilds the tunnel when it is not ours.
        private const val SLOT_CHECK_INTERVAL_MS = 5_000L
        // Time given to the competing VPN to finish its own startup before the
        // slot is taken back; reclaiming immediately only races its watchdog.
        private const val SLOT_LOSS_SETTLE_MS = 3_000L
        // Consecutive reclaims before giving up, so an always-on VPN cannot turn
        // this into an endless fight.
        private const val MAX_SLOT_RECLAIM_ATTEMPTS = 5

        // Actions (kept for service start/stop intents)
        const val ACTION_CONNECT = "vn.unlimit.softether.CONNECT"
        const val ACTION_DISCONNECT = "vn.unlimit.softether.DISCONNECT"

        // State string constants
        const val STATE_CONNECTED = "CONNECTED"
        const val STATE_DISCONNECTED = "DISCONNECTED"
        const val STATE_ERROR = "ERROR"
        const val STATE_CONNECTING = "CONNECTING"
        const val STATE_TLS_HANDSHAKE = "TLS_HANDSHAKE"
        const val STATE_PROTOCOL_HANDSHAKE = "PROTOCOL_HANDSHAKE"
        const val STATE_AUTHENTICATING = "AUTHENTICATING"
        const val STATE_SESSION_SETUP = "SESSION_SETUP"
        const val STATE_DISCONNECTING = "DISCONNECTING"

        // Extras
        const val EXTRA_CONFIG = "config"

        // Static state — survives Activity recreation, updated on every state change
        var currentState: String = STATE_DISCONNECTED
            private set
        var currentAssignedIp: String = ""
            private set
        // Reason of the last ERROR state, kept for listeners that attach after
        // the failure and for the final STATE_ERROR broadcast in stopVpn().
        var currentErrorMessage: String = ""
            private set
        /**
         * True while this service instance exists. It is the only signal that
         * tells the app the previous instance is really gone, which matters
         * because [currentState] flips to DISCONNECTED the moment a teardown
         * starts — while the teardown itself (and the stopSelf() after it) still
         * runs on a background thread. A connect sent into that window is served
         * by the about-to-die instance and killed by its onDestroy right after
         * starting, which is how "enable SSL on the active profile" sometimes
         * left the tunnel down until the profile was toggled off and on.
         */
        @Volatile
        var instanceAlive: Boolean = false
            private set
        // Wall-clock time the tunnel last reached CONNECTED, or 0 while down.
        // The UI's uptime timer used to be anchored in Dart memory, which is lost
        // when the Activity is recreated (backgrounding the app), so the timer
        // restarted from zero on return. The service outlives the Activity, so the
        // anchor lives here and the app can rebuild the timer from it.
        @Volatile
        var connectedAtMs: Long = 0L
            private set

        /** Tunnel uptime in milliseconds, or 0 when no tunnel is up. */
        fun connectionUptimeMs(): Long {
            val at = connectedAtMs
            return if (at == 0L) 0L else System.currentTimeMillis() - at
        }

        var currentTrafficSnapshot: SoftEtherTrafficSnapshot = SoftEtherTrafficSnapshot.EMPTY
            private set
        var lastTrafficSnapshot: SoftEtherTrafficSnapshot = SoftEtherTrafficSnapshot.EMPTY
            private set
        var mDisplaySpeed: Boolean = true

        /**
         * Live energy-saving state. Seeded from the profile on every connect
         * and updated by the settings switch without a reconnect: the
         * controller reads it on each cadence decision, and the running
         * session re-applies the native idle poll right away (see
         * [applyPowerSavingLive]).
         */
        @Volatile
        var powerSavingLive: Boolean = false

        /** The running service instance, if any, so settings changes reach it. */
        @Volatile
        private var liveInstance: SoftEtherVpnService? = null

        /** Pushes the current energy-saving flag into the live session, if any. */
        fun applyPowerSavingLive() {
            liveInstance?.controller?.onPowerSavingChanged()
        }

        private val stateListeners = mutableListOf<StateListener>()
        private val trafficListeners = mutableListOf<TrafficListener>()
        private val mainHandler = Handler(Looper.getMainLooper())

        fun addStateListener(listener: StateListener) {
            if (!stateListeners.contains(listener)) {
                stateListeners.add(listener)
                // Immediately deliver current state (same as OpenVPN's mLaststate replay)
                listener.onSoftEtherStateChanged(currentState, currentAssignedIp, currentErrorMessage)
            }
        }

        fun removeStateListener(listener: StateListener) {
            stateListeners.remove(listener)
        }

        fun addTrafficListener(listener: TrafficListener) {
            if (!trafficListeners.contains(listener)) {
                trafficListeners.add(listener)
                listener.onSoftEtherTrafficUpdated(currentTrafficSnapshot)
            }
        }

        fun removeTrafficListener(listener: TrafficListener) {
            trafficListeners.remove(listener)
        }

        var notificationTargetActivity: Class<*>? = null

        private fun notifyListeners(state: String, assignedIp: String, errorMessage: String = "") {
            currentState = state
            currentAssignedIp = assignedIp
            currentErrorMessage = if (state == STATE_ERROR) errorMessage else ""
            val publishedError = currentErrorMessage
            // Anchor (or clear) the uptime timer on the transition, not on every
            // event, so a reconnect starts a fresh timer and a disconnect stops it.
            if (state == STATE_CONNECTED) {
                if (connectedAtMs == 0L) connectedAtMs = System.currentTimeMillis()
            } else if (state == STATE_DISCONNECTED || state == STATE_ERROR) {
                connectedAtMs = 0L
            }
            mainHandler.post {
                stateListeners.forEach {
                    it.onSoftEtherStateChanged(state, assignedIp, publishedError)
                }
            }
        }

        private fun notifyTrafficListeners(snapshot: SoftEtherTrafficSnapshot) {
            storeTrafficSnapshot(snapshot)
            mainHandler.post {
                trafficListeners.forEach { it.onSoftEtherTrafficUpdated(snapshot) }
            }
        }

        /**
         * Stores the latest snapshot without delivering it. Used while the screen
         * is off, so the app still gets the current figures when it comes back.
         */
        private fun storeTrafficSnapshot(snapshot: SoftEtherTrafficSnapshot) {
            currentTrafficSnapshot = snapshot
            if (snapshot.inBytes > 0L || snapshot.outBytes > 0L || snapshot.diffInBytes > 0L || snapshot.diffOutBytes > 0L) {
                lastTrafficSnapshot = snapshot
            }
        }
    }

    private val serviceScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
    private var controller: ConnectionController? = null
    private var vpnInterface: ParcelFileDescriptor? = null
    private var isRunning = false
    private var mWasConnected = false
    private var mIsUserDisconnect = false
    // True while the "disconnected by error" notification is on screen. The
    // service-stop path then skips its own "disconnected" notification: both
    // carry the app name, and the shade showed the pair as two SoftSSTP entries.
    private var errorNotificationShown = false
    private var networkCallbackRegistered = false
    private var cachedContentPendingIntent: PendingIntent? = null
    private var cachedContentPendingIntentTarget: Class<*>? = null
    private var lastStateUpdateTime = 0L
    private var pendingStateUpdate: (() -> Unit)? = null
    private var currentSessionName: String? = null

    // Screen state. The tunnel itself does not depend on it; everything that
    // only exists for the user interface does: the traffic snapshot delivery,
    // the foreground notification refresh and the native idle poll are relaxed
    // while the screen is off and restored when it comes back.
    private var screenStateMonitor: ScreenStateMonitor? = null

    /** True while the device screen is on. Read by the controller. */
    @Volatile
    var isScreenInteractive: Boolean = true
        private set

    // Traffic totals are accumulated in memory and written to SharedPreferences
    // in batches instead of once per second, so an idle tunnel does not hit the
    // disk 60 times a minute. Anything pending is flushed on teardown.
    private var pendingDownloadedBytes = 0L
    private var pendingUploadedBytes = 0L
    private var lastTrafficPersistAtMs = 0L

    // Started lazily (see registerNetworkReceiver): this service is created inside
    // the startForegroundService() deadline, and spawning a HandlerThread in the
    // instance initialiser puts an OS thread creation on that critical path.
    private val networkCallbackThread by lazy { HandlerThread("network-callback").apply { start() } }

    // Watches whether the default VPN slot is still ours while a session is up
    // (see SLOT_CHECK_INTERVAL_MS). The attempt counter bounds the reclaims.
    private var jobSlotWatchdog: Job? = null
    private var slotReclaimAttempts = 0
    // True when the tunnel was built to carry the default route, which is when
    // losing the default network means the tunnel is being bypassed.
    private var routesDefaultTraffic = false

    // The default-network callback reports networks one by one, and the order of
    // "new network up" and "old network gone" is not guaranteed: a late onLost()
    // for the network that just went away must not mark the device offline while
    // the new one is already up. The reconnect flow waits on that flag, so it
    // tracks the whole set.
    private val availableNetworks: MutableSet<Network> =
        Collections.synchronizedSet(mutableSetOf<Network>())

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            Log.d(TAG, "Network available")
            availableNetworks.add(network)
            controller?.onNetworkChanged(true)
        }

        override fun onLost(network: Network) {
            Log.d(TAG, "Network lost")
            availableNetworks.remove(network)
            controller?.onNetworkChanged(availableNetworks.isNotEmpty())
        }
    }

    // Watches the underlying (non-VPN) networks separately: registerDefaultNetworkCallback
    // reports the default network, which is our own tunnel while it is up, so it
    // never sees Wi-Fi or mobile data come back. A parked tunnel waits for exactly
    // that, and without this it would sit until the fallback timeout.
    private val underlyingNetworkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            controller?.onNetworkChanged(true)
        }
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Service created")
        instanceAlive = true
        liveInstance = this
        SoftEtherLog.init(this)
        SoftEtherLog.append("SERVICE", "Service created")
        // Only the notification channel is created here: this runs inside the
        // startForegroundService() window, so no other binder calls (the network
        // callback registration is a round trip to ConnectivityService) belong on
        // this path. The receiver is registered in startVpn() instead.
        createNotificationChannel()

        // Track the screen so the UI-only work can stop while it is off.
        screenStateMonitor = ScreenStateMonitor(this) { interactive ->
            onScreenStateChanged(interactive)
        }.also { it.start() }
        isScreenInteractive = screenStateMonitor?.isInteractive ?: true
    }

    /**
     * Called when the screen turns on or off. The tunnel keeps running either
     * way; only the periodic UI work is suspended, so an idle tunnel with the
     * screen off does not publish a snapshot (and redraw the notification) once
     * per second.
     */
    private fun onScreenStateChanged(interactive: Boolean) {
        isScreenInteractive = interactive
        SoftEtherLog.append(
            "SERVICE",
            if (interactive) "Screen on — resuming UI updates" else "Screen off — suspending UI updates"
        )
        // Relax/restore the native idle poll and wake the snapshot loop, so the
        // app and the notification are current the moment the screen comes back.
        controller?.onScreenStateChanged(interactive)
        if (interactive) {
            // Deliver whatever the last snapshot was right away instead of
            // waiting for the next tick of the (now slow) idle cadence.
            notifyTrafficListeners(currentTrafficSnapshot)
        }
    }

    private fun triggerDisconnectNotification() {
        // Cancel the persistent status notification first
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.cancel(NOTIFICATION_ID)

        val channelId = NOTIFICATION_CHANNEL_ERROR_ID

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // Delete old channel to ensure new settings (sound/vibration) take effect
            // notificationManager.deleteNotificationChannel(channelId) // Use with caution, might be annoying if called often

            val channel = NotificationChannel(
                channelId,
                getString(R.string.softether_channel_name_error),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.softether_channel_description_error)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 250, 250, 250)
                
                // Set sound
                val soundUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
                setSound(soundUri, AudioAttributes.Builder()
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .build())
                
                // Force show lights as well for visibility
                enableLights(true)
                lightColor = android.graphics.Color.RED
            }
            // Create (or update) the channel
            notificationManager.createNotificationChannel(channel)
        }

        // Intent to reopen the host app when the notification is tapped
        val contentIntent = buildNotificationContentIntent()
        val contentPendingIntent = PendingIntent.getActivity(
            this, 0, contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val builder = NotificationCompat.Builder(this, channelId)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.softether_channel_name_error))
            .setContentText(getString(R.string.softether_notification_disconnected_error))
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setDefaults(Notification.DEFAULT_ALL)
            .setVibrate(longArrayOf(0, 250, 250, 250)) // Explicitly set on builder too for pre-O
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)

        notificationManager.notify(NOTIFICATION_CHANNEL_ERROR_ID.hashCode(), builder.build())
        errorNotificationShown = true
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand: action=${intent?.action}")

        // Android requires startForeground() within ~5s of startForegroundService().
        // Take the foreground slot FIRST with a notification that needs no
        // PendingIntent and no reflection: PendingIntent.getActivity() (used by
        // createNotification below) is a synchronous binder call into
        // ActivityManagerService, and this service is started from the UI thread
        // immediately after another AMS round trip (startForegroundService). When
        // AMS is busy -- e.g. while the system is bringing up a VPN -- that call
        // can eat the deadline, and the app is killed with
        // "Context.startForegroundService() did not then call Service.startForeground()".
        startForeground(NOTIFICATION_ID, createStubNotification())

        // Deadline satisfied: now replace it with the real notification.
        // Use the correct text and omit the disconnect action when disconnecting.
        val isDisconnectAction = intent?.action == ACTION_DISCONNECT
        startForeground(
            NOTIFICATION_ID,
            createNotification(
                if (isDisconnectAction) getString(R.string.softether_disconnecting) else getString(R.string.softether_connecting),
                !isDisconnectAction
            )
        )

        when (intent?.action) {
            ACTION_CONNECT -> {
                mIsUserDisconnect = false
                val config = IntentCompat.getParcelableExtra(intent, EXTRA_CONFIG, ConnectionConfig::class.java)

                if (config != null) {
                    startVpn(config)
                } else {
                    Log.e(TAG, "No configuration provided")
                    stopSelf()
                }
            }
            ACTION_DISCONNECT -> {
                mIsUserDisconnect = true
                stopVpn()
            }
            else -> {
                Log.w(TAG, "Unknown action: ${intent?.action}")
                stopSelf()
            }
        }

        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? {
        return null
    }

    /**
     * Called when another VPN app (an always-on ad blocker, for example) takes
     * our VPN slot. The system has already torn our interface down, so the
     * tunnel is dead. Doing nothing here left the service running with a dead
     * session and `isRunning` still set: the app's next connect became a silent
     * no-op ("VPN already running"), the tunnel could not be brought back until
     * the app was force-closed, and the leftover service showed up as a second
     * SoftSSTP entry next to the other protocol's tunnel. Stop cleanly instead,
     * and report it as a connection error so the app explains what happened; its
     * next connect re-prepares the slot and dethrones the competing VPN.
     */
    override fun onRevoke() {
        SoftEtherLog.append("SERVICE", "VPN slot revoked by another app")
        if (mIsUserDisconnect) {
            super.onRevoke()
            return
        }
        stopVpn(disconnectByError = true)
    }

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "Service destroyed")
        SoftEtherLog.append("SERVICE", "SoftEther service destroyed")
        
        // Cancel any ongoing connection attempt
        connectionJob?.cancel()
        connectionJob = null
        isRunning = false
        stopSlotWatchdog()
        
        // Clean up resources OFF the main thread: disconnect/destroy make
        // blocking native calls (nativeDisconnect waits on connect_mutex and
        // can block for the whole connect timeout when a connect is in
        // flight — running that on main caused an ANR in softether_disconnect).
        val currentController = controller
        controller = null

        // Non-blocking cancel first so a connect flow still running on the IO
        // scope can't publish CONNECTED / a new TUN after the service is gone.
        try {
            currentController?.requestCancel()
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling controller on destroy", e)
        }
        
        try {
            vpnInterface?.close()
            vpnInterface = null
        } catch (e: Exception) {
            Log.e(TAG, "Error closing VPN interface on destroy", e)
        }
        
        unregisterNetworkReceiver()
        screenStateMonitor?.stop()
        screenStateMonitor = null
        // Never lose the traffic accumulated since the last batch write.
        flushPersistedTraffic()
        notifyTrafficListeners(SoftEtherTrafficSnapshot.EMPTY)

        // The service is going away: never leave the shared (static) state at
        // CONNECTED/ERROR, or every screen keeps believing a tunnel is up and
        // refuses to start a new connect.
        if (currentState != STATE_DISCONNECTED) {
            sendConnectionStateBroadcast(STATE_DISCONNECTED)
        }
        // The instance is gone from here on, and in every path that matters the
        // session teardown has already completed: stopVpn() destroys the
        // controller before calling stopSelf(), and the cleanup below only ever
        // runs on a controller it already nulled. Flipping this lets the app
        // start the next connect against a fresh instance instead of racing this
        // one's death.
        instanceAlive = false
        if (liveInstance === this) liveInstance = null
        // NonCancellable: serviceScope is cancelled right below, but this
        // cleanup must still run to free the native connection.
        serviceScope.launch(NonCancellable + Dispatchers.IO) {
            try {
                currentController?.destroyResources()
            } catch (e: Exception) {
                Log.e(TAG, "Error destroying controller on destroy", e)
            }
        }
        serviceScope.cancel()
    }

    @Volatile
    private var connectionJob: kotlinx.coroutines.Job? = null
    @Volatile
    private var isStopping = false

    // Bumped on every connect request. A teardown only stops the service when no
    // new session has taken over meanwhile, so a connect that arrives while the
    // previous session is still cleaning up is not killed by its pending stop.
    @Volatile
    private var sessionGeneration = 0

    private fun startVpn(config: ConnectionConfig) {
        // `isRunning` is true only while a session is actually up, so a connect
        // that arrives with the flag still set but no live controller is served
        // instead of being silently dropped — that drop is what made the tunnel
        // impossible to bring back until the app was force-closed.
        if (isRunning && controller?.isConnected() == true) {
            Log.w(TAG, "VPN already running")
            return
        }
        if (connectionJob?.isActive == true) {
            Log.w(TAG, "VPN already connecting")
            return
        }
        if (isRunning) {
            Log.w(TAG, "Stale running flag without a live session — starting anyway")
            isRunning = false
        }

        // This request owns the service from now on: invalidate the pending stop
        // of a session that is still tearing down, so it cannot take this one
        // with it, and let the state callbacks update the UI again.
        val generation = ++sessionGeneration
        isStopping = false

        // Registered here rather than in onCreate(): the service is created inside
        // the startForegroundService() deadline and this call is a binder round
        // trip to ConnectivityService.
        registerNetworkReceiver()

        Log.d(TAG, "Starting VPN with config: ${config.serverHost}:${config.serverPort}")
        SoftEtherLog.append(
            "SERVICE",
            "Connect requested: ${config.serverHost}:${config.serverPort} hub=${config.virtualHub} user=${config.username}"
        )
        lastTrafficSnapshot = SoftEtherTrafficSnapshot.EMPTY
        notifyTrafficListeners(SoftEtherTrafficSnapshot.EMPTY)
        errorNotificationShown = false

        // Store session name for use in notifications
        currentSessionName = config.sessionName

        // Build the controller up-front so this connect flow owns a stable
        // reference; a stale flow can then never destroy the *new* controller.
        val newController = ConnectionController(
            service = this@SoftEtherVpnService,
            config = config,
            onStateChange = { state ->
                if (sessionGeneration == generation) handleConnectionState(state, config.serverHost)
            },
            onError = { error ->
                Log.e(TAG, "VPN Error: $error")
                // updateNotification(getString(R.string.softether_disconnected_by_error))
                if (sessionGeneration == generation) {
                    mIsUserDisconnect = false
                    stopVpn(disconnectByError = true)
                }
            },
            onTrafficUpdate = { snapshot ->
                if (sessionGeneration == generation) handleTrafficUpdate(snapshot)
            },
            onWaitingForNetwork = { waiting ->
                if (waiting && sessionGeneration == generation) {
                    updateNotification(getString(R.string.softether_waiting_network), true)
                }
            }
        )
        controller = newController

        connectionJob = serviceScope.launch {
            // Callbacks from a session that has already been replaced must not
            // touch the current one: a stale session reporting DISCONNECTED (or
            // an error) would stop the service under the fresh tunnel.
            fun isCurrent(): Boolean = sessionGeneration == generation

            try {
                // Establish connection (fires onStateChange -> STATE_CONNECTED with IP after DHCP)
                newController.connect()

                // connect() throws CancellationException on cancel and only returns
                // normally when a tunnel is actually up. Never resurrect isRunning
                // after stopVpn() has already cleared it.
                val tunnelUp = newController.isConnected()
                if (tunnelUp && !isStopping && sessionGeneration == generation) {
                    isRunning = true
                    Log.d(TAG, "VPN connection established")
                } else {
                    Log.d(TAG, "Connect flow finished without an active tunnel " +
                            "(connected=$tunnelUp, stopping=$isStopping, gen=$generation/$sessionGeneration)")
                    // Covers the silent-return cases (network unavailable, state
                    // guard, superseded flow) so the service does not linger as a
                    // zombie that refuses the next connect.
                    if (!isStopping && sessionGeneration == generation) {
                        stopVpn(disconnectByError = true)
                    }
                }

            } catch (e: kotlinx.coroutines.CancellationException) {
                // Connection was canceled (user pressed cancel)
                Log.d(TAG, "Connection cancelled by user")
                // A newer connect request owns the service now: this cancellation
                // belongs to the previous session, and marking the new one as a
                // user disconnect would hide its errors and leave the service
                // running with a dead tunnel.
                if (sessionGeneration != generation) return@launch
                mIsUserDisconnect = true
                // Clean up whatever the connect flow created (TUN interface,
                // terminal, deferred native handle). Idempotent — safe even if
                // the controller already tore itself down.
                try {
                    newController.destroyResources()
                } catch (ce: Exception) {
                    Log.e(TAG, "Error destroying resources on cancel", ce)
                }
                if (controller === newController) {
                    controller = null
                }
                sendConnectionStateBroadcast(STATE_DISCONNECTED)
                // stopForeground was already done by stopVpn(); make sure the
                // service itself also stops, or the process lingers with the
                // VPN route alive. Unless a newer connect request already took
                // over the service, which this stale teardown must not stop.
                if (sessionGeneration == generation) {
                    stopSelf()
                }
            } catch (e: Throwable) {
                // Throwable, not Exception: the connect flow rethrows whatever it
                // caught (ConnectionController.connect catches Throwable), and an
                // Error escaping this coroutine (SupervisorJob, no
                // CoroutineExceptionHandler) is an uncaught exception that kills
                // the process. Report it as a failed connect instead.
                Log.e(TAG, "Failed to start VPN", e)
                SoftEtherLog.append("ERROR", "Connect failed: ${e.javaClass.simpleName}: ${e.message}")
                // updateNotification("Connection failed: ${e.message}")
                // Only the session that is still current may report the failure
                // and stop the service.
                if (sessionGeneration != generation) return@launch
                mIsUserDisconnect = false
                stopVpn(disconnectByError = true)
            }
        }
    }

    private fun stopVpn(disconnectByError: Boolean = false) {
        if (isStopping) {
            Log.d(TAG, "Already stopping, skipping re-entrant call")
            return
        }
        isStopping = true

        Log.d(TAG, "Stopping VPN")
        isRunning = false
        stopSlotWatchdog()
        // Mirror the SSTP service: the app log gets an explicit end-of-session
        // line, so a disconnect (user, error, or protocol switch) is visible
        // without a logcat.
        SoftEtherLog.append(
            "SERVICE",
            if (disconnectByError) "Disconnect requested (error)" else "Disconnect requested"
        )

        // Send disconnect/error broadcast immediately so the UI reacts right away
        sendConnectionStateBroadcast(
            if (disconnectByError) STATE_ERROR else STATE_DISCONNECTED,
            errorMessage = if (disconnectByError) {
                currentErrorMessage.ifEmpty { controller?.lastErrorMessage.orEmpty() }
            } else {
                ""
            }
        )
        notifyTrafficListeners(SoftEtherTrafficSnapshot.EMPTY)

        // Cancel the connection coroutine so it won't interfere
        connectionJob?.cancel()
        connectionJob = null

        // Move UI-facing cleanup (notification, foreground) to happen
        // immediately on the main thread so the user sees "disconnected"
        // right away. When the tunnel died by error the error notification is
        // already telling the user that, so this one is skipped: both carry the
        // app name and the shade showed the pair as two SoftSSTP entries.
        if (disconnectByError && errorNotificationShown) {
            errorNotificationShown = false
        } else {
            showDisconnectedNotification()
        }
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)

        // Snapshot references and clear them immediately so onDestroy()
        // won't try to free the same resources concurrently.
        val currentController = controller
        val currentInterface = vpnInterface
        controller = null
        vpnInterface = null
        // Remember which session this teardown belongs to: a connect that arrives
        // while it runs must not be killed by the stopSelf() below.
        val generation = sessionGeneration

        // Cancel the controller synchronously (non-blocking) *before* any async
        // cleanup runs. Otherwise a connect flow blocked in native code — or one
        // about to publish CONNECTED — can win the race and leave an orphaned
        // TUN behind (VPN key icon stuck in the status bar, and the next
        // VpnService.establish() returning null).
        try {
            currentController?.requestCancel()
        } catch (e: Exception) {
            Log.e(TAG, "Error cancelling controller", e)
        }

        // Clean up resources on a background thread WITHOUT calling the
        // blocking graceful disconnect (nativeDisconnect waits for server
        // ACK which can hang).  destroyResources() just frees native memory
        // and closes fds — fast and non-blocking.
        serviceScope.launch(NonCancellable) {
            withContext(Dispatchers.IO) {
                try {
                    currentController?.destroyResources()
                } catch (e: Exception) {
                    Log.e(TAG, "Error destroying controller resources", e)
                }
                // Safety net: the service-level reference may still hold a live
                // TUN if the controller never published (or already released) it.
                // A leaked PFD keeps the VPN key icon up and makes every later
                // VpnService.establish() return null.
                try {
                    currentInterface?.close()
                } catch (e: Exception) {
                    Log.e(TAG, "Error closing VPN interface during stop", e)
                }
            }
            // A connect that arrived while this teardown was running owns the
            // service now; stopping it here would kill the fresh session.
            if (sessionGeneration == generation) {
                stopSelf()
            }
        }
    }

    /**
     * Show disconnected notification (dismissable, no action buttons)
     */
    private fun showDisconnectedNotification() {
        val contentPendingIntent = getContentPendingIntent()

        val notification = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(getString(R.string.softether_vpn_service))
            .setContentText(getString(R.string.softether_disconnected))
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(contentPendingIntent)
            .setOngoing(false)  // Dismissable
            .setAutoCancel(true)  // Auto-dismiss when tapped
            .build()

        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    /**
     * Notify listeners of state change and update notification.
     * Uses in-process listener pattern (no broadcasts) — works on all Android versions.
     */
    private fun sendConnectionStateBroadcast(
        state: String,
        hostname: String = "",
        errorMessage: String = ""
    ) {
        val ip = hostname.ifEmpty { currentAssignedIp }
        notifyListeners(
            state,
            if (state == STATE_DISCONNECTED || state == STATE_ERROR) "" else ip,
            errorMessage
        )
        Log.d(TAG, if (ip.isNotEmpty()) "State changed: $state ip=$ip" else "State changed: $state")
    }

    /**
     * Establish the VPN tunnel interface
     */
    fun establishVpnInterface(config: ConnectionConfig): ParcelFileDescriptor? {
        // Claim the VPN slot before building the interface. While we sit parked
        // without network another VPN (an ad blocker, for example) can take the
        // slot; establish() then returns null and the automatic reconnect burnt
        // all its attempts and gave up. prepare() returns null when this app is
        // already authorised and dethrones the competing VPN.
        try {
            if (prepare(this) != null) {
                SoftEtherLog.append("SERVICE", "VPN consent required; cannot reclaim slot in background")
                return null
            }
        } catch (e: Exception) {
            Log.w(TAG, "VpnService.prepare failed: ${e.message}")
        }

        // Blocking TUN fd. AOSP's Builder defaults to NON-blocking, and
        // TunTerminal's read loop treats a 0-length read as "nothing to do" —
        // but that is exactly what a non-blocking empty TUN returns (libcore
        // maps EAGAIN to 0), so the loop spun at a full CPU core on an idle
        // tunnel. The SSTP side already calls setBlocking(true).
        val builder = Builder()
            .setSession(config.sessionName)
            .setMtu(config.mtu)
            .addAddress(config.localAddress, config.prefixLength)
            .addDnsServer(config.dnsServer)
            .setBlocking(true)

        // Add secondary DNS if it differs from primary and is valid
        if (config.secondaryDnsServer.isNotEmpty() && config.secondaryDnsServer != config.dnsServer) {
            builder.addDnsServer(config.secondaryDnsServer)
        }

        // Add routes
        routesDefaultTraffic = config.routes.any { it.address == "0.0.0.0" && it.prefixLength == 0 }
        config.routes.forEach { route ->
            builder.addRoute(route.address, route.prefixLength)
        }

        // IPv6 tunnel: unique per-install ULA address, full default route, public DNS
        // Multiple clients must not share the same ULA — derive a stable unique one.
        // Never let IPv6 address setup take down the whole tunnel on a bad value.
        // The profile's IPv6 switch (shared with SSTP) controls this block.
        if (config.ipv6Enabled) {
            val localV6 = try {
                if (config.localAddressV6.isBlank() || config.localAddressV6 == "fd00::2") {
                    deriveUniqueLocalAddressV6()
                } else {
                    config.localAddressV6
                }
            } catch (e: Exception) {
                Log.w(TAG, "IPv6 ULA derivation failed, skipping IPv6 address", e)
                ""
            }
            if (localV6.isNotEmpty()) {
                try {
                    builder.addAddress(localV6, config.prefixLengthV6)
                } catch (e: Exception) {
                    Log.w(TAG, "Invalid IPv6 ULA, skipping: $localV6", e)
                }
            }
            if (config.dnsServerV6.isNotEmpty()) {
                builder.addDnsServer(config.dnsServerV6)
            }
            config.routesV6.forEach { route ->
                builder.addRoute(route.address, route.prefixLength)
            }
        }

        // Split tunnelling. The Android builder forbids mixing allowed and
        // disallowed applications, so an allow-list wins when present.
        if (config.allowedApps.isNotEmpty()) {
            // Always tunnel the host app too, otherwise its own traffic would
            // bypass the tunnel and the public-IP probe would report the direct
            // address instead of the VPN exit address.
            val allowed = config.allowedApps.toMutableSet()
            allowed.add(packageName)
            allowed.forEach { pkg ->
                try {
                    builder.addAllowedApplication(pkg)
                } catch (e: PackageManager.NameNotFoundException) {
                    Log.w(TAG, "Allowed app not found, skipping: $pkg")
                }
            }
        } else {
            // Exclude apps from the VPN tunnel (they use the normal network).
            config.excludedApps.forEach { packageName ->
                try {
                    builder.addDisallowedApplication(packageName)
                } catch (e: PackageManager.NameNotFoundException) {
                    Log.w(TAG, "Excluded app not found, skipping: $packageName")
                }
            }
        }

        // Configure as metered/unmetered
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(config.isMetered)
        }

        // Set underlying networks
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            builder.setUnderlyingNetworks(null)
        }

        vpnInterface = builder.establish()
        return vpnInterface
    }

    /**
     * Stable unique ULA (fd00::/8) per install so concurrent clients never
     * share an address. Derived from ANDROID_ID when available, else a random
     * value persisted across sessions.
     */
    private fun deriveUniqueLocalAddressV6(): String {
        val androidId = try {
            Settings.Secure.getString(contentResolver, Settings.Secure.ANDROID_ID)
        } catch (e: Exception) {
            null
        }
        if (!androidId.isNullOrBlank()) {
            val hex = androidId.filter { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }.lowercase()
            if (hex.length >= 4) {
                return buildUla(hex)
            }
        }
        val prefs = getSharedPreferences("softether_vpn", Context.MODE_PRIVATE)
        prefs.getString(KEY_ULA_V6, null)?.let { return it }
        val generated = buildUla(java.util.UUID.randomUUID().toString().replace("-", "").take(16))
        prefs.edit().putString(KEY_ULA_V6, generated).apply()
        return generated
    }

    private fun buildUla(hex: String): String {
        val groups = hex.chunked(4).joinToString(":")
        return "fd00::$groups"
    }

    /**
     * Builds the notification's content intent.
     *
     * Prefers the activity registered by the host app via
     * [notificationTargetActivity]. When none is set it falls back to the app's
     * launcher activity, so tapping the notification can never crash on a
     * hard-coded class that does not exist in this app.
     */
    private fun buildNotificationContentIntent(): Intent {
        val target = notificationTargetActivity
        val intent = if (target != null) {
            Intent().apply {
                setClass(this@SoftEtherVpnService, target)
                try {
                    val startKey = target.getField("TYPE_START")?.get(null)?.toString()
                    val startValue = target.getField("TYPE_FROM_NOTIFY")?.get(null)?.toString()?.toInt()
                    if (startKey != null && startValue != null) {
                        putExtra(startKey, startValue)
                    }
                } catch (_: Exception) {
                    // Target activity does not follow the TYPE_START convention.
                }
            }
        } else {
            packageManager.getLaunchIntentForPackage(packageName) ?: Intent()
        }
        intent.flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
        return intent
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                NOTIFICATION_CHANNEL_ID,
                "SoftEther VPN",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "SoftEther VPN connection status"
                setShowBadge(false)
            }

            val notificationManager = getSystemService(NotificationManager::class.java)
            notificationManager?.createNotificationChannel(channel)
        }
    }

    /**
     * Cheapest possible foreground notification: no PendingIntent, no reflection,
     * no extra bundle work. Replaced a few lines later by [createNotification].
     */
    private fun createStubNotification(): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, NOTIFICATION_CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this)
        }
        return builder
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(getString(R.string.softether_notification_title_notconnect))
            .setOngoing(true)
            .setAutoCancel(false)
            .build()
    }

    /**
     * Content PendingIntent is cached: it is rebuilt on every notification update
     * (once per second while connected) and PendingIntent.getActivity() is a
     * synchronous binder call into ActivityManagerService. Re-issuing the same
     * intent every second needlessly competes with AMS — the same AMS calls whose
     * latency determines whether startForegroundService() meets its deadline.
     */
    private fun getContentPendingIntent(): PendingIntent {
        val target = notificationTargetActivity
        cachedContentPendingIntent?.let {
            if (cachedContentPendingIntentTarget === target) return it
        }
        val contentIntent = buildNotificationContentIntent()
        val pendingIntent = PendingIntent.getActivity(
            this, 0, contentIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        cachedContentPendingIntent = pendingIntent
        cachedContentPendingIntentTarget = target
        return pendingIntent
    }

    private fun createNotification(content: String, showDisconnectAction: Boolean = true): Notification {
        val contentPendingIntent = getContentPendingIntent()

        val notificationTitle = if (!currentSessionName.isNullOrEmpty()) {
            getString(R.string.softether_notification_title, currentSessionName)
        } else {
            getString(R.string.softether_notification_title_notconnect)
        }

        val builder = NotificationCompat.Builder(this, NOTIFICATION_CHANNEL_ID)
            .setContentTitle(notificationTitle)
            .setContentText(content)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentIntent(contentPendingIntent)
            .setOngoing(true)
            .setAutoCancel(false)

        if (showDisconnectAction) {
            val disconnectIntent = Intent(this, SoftEtherVpnService::class.java).apply {
                action = ACTION_DISCONNECT
            }
            val disconnectPendingIntent = PendingIntent.getService(
                this, 1, disconnectIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                getString(R.string.softether_disconnect),
                disconnectPendingIntent
            )
        }

        return builder.build()
    }

    private fun updateNotification(content: String, showDisconnectAction: Boolean = true) {
        val notification = createNotification(content, showDisconnectAction)
        val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        notificationManager.notify(NOTIFICATION_ID, notification)
    }

    private fun handleTrafficUpdate(snapshot: SoftEtherTrafficSnapshot) {
        accumulatePersistedTraffic(snapshot.diffInBytes, snapshot.diffOutBytes)
        // The snapshot is stored either way (the app reads the current values on
        // demand), but nothing is delivered to the UI and the notification is not
        // redrawn while the screen is off — nobody can see either of them, and
        // doing it once per second is what kept waking the CPU for nothing.
        storeTrafficSnapshot(snapshot)
        if (!isScreenInteractive) return
        notifyTrafficListeners(snapshot)
        if (currentState == STATE_CONNECTED && mDisplaySpeed) {
            updateNotification(formatTrafficSnapshot(snapshot))
        }
    }

    /**
     * Accumulates the byte deltas in memory and writes them to
     * SharedPreferences at most once per [TRAFFIC_PERSIST_INTERVAL_MS].
     * The totals are a user-visible statistic, not session state, so losing a
     * few seconds on a crash is acceptable — writing every second is not.
     */
    private fun accumulatePersistedTraffic(downloadedDelta: Long, uploadedDelta: Long) {
        if (downloadedDelta <= 0L && uploadedDelta <= 0L) return
        pendingDownloadedBytes += downloadedDelta
        pendingUploadedBytes += uploadedDelta
        val now = System.currentTimeMillis()
        if (lastTrafficPersistAtMs != 0L &&
            now - lastTrafficPersistAtMs < TRAFFIC_PERSIST_INTERVAL_MS
        ) return
        flushPersistedTraffic()
    }

    /** Writes any pending traffic totals to SharedPreferences. */
    private fun flushPersistedTraffic() {
        val downloaded = pendingDownloadedBytes
        val uploaded = pendingUploadedBytes
        if (downloaded <= 0L && uploaded <= 0L) return
        pendingDownloadedBytes = 0L
        pendingUploadedBytes = 0L
        lastTrafficPersistAtMs = System.currentTimeMillis()
        val prefs = getTrafficPrefs()
        prefs.edit()
            .putLong(DOWNLOADED_DATA_KEY, prefs.getLong(DOWNLOADED_DATA_KEY, 0L) + downloaded)
            .putLong(UPLOADED_DATA_KEY, prefs.getLong(UPLOADED_DATA_KEY, 0L) + uploaded)
            .apply()
    }

    private fun getTrafficPrefs(): SharedPreferences {
        return applicationContext.getSharedPreferences(
            applicationContext.packageName + TRAFFIC_PREFS_SUFFIX,
            Context.MODE_PRIVATE
        )
    }

    private fun formatTrafficSnapshot(snapshot: SoftEtherTrafficSnapshot): String {
        // Speed only, matching the SSTP notification: the totals made the
        // status line too long and are already shown in the app.
        return getString(
            R.string.softether_statusline_speed,
            humanReadableByteCount(snapshot.inBytesPerSecond(), true),
            humanReadableByteCount(snapshot.outBytesPerSecond(), true)
        )
    }

    private fun humanReadableByteCount(bytes: Long, speed: Boolean): String {
        val value = if (speed) bytes * 8.0 else bytes.toDouble()
        val unit = if (speed) 1000.0 else 1024.0
        val units = if (speed) {
            arrayOf("bit/s", "kbit/s", "Mbit/s", "Gbit/s")
        } else {
            arrayOf("B", "KB", "MB", "GB")
        }
        if (value <= 0.0) {
            return if (speed) "0 bit/s" else "0 B"
        }
        val exp = kotlin.math.min((kotlin.math.ln(value) / kotlin.math.ln(unit)).toInt(), units.lastIndex)
        val scaled = value / Math.pow(unit, exp.toDouble())
        return String.format(java.util.Locale.getDefault(), "%.1f %s", scaled, units[exp])
    }

    private var pendingStateRunnable: Runnable? = null

    @Volatile
    private var lastLoggedState: ConnectionState? = null

    private fun handleConnectionState(state: ConnectionState, hostname: String) {
        if (state != lastLoggedState) {
            lastLoggedState = state
            SoftEtherLog.append("STATE", state.name)
        }
        // During user-initiated stopVpn() we already sent STATE_DISCONNECTED to listeners,
        // removed the foreground notification, and launched IO cleanup.
        // Do NOT touch the notification here — the controller's disconnect() fires
        // onStateChange from the IO thread and would re-show a notification with a
        // disconnect action button.
        if (isStopping) {
            return
        }

        // Cancel any previously pending delayed state update to prevent stale state
        // from overwriting a newer state (e.g., old AUTH firing after CONNECTED)
        pendingStateRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingStateRunnable = null

        // If we are in ERROR state or DISCONNECTED (and not user disconnect),
        // show error notification but ALWAYS broadcast to activity so it doesn't get stuck
        if ((state == ConnectionState.ERROR || state == ConnectionState.DISCONNECTED) && !mIsUserDisconnect) {
            if (mWasConnected) {
                triggerDisconnectNotification()
                mWasConnected = false
            }
            // Still broadcast so the activity learns the connection is gone
            val stateValue = when (state) {
                ConnectionState.ERROR -> STATE_ERROR
                else -> STATE_DISCONNECTED
            }
            sendConnectionStateBroadcast(
                stateValue,
                "",
                if (state == ConnectionState.ERROR) controller?.lastErrorMessage.orEmpty() else ""
            )
            // The tunnel is gone and the user did not ask for it, so stop the
            // service instead of leaving it running with a foreground
            // notification and `isRunning` still set. That stale state made the
            // app's next connect a silent no-op ("VPN already running") and kept
            // a second SoftSSTP entry alive next to the other protocol's tunnel.
            // Re-entrant safe: stopVpn() ignores a second call.
            stopVpn(disconnectByError = state == ConnectionState.ERROR)
            return
        }

        val message = when (state) {
            ConnectionState.CONNECTING -> getString(R.string.softether_connecting)
            ConnectionState.TLS_HANDSHAKE -> getString(R.string.softether_tls_handshake)
            ConnectionState.PROTOCOL_HANDSHAKE -> getString(R.string.softether_protocol_handshake)
            ConnectionState.AUTHENTICATING -> getString(R.string.softether_authenticating)
            ConnectionState.SESSION_SETUP -> getString(R.string.softether_session_setup)
            ConnectionState.CONNECTED -> {
                val displayIp = controller?.assignedLocalIp ?: hostname
                getString(R.string.softether_connected, displayIp)
            }
            ConnectionState.DISCONNECTING -> getString(R.string.softether_disconnecting)
            ConnectionState.DISCONNECTED -> getString(R.string.softether_disconnected)
            ConnectionState.ERROR -> getString(R.string.softether_disconnected_by_error)
        }

        // Don't show the disconnect action button when we're already disconnecting
        val showDisconnectAction = state != ConnectionState.DISCONNECTING

        if (state == ConnectionState.CONNECTED) {
            mWasConnected = true
            mIsUserDisconnect = false
            startSlotWatchdog()
        }

        // Terminal states always pass through immediately
        val isTerminalState = state == ConnectionState.CONNECTED ||
                state == ConnectionState.DISCONNECTED ||
                state == ConnectionState.ERROR

        // Rate-limit non-terminal states to avoid flooding the UI
        val now = System.currentTimeMillis()
        if (!isTerminalState && now - lastStateUpdateTime < 200) {
            // Cancel any previously queued pending update first
            pendingStateRunnable?.let { mainHandler.removeCallbacks(it) }
            val stateValue = when (state) {
                ConnectionState.CONNECTING -> STATE_CONNECTING
                ConnectionState.TLS_HANDSHAKE -> STATE_TLS_HANDSHAKE
                ConnectionState.PROTOCOL_HANDSHAKE -> STATE_PROTOCOL_HANDSHAKE
                ConnectionState.AUTHENTICATING -> STATE_AUTHENTICATING
                ConnectionState.SESSION_SETUP -> STATE_SESSION_SETUP
                ConnectionState.CONNECTED -> STATE_CONNECTED
                ConnectionState.DISCONNECTING -> STATE_DISCONNECTING
                ConnectionState.DISCONNECTED -> STATE_DISCONNECTED
                ConnectionState.ERROR -> STATE_ERROR
            }
            pendingStateRunnable = Runnable {
                pendingStateRunnable = null
                updateNotification(message, showDisconnectAction)
                sendConnectionStateBroadcast(stateValue, "")
            }
            mainHandler.postDelayed(pendingStateRunnable!!, 200)
            return
        }

        lastStateUpdateTime = now

        // Terminal states clear any pending update
        if (isTerminalState) {
            pendingStateRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingStateRunnable = null
        }

        updateNotification(message, showDisconnectAction)

        val stateValue = when (state) {
            ConnectionState.CONNECTING -> STATE_CONNECTING
            ConnectionState.TLS_HANDSHAKE -> STATE_TLS_HANDSHAKE
            ConnectionState.PROTOCOL_HANDSHAKE -> STATE_PROTOCOL_HANDSHAKE
            ConnectionState.AUTHENTICATING -> STATE_AUTHENTICATING
            ConnectionState.SESSION_SETUP -> STATE_SESSION_SETUP
            ConnectionState.CONNECTED -> STATE_CONNECTED
            ConnectionState.DISCONNECTING -> STATE_DISCONNECTING
            ConnectionState.DISCONNECTED -> STATE_DISCONNECTED
            ConnectionState.ERROR -> STATE_ERROR
        }
        sendConnectionStateBroadcast(
            stateValue,
            if (state == ConnectionState.CONNECTED) (controller?.assignedLocalIp ?: hostname) else ""
        )
    }

    private fun registerNetworkReceiver() {
        if (networkCallbackRegistered) return
        val cm = ContextCompat.getSystemService(this, ConnectivityManager::class.java)
            ?: return
        // Register with a background Handler so ConnectivityManager's callback
        // delivery (incl. unparceling the NetworkCapabilities parcel) runs off
        // the main thread — otherwise a large parcel unparceled on main causes
        // ANRs in androidx ConnectivityManager$CallbackHandler (see Android docs).
        cm.registerDefaultNetworkCallback(networkCallback, Handler(networkCallbackThread.looper))

        // Underlying networks only: no VPN transport, so our own tunnel cannot
        // stand in for a real network.
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        try {
            cm.registerNetworkCallback(request, underlyingNetworkCallback, Handler(networkCallbackThread.looper))
        } catch (e: Exception) {
            Log.w(TAG, "Could not watch underlying networks", e)
        }
        networkCallbackRegistered = true
    }

    private fun unregisterNetworkReceiver() {
        if (!networkCallbackRegistered) return
        networkCallbackRegistered = false
        val cm = ContextCompat.getSystemService(this, ConnectivityManager::class.java)
            ?: return
        try {
            cm.unregisterNetworkCallback(networkCallback)
        } catch (e: IllegalArgumentException) {
            // Callback was not registered
        }
        try {
            cm.unregisterNetworkCallback(underlyingNetworkCallback)
        } catch (e: IllegalArgumentException) {
            // Callback was not registered
        }
        if (networkCallbackThread.isAlive) {
            networkCallbackThread.quitSafely()
        }
    }


    /**
     * True while the active network is the VPN network this service established.
     *
     * The tunnel address is what identifies our own VPN: the network that owns
     * the default route carries the address this service assigned to its
     * interface. The session id would say the same, but the platform strips it
     * from the capabilities a regular app gets (it reads back as null, while
     * dumpsys still shows it).
     *
     * Only asked when this tunnel was built to carry the default route: with
     * split tunneling the VPN is not supposed to be the default network, and
     * treating that as a lost slot would restart a working tunnel forever. A
     * device with no network at all is left to the reconnect logic.
     */
    private fun isVpnSlotOurs(): Boolean {
        if (!routesDefaultTraffic) return true
        val ownIp = controller?.assignedLocalIp
        if (ownIp.isNullOrBlank()) return true
        val cm = ContextCompat.getSystemService(this, ConnectivityManager::class.java) ?: return true
        // Asking for the active network is not enough: with the screen off the
        // platform hands back the plain Wi-Fi network while our VPN network is
        // still up and still carrying the default traffic (the default route
        // lives in the VPN's own routing table). That read as "slot lost" and
        // rebuilt a perfectly healthy tunnel every minute. Owning the slot means
        // some VPN network carries this tunnel's own address — the active network
        // is irrelevant either way.
        return cm.allNetworks.any { network ->
            val caps = cm.getNetworkCapabilities(network) ?: return@any false
            if (!caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return@any false
            val linkProperties = cm.getLinkProperties(network) ?: return@any false
            linkProperties.linkAddresses.any { it.address.hostAddress == ownIp }
        }
    }

    /** TEMPORARY diagnostic for the slot watchdog. */
    private fun describeNetworks(): String {
        val cm = ContextCompat.getSystemService(this, ConnectivityManager::class.java) ?: return "cm=null"
        val active = cm.activeNetwork?.let { cm.getNetworkCapabilities(it)?.let { c -> "activeVpn=${c.hasTransport(NetworkCapabilities.TRANSPORT_VPN)}" } } ?: "active=null"
        val all = cm.allNetworks.joinToString("; ") { n ->
            val caps = cm.getNetworkCapabilities(n)
            val lp = cm.getLinkProperties(n)
            "h=${n.networkHandle} vpn=${caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true} " +
                "addrs=${lp?.linkAddresses?.joinToString(",") { it.address.hostAddress ?: "?" }}"
        }
        return "$active | $all"
    }

    /**
     * Watches the VPN slot while a session is up. Rebuilding the tunnel is what
     * takes the slot back: establishVpnInterface() calls prepare(), which
     * dethrones the competing VPN.
     */
    private fun startSlotWatchdog() {
        if (jobSlotWatchdog?.isActive == true) return
        jobSlotWatchdog = serviceScope.launch {
            while (!isStopping) {
                delay(SLOT_CHECK_INTERVAL_MS)
                if (isStopping || controller?.isConnected() != true) continue
                if (isVpnSlotOurs()) {
                    slotReclaimAttempts = 0
                    continue
                }
                // TEMPORARY diagnostic: why does the slot look lost?
                SoftEtherLog.append(
                    "DIAG",
                    "slot check failed: ownIp=${controller?.assignedLocalIp} " +
                        "routesDefault=$routesDefaultTraffic ${describeNetworks()}"
                )
                // Another VPN owns the slot now. Give its startup a moment to
                // finish, then look again before acting on it.
                delay(SLOT_LOSS_SETTLE_MS)
                if (isVpnSlotOurs()) continue
                if (slotReclaimAttempts >= MAX_SLOT_RECLAIM_ATTEMPTS) {
                    if (slotReclaimAttempts == MAX_SLOT_RECLAIM_ATTEMPTS) {
                        slotReclaimAttempts++
                        SoftEtherLog.append("ERROR", "VPN slot is held by another app — giving up")
                    }
                    continue
                }
                slotReclaimAttempts++
                SoftEtherLog.append(
                    "SERVICE",
                    "VPN slot taken by another app — rebuilding the tunnel " +
                        "(attempt $slotReclaimAttempts/$MAX_SLOT_RECLAIM_ATTEMPTS)"
                )
                controller?.attemptReconnect()
            }
        }
    }

    private fun stopSlotWatchdog() {
        jobSlotWatchdog?.cancel()
        jobSlotWatchdog = null
    }
}
