package de.dennis.aod

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.KeyguardManager
import android.appwidget.AppWidgetHost
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.BitmapFactory
import android.graphics.Color
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.CalendarContract
import android.text.format.DateFormat
import android.util.SizeF
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextClock
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.random.Random

/**
 * Die eigentliche Always-On-Anzeige: schwarzer Bildschirm mit Uhr, Datum, Akku,
 * Benachrichtigungssymbolen und Widgets. Wird über dem Sperrbildschirm angezeigt.
 */
class AodActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var content: View
    private lateinit var battery: TextView
    private lateinit var icons: LinearLayout
    private lateinit var alarm: TextView
    private lateinit var calendar: TextView
    private lateinit var media: View
    private lateinit var mediaTitle: TextView
    private lateinit var mediaArtist: TextView
    private lateinit var mediaPlay: ImageButton
    private lateinit var hostedWidget: FrameLayout
    private lateinit var gestures: GestureDetector

    private val handler = Handler(Looper.getMainLooper())
    private var proximityLock: PowerManager.WakeLock? = null
    private var widgetHost: AppWidgetHost? = null

    private var mediaController: MediaController? = null
    private val mediaCallback = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) = updateMedia()
        override fun onPlaybackStateChanged(state: PlaybackState?) = updateMedia()
        override fun onSessionDestroyed() = pickMediaSession(activeSessions())
    }
    private val sessionsListener =
        MediaSessionManager.OnActiveSessionsChangedListener { pickMediaSession(it) }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val pct = if (level >= 0) level * 100 / scale else 0
            battery.text = if (charging) "⚡ $pct %" else "$pct %"
        }
    }

    /** Wecker wurde gestellt/geändert -> Anzeige sofort anpassen. */
    private val alarmReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = refreshAlarm()
    }

    /** Jede Minute: Inhalt leicht verschieben (gegen Einbrennen) und Widgets aktualisieren. */
    private val minuteTask = object : Runnable {
        override fun run() {
            val maxX = resources.displayMetrics.widthPixels * 0.06f
            val maxY = resources.displayMetrics.heightPixels * 0.08f
            content.animate()
                .translationX(Random.nextFloat() * 2 * maxX - maxX)
                .translationY(Random.nextFloat() * 2 * maxY - maxY)
                .setDuration(1500)
                .start()
            refreshAlarm()
            refreshCalendar()
            handler.postDelayed(this, 60_000)
        }
    }

    // ---------------- Akku sparen im Dunkeln ----------------
    private var sensorManager: SensorManager? = null
    private var isDark = false
    private var pendingDark = false
    private val applyDarkTask = Runnable { setDark(pendingDark) }

    /** Im Dunkeln lange genug -> Bildschirm darf über die normale Display-Zeitabschaltung ausgehen. */
    private val darkOffTask = Runnable {
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        content.animate().alpha(0f).setDuration(2000).start()
    }

    private val lightListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val lux = event.values[0]
            // Hysterese, damit es nicht ständig hin- und herspringt
            val dark = if (isDark) lux < DARK_LUX_OFF else lux < DARK_LUX_ON
            if (dark != pendingDark) {
                pendingDark = dark
                handler.removeCallbacks(applyDarkTask)
                handler.postDelayed(applyDarkTask, 4000)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
    }

    private val timeoutTask = Runnable {
        AodService.suppressUntilUnlock = true
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        prefs = Prefs(this)

        setShowWhenLocked(true)
        setTurnScreenOn(true)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.attributes = window.attributes.apply {
            layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }

        setContentView(R.layout.activity_aod)
        content = findViewById(R.id.content)
        battery = findViewById(R.id.battery)
        icons = findViewById(R.id.icons)
        alarm = findViewById(R.id.alarm)
        calendar = findViewById(R.id.calendar)
        media = findViewById(R.id.media)
        mediaTitle = findViewById(R.id.mediaTitle)
        mediaArtist = findViewById(R.id.mediaArtist)
        mediaPlay = findViewById(R.id.mediaPlay)
        hostedWidget = findViewById(R.id.hostedWidget)
        hideSystemBars()
        applyBrightness()
        applyClockDesign()
        applyBackground()

        findViewById<TextView>(R.id.hint).setText(
            if (prefs.singleTapToExit) R.string.tap_hint else R.string.double_tap_hint
        )

        gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                if (!prefs.singleTapToExit) return false
                unlock()
                return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                unlock()
                return true
            }
        })
        findViewById<View>(R.id.root).setOnTouchListener { _, ev -> gestures.onTouchEvent(ev) }

        setupMediaButtons()
        setupHostedWidget()

        // Bildschirm aus, wenn das Handy in der Tasche/umgedreht liegt (Näherungssensor).
        val pm = getSystemService(PowerManager::class.java)
        if (pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) {
            proximityLock = pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "aod:proximity")
        }
    }

    override fun onResume() {
        super.onResume()
        // Beim Zurückkehren sofort alles auffrischen.
        refreshIcons()
        refreshAlarm()
        refreshCalendar()
        pickMediaSession(activeSessions())
    }

    override fun onPause() {
        super.onPause()
        lastVisibleAt = SystemClock.elapsedRealtime()
    }

    /*
     * Alles Live-Aktualisierende läuft von onStart bis onStop (solange die Anzeige sichtbar ist),
     * nicht nur onResume/onPause: Über dem Sperrbildschirm ist die Anzeige oft sichtbar,
     * aber nicht „resumed“ – dann blieben Musik, Wecker und Termin sonst leer.
     */
    override fun onStart() {
        super.onStart()
        registerReceiver(batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        registerReceiver(alarmReceiver, IntentFilter(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED))
        NotificationWatcher.listener = {
            runOnUiThread {
                refreshIcons()
                // Benachrichtigungs-Dienst ist (wieder) verbunden -> Musik neu suchen
                if (mediaController == null) startMedia()
            }
        }
        refreshIcons()
        startMedia()
        runCatching { widgetHost?.startListening() }
        handler.post(minuteTask)
        if (prefs.timeoutMinutes > 0) handler.postDelayed(timeoutTask, prefs.timeoutMinutes * 60_000L)
        proximityLock?.takeIf { !it.isHeld }?.acquire(12 * 60 * 60 * 1000L)
        startLightSensor()
    }

    override fun onStop() {
        super.onStop()
        lastVisibleAt = SystemClock.elapsedRealtime()
        runCatching { unregisterReceiver(batteryReceiver) }
        runCatching { unregisterReceiver(alarmReceiver) }
        NotificationWatcher.listener = null
        stopMedia()
        runCatching { widgetHost?.stopListening() }
        handler.removeCallbacksAndMessages(null)
        sensorManager?.unregisterListener(lightListener)
        proximityLock?.takeIf { it.isHeld }?.release()
        // Sobald etwas anderes im Vordergrund ist (Entsperren, Anruf …) AOD schließen.
        if (!isFinishing) finish()
    }

    override fun onDestroy() {
        lastVisibleAt = SystemClock.elapsedRealtime()
        if (current === this) current = null
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        // Zurück-Taste ignorieren
    }

    private fun unlock() {
        val km = getSystemService(KeyguardManager::class.java)
        km.requestDismissKeyguard(this, null)
        finish()
    }

    // ---------------- Benachrichtigungen ----------------

    private fun refreshIcons() {
        icons.removeAllViews()
        if (!prefs.showNotifications) return
        val list = NotificationWatcher.instance?.currentIcons() ?: return
        val size = (resources.displayMetrics.density * 22).toInt()
        val margin = (resources.displayMetrics.density * 6).toInt()
        for (icon in list.take(8)) {
            val iv = ImageView(this)
            iv.setImageIcon(icon)
            iv.imageTintList = ColorStateList.valueOf(Color.parseColor("#BBBBBB"))
            iv.layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginStart = margin; marginEnd = margin
            }
            icons.addView(iv)
        }
    }

    // ---------------- Widget: Wecker ----------------

    private fun refreshAlarm() {
        val next = getSystemService(AlarmManager::class.java).nextAlarmClock
        if (!prefs.showAlarm || next == null) {
            alarm.visibility = View.GONE
            return
        }
        val pattern = if (DateFormat.is24HourFormat(this)) "EEE HH:mm" else "EEE h:mm a"
        alarm.text = "⏰  " + SimpleDateFormat(pattern, Locale.getDefault()).format(Date(next.triggerTime))
        alarm.visibility = View.VISIBLE
    }

    // ---------------- Widget: Kalender ----------------

    private fun refreshCalendar() {
        if (!prefs.showCalendar ||
            checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED
        ) {
            calendar.visibility = View.GONE
            return
        }
        val now = System.currentTimeMillis()
        val builder = CalendarContract.Instances.CONTENT_URI.buildUpon()
        ContentUris.appendId(builder, now - 24 * 60 * 60 * 1000L) // ganztägige Termine von heute mitnehmen
        ContentUris.appendId(builder, now + 48 * 60 * 60 * 1000L)
        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY
        )
        val timeFmt = SimpleDateFormat(
            if (DateFormat.is24HourFormat(this)) "HH:mm" else "h:mm a", Locale.getDefault()
        )
        var timed: String? = null
        var allDayText: String? = null
        runCatching {
            contentResolver.query(
                builder.build(), projection, null, null, "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { c ->
                while (c.moveToNext()) {
                    val title = c.getString(0)
                    if (title.isNullOrBlank()) continue
                    val begin = c.getLong(1)
                    val end = c.getLong(2)
                    val allDay = c.getInt(3) == 1
                    if (end <= now) continue
                    if (allDay) {
                        // Ganztägige Termine sind in UTC gespeichert.
                        val day = dayLabel(begin, utc = true)
                        if (allDayText == null && day != null) allDayText = "📅  $day: $title"
                    } else if (timed == null) {
                        val day = if (begin <= now) getString(R.string.cal_now) else dayLabel(begin, utc = false)
                        if (day != null) timed = "📅  $day ${timeFmt.format(Date(begin))}  $title"
                    }
                    if (timed != null) break
                }
            }
        }
        // Uhrzeit-Termine haben Vorrang, sonst ganztägige.
        val text = timed ?: allDayText
        calendar.text = text ?: ""
        calendar.visibility = if (text != null) View.VISIBLE else View.GONE
    }

    /** "Heute" / "Morgen" für einen Zeitpunkt, null wenn weiter weg. */
    private fun dayLabel(time: Long, utc: Boolean): String? {
        val cal = java.util.Calendar.getInstance(
            if (utc) java.util.TimeZone.getTimeZone("UTC") else java.util.TimeZone.getDefault()
        ).apply { timeInMillis = time }
        val today = java.util.Calendar.getInstance()
        val sameDay = { a: java.util.Calendar, b: java.util.Calendar ->
            a.get(java.util.Calendar.YEAR) == b.get(java.util.Calendar.YEAR) &&
                a.get(java.util.Calendar.DAY_OF_YEAR) == b.get(java.util.Calendar.DAY_OF_YEAR)
        }
        if (sameDay(cal, today)) return getString(R.string.cal_today)
        today.add(java.util.Calendar.DAY_OF_YEAR, 1)
        if (sameDay(cal, today)) return getString(R.string.cal_tomorrow)
        return null
    }

    // ---------------- Widget: Musik ----------------

    private fun setupMediaButtons() {
        findViewById<ImageButton>(R.id.mediaPrev).setOnClickListener {
            mediaController?.transportControls?.skipToPrevious()
        }
        findViewById<ImageButton>(R.id.mediaNext).setOnClickListener {
            mediaController?.transportControls?.skipToNext()
        }
        mediaPlay.setOnClickListener {
            val c = mediaController ?: return@setOnClickListener
            if (c.playbackState?.state == PlaybackState.STATE_PLAYING) c.transportControls.pause()
            else c.transportControls.play()
        }
        val tint = ColorStateList.valueOf(Color.parseColor("#AAAAAA"))
        for (id in intArrayOf(R.id.mediaPrev, R.id.mediaPlay, R.id.mediaNext)) {
            findViewById<ImageButton>(id).imageTintList = tint
        }
    }

    private fun listenerComponent() = ComponentName(this, NotificationWatcher::class.java)

    private fun activeSessions(): List<MediaController>? = runCatching {
        getSystemService(MediaSessionManager::class.java).getActiveSessions(listenerComponent())
    }.getOrNull()

    private fun startMedia() {
        if (!prefs.showMedia) {
            media.visibility = View.GONE
            return
        }
        // Funktioniert nur mit erlaubtem Benachrichtigungszugriff, sonst SecurityException.
        runCatching {
            getSystemService(MediaSessionManager::class.java)
                .addOnActiveSessionsChangedListener(sessionsListener, listenerComponent(), handler)
        }
        pickMediaSession(activeSessions())
    }

    private fun stopMedia() {
        runCatching {
            getSystemService(MediaSessionManager::class.java)
                .removeOnActiveSessionsChangedListener(sessionsListener)
        }
        mediaController?.unregisterCallback(mediaCallback)
        mediaController = null
    }

    private fun pickMediaSession(list: List<MediaController>?) {
        mediaController?.unregisterCallback(mediaCallback)
        mediaController = list?.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING }
            ?: list?.firstOrNull()
        mediaController?.registerCallback(mediaCallback, handler)
        updateMedia()
    }

    private fun updateMedia() {
        val c = mediaController
        val md = c?.metadata
        val title = md?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: md?.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE)
            ?: md?.description?.title?.toString()
        if (!prefs.showMedia || c == null || md == null || title.isNullOrBlank()) {
            media.visibility = View.GONE
            return
        }
        mediaTitle.text = title
        mediaArtist.text = md.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: md.description?.subtitle?.toString() ?: ""
        val playing = c.playbackState?.state == PlaybackState.STATE_PLAYING
        mediaPlay.setImageResource(
            if (playing) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        )
        media.visibility = View.VISIBLE
    }

    // ---------------- Beliebiges Android-Widget ----------------

    private fun setupHostedWidget() {
        hostedWidget.removeAllViews()
        val id = prefs.hostedWidgetId
        val info = if (id != -1) WidgetHost.manager(this).getAppWidgetInfo(id) else null
        if (info == null) {
            hostedWidget.visibility = View.GONE
            return
        }
        val host = WidgetHost.host(this)
        widgetHost = host
        val view = runCatching { host.createView(this, id, info) }.getOrNull()
        if (view == null) {
            hostedWidget.visibility = View.GONE
            return
        }
        val density = resources.displayMetrics.density
        val widthPx = (320 * density).toInt()
        val heightPx = maxOf(info.minHeight, (150 * density).toInt())
        view.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, heightPx)
        hostedWidget.addView(view)
        hostedWidget.visibility = View.VISIBLE

        // Dem Widget mitteilen, wie groß es ist. Ohne diese Angabe bleiben viele moderne
        // Widgets (Android 12+) leer oder zeigen „Widget kann nicht geladen werden“.
        val wDp = widthPx / density
        val hDp = heightPx / density
        runCatching {
            if (Build.VERSION.SDK_INT >= 31) {
                view.updateAppWidgetSize(Bundle(), listOf(SizeF(wDp, hDp)))
            } else {
                @Suppress("DEPRECATION")
                view.updateAppWidgetSize(null, wDp.toInt(), hDp.toInt(), wDp.toInt(), hDp.toInt())
            }
        }
    }

    // ---------------- Uhr-Design ----------------

    private fun applyClockDesign() {
        val clock = findViewById<TextClock>(R.id.clock)
        val analog = findViewById<AnalogClockView>(R.id.analogClock)
        val color = ClockDesign.color(prefs.clockColor)
        when (prefs.clockStyle) {
            2 -> { // analog
                clock.visibility = View.GONE
                analog.visibility = View.VISIBLE
                analog.color = color
            }
            else -> {
                analog.visibility = View.GONE
                clock.visibility = View.VISIBLE
                clock.setTextColor(color)
                clock.typeface = ClockDesign.typeface(prefs.clockFont)
                if (prefs.clockStyle == 1) {
                    // Große Ziffern: Stunden über Minuten
                    clock.format24Hour = "HH\nmm"
                    clock.format12Hour = "hh\nmm"
                    clock.textSize = 120f
                    clock.setLineSpacing(0f, 0.85f)
                } else {
                    clock.format24Hour = "HH:mm"
                    clock.format12Hour = "h:mm"
                    clock.textSize = 84f
                }
            }
        }
    }

    // ---------------- Hintergrundbild ----------------

    private fun applyBackground() {
        val view = findViewById<ImageView>(R.id.background)
        val file = ClockDesign.backgroundFile(this)
        val bmp = if (file.exists()) runCatching { BitmapFactory.decodeFile(file.path) }.getOrNull() else null
        if (bmp == null) {
            view.visibility = View.GONE
            return
        }
        view.setImageBitmap(bmp)
        view.alpha = prefs.bgBrightness.coerceIn(0, 100) / 100f
        view.visibility = View.VISIBLE
    }

    // ---------------- Dunkel-Modus ----------------

    private fun startLightSensor() {
        if (!prefs.dimInDark && prefs.darkOffMinutes == 0) return
        val sm = getSystemService(SensorManager::class.java)
        val light = sm?.getDefaultSensor(Sensor.TYPE_LIGHT) ?: return
        sensorManager = sm
        sm.registerListener(lightListener, light, SensorManager.SENSOR_DELAY_NORMAL)
    }

    private fun setDark(dark: Boolean) {
        if (dark == isDark) return
        isDark = dark
        applyBrightness()
        handler.removeCallbacks(darkOffTask)
        if (dark && prefs.darkOffMinutes > 0) {
            handler.postDelayed(darkOffTask, prefs.darkOffMinutes * 60_000L)
        } else {
            // Wieder hell: Anzeige zurückholen
            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            content.animate().alpha(1f).setDuration(500).start()
        }
    }

    private fun applyBrightness() {
        window.attributes = window.attributes.apply {
            screenBrightness = if (isDark && prefs.dimInDark) 0.01f
            else prefs.brightness.coerceIn(1, 100) / 100f
        }
        // Im Dunkeln auch den Inhalt etwas zurücknehmen
        content.alpha = if (isDark && prefs.dimInDark) 0.6f else 1f
        findViewById<View>(R.id.background).alpha =
            prefs.bgBrightness.coerceIn(0, 100) / 100f * (if (isDark && prefs.dimInDark) 0.5f else 1f)
    }

    private fun hideSystemBars() {
        window.setDecorFitsSystemWindows(false)
        window.insetsController?.let {
            it.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
            it.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    companion object {
        @Volatile var current: AodActivity? = null
        @Volatile var lastVisibleAt: Long = 0

        /** Unter diesem Lichtwert (Lux) gilt es als dunkel, darüber wieder als hell. */
        private const val DARK_LUX_ON = 3f
        private const val DARK_LUX_OFF = 10f
    }
}
