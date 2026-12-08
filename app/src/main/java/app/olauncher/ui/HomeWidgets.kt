package app.olauncher.ui

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.Spannable
import android.text.SpannableString
import android.text.format.DateFormat
import android.text.style.ForegroundColorSpan
import android.content.res.ColorStateList
import android.text.InputType
import android.annotation.SuppressLint
import android.view.Gravity
import android.view.MotionEvent
import android.view.WindowManager
import android.widget.EditText
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationManagerCompat
import androidx.core.view.isVisible
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import app.olauncher.R
import app.olauncher.data.Constants
import app.olauncher.data.Prefs
import app.olauncher.databinding.DialogWeatherBinding
import app.olauncher.databinding.HomeMediaBinding
import app.olauncher.databinding.HomeWidgetsBinding
import app.olauncher.helper.createDialog
import app.olauncher.helper.dpToPx
import app.olauncher.helper.getColorFromAttr
import app.olauncher.helper.widgets.CalendarEvent
import app.olauncher.helper.widgets.CalendarHelper
import app.olauncher.helper.widgets.MediaNotificationListener
import app.olauncher.helper.widgets.WeatherHelper
import app.olauncher.helper.widgets.WeatherInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Weather, calendar and Spotify widgets on the home screen.
 * Owned by [HomeFragment]; call [onResume] and [onPause] from the fragment.
 */
class HomeWidgets(
    private val fragment: Fragment,
    private val binding: HomeWidgetsBinding,
    private val media: HomeMediaBinding, // Spotify, at the bottom of the screen
    private val prefs: Prefs,
) {
    private val context: Context get() = fragment.requireContext()
    private val handler = Handler(Looper.getMainLooper())
    private var horizontalGravity = Gravity.START

    init {
        binding.weatherLayout.setOnClickListener { showWeatherDialog() }
        binding.noteText.setOnClickListener { showNoteDialog() }
        initSeeking()

        media.mediaInfo.setOnClickListener { openSpotify() }
        media.mediaPrevious.setOnClickListener { controller?.transportControls?.skipToPrevious() }
        media.mediaNext.setOnClickListener { controller?.transportControls?.skipToNext() }
        media.mediaIdleLabel.setOnClickListener { openSpotify() }
        media.mediaIdlePlay.setOnClickListener { startSpotifyPlayback() }
        media.mediaPlayPause.setOnClickListener {
            val controls = controller?.transportControls ?: return@setOnClickListener
            if (isPlaying(controller?.playbackState)) controls.pause() else controls.play()
        }
        media.mediaLike.setOnClickListener {
            val action = findLikeAction(controller?.playbackState) ?: return@setOnClickListener
            controller?.transportControls?.sendCustomAction(action, action.extras)
        }
    }

    fun onResume() {
        // Widgets need the vertical space they only have in portrait
        if (context.resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            binding.root.isVisible = false
            media.root.isVisible = false
            return
        }
        refreshWeather()
        refreshCalendar()
        renderNote()
        startMedia()
        updateRootVisibility()
    }

    fun onPause() {
        stopMedia()
        handler.removeCallbacksAndMessages(null)
    }

    fun setAlignment(gravity: Int) {
        horizontalGravity = gravity
        binding.root.gravity = gravity
        binding.calendarLayout.gravity = gravity
        binding.noteText.gravity = gravity
        for (i in 0 until binding.calendarLayout.childCount)
            (binding.calendarLayout.getChildAt(i) as? TextView)?.gravity = gravity
        media.root.gravity = gravity
        media.mediaLayout.gravity = gravity
        (media.mediaIdle.layoutParams as LinearLayout.LayoutParams).apply {
            marginStart = if (gravity == Gravity.START) (-8).dpToPx() else 0
        }
        media.mediaInfo.gravity = gravity
        media.mediaTitle.gravity = gravity
        media.mediaArtist.gravity = gravity
        // Line the control icons up with the text edge, not their touch padding
        (media.mediaControls.layoutParams as LinearLayout.LayoutParams).apply {
            marginStart = if (gravity == Gravity.START) (-8).dpToPx() else 0
            marginEnd = if (gravity == Gravity.END) (-8).dpToPx() else 0
        }
        media.mediaControls.requestLayout()
    }

    private fun updateRootVisibility() {
        binding.root.isVisible = binding.weatherLayout.isVisible || binding.calendarLayout.isVisible ||
                binding.noteText.isVisible
        media.root.isVisible = media.mediaLayout.isVisible || media.mediaIdle.isVisible
    }

    // region Weather

    private var weatherJob: Job? = null
    private var lastWeatherAttempt = 0L

    private fun refreshWeather() {
        if (!prefs.weatherWidget || !WeatherHelper.hasLocationPermission(context)) {
            binding.weatherLayout.isVisible = false
            return
        }
        renderWeather()

        val now = System.currentTimeMillis()
        // Weather cached by older versions has no forecast yet
        val stale = now - prefs.weatherCacheTime > Constants.WEATHER_REFRESH_MINUTES * 60_000L ||
                WeatherInfo.fromJson(prefs.weatherCache)?.hourly.isNullOrEmpty()
        // After a failed attempt, wait a bit instead of retrying on every return to home
        val recentlyTried = now - lastWeatherAttempt < 2 * 60_000L
        if (!stale || recentlyTried || weatherJob?.isActive == true) return

        lastWeatherAttempt = now
        val appContext = context.applicationContext
        weatherJob = fragment.viewLifecycleOwner.lifecycleScope.launch {
            val location = WeatherHelper.getLocation(appContext) ?: return@launch
            val json = WeatherHelper.fetchWeather(location.latitude, location.longitude) ?: return@launch
            prefs.weatherCache = json
            prefs.weatherCacheTime = System.currentTimeMillis()
            val name = WeatherHelper.getLocationName(appContext, location)
            if (name.isNotEmpty()) prefs.weatherLocationName = name
            renderWeather()
            updateRootVisibility()
        }
    }

    private fun renderWeather() {
        val tooOld = System.currentTimeMillis() - prefs.weatherCacheTime > 12 * 60 * 60_000L
        val info = if (tooOld) null else WeatherInfo.fromJson(prefs.weatherCache)
        if (info == null) {
            binding.weatherLayout.isVisible = false
            return
        }
        binding.weatherLayout.isVisible = true
        binding.weatherIcon.setImageResource(info.iconRes)
        binding.weatherTemp.text = info.formatTemp(info.temperature)
    }

    private fun showWeatherDialog() {
        val info = WeatherInfo.fromJson(prefs.weatherCache) ?: return
        val context = context
        val dialog = context.createDialog(R.string.weather, R.string.okay) { container ->
            val body = DialogWeatherBinding.inflate(LayoutInflater.from(container.context), container, false)
            body.weatherIcon.setImageResource(info.iconRes)
            body.weatherTemp.text = info.formatTemp(info.temperature)
            body.weatherCondition.text = context.getString(info.condition.labelRes)

            // Every other hour for the next 12 hours
            info.hourly.filterIndexed { index, _ -> index % 2 == 0 }.take(6).forEachIndexed { index, hour ->
                val label = if (index == 0) context.getString(R.string.weather_now) else formatHour(hour.time)
                body.weatherHourly.addView(
                    createHourColumn(label, hour.iconRes, info.formatTemp(hour.temperature)),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                )
            }
            body.weatherHourly.isVisible = body.weatherHourly.childCount > 0

            info.daily.take(5).forEachIndexed { index, day ->
                if (day.high == null || day.low == null) return@forEachIndexed
                val label = if (index == 0) context.getString(R.string.calendar_today) else formatWeekday(day.date)
                body.weatherDaily.addView(
                    createDayRow(label, day.iconRes, context.getString(R.string.weather_high_low, info.formatTemp(day.high), info.formatTemp(day.low)))
                )
            }
            body.weatherDaily.isVisible = body.weatherDaily.childCount > 0

            val rows = mutableListOf<Pair<Int, String>>()
            // Today's high / low is already in the daily list when there is one
            if (info.high != null && info.low != null && body.weatherDaily.childCount == 0)
                rows += R.string.weather_label_high_low to
                        context.getString(R.string.weather_high_low, info.formatTemp(info.high), info.formatTemp(info.low))
            info.rainChance?.let { rows += R.string.weather_label_rain to "$it%" }
            rows += R.string.weather_label_feels_like to info.formatTemp(info.feelsLike)
            rows += R.string.weather_label_humidity to "${info.humidity}%"
            rows += R.string.weather_label_wind to info.formatWind()
            info.sunrise?.let { rows += R.string.weather_label_sunrise to formatClockTime(it) }
            info.sunset?.let { rows += R.string.weather_label_sunset to formatClockTime(it) }
            for ((label, value) in rows) body.weatherRows.addView(createWeatherRow(context.getString(label), value))

            val footer = mutableListOf<String>()
            if (prefs.weatherLocationName.isNotEmpty()) footer += prefs.weatherLocationName
            footer += context.getString(R.string.weather_updated, DateFormat.getTimeFormat(context).format(Date(prefs.weatherCacheTime)))
            body.weatherFooter.text = footer.joinToString("  ·  ")
            body.root
        }
        dialog.showRespectingStatusBar()
    }

    private fun createHourColumn(label: String, iconRes: Int, temp: String): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            addView(TextView(context, null, 0, R.style.TextSmall).apply {
                text = label
                textSize = 12f
                alpha = 0.6f
                maxLines = 1
                setTextColor(context.getColorFromAttr(R.attr.primaryColor))
            })
            addView(ImageView(context).apply {
                setImageResource(iconRes)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(22.dpToPx(), 22.dpToPx()).apply { setMargins(0, 6.dpToPx(), 0, 6.dpToPx()) })
            addView(TextView(context, null, 0, R.style.TextSmall).apply {
                text = temp
                setTextColor(context.getColorFromAttr(R.attr.primaryColor))
            })
        }

    private fun createDayRow(label: String, iconRes: Int, temps: String): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 5.dpToPx(), 0, 5.dpToPx())
            addView(TextView(context, null, 0, R.style.TextSmall).apply {
                text = label
                setTextColor(context.getColorFromAttr(R.attr.primaryColor))
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(ImageView(context).apply {
                setImageResource(iconRes)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(20.dpToPx(), 20.dpToPx()))
            addView(TextView(context, null, 0, R.style.TextSmallBold).apply {
                text = temps
                gravity = Gravity.END
                setTextColor(context.getColorFromAttr(R.attr.primaryColor))
            }, LinearLayout.LayoutParams(88.dpToPx(), LinearLayout.LayoutParams.WRAP_CONTENT))
        }

    /** "14:00" from the API as "14:00" or "2 PM", following the 12/24 hour setting. */
    private fun formatHour(hhmm: String): String = try {
        val parsed = SimpleDateFormat("HH:mm", Locale.US).parse(hhmm)
        val pattern = if (DateFormat.is24HourFormat(context)) "HH:mm" else "h a"
        if (parsed == null) hhmm else SimpleDateFormat(pattern, Locale.getDefault()).format(parsed)
    } catch (e: Exception) {
        hhmm
    }

    /** "2026-12-09" as a short weekday, e.g. "Wed". */
    private fun formatWeekday(date: String): String = try {
        val parsed = SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date)
        if (parsed == null) date else SimpleDateFormat("EEE", Locale.getDefault()).format(parsed)
    } catch (e: Exception) {
        date
    }

    private fun createWeatherRow(label: String, value: String): View {
        fun cell(text: String, bold: Boolean) = TextView(context, null, 0, if (bold) R.style.TextSmallBold else R.style.TextSmall).apply {
            this.text = text
            setTextColor(context.getColorFromAttr(R.attr.primaryColor))
        }
        return FrameLayout(context).apply {
            setPadding(0, 6.dpToPx(), 0, 6.dpToPx())
            addView(cell(label, false), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START
            ))
            addView(cell(value, true), FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.END
            ))
        }
    }

    /** "18:05" from the API, shown in the user's 12/24 hour setting. */
    private fun formatClockTime(hhmm: String): String = try {
        val parsed = SimpleDateFormat("HH:mm", Locale.US).parse(hhmm)
        if (parsed == null) hhmm else DateFormat.getTimeFormat(context).format(parsed)
    } catch (e: Exception) {
        hhmm
    }

    // endregion

    // region Calendar

    private var calendarJob: Job? = null

    private fun refreshCalendar() {
        if (!prefs.calendarWidget || !CalendarHelper.hasCalendarPermission(context)) {
            binding.calendarLayout.isVisible = false
            return
        }
        if (calendarJob?.isActive == true) return
        val appContext = context.applicationContext
        calendarJob = fragment.viewLifecycleOwner.lifecycleScope.launch {
            val events = withContext(Dispatchers.IO) { CalendarHelper.getUpcomingEvents(appContext, maxEvents = 2) }
            renderCalendar(events)
            updateRootVisibility()
        }
    }

    private fun renderCalendar(events: List<CalendarEvent>) {
        val layout = binding.calendarLayout
        layout.removeAllViews()
        if (events.isEmpty()) {
            layout.addView(createCalendarRow(null, context.getString(R.string.calendar_no_events)).apply {
                alpha = 0.75f
                setOnClickListener { CalendarHelper.openGoogleCalendar(context) }
            })
        } else {
            for (event in events) {
                layout.addView(createCalendarRow(eventTimeLabel(event), event.title.ifEmpty { "—" }).apply {
                    setOnClickListener { CalendarHelper.openEvent(context, event) }
                    setOnLongClickListener {
                        CalendarHelper.openGoogleCalendar(context)
                        true
                    }
                })
            }
        }
        layout.isVisible = true
    }

    private fun eventTimeLabel(event: CalendarEvent): String {
        val now = System.currentTimeMillis()
        val day = CalendarHelper.dayIndex(maxOf(event.begin, now))
        val dayLabel = if (day <= 0) context.getString(R.string.calendar_today) else context.getString(R.string.calendar_tomorrow)
        return when {
            event.allDay -> dayLabel
            event.begin <= now -> context.getString(R.string.calendar_now)
            day <= 0 -> DateFormat.getTimeFormat(context).format(Date(event.begin))
            else -> "$dayLabel ${DateFormat.getTimeFormat(context).format(Date(event.begin))}"
        }
    }

    private fun createCalendarRow(label: String?, title: String): TextView {
        val text = if (label == null) SpannableString(title) else SpannableString("$label   $title").apply {
            setSpan(
                ForegroundColorSpan(context.getColorFromAttr(R.attr.primaryColorTrans80)),
                0, label.length, Spannable.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        return TextView(context, null, 0, R.style.TextSmall).apply {
            this.text = text
            gravity = horizontalGravity
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            maxWidth = 300.dpToPx()
            setPadding(3.dpToPx(), 4.dpToPx(), 3.dpToPx(), 4.dpToPx())
            isClickable = true
            isFocusable = true
        }
    }

    // endregion

    // region Note

    private fun renderNote() {
        binding.noteText.isVisible = prefs.noteWidget
        if (!prefs.noteWidget) return
        val note = prefs.noteText
        binding.noteText.text = note.ifBlank { context.getString(R.string.note_placeholder) }
        binding.noteText.alpha = if (note.isBlank()) 0.5f else 1f
    }

    private fun showNoteDialog() {
        val context = context
        lateinit var input: EditText
        val dialog = context.createDialog(
            title = R.string.note,
            action = R.string.save,
            neutral = if (prefs.noteText.isNotBlank()) R.string.clear else 0,
            onNeutral = {
                prefs.noteText = ""
                renderNote()
            },
            onAction = {
                prefs.noteText = input.text.toString().trim()
                renderNote()
            },
        ) { container ->
            input = EditText(container.context).apply {
                setText(prefs.noteText)
                setSelection(text.length)
                hint = context.getString(R.string.note_hint)
                textSize = 18f
                maxLines = 3
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                        InputType.TYPE_TEXT_FLAG_MULTI_LINE
                setTextColor(context.getColorFromAttr(R.attr.primaryColor))
                setHintTextColor(context.getColorFromAttr(R.attr.primaryColorTrans50))
                backgroundTintList = ColorStateList.valueOf(context.getColorFromAttr(R.attr.primaryColorTrans50))
            }
            FrameLayout(container.context).apply {
                setPadding(0, 16.dpToPx(), 8.dpToPx(), 8.dpToPx())
                addView(input, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
            }
        }
        dialog.showRespectingStatusBar()
        // Open the keyboard straight away
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        input.requestFocus()
    }

    // endregion

    // region Spotify

    private var sessionManager: MediaSessionManager? = null
    private var controller: MediaController? = null
    private val listenerComponent by lazy { ComponentName(context, MediaNotificationListener::class.java) }
    private val sessionsListener = MediaSessionManager.OnActiveSessionsChangedListener { attachSpotify(it) }
    private val hideMediaRunnable = Runnable { renderMedia() }

    private val controllerCallback = object : MediaController.Callback() {
        override fun onPlaybackStateChanged(state: PlaybackState?) = renderMedia()
        override fun onMetadataChanged(metadata: MediaMetadata?) = renderMedia()
        override fun onSessionDestroyed() {
            detachController()
            renderMedia()
        }
    }

    private fun hasNotificationAccess(): Boolean =
        NotificationManagerCompat.getEnabledListenerPackages(context).contains(context.packageName)

    private fun startMedia() {
        if (!prefs.mediaWidget || !hasNotificationAccess()) {
            media.mediaLayout.isVisible = false
            media.mediaIdle.isVisible = false
            return
        }
        if (sessionManager != null) return
        val manager = context.getSystemService(Context.MEDIA_SESSION_SERVICE) as? MediaSessionManager ?: return
        try {
            manager.addOnActiveSessionsChangedListener(sessionsListener, listenerComponent)
            sessionManager = manager
            attachSpotify(manager.getActiveSessions(listenerComponent))
        } catch (e: SecurityException) {
            // Notification access was revoked in the meantime
            media.mediaLayout.isVisible = false
            media.mediaIdle.isVisible = false
        }
    }

    private fun stopMedia() {
        try {
            sessionManager?.removeOnActiveSessionsChangedListener(sessionsListener)
        } catch (e: Exception) {
            e.printStackTrace()
        }
        sessionManager = null
        detachController()
    }

    private fun attachSpotify(controllers: List<MediaController>?) {
        val spotify = controllers?.firstOrNull { it.packageName == Constants.SPOTIFY_PACKAGE }
        if (spotify?.sessionToken != controller?.sessionToken) {
            detachController()
            controller = spotify
            spotify?.registerCallback(controllerCallback, handler)
        }
        renderMedia()
    }

    private fun detachController() {
        controller?.unregisterCallback(controllerCallback)
        controller = null
    }

    private fun renderMedia() {
        if (!fragment.isAdded || fragment.view == null) return
        handler.removeCallbacks(hideMediaRunnable)

        val state = controller?.playbackState
        val metadata = controller?.metadata
        val title = metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
            ?: metadata?.description?.title?.toString()
        val artist = metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST)
            ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST)
            ?: metadata?.description?.subtitle?.toString()

        val playing = isPlaying(state)
        // Keep the widget around for a while after pausing, so playback can be resumed from home
        val pausedFor = if (state != null && !playing) SystemClock.elapsedRealtime() - state.lastPositionUpdateTime else 0L
        val recentlyPaused = state?.state == PlaybackState.STATE_PAUSED && pausedFor in 0L until PAUSED_GRACE_MS

        if (title.isNullOrBlank() || !(playing || recentlyPaused)) {
            media.mediaLayout.isVisible = false
            // A quiet play button instead, so music can be started from home
            media.mediaIdle.isVisible = isSpotifyInstalled()
            updateRootVisibility()
            return
        }
        media.mediaIdle.isVisible = false
        if (!playing) handler.postDelayed(hideMediaRunnable, PAUSED_GRACE_MS - pausedFor + 500)

        media.mediaTitle.text = title
        media.mediaArtist.text = artist.orEmpty()
        media.mediaArtist.isVisible = !artist.isNullOrBlank()
        media.mediaPlayPause.setImageResource(if (playing) R.drawable.ic_media_pause else R.drawable.ic_media_play)
        updateProgress()

        val likeAction = findLikeAction(state)
        media.mediaLike.isVisible = likeAction != null
        if (likeAction != null) {
            val liked = isLikedState(likeAction)
            media.mediaLike.setImageResource(if (liked) R.drawable.ic_heart_filled else R.drawable.ic_heart)
            media.mediaLike.contentDescription = context.getString(if (liked) R.string.media_unlike else R.string.media_like)
        }

        media.mediaLayout.isVisible = true
        updateRootVisibility()
    }

    private var seeking = false

    private fun currentDuration(): Long = controller?.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L

    /** Tap or drag along the hairline to jump in the song; the line thickens while dragging. */
    @SuppressLint("ClickableViewAccessibility")
    private fun initSeeking() {
        media.mediaProgress.setOnTouchListener { view, event ->
            val duration = currentDuration()
            if (duration <= 0L || view.width == 0) return@setOnTouchListener false
            val fraction = (event.x / view.width).coerceIn(0f, 1f)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    seeking = true
                    // Keep the home screen's swipe gestures from taking over the drag
                    view.parent?.requestDisallowInterceptTouchEvent(true)
                    handler.removeCallbacks(progressTicker)
                    media.mediaProgressBar.scaleY = 2f
                    media.mediaProgressFill.scaleX = fraction
                }

                MotionEvent.ACTION_MOVE -> media.mediaProgressFill.scaleX = fraction

                MotionEvent.ACTION_UP -> {
                    media.mediaProgressFill.scaleX = fraction
                    controller?.transportControls?.seekTo((fraction * duration).toLong())
                    endSeeking()
                    // Spotify reports the new position shortly; carry on ticking from there
                    handler.postDelayed(progressTicker, 1_000)
                }

                MotionEvent.ACTION_CANCEL -> {
                    endSeeking()
                    updateProgress()
                }
            }
            true
        }
    }

    private fun endSeeking() {
        seeking = false
        media.mediaProgressBar.scaleY = 1f
    }

    /** Fills the hairline under the title; ticks once a second while playing. */
    private fun updateProgress() {
        handler.removeCallbacks(progressTicker)
        if (seeking) return
        val state = controller?.playbackState
        val duration = currentDuration()
        if (state == null || duration <= 0L || state.position < 0L) {
            media.mediaProgress.isVisible = false
            return
        }
        // The session only reports the position at its last update, so extrapolate while playing
        val playing = state.state == PlaybackState.STATE_PLAYING
        val elapsed = if (playing) ((SystemClock.elapsedRealtime() - state.lastPositionUpdateTime) * state.playbackSpeed).toLong() else 0L
        val position = (state.position + elapsed).coerceIn(0L, duration)
        media.mediaProgressFill.scaleX = position.toFloat() / duration
        media.mediaProgress.isVisible = true
        if (playing) handler.postDelayed(progressTicker, 1_000)
    }

    private val progressTicker = Runnable { if (media.mediaLayout.isVisible) updateProgress() }

    private fun isSpotifyInstalled(): Boolean =
        context.packageManager.getLaunchIntentForPackage(Constants.SPOTIFY_PACKAGE) != null

    /**
     * Resumes Spotify from the home screen. With a live session that is a plain play;
     * otherwise a media play key goes to Spotify, which resumes what was last playing.
     * If nothing is playing a few seconds later, Spotify is opened instead.
     */
    private fun startSpotifyPlayback() {
        val controls = controller?.transportControls
        if (controls != null) {
            controls.play()
        } else {
            for (keyAction in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
                val intent = Intent(Intent.ACTION_MEDIA_BUTTON)
                    .setPackage(Constants.SPOTIFY_PACKAGE)
                    .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(keyAction, KeyEvent.KEYCODE_MEDIA_PLAY))
                context.sendBroadcast(intent)
            }
        }
        handler.removeCallbacks(openSpotifyIfSilent)
        handler.postDelayed(openSpotifyIfSilent, 3_000)
    }

    private val openSpotifyIfSilent = Runnable {
        if (fragment.isResumed && !isPlaying(controller?.playbackState)) openSpotify()
    }

    private fun isPlaying(state: PlaybackState?): Boolean = when (state?.state) {
        PlaybackState.STATE_PLAYING,
        PlaybackState.STATE_BUFFERING,
        PlaybackState.STATE_CONNECTING,
        PlaybackState.STATE_FAST_FORWARDING,
        PlaybackState.STATE_REWINDING,
        PlaybackState.STATE_SKIPPING_TO_NEXT,
        PlaybackState.STATE_SKIPPING_TO_PREVIOUS,
        PlaybackState.STATE_SKIPPING_TO_QUEUE_ITEM -> true

        else -> false
    }

    /**
     * Spotify exposes "Add to / Remove from Liked Songs" as a custom media session action
     * (it is what the heart in the system media controls uses). Its id is not documented,
     * so match on the action id and English name.
     */
    private fun findLikeAction(state: PlaybackState?): PlaybackState.CustomAction? =
        state?.customActions?.firstOrNull { action ->
            val text = "${action.action} ${action.name}".lowercase(Locale.ROOT)
            LIKE_KEYWORDS.any { text.contains(it) }
        }

    private fun isLikedState(action: PlaybackState.CustomAction): Boolean {
        val text = "${action.action} ${action.name}".lowercase(Locale.ROOT)
        return UNLIKE_KEYWORDS.any { text.contains(it) }
    }

    private fun openSpotify() {
        try {
            val launchIntent = context.packageManager.getLaunchIntentForPackage(Constants.SPOTIFY_PACKAGE)
            if (launchIntent != null) {
                context.startActivity(launchIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            controller?.sessionActivity?.send()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    // endregion

    companion object {
        private const val PAUSED_GRACE_MS = 5 * 60_000L
        private val LIKE_KEYWORDS = listOf("like", "heart", "favorite", "favourite", "collection", "save")
        private val UNLIKE_KEYWORDS = listOf("remove", "unlike", "unheart", "unsave", "unfavorite", "unfavourite")
    }
}
