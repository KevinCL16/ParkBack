package edu.utdallas.parkback

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Binder
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import java.io.File

/** A GPS test session stays alive after the Activity is hidden or recreated. */
class RecordingService : Service(), SensorRecorder.Listener {
    inner class LocalBinder : Binder() { val service get() = this@RecordingService }

    private data class Start(val length: Double, val forceAccel: Boolean, val referenceId: String?,
                             val lengthConfig: StepLengthConfig, val calibration: ImuCalibration,
                             val fieldTest: FieldTestPreset?)
    private val main = Handler(Looper.getMainLooper())
    private lateinit var recorder: SensorRecorder
    private var listener: SensorRecorder.Listener? = null
    private var shutdown = false
    private var ready = false
    private var previousZip: File? = null
    private var status: String? = null
    private var gpsStatus: String? = null
    private var errorMessage: String? = null
    private var liveError: String? = null
    private var pendingGpsStart: Start? = null
    private var stopReason: String? = null
    private var wakeLock: PowerManager.WakeLock? = null

    var busy = false
        private set
    var gpsTest = false
        private set
    var activeFieldTest: FieldTestPreset? = null
        private set
    var activeStepLength: Double? = null
        private set
    val stopping get() = stopReason != null
    var startedNs: Long? = null
        private set
    var navigator: ReturnNavigator? = null
        private set
    var alternateReturnRoute: ReturnRoute3D? = null
        private set
    var heightReference: ReturnHeightReference? = null
        private set

    override fun onCreate() {
        super.onCreate()
        recorder = SensorRecorder(this, this)
    }

    override fun onBind(intent: Intent) = LocalBinder()

    fun attach(client: SensorRecorder.Listener) {
        listener = client
        if (ready) client.onReady(previousZip)
        status?.let(client::onStatus)
        gpsStatus?.let(client::onGpsStatus)
        errorMessage?.let(client::onError)
        liveError?.let(client::onLiveError)
    }

    fun detach(client: SensorRecorder.Listener) {
        if (listener === client) listener = null
    }

    fun begin(length: Double, forceAccel: Boolean, lengthConfig: StepLengthConfig, gps: Boolean,
              navigation: ReturnNavigator?, height: ReturnHeightReference?, calibration: ImuCalibration,
              fieldTest: FieldTestPreset? = null, alternateRoute: ReturnRoute3D? = null) {
        if (busy) return
        busy = true
        gpsTest = gps
        activeFieldTest = fieldTest
        activeStepLength = length
        navigator = navigation
        alternateReturnRoute = alternateRoute
        heightReference = height
        errorMessage = null
        liveError = null
        gpsStatus = null
        val start = Start(length, forceAccel, navigation?.route?.sessionId, lengthConfig, calibration, fieldTest)
        if (gps) {
            pendingGpsStart = start
            try {
                startForegroundService(Intent(this, RecordingService::class.java).setAction(ACTION_START))
            } catch (error: RuntimeException) {
                failStart(error)
            }
        } else {
            startCapture(start, false)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> pendingGpsStart?.let { pending ->
                pendingGpsStart = null
                try {
                    showNotification()
                    wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
                        .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ParkBack:GPS recording").apply { acquire() }
                    startCapture(pending, true)
                    stopReason?.let(recorder::stop)
                } catch (error: RuntimeException) {
                    failStart(error)
                }
            }
            ACTION_STOP -> if (busy) stop("notification_stop") else stopSelf()
            else -> if (!busy) stopSelf()
        }
        return START_NOT_STICKY
    }

    private fun startCapture(settings: Start, gps: Boolean) {
        recorder.start(settings.length, settings.forceAccel, settings.referenceId, settings.lengthConfig, gps,
            settings.calibration, settings.fieldTest)
    }

    private fun showNotification() {
        (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).createNotificationChannel(
            NotificationChannel(CHANNEL, "ParkBack test recording", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, RecordingService::class.java)
            .setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setContentTitle("ParkBack GPS + IMU recording")
            .setContentText("Tap to open ParkBack or stop the test.")
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, "Stop recording", stop).build())
            .setOngoing(true)
            .build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        else startForeground(1, notification)
    }

    fun stop(reason: String) {
        if (!busy || stopReason != null) return
        stopReason = reason
        if (pendingGpsStart == null) recorder.stop(reason)
    }

    fun annotate(label: String, timestampNs: Long) = recorder.annotate(label, timestampNs)

    private fun failStart(error: RuntimeException) {
        finishState()
        errorMessage = "Could not start GPS test: ${error.message}. Check precise location and Android Location."
        listener?.onError(errorMessage!!)
    }

    private fun finishState() {
        busy = false
        startedNs = null
        pendingGpsStart = null
        stopReason = null
        navigator = null
        alternateReturnRoute = null
        heightReference = null
        liveError = null
        gpsStatus = null
        wakeLock?.takeIf { it.isHeld }?.release()
        wakeLock = null
        if (gpsTest) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        gpsTest = false
        activeFieldTest = null
        activeStepLength = null
    }

    private fun dispatch(action: () -> Unit) { main.post { if (!shutdown) action() } }

    override fun onReady(previousZip: File?) = dispatch {
        ready = true
        this.previousZip = previousZip
        listener?.onReady(previousZip)
    }
    override fun onStarted(startNs: Long) = dispatch {
        startedNs = startNs
        listener?.onStarted(startNs)
    }
    override fun onStatus(text: String) = dispatch {
        status = text
        listener?.onStatus(text)
    }
    override fun onGpsStatus(text: String) = dispatch {
        if (busy && gpsStatus != text) {
            gpsStatus = text
            listener?.onGpsStatus(text)
        }
    }
    override fun onLiveUpdate(snapshot: LivePdrSnapshot) = dispatch { listener?.onLiveUpdate(snapshot) }
    override fun onLiveError(message: String) = dispatch {
        liveError = message
        listener?.onLiveError(message)
    }
    override fun onFinished(zip: File) = dispatch {
        if (activeFieldTest == FieldTestPreset.GARAGE_OUTBOUND) {
            getSharedPreferences(FieldTestPreset.PREFERENCES, MODE_PRIVATE).edit()
                .putString(FieldTestPreset.OUTBOUND_FILE, zip.name).apply()
        }
        finishState()
        previousZip = zip
        listener?.onFinished(zip)
    }
    override fun onError(message: String) = dispatch {
        finishState()
        errorMessage = message
        listener?.onError(message)
    }

    override fun onDestroy() {
        shutdown = true
        finishState()
        recorder.close()
        super.onDestroy()
    }

    private companion object {
        const val CHANNEL = "parkback_recording"
        const val ACTION_START = "edu.utdallas.parkback.START_GPS"
        const val ACTION_STOP = "edu.utdallas.parkback.STOP_GPS"
    }
}
