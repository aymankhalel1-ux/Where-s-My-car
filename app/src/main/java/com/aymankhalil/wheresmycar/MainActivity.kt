package com.aymankhalil.wheresmycar

import android.Manifest
import android.app.Activity
import android.app.AlarmManager
import android.app.AlertDialog
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.provider.MediaStore
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.Base64
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// «أين سيارتي؟» — نسخة أندرويد حقيقية من تطبيق الويب my-carlocation بنفس الشكل والمواصفات.

data class CarRecord(
    var id: String,
    var placeName: String,
    var floor: String,
    var zone: String,
    var spot: String,
    var notes: String,
    var photo: String?,
    var lat: Double,
    var lng: Double,
    var accuracy: Int?,
    var hourlyRate: Double?,
    var address: String?,
    var timestamp: Long
)

data class Favorite(
    var id: String,
    var icon: String,
    var name: String,
    var address: String,
    var notes: String,
    var lat: Double,
    var lng: Double,
    var updatedAt: Long
)

class TimerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra("title") ?: "Where's My Car?"
        val body = intent.getStringExtra("body") ?: ""
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                NotificationChannel("parking_timer", "Parking reminder", NotificationManager.IMPORTANCE_HIGH)
            )
        }
        val open = PendingIntent.getActivity(
            context, 7,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = if (Build.VERSION.SDK_INT >= 26) {
            android.app.Notification.Builder(context, "parking_timer")
        } else {
            @Suppress("DEPRECATION") android.app.Notification.Builder(context)
        }
        val notif = builder
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        try { nm.notify(42, notif) } catch (e: SecurityException) { }
        context.getSharedPreferences("wheres_my_car", Context.MODE_PRIVATE)
            .edit().remove("timerEnd").apply()
    }
}

class MainActivity : Activity(), SensorEventListener {

    private enum class Screen { HOME, SAVE, RETURN, FAVORITES, HISTORY, SETTINGS, FAV_EDIT }

    private var screen = Screen.HOME
    private var lang = "en"
    private var theme = "light"
    private var uiSize = "medium"
    private var currentCar: CarRecord? = null
    private var historyItems = mutableListOf<CarRecord>()
    private var favoriteItems = mutableListOf<Favorite>()
    private var historyFilter = "all"
    private var historySearch = ""
    private var timerEnd = 0L
    private var arrivalDismissed = false
    private var arrivalChecked = false

    // Save draft
    private var draftLat = 30.0444
    private var draftLng = 31.2357
    private var draftAccuracy: Int? = null
    private var draftManual = false
    private var selectedFloor = ""
    private var selectedPhoto: String? = null
    private var saveMap: WebView? = null
    private var saveStatusText: TextView? = null
    private var draftPlace = ""
    private var draftFloorCustom = ""
    private var draftZone = ""
    private var draftSpot = ""
    private var draftNotes = ""
    private var draftRate = ""
    private var draftTimerMins = 0
    private var saveBadgeText: TextView? = null

    // Return state
    private var returnTarget: CarRecord? = null
    private var returnMap: WebView? = null
    private var myLat: Double? = null
    private var myLng: Double? = null
    private var myAcc: Float? = null
    private var azimuth: Float? = null
    private var gpsCourse: Float? = null
    private var arrivedShown = false
    private var compassView: CompassView? = null
    private var distValText: TextView? = null
    private var walkValText: TextView? = null
    private var compassDistText: TextView? = null
    private var compassDirText: TextView? = null
    private var compassAccText: TextView? = null
    private var routeInfoText: TextView? = null
    private var homeDistBadge: TextView? = null
    private var parkedText: TextView? = null
    private var timerBannerText: TextView? = null

    // Favorite edit draft
    private var favEditId: String? = null
    private var favLat = 30.0444
    private var favLng = 31.2357
    private var favMap: WebView? = null
    private var favLatInput: EditText? = null
    private var favLngInput: EditText? = null
    private var favStatusText: TextView? = null

    private val handler = Handler(Looper.getMainLooper())
    private var locationListener: LocationListener? = null
    private var bestGpsListener: LocationListener? = null
    private var sensorManager: SensorManager? = null
    private var tickerRunning = false

    companion object {
        private const val REQ_LOCATION = 11
        private const val REQ_PHOTO_GALLERY = 21
        private const val REQ_PHOTO_CAMERA = 22
        private const val REQ_EXPORT = 31
        private const val REQ_IMPORT = 32
        private const val VERSION = "v0.1.0"
    }

    // ---------- language / theme helpers ----------
    private fun t(en: String, ar: String): String = if (lang == "ar") ar else en
    private fun isDark() = theme == "dark"
    private fun bg() = if (isDark()) Color.parseColor("#0b1120") else Color.parseColor("#f1f5f9")
    private fun surface() = if (isDark()) Color.parseColor("#111827") else Color.WHITE
    private fun surface2() = if (isDark()) Color.parseColor("#1e293b") else Color.parseColor("#f8fafc")
    private fun textColor() = if (isDark()) Color.parseColor("#f8fafc") else Color.parseColor("#0f172a")
    private fun muted() = if (isDark()) Color.parseColor("#94a3b8") else Color.parseColor("#64748b")
    private fun border() = if (isDark()) Color.parseColor("#1e293b") else Color.parseColor("#e2e8f0")
    private fun primary() = if (isDark()) Color.parseColor("#3b82f6") else Color.parseColor("#1d4ed8")
    private fun primaryLight() = if (isDark()) Color.parseColor("#60a5fa") else Color.parseColor("#2563eb")

    private fun uiFactor(): Float = when (uiSize) {
        "small" -> 0.85f
        "large" -> 1.3f
        else -> 1.0f
    }

    private fun dp(v: Int): Int = (v * uiFactor() * resources.displayMetrics.density).roundToInt()
    private fun dpRaw(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
    }

    // ---------- UI primitives (fixed dp font, like Captain Pro) ----------
    private fun tv(text: String, size: Float, color: Int, bold: Boolean = false): TextView {
        val v = TextView(this)
        v.text = text
        v.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size * uiFactor())
        v.setTextColor(color)
        if (bold) v.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        return v
    }

    private fun roundedBg(color: Int, radius: Int, strokeColor: Int? = null): GradientDrawable {
        val d = GradientDrawable()
        d.shape = GradientDrawable.RECTANGLE
        d.setColor(color)
        d.cornerRadius = dp(radius).toFloat()
        if (strokeColor != null) d.setStroke(max(1, dpRaw(1)), strokeColor)
        return d
    }

    private fun gradientBg(c1: String, c2: String, radius: Int): GradientDrawable {
        val d = GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor(c1), Color.parseColor(c2))
        )
        d.shape = GradientDrawable.RECTANGLE
        d.cornerRadius = dp(radius).toFloat()
        return d
    }

    private fun btn(text: String, bgColor: Int, fg: Int, size: Float = 15f, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.setTextSize(TypedValue.COMPLEX_UNIT_DIP, size * uiFactor())
        b.setTextColor(fg)
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        b.isAllCaps = false
        b.background = roundedBg(bgColor, 15)
        b.setPadding(dp(14), dp(11), dp(14), dp(11))
        b.setOnClickListener { onClick() }
        return b
    }

    private fun outlineBtn(text: String, size: Float = 13.5f, onClick: () -> Unit): Button {
        val b = btn(text, surface2(), textColor(), size, onClick)
        b.background = roundedBg(surface2(), 11, border())
        return b
    }

    private fun dangerBtn(text: String, size: Float = 13.5f, onClick: () -> Unit): Button {
        val soft = if (isDark()) Color.parseColor("#3b1d24") else Color.parseColor("#fee2e2")
        return btn(text, soft, Color.parseColor("#ef4444"), size, onClick)
    }

    private fun card(): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = roundedBg(surface(), 18, border())
        c.setPadding(dp(16), dp(16), dp(16), dp(16))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(14)
        c.layoutParams = lp
        return c
    }

    private fun itemCard(): LinearLayout {
        val c = LinearLayout(this)
        c.orientation = LinearLayout.VERTICAL
        c.background = roundedBg(surface2(), 15, border())
        c.setPadding(dp(13), dp(13), dp(13), dp(13))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(10)
        c.layoutParams = lp
        return c
    }

    private fun row(gravity: Int = Gravity.CENTER_VERTICAL): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        r.gravity = gravity
        return r
    }

    private fun spacer(h: Int): View {
        val v = View(this)
        v.layoutParams = LinearLayout.LayoutParams(1, dp(h))
        return v
    }

    private fun badge(text: String, bgColor: Int, fg: Int): TextView {
        val v = tv(text, 12.5f, fg, true)
        v.background = roundedBg(bgColor, 999)
        v.setPadding(dp(10), dp(4), dp(10), dp(4))
        return v
    }

    private fun input(hint: String, value: String = "", numeric: Boolean = false, multi: Boolean = false): EditText {
        val e = EditText(this)
        e.hint = hint
        e.setText(value)
        e.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 15f * uiFactor())
        e.setTextColor(textColor())
        e.setHintTextColor(muted())
        e.background = roundedBg(surface2(), 13, border())
        e.setPadding(dp(13), dp(11), dp(13), dp(11))
        if (numeric) e.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        if (multi) { e.minLines = 2; e.gravity = Gravity.TOP }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        e.layoutParams = lp
        return e
    }

    private fun label(text: String): TextView {
        val v = tv(text, 13.5f, textColor(), true)
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(6)
        lp.topMargin = dp(10)
        v.layoutParams = lp
        return v
    }

    private fun chip(text: String, active: Boolean, onClick: () -> Unit): Button {
        val b = if (active) btn(text, primary(), Color.WHITE, 13.5f, onClick)
        else outlineBtn(text, 13.5f, onClick)
        b.background = if (active) roundedBg(primary(), 999) else roundedBg(surface2(), 999, border())
        b.setPadding(dp(13), dp(7), dp(13), dp(7))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.marginEnd = dp(8)
        lp.bottomMargin = dp(8)
        b.layoutParams = lp
        return b
    }

    private fun alertBox(text: String, kind: String): TextView {
        val (bgC, fg) = when (kind) {
            "warning" -> Pair(
                if (isDark()) Color.parseColor("#3a2c10") else Color.parseColor("#fef3c7"),
                if (isDark()) Color.parseColor("#fbbf24") else Color.parseColor("#b45309")
            )
            "danger" -> Pair(
                if (isDark()) Color.parseColor("#3b1d24") else Color.parseColor("#fee2e2"),
                Color.parseColor("#ef4444")
            )
            else -> Pair(
                if (isDark()) Color.parseColor("#17263f") else Color.parseColor("#dbeafe"),
                primaryLight()
            )
        }
        val v = tv(text, 13.5f, fg, true)
        v.background = roundedBg(bgC, 13)
        v.setPadding(dp(14), dp(12), dp(14), dp(12))
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(12)
        v.layoutParams = lp
        return v
    }

    private fun confirmDialog(message: String, onYes: () -> Unit) {
        AlertDialog.Builder(this)
            .setMessage(message)
            .setPositiveButton(t("Yes", "نعم")) { _, _ -> onYes() }
            .setNegativeButton(t("Cancel", "إلغاء"), null)
            .show()
    }

    // ---------- storage (JSON, backup-compatible with the web version) ----------
    private fun prefs() = getSharedPreferences("wheres_my_car", Context.MODE_PRIVATE)

    private fun recordToJson(r: CarRecord): JSONObject = JSONObject().apply {
        put("id", r.id); put("placeName", r.placeName); put("floor", r.floor)
        put("zone", r.zone); put("spot", r.spot); put("notes", r.notes)
        put("photo", r.photo ?: JSONObject.NULL)
        put("lat", r.lat); put("lng", r.lng)
        put("accuracy", r.accuracy ?: JSONObject.NULL)
        put("hourlyRate", r.hourlyRate ?: JSONObject.NULL)
        put("address", r.address ?: JSONObject.NULL)
        put("timestamp", r.timestamp)
    }

    private fun recordFromJson(o: JSONObject): CarRecord = CarRecord(
        id = o.optString("id", "park_" + System.currentTimeMillis()),
        placeName = o.optString("placeName", ""),
        floor = o.optString("floor", ""),
        zone = o.optString("zone", ""),
        spot = o.optString("spot", ""),
        notes = o.optString("notes", ""),
        photo = if (o.isNull("photo")) null else o.optString("photo").ifEmpty { null },
        lat = o.optDouble("lat", 0.0),
        lng = o.optDouble("lng", 0.0),
        accuracy = if (o.isNull("accuracy")) null else o.optInt("accuracy"),
        hourlyRate = if (o.isNull("hourlyRate")) null else o.optDouble("hourlyRate"),
        address = if (o.isNull("address")) null else o.optString("address").ifEmpty { null },
        timestamp = o.optLong("timestamp", System.currentTimeMillis())
    )

    private fun favToJson(f: Favorite): JSONObject = JSONObject().apply {
        put("id", f.id); put("icon", f.icon); put("name", f.name)
        put("address", f.address); put("notes", f.notes)
        put("lat", f.lat); put("lng", f.lng); put("updatedAt", f.updatedAt)
    }

    private fun favFromJson(o: JSONObject): Favorite = Favorite(
        id = o.optString("id", "fav_" + System.currentTimeMillis()),
        icon = o.optString("icon", "⭐"),
        name = o.optString("name", ""),
        address = o.optString("address", ""),
        notes = o.optString("notes", ""),
        lat = o.optDouble("lat", 0.0),
        lng = o.optDouble("lng", 0.0),
        updatedAt = o.optLong("updatedAt", System.currentTimeMillis())
    )

    private fun saveAll() {
        val hist = JSONArray(); historyItems.forEach { hist.put(recordToJson(it)) }
        val favs = JSONArray(); favoriteItems.forEach { favs.put(favToJson(it)) }
        prefs().edit()
            .putString("lang", lang)
            .putString("theme", theme)
            .putString("uiSize", uiSize)
            .putString("currentCar", currentCar?.let { recordToJson(it).toString() })
            .putString("history", hist.toString())
            .putString("favorites", favs.toString())
            .putLong("timerEnd", timerEnd)
            .apply()
    }

    private fun loadAll() {
        val p = prefs()
        lang = p.getString("lang", "en") ?: "en"
        theme = p.getString("theme", "light") ?: "light"
        uiSize = p.getString("uiSize", "medium") ?: "medium"
        timerEnd = p.getLong("timerEnd", 0L)
        try {
            p.getString("currentCar", null)?.let { currentCar = recordFromJson(JSONObject(it)) }
            val hist = JSONArray(p.getString("history", "[]") ?: "[]")
            historyItems = mutableListOf()
            for (i in 0 until hist.length()) historyItems.add(recordFromJson(hist.getJSONObject(i)))
            historyItems.sortByDescending { it.timestamp }
            val favs = JSONArray(p.getString("favorites", "[]") ?: "[]")
            favoriteItems = mutableListOf()
            for (i in 0 until favs.length()) favoriteItems.add(favFromJson(favs.getJSONObject(i)))
            favoriteItems.sortByDescending { it.updatedAt }
        } catch (e: Exception) { }
    }

    // ---------- formatting ----------
    private fun formatDistance(meters: Double?): String {
        if (meters == null || meters.isNaN()) return "--"
        return if (meters < 1000) {
            if (lang == "ar") "${meters.roundToInt()} متر" else "${meters.roundToInt()} m"
        } else {
            val km = String.format(Locale.US, "%.2f", meters / 1000)
            if (lang == "ar") "$km كم" else "$km km"
        }
    }

    private fun formatWalkTime(meters: Double?): String {
        if (meters == null || meters.isNaN()) return "--"
        val mins = max(1, (meters / 80).roundToInt())
        return if (mins < 60) {
            if (lang == "ar") "$mins دقيقة" else "$mins min"
        } else {
            if (lang == "ar") "${mins / 60} س ${mins % 60} د" else "${mins / 60} h ${mins % 60} min"
        }
    }

    private fun formatDateTime(ts: Long): String {
        val pattern = if (lang == "ar") "EEE d MMM yyyy، hh:mm a" else "EEE d MMM yyyy, hh:mm a"
        return SimpleDateFormat(pattern, if (lang == "ar") Locale("ar", "EG") else Locale.UK)
            .format(Date(ts))
    }

    private fun distanceMeters(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLng = Math.toRadians(lng2 - lng1)
        val a = sin(dLat / 2) * sin(dLat / 2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLng / 2) * sin(dLng / 2)
        return r * 2 * atan2(sqrt(a), sqrt(1 - a))
    }

    private fun bearingDeg(lat1: Double, lng1: Double, lat2: Double, lng2: Double): Double {
        val dLng = Math.toRadians(lng2 - lng1)
        val y = sin(dLng) * cos(Math.toRadians(lat2))
        val x = cos(Math.toRadians(lat1)) * sin(Math.toRadians(lat2)) -
            sin(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * cos(dLng)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    private fun directionName(deg: Double): String {
        val en = listOf("north", "north-east", "east", "south-east", "south", "south-west", "west", "north-west")
        val ar = listOf("الشمال", "الشمال الشرقي", "الشرق", "الجنوب الشرقي", "الجنوب", "الجنوب الغربي", "الغرب", "الشمال الغربي")
        val idx = (((deg + 22.5) % 360) / 45).toInt() % 8
        return if (lang == "ar") ar[idx] else en[idx]
    }

    private fun floorName(floor: String): String {
        if (lang != "en") return floor
        return when (floor) {
            "الأرضي" -> "Ground"; "الأول" -> "First"; "الثاني" -> "Second"; "السطح" -> "Roof"
            else -> floor
        }
    }

    private fun displayPlaceName(name: String, fallbackEn: String, fallbackAr: String): String {
        if (name.isEmpty()) return t(fallbackEn, fallbackAr)
        if (name == "موقع ركن السيارة") return t("Parking location", "موقع ركن السيارة")
        if (name == "موقع ركن") return t("Parking spot", "موقع ركن")
        return name
    }

    private fun parkedDuration(ms: Long): String {
        val mins = ms / 60000
        return when {
            mins < 1 -> t("less than a minute", "أقل من دقيقة")
            mins < 60 -> if (lang == "ar") "$mins دقيقة" else "$mins min"
            mins < 1440 -> {
                val h = mins / 60; val m = mins % 60
                if (lang == "ar") "$h س $m د" else "$h h $m min"
            }
            else -> {
                val d = mins / 1440; val h = (mins % 1440) / 60
                if (lang == "ar") "$d يوم $h س" else "$d d $h h"
            }
        }
    }

    // ---------- location ----------
    private fun hasLocationPermission(): Boolean =
        checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun requestLocationPermission() {
        requestPermissions(
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            REQ_LOCATION
        )
    }

    private fun locationManager() = getSystemService(Context.LOCATION_SERVICE) as LocationManager

    // Multiple GPS readings, keep the most accurate (stop at <=8m or after 12s) — same as the original.
    private fun getBestGPS(onProgress: (Location, Int) -> Unit, onDone: (Location?) -> Unit) {
        if (!hasLocationPermission()) { requestLocationPermission(); onDone(null); return }
        stopBestGPS()
        var best: Location? = null
        var fixes = 0
        var finished = false
        val lm = locationManager()
        lateinit var listener: LocationListener
        fun finish() {
            if (finished) return
            finished = true
            try { lm.removeUpdates(listener) } catch (e: Exception) { }
            if (bestGpsListener === listener) bestGpsListener = null
            onDone(best)
        }
        listener = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                fixes++
                if (best == null || loc.accuracy < (best?.accuracy ?: Float.MAX_VALUE)) best = loc
                best?.let { onProgress(it, fixes) }
                if ((best?.accuracy ?: 999f) <= 8f) finish()
            }
            @Deprecated("deprecated") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) { }
            override fun onProviderEnabled(p: String) { }
            override fun onProviderDisabled(p: String) { }
        }
        bestGpsListener = listener
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER))
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 500L, 0f, listener, Looper.getMainLooper())
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 500L, 0f, listener, Looper.getMainLooper())
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)?.let {
                best = it; onProgress(it, 0)
            }
        } catch (e: SecurityException) { finish(); return }
        handler.postDelayed({ finish() }, 12000)
    }

    private fun stopBestGPS() {
        bestGpsListener?.let {
            try { locationManager().removeUpdates(it) } catch (e: Exception) { }
        }
        bestGpsListener = null
    }

    private fun startTracking(onUpdate: (Location) -> Unit) {
        stopTracking()
        if (!hasLocationPermission()) { requestLocationPermission(); return }
        val lm = locationManager()
        val listener = object : LocationListener {
            override fun onLocationChanged(loc: Location) { onUpdate(loc) }
            @Deprecated("deprecated") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) { }
            override fun onProviderEnabled(p: String) { }
            override fun onProviderDisabled(p: String) { }
        }
        locationListener = listener
        try {
            if (lm.isProviderEnabled(LocationManager.GPS_PROVIDER))
                lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 1f, listener, Looper.getMainLooper())
            if (lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER))
                lm.requestLocationUpdates(LocationManager.NETWORK_PROVIDER, 2000L, 2f, listener, Looper.getMainLooper())
        } catch (e: SecurityException) { }
    }

    private fun stopTracking() {
        locationListener?.let {
            try { locationManager().removeUpdates(it) } catch (e: Exception) { }
        }
        locationListener = null
    }

    // ---------- map (WebView + local Leaflet + OSM tiles, like the original) ----------
    inner class MapBridge(private val onPin: (Double, Double) -> Unit) {
        @JavascriptInterface
        fun onPin(lat: Double, lng: Double) {
            handler.post { onPin(lat, lng) }
        }
    }

    private fun makeMap(heightDp: Int, onPin: (Double, Double) -> Unit, onReady: (WebView) -> Unit): WebView {
        val wv = WebView(this)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.addJavascriptInterface(MapBridge(onPin), "Android")
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView?, url: String?) {
                val lblSat = t("🛰️ Satellite", "🛰️ قمر صناعي")
                val lblMap = t("🗺️ Map", "🗺️ خريطة")
                wv.evaluateJavascript(
                    "window.lblSat=${JSONObject.quote(lblSat)};window.lblMap=${JSONObject.quote(lblMap)};" +
                        "document.getElementById('layerBtn').textContent=window.lblSat;", null
                )
                onReady(wv)
            }
        }
        wv.loadUrl("file:///android_asset/map.html")
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp)
        )
        lp.bottomMargin = dp(10)
        wv.layoutParams = lp
        return wv
    }

    private fun js(wv: WebView?, script: String) {
        wv?.evaluateJavascript(script, null)
    }

    // ---------- external actions ----------
    private fun openUrl(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            toast(t("Couldn't open the link", "تعذر فتح الرابط"))
        }
    }

    private fun googleMapsLink(lat: Double, lng: Double, mode: String): String =
        "https://www.google.com/maps/dir/?api=1&destination=$lat,$lng&travelmode=$mode"

    private fun wazeLink(lat: Double, lng: Double): String =
        "https://waze.com/ul?ll=$lat,$lng&navigate=yes"

    private fun copyText(text: String, okMsg: String) {
        val cm = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("car", text))
        toast(okMsg)
    }

    private fun shareCar(r: CarRecord) {
        val name = displayPlaceName(r.placeName, "Saved car location", "موقع السيارة المحفوظ")
        val text = t("My car is parked here: $name", "عربيتي راكنة هنا: $name") +
            "\n" + googleMapsLink(r.lat, r.lng, "walking")
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, t("My car location", "موقع سيارتي"))
            putExtra(Intent.EXTRA_TEXT, text)
        }
        try {
            startActivity(Intent.createChooser(intent, t("Share car location", "مشاركة موقع السيارة")))
        } catch (e: Exception) {
            copyText(googleMapsLink(r.lat, r.lng, "walking"), t("🔗 Link copied — send it to anyone", "🔗 تم نسخ الرابط — ابعته لأي حد"))
        }
    }

    private fun fetchStreetAddress(record: CarRecord) {
        Thread {
            try {
                val url = URL(
                    "https://nominatim.openstreetmap.org/reverse?format=json&lat=${record.lat}&lon=${record.lng}&accept-language=${if (lang == "ar") "ar" else "en"}"
                )
                val conn = url.openConnection() as HttpURLConnection
                conn.setRequestProperty("User-Agent", "WheresMyCar-Android")
                conn.connectTimeout = 8000; conn.readTimeout = 8000
                val body = conn.inputStream.bufferedReader().readText()
                val addr = JSONObject(body).optString("display_name", "")
                if (addr.isNotEmpty()) {
                    handler.post {
                        record.address = addr
                        historyItems.find { it.id == record.id }?.address = addr
                        if (currentCar?.id == record.id) currentCar?.address = addr
                        saveAll()
                        if (screen == Screen.HOME) render()
                    }
                }
            } catch (e: Exception) { }
        }.start()
    }

    private fun fetchWalkingRoute(fromLat: Double, fromLng: Double, target: CarRecord) {
        Thread {
            try {
                val url = URL(
                    "https://router.project-osrm.org/route/v1/foot/$fromLng,$fromLat;${target.lng},${target.lat}?overview=full&geometries=geojson"
                )
                val conn = url.openConnection() as HttpURLConnection
                conn.setRequestProperty("User-Agent", "WheresMyCar-Android")
                conn.connectTimeout = 8000; conn.readTimeout = 8000
                val body = conn.inputStream.bufferedReader().readText()
                val routes = JSONObject(body).optJSONArray("routes") ?: return@Thread
                if (routes.length() == 0) return@Thread
                val route = routes.getJSONObject(0)
                val dist = route.optDouble("distance", 0.0)
                val dur = route.optDouble("duration", 0.0)
                val coords = route.getJSONObject("geometry").getJSONArray("coordinates")
                val pts = JSONArray()
                for (i in 0 until coords.length()) {
                    val c = coords.getJSONArray(i)
                    pts.put(JSONArray().put(c.getDouble(1)).put(c.getDouble(0)))
                }
                handler.post {
                    js(returnMap, "setRoute(${JSONObject.quote(pts.toString())})")
                    routeInfoText?.text = t(
                        "🚶 Walking route: ${formatDistance(dist)} • ${formatWalkTime(dist)}",
                        "🚶 مسار المشي: ${formatDistance(dist)} • ${formatWalkTime(dist)}"
                    )
                }
            } catch (e: Exception) { }
        }.start()
    }

    // ---------- lifecycle ----------
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        loadAll()
        sensorManager = getSystemService(Context.SENSOR_SERVICE) as SensorManager
        render()
        startTicker()
        checkSmartArrival()
    }

    override fun onResume() {
        super.onResume()
        val sm = sensorManager ?: return
        sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.let {
            sm.registerListener(this, it, SensorManager.SENSOR_DELAY_UI)
        }
    }

    override fun onPause() {
        super.onPause()
        sensorManager?.unregisterListener(this)
    }

    override fun onDestroy() {
        stopTracking(); stopBestGPS()
        super.onDestroy()
    }

    override fun onSensorChanged(event: SensorEvent) {
        if (event.sensor.type != Sensor.TYPE_ROTATION_VECTOR) return
        val matrix = FloatArray(9)
        SensorManager.getRotationMatrixFromVector(matrix, event.values)
        val orientation = FloatArray(3)
        SensorManager.getOrientation(matrix, orientation)
        var az = Math.toDegrees(orientation[0].toDouble()).toFloat()
        if (az < 0) az += 360f
        azimuth = az
        if (screen == Screen.RETURN) updateCompass()
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) { }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION) {
            if (grantResults.isNotEmpty() && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                render()
            } else {
                toast(t(
                    "⚠️ Location permission denied. Enable location permission to see the distance, or open Google Maps directly.",
                    "⚠️ تم رفض إذن الموقع. فعّل إذن الموقع لحساب المسافة، أو افتح Google Maps مباشرة."
                ))
            }
        }
    }

    @Deprecated("deprecated")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (resultCode != RESULT_OK) return
        when (requestCode) {
            REQ_PHOTO_GALLERY -> {
                val uri = data?.data ?: return
                Thread {
                    try {
                        val input = contentResolver.openInputStream(uri)
                        val bmp = BitmapFactory.decodeStream(input)
                        input?.close()
                        if (bmp != null) {
                            selectedPhoto = bitmapToBase64(bmp)
                            handler.post { render() }
                        }
                    } catch (e: Exception) { }
                }.start()
            }
            REQ_PHOTO_CAMERA -> {
                @Suppress("DEPRECATION")
                val bmp = data?.extras?.get("data") as? Bitmap ?: return
                selectedPhoto = bitmapToBase64(bmp)
                render()
            }
            REQ_EXPORT -> {
                val uri = data?.data ?: return
                Thread {
                    try {
                        val payload = backupJson()
                        contentResolver.openOutputStream(uri)?.use {
                            it.write(payload.toString(2).toByteArray(Charsets.UTF_8))
                        }
                        handler.post { toast(t("⬇️ Backup downloaded successfully", "⬇️ تم تنزيل النسخة الاحتياطية بنجاح")) }
                    } catch (e: Exception) {
                        handler.post { toast(t("⚠️ Couldn't read the backup file.", "⚠️ تعذر قراءة ملف النسخة الاحتياطية.")) }
                    }
                }.start()
            }
            REQ_IMPORT -> {
                val uri = data?.data ?: return
                Thread {
                    try {
                        val text = contentResolver.openInputStream(uri)?.bufferedReader()?.readText() ?: ""
                        handler.post { importBackup(text) }
                    } catch (e: Exception) {
                        handler.post { toast(t("⚠️ Couldn't read the backup file.", "⚠️ تعذر قراءة ملف النسخة الاحتياطية.")) }
                    }
                }.start()
            }
        }
    }

    private fun bitmapToBase64(bmp: Bitmap): String {
        val maxSide = 1024
        val scale = min(1f, maxSide.toFloat() / max(bmp.width, bmp.height))
        val scaled = if (scale < 1f) {
            Bitmap.createScaledBitmap(bmp, (bmp.width * scale).roundToInt(), (bmp.height * scale).roundToInt(), true)
        } else bmp
        val out = ByteArrayOutputStream()
        scaled.compress(Bitmap.CompressFormat.JPEG, 80, out)
        return "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
    }

    private fun photoBitmap(base64: String): Bitmap? {
        return try {
            val raw = base64.substringAfter(",", base64)
            val bytes = Base64.decode(raw, Base64.DEFAULT)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        } catch (e: Exception) { null }
    }

    private fun backupJson(): JSONObject {
        val hist = JSONArray(); historyItems.forEach { hist.put(recordToJson(it)) }
        val favs = JSONArray(); favoriteItems.forEach { favs.put(favToJson(it)) }
        return JSONObject().apply {
            put("app", "MyCarLocation")
            put("version", 1)
            put("exportedAt", SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date()))
            put("currentCar", currentCar?.let { recordToJson(it) } ?: JSONObject.NULL)
            put("favorites", favs)
            put("history", hist)
            put("settings", JSONObject().apply {
                put("lang", lang); put("theme", theme); put("uiSize", uiSize)
            })
        }
    }

    private fun importBackup(text: String) {
        try {
            val data = JSONObject(text)
            if (data.optString("app") != "MyCarLocation") throw Exception("invalid")
            if (!data.isNull("currentCar")) currentCar = recordFromJson(data.getJSONObject("currentCar"))
            val favs = data.optJSONArray("favorites")
            if (favs != null) {
                favoriteItems = mutableListOf()
                for (i in 0 until favs.length()) favoriteItems.add(favFromJson(favs.getJSONObject(i)))
            }
            val hist = data.optJSONArray("history")
            if (hist != null) {
                historyItems = mutableListOf()
                for (i in 0 until hist.length()) historyItems.add(recordFromJson(hist.getJSONObject(i)))
                historyItems.sortByDescending { it.timestamp }
            }
            data.optJSONObject("settings")?.let { s ->
                uiSize = s.optString("uiSize", uiSize)
            }
            saveAll()
            toast(t("✅ Backup imported successfully!", "✅ تم استيراد النسخة الاحتياطية بنجاح!"))
            screen = Screen.HOME
            render()
        } catch (e: Exception) {
            toast(t("⚠️ Couldn't read the backup file.", "⚠️ تعذر قراءة ملف النسخة الاحتياطية."))
        }
    }

    // ---------- timer ----------
    private fun startParkingTimer(minutes: Int) {
        timerEnd = System.currentTimeMillis() + minutes * 60000L
        saveAll()
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 41)
        }
        val intent = Intent(this, TimerReceiver::class.java).apply {
            putExtra("title", t("Where's My Car?", "أين سيارتي؟"))
            putExtra("body", t("Your parking reminder time is up.", "انتهى وقت التذكير المحدد لركن سيارتك."))
        }
        val pi = PendingIntent.getBroadcast(
            this, 42, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val am = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        try {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, timerEnd, pi)
        } catch (e: Exception) {
            try { am.set(AlarmManager.RTC_WAKEUP, timerEnd, pi) } catch (e2: Exception) { }
        }
    }

    private fun cancelParkingTimer() {
        timerEnd = 0L
        saveAll()
        val intent = Intent(this, TimerReceiver::class.java)
        val pi = PendingIntent.getBroadcast(
            this, 42, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        (getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(pi)
        toast(t("Parking reminder cancelled", "تم إلغاء مؤقت التذكير"))
        render()
    }

    private fun startTicker() {
        if (tickerRunning) return
        tickerRunning = true
        val tick = object : Runnable {
            override fun run() {
                if (timerEnd > 0) {
                    val remain = timerEnd - System.currentTimeMillis()
                    if (remain <= 0) {
                        timerEnd = 0L; saveAll()
                        toast(t("⏰ Your parking reminder time is up!", "⏰ انتهى وقت التذكير الخاص بموقف سيارتك!"))
                        if (screen == Screen.HOME) render()
                    } else {
                        val mm = remain / 60000; val ss = (remain % 60000) / 1000
                        timerBannerText?.text = t("⏱️ Parking reminder: ", "⏱️ تذكير الركن: ") +
                            String.format(Locale.US, "%02d:%02d", mm, ss)
                    }
                }
                currentCar?.let { car ->
                    parkedText?.text = parkedLine(car)
                }
                handler.postDelayed(this, 1000)
            }
        }
        handler.post(tick)
    }

    private fun parkedLine(car: CarRecord): String {
        val elapsed = System.currentTimeMillis() - car.timestamp
        var line = t("⏱️ Parked for ${parkedDuration(elapsed)}", "⏱️ راكن من ${parkedDuration(elapsed)}")
        car.hourlyRate?.let { rate ->
            val cost = rate * elapsed / 3600000.0
            val c = String.format(Locale.US, "%.0f", cost)
            line += "  •  " + t("≈ $c EGP", "≈ $c جنيه")
        }
        return line
    }

    private fun checkSmartArrival() {
        val car = currentCar ?: return
        if (arrivalDismissed || arrivalChecked) return
        if (System.currentTimeMillis() - car.timestamp < 25 * 60 * 1000) return
        if (!hasLocationPermission()) return
        arrivalChecked = true
        try {
            val lm = locationManager()
            val last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) ?: return
            val dist = distanceMeters(last.latitude, last.longitude, car.lat, car.lng)
            if (dist > 250) {
                handler.post { if (screen == Screen.HOME) render() }
            }
        } catch (e: SecurityException) { }
    }

    private fun showArrivalBanner(): Boolean {
        val car = currentCar ?: return false
        if (arrivalDismissed) return false
        if (System.currentTimeMillis() - car.timestamp < 25 * 60 * 1000) return false
        if (!hasLocationPermission()) return false
        return try {
            val lm = locationManager()
            val last = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
                ?: lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER) ?: return false
            distanceMeters(last.latitude, last.longitude, car.lat, car.lng) > 250
        } catch (e: SecurityException) { false }
    }

    // ---------- shell: header + content + bottom nav ----------
    private fun render() {
        stopTracking()
        saveMap = null; returnMap = null; favMap = null
        compassView = null; distValText = null; walkValText = null
        compassDistText = null; compassDirText = null; compassAccText = null
        routeInfoText = null; homeDistBadge = null; parkedText = null; timerBannerText = null

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(bg())
        root.layoutDirection = if (lang == "ar") View.LAYOUT_DIRECTION_RTL else View.LAYOUT_DIRECTION_LTR

        root.addView(buildHeader())

        val scroll = ScrollView(this)
        scroll.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        )
        val content = LinearLayout(this)
        content.orientation = LinearLayout.VERTICAL
        content.setPadding(dp(14), dp(16), dp(14), dp(26))
        when (screen) {
            Screen.HOME -> buildHome(content)
            Screen.SAVE -> buildSave(content)
            Screen.RETURN -> buildReturn(content)
            Screen.FAVORITES -> buildFavorites(content)
            Screen.HISTORY -> buildHistory(content)
            Screen.SETTINGS -> buildSettings(content)
            Screen.FAV_EDIT -> buildFavEdit(content)
        }
        scroll.addView(content)
        root.addView(scroll)
        root.addView(buildBottomNav())
        setContentView(root)
    }

    private fun buildHeader(): View {
        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        header.background = gradientBg("#0f172a", "#1e3a8a", 0)
        header.setPadding(dpRaw(16), dpRaw(14), dpRaw(16), dpRaw(14))

        val iconBox = TextView(this)
        iconBox.text = "🚗"
        iconBox.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 22f * uiFactor())
        iconBox.gravity = Gravity.CENTER
        iconBox.background = roundedBg(Color.parseColor("#24365e"), 12, Color.parseColor("#3b4f7a"))
        iconBox.layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        header.addView(iconBox)

        val titles = LinearLayout(this)
        titles.orientation = LinearLayout.VERTICAL
        val tlp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        tlp.marginStart = dp(10)
        titles.layoutParams = tlp
        titles.addView(tv(t("Where's My Car?", "أين سيارتي؟"), 18f, Color.WHITE, true))
        titles.addView(tv("My Car Location", 11.5f, Color.parseColor("#cbd5e1"), true))
        header.addView(titles)

        val themeBtn = Button(this)
        themeBtn.text = if (isDark()) "☀️" else "🌙"
        themeBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 16f * uiFactor())
        themeBtn.background = roundedBg(Color.parseColor("#24365e"), 12, Color.parseColor("#3b4f7a"))
        themeBtn.setPadding(dp(8), dp(6), dp(8), dp(6))
        themeBtn.setOnClickListener {
            theme = if (isDark()) "light" else "dark"
            saveAll(); render()
        }
        header.addView(themeBtn)

        val langBtn = Button(this)
        langBtn.text = if (lang == "en") "🌐 عربي" else "🌐 EN"
        langBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 13f * uiFactor())
        langBtn.setTextColor(Color.WHITE)
        langBtn.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        langBtn.isAllCaps = false
        langBtn.background = roundedBg(Color.parseColor("#24365e"), 12, Color.parseColor("#3b4f7a"))
        langBtn.setPadding(dp(10), dp(8), dp(10), dp(8))
        val llp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        llp.marginStart = dp(8)
        langBtn.layoutParams = llp
        langBtn.setOnClickListener {
            lang = if (lang == "en") "ar" else "en"
            saveAll(); render()
        }
        header.addView(langBtn)
        return header
    }

    private fun buildBottomNav(): View {
        val nav = LinearLayout(this)
        nav.orientation = LinearLayout.HORIZONTAL
        nav.setBackgroundColor(surface())
        nav.setPadding(0, dp(6), 0, dp(8))
        val items = listOf(
            Triple("🏠", t("Home", "الرئيسية"), Screen.HOME),
            Triple("⭐", t("Favorites", "المفضلة"), Screen.FAVORITES),
            Triple("🕒", t("History", "السجل"), Screen.HISTORY),
            Triple("⚙️", t("Settings", "الإعدادات"), Screen.SETTINGS)
        )
        for ((icon, labelText, target) in items) {
            val active = screen == target ||
                (target == Screen.HOME && (screen == Screen.SAVE || screen == Screen.RETURN)) ||
                (target == Screen.FAVORITES && screen == Screen.FAV_EDIT)
            val cell = LinearLayout(this)
            cell.orientation = LinearLayout.VERTICAL
            cell.gravity = Gravity.CENTER
            cell.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val ico = tv(icon, 20f, textColor())
            ico.gravity = Gravity.CENTER
            val lbl = tv(labelText, 12f, if (active) primary() else muted(), true)
            lbl.gravity = Gravity.CENTER
            cell.addView(ico); cell.addView(lbl)
            cell.setOnClickListener { screen = target; render() }
            nav.addView(cell)
        }
        return nav
    }

    private fun cardHeader(title: String, actionText: String? = null, action: (() -> Unit)? = null): View {
        val r = row()
        val titleView = tv(title, 16f, textColor(), true)
        titleView.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        r.addView(titleView)
        if (actionText != null && action != null) {
            r.addView(outlineBtn(actionText, 13f, action))
        }
        val lp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        lp.bottomMargin = dp(12)
        r.layoutParams = lp
        return r
    }

    // ---------- HOME ----------
    private fun buildHome(content: LinearLayout) {
        if (showArrivalBanner()) {
            val banner = LinearLayout(this)
            banner.orientation = LinearLayout.VERTICAL
            banner.background = roundedBg(
                if (isDark()) Color.parseColor("#17263f") else Color.parseColor("#dbeafe"), 13
            )
            banner.setPadding(dp(14), dp(12), dp(14), dp(12))
            val blp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            blp.bottomMargin = dp(12)
            banner.layoutParams = blp
            banner.addView(tv(
                t("💡 Looks like you've arrived somewhere new! Want to save your car's location now?",
                    "💡 يبدو أنك وصلت إلى مكان جديد! هل تريد حفظ مكان سيارتك الآن؟"),
                13.5f, primaryLight(), true
            ))
            val actions = row()
            actions.setPadding(0, dp(8), 0, 0)
            actions.addView(btn(t("📍 Save now", "📍 احفظ الآن"), primary(), Color.WHITE, 13f) {
                openSave()
            })
            val later = outlineBtn(t("Later", "لاحقًا"), 13f) {
                arrivalDismissed = true; render()
            }
            val llp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            llp.marginStart = dp(8)
            later.layoutParams = llp
            actions.addView(later)
            banner.addView(actions)
            content.addView(banner)
        }

        if (timerEnd > System.currentTimeMillis()) {
            val pill = row()
            pill.background = roundedBg(
                if (isDark()) Color.parseColor("#17263f") else Color.parseColor("#dbeafe"), 13
            )
            pill.setPadding(dp(14), dp(10), dp(14), dp(10))
            val plp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            plp.bottomMargin = dp(12)
            pill.layoutParams = plp
            val txt = tv(t("⏱️ Parking reminder: --:--", "⏱️ تذكير الركن: --:--"), 14f, primaryLight(), true)
            txt.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            timerBannerText = txt
            pill.addView(txt)
            pill.addView(dangerBtn(t("Cancel", "إلغاء"), 13f) { cancelParkingTimer() })
            content.addView(pill)
        }

        val saveBtn = Button(this)
        saveBtn.text = t("📍 Save my car's location", "📍 احفظ مكان سيارتي")
        saveBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 18f * uiFactor())
        saveBtn.setTextColor(Color.WHITE)
        saveBtn.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        saveBtn.isAllCaps = false
        saveBtn.background = gradientBg("#1d4ed8", "#2563eb", 15)
        saveBtn.setPadding(dp(20), dp(18), dp(20), dp(18))
        val slp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        slp.bottomMargin = dp(12)
        saveBtn.layoutParams = slp
        saveBtn.setOnClickListener { openSave() }
        content.addView(saveBtn)

        val returnBtn = Button(this)
        returnBtn.text = t("🚗 Back to my car", "🚗 ارجع إلى سيارتي")
        returnBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f * uiFactor())
        returnBtn.setTextColor(Color.WHITE)
        returnBtn.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        returnBtn.isAllCaps = false
        returnBtn.background = if (isDark()) gradientBg("#1e293b", "#1e3a8a", 15)
        else gradientBg("#0f172a", "#1e3a8a", 15)
        returnBtn.setPadding(dp(20), dp(17), dp(20), dp(17))
        val rlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        rlp.bottomMargin = dp(16)
        returnBtn.layoutParams = rlp
        returnBtn.setOnClickListener { openReturn(null) }
        content.addView(returnBtn)

        // Last saved car card
        val lastCard = card()
        val headerRow = row()
        val titleView = tv(t("🚘 Last saved car location", "🚘 آخر موقع محفوظ للسيارة"), 16f, textColor(), true)
        titleView.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        headerRow.addView(titleView)
        val distBadge = badge("--", if (isDark()) Color.parseColor("#17263f") else Color.parseColor("#dbeafe"), primaryLight())
        distBadge.visibility = View.GONE
        homeDistBadge = distBadge
        headerRow.addView(distBadge)
        val hlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        hlp.bottomMargin = dp(12)
        headerRow.layoutParams = hlp
        lastCard.addView(headerRow)

        val car = currentCar
        if (car == null) {
            lastCard.addView(alertBox(
                t("⚠️ No saved car location yet. Tap “📍 Save my car's location” when you park to record it right away.",
                    "⚠️ لا يوجد موقع محفوظ للسيارة حاليًا. اضغط على «📍 احفظ مكان سيارتي» عند الركن لتسجيل موقعها فورًا."),
                "warning"
            ))
            val map = makeMap(230, { _, _ -> }) { wv ->
                js(wv, "center(${car?.lat ?: 30.0444}, ${car?.lng ?: 31.2357}, 15)")
                centerHomeOnMe(wv, null)
            }
            lastCard.addView(map)
            lastCard.addView(outlineBtn(t("📍 My current location", "📍 موقعي الحالي"), 13.5f) {
                centerHomeOnMe(map, null)
            })
        } else {
            lastCard.addView(carDetails(car, showParked = true))
            val map = makeMap(230, { _, _ -> }) { wv ->
                js(wv, "setCar(${car.lat}, ${car.lng}); center(${car.lat}, ${car.lng}, 16)")
                centerHomeOnMe(wv, car)
            }
            lastCard.addView(map)
            val actions1 = row()
            actions1.addView(btn(t("🧭 Navigate to the car", "🧭 توجيه إلى السيارة"), primary(), Color.WHITE, 13.5f) {
                openReturn(car)
            })
            val gBtn = outlineBtn(t("🗺️ Google Maps", "🗺️ خرائط جوجل"), 13.5f) {
                openUrl(googleMapsLink(car.lat, car.lng, "walking"))
            }
            val glp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            glp.marginStart = dp(8)
            gBtn.layoutParams = glp
            actions1.addView(gBtn)
            lastCard.addView(actions1)
            val actions2 = row()
            actions2.setPadding(0, dp(8), 0, 0)
            actions2.addView(outlineBtn(t("🔗 Share car location", "🔗 مشاركة موقع السيارة"), 13f) { shareCar(car) })
            val copyBtn = outlineBtn(t("📋 Copy coordinates", "📋 نسخ الإحداثيات"), 13f) {
                copyText("${car.lat}, ${car.lng}", t("📋 Coordinates copied", "📋 تم نسخ الإحداثيات"))
            }
            val clp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            clp.marginStart = dp(8)
            copyBtn.layoutParams = clp
            actions2.addView(copyBtn)
            val clearBtn = dangerBtn(t("🗑️ Clear current parking", "🗑️ مسح الركنة الحالية"), 13f) {
                confirmDialog(t(
                    "Delete the current parking spot? You can save a new one anytime.",
                    "تحذف الركنة الحالية؟ تقدر تحفظ ركنة جديدة في أي وقت."
                )) {
                    currentCar = null
                    saveAll()
                    toast(t("🗑️ Current parking cleared", "🗑️ تم مسح الركنة الحالية"))
                    render()
                }
            }
            val xlp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            xlp.marginStart = dp(8)
            clearBtn.layoutParams = xlp
            actions2.addView(clearBtn)
            lastCard.addView(actions2)
            val myLocBtn = outlineBtn(t("📍 My current location", "📍 موقعي الحالي"), 13.5f) {
                centerHomeOnMe(map, car)
            }
            val mlp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            mlp.topMargin = dp(8)
            myLocBtn.layoutParams = mlp
            lastCard.addView(myLocBtn)
        }
        content.addView(lastCard)

        // Favorites preview
        val favCard = card()
        favCard.addView(cardHeader(t("⭐ Favorite places", "⭐ الأماكن المفضلة"), t("Show all", "عرض الكل")) {
            screen = Screen.FAVORITES; render()
        })
        if (favoriteItems.isEmpty()) {
            val empty = row()
            empty.addView(tv(t("No favorite places yet. ", "لا توجد أماكن مفضلة بعد. "), 13.5f, muted()))
            val addFirst = tv(t("Add your first place", "أضف مكانك الأول"), 13.5f, primaryLight(), true)
            addFirst.setOnClickListener { openFavEdit(null) }
            empty.addView(addFirst)
            favCard.addView(empty)
        } else {
            favoriteItems.take(3).forEach { fav ->
                favCard.addView(favoriteItem(fav, compact = true))
            }
        }
        content.addView(favCard)

        // Recent history preview
        val histCard = card()
        histCard.addView(cardHeader(t("🕒 Recent parking", "🕒 أحدث المواقف"), t("Full history", "السجل الكامل")) {
            screen = Screen.HISTORY; render()
        })
        if (historyItems.isEmpty()) {
            histCard.addView(tv(
                t("Your past parking records will appear here automatically.",
                    "سيظهر هنا سجل جميع عمليات الركن السابقة تلقائيًا."),
                13.5f, muted()
            ))
        } else {
            historyItems.take(3).forEach { rec ->
                histCard.addView(historyItem(rec, compact = true))
            }
        }
        content.addView(histCard)
    }

    private fun centerHomeOnMe(map: WebView?, car: CarRecord?) {
        if (!hasLocationPermission()) { requestLocationPermission(); return }
        getBestGPS({ loc, _ ->
            myLat = loc.latitude; myLng = loc.longitude; myAcc = loc.accuracy
            js(map, "setMe(${loc.latitude}, ${loc.longitude}, ${loc.accuracy})")
            if (car != null) {
                val dist = distanceMeters(loc.latitude, loc.longitude, car.lat, car.lng)
                homeDistBadge?.visibility = View.VISIBLE
                homeDistBadge?.text = t("Away ${formatDistance(dist)}", "تبعد ${formatDistance(dist)}")
            }
        }) { loc ->
            if (loc != null) {
                js(map, "center(${loc.latitude}, ${loc.longitude}, 16)")
            }
        }
    }

    private fun carDetails(car: CarRecord, showParked: Boolean): View {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.addView(tv(
            displayPlaceName(car.placeName, "Saved car location", "موقع السيارة المحفوظ"),
            16f, textColor(), true
        ))
        car.address?.let {
            if (it.isNotEmpty()) box.addView(tv("📍 $it", 13f, muted()))
        }
        box.addView(tv(formatDateTime(car.timestamp), 13f, muted()))
        if (showParked) {
            val parked = tv(parkedLine(car), 13.5f, primaryLight(), true)
            parkedText = parked
            box.addView(parked)
        }
        val grid = row()
        grid.setPadding(0, dp(10), 0, dp(10))
        fun pill(labelText: String, value: String): View {
            val p = LinearLayout(this)
            p.orientation = LinearLayout.VERTICAL
            p.background = roundedBg(surface2(), 13, border())
            p.setPadding(dp(12), dp(10), dp(12), dp(10))
            p.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            p.addView(tv(labelText, 11.5f, muted(), true))
            p.addView(tv(value.ifEmpty { t("Not set", "غير محدد") }, 15f, textColor(), true))
            return p
        }
        val floorPill = pill(t("Floor", "الدور"), floorName(car.floor))
        grid.addView(floorPill)
        val zoneSpot = listOf(car.zone, if (car.spot.isNotEmpty()) t("Spot ${car.spot}", "موقف ${car.spot}") else "")
            .filter { it.isNotEmpty() }.joinToString(" / ")
        val zonePill = pill(t("Zone / Spot", "القطاع / الموقف"), zoneSpot)
        val zlp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        zlp.marginStart = dp(10)
        zonePill.layoutParams = zlp
        grid.addView(zonePill)
        box.addView(grid)
        if (car.notes.isNotEmpty()) {
            box.addView(tv(t("Notes", "ملاحظات"), 11.5f, muted(), true))
            box.addView(tv(car.notes, 14f, textColor()))
        }
        car.photo?.let { photo ->
            photoBitmap(photo)?.let { bmp ->
                val img = ImageView(this)
                img.setImageBitmap(bmp)
                img.scaleType = ImageView.ScaleType.CENTER_CROP
                val ilp = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, dp(200)
                )
                ilp.topMargin = dp(10)
                ilp.bottomMargin = dp(10)
                img.layoutParams = ilp
                img.setOnClickListener { showPhotoDialog(bmp) }
                box.addView(img)
            }
        }
        return box
    }

    private fun showPhotoDialog(bmp: Bitmap) {
        val img = ImageView(this)
        img.setImageBitmap(bmp)
        img.adjustViewBounds = true
        AlertDialog.Builder(this)
            .setView(img)
            .setPositiveButton(t("Close", "إغلاق"), null)
            .show()
    }

    // ---------- SAVE ----------
    private fun openSave() {
        draftAccuracy = null
        draftManual = false
        selectedFloor = ""
        selectedPhoto = null
        draftPlace = ""; draftFloorCustom = ""; draftZone = ""
        draftSpot = ""; draftNotes = ""; draftRate = ""; draftTimerMins = 0
        screen = Screen.SAVE
        render()
    }

    private fun gpsQuality(accuracy: Int): String = when {
        accuracy <= 20 -> t("Excellent", "ممتازة")
        accuracy <= 100 -> t("Fair", "متوسطة")
        else -> t("Poor", "ضعيفة")
    }

    private fun updateSaveBadge() {
        val acc = draftAccuracy
        saveBadgeText?.text = when {
            draftManual -> t("📍 Manual location on the map", "📍 موقع يدوي على الخريطة")
            acc != null -> t("Accuracy: ±$acc m (${gpsQuality(acc)})", "الدقة: ±$acc متر (${gpsQuality(acc)})")
            else -> t("Accuracy: --", "الدقة: --")
        }
    }

    private fun detectSaveGPS() {
        saveStatusText?.text = t(
            "🛰️ Locating you via GPS — taking several readings and keeping the most accurate...",
            "🛰️ جاري تحديد موقعك عبر GPS — نلتقط عدة قراءات ونحتفظ بأدقها..."
        )
        getBestGPS({ loc, fixes ->
            if (!draftManual) {
                draftLat = loc.latitude; draftLng = loc.longitude
                draftAccuracy = loc.accuracy.roundToInt()
                js(saveMap, "setPin($draftLat, $draftLng, true); setMe($draftLat, $draftLng, ${loc.accuracy})")
                updateSaveBadge()
                saveStatusText?.text = t(
                    "🛰️ Improving accuracy... reading $fixes — best accuracy so far ±${loc.accuracy.roundToInt()} m.",
                    "🛰️ جاري تحسين الدقة... قراءة $fixes — أفضل دقة حتى الآن ±${loc.accuracy.roundToInt()} متر."
                )
            }
        }) { loc ->
            if (loc == null) {
                saveStatusText?.text = t(
                    "⚠️ Couldn't determine your current location. Drag the pin on the map to the car's spot.",
                    "⚠️ تعذر تحديد موقعك الحالي. اسحب الدبوس على الخريطة لمكان العربية."
                )
                return@getBestGPS
            }
            val acc = loc.accuracy.roundToInt()
            if (!draftManual) {
                draftLat = loc.latitude; draftLng = loc.longitude; draftAccuracy = acc
                js(saveMap, "setPin($draftLat, $draftLng, true); setMe($draftLat, $draftLng, ${loc.accuracy})")
                updateSaveBadge()
            }
            saveStatusText?.text = when {
                acc >= 500 -> t(
                    "⚠️ Accuracy ±$acc m — this is “approximate location”, not precise GPS. Fix: phone Settings → Apps → Where's My Car → Permissions → Location → turn on “Use precise location”, and make sure Location is on. Until then, drag the pin to the car's spot on the map.",
                    "⚠️ الدقة ±$acc متر — دي دقة «الموقع التقريبي» مش GPS دقيق. الحل: إعدادات الموبايل ← التطبيقات ← أين سيارتي؟ ← الأذونات ← الموقع ← فعّل «استخدام الموقع الدقيق»، وتأكد إن الموقع شغال. ولحد ما يتظبط، اسحب الدبوس لمكان العربية على الخريطة."
                )
                acc > 100 -> t(
                    "⚠️ Weak accuracy (±$acc m) — you're probably inside a building (mall / garage) where GPS doesn't work well. Drag the pin on the map to the car's exact spot, and write the floor and spot number.",
                    "⚠️ الدقة ضعيفة (±$acc متر) — غالبًا أنت جوه مبنى (مول / جراج) والـ GPS لا يعمل بدقة هناك. اسحب الدبوس على الخريطة لمكان العربية بالظبط، واكتب الدور ورقم الموقف."
                )
                else -> t(
                    "✅ Coordinates captured (${String.format(Locale.US, "%.5f", draftLat)}, ${String.format(Locale.US, "%.5f", draftLng)}) with the best available accuracy.",
                    "✅ تم التقاط الإحداثيات (${String.format(Locale.US, "%.5f", draftLat)}, ${String.format(Locale.US, "%.5f", draftLng)}) بأفضل دقة متاحة."
                )
            }
        }
    }

    private fun buildSave(content: LinearLayout) {
        val card = card()
        card.addView(cardHeader(t("📍 Save my car's location", "📍 حفظ مكان سيارتي"), t("Back", "رجوع")) {
            screen = Screen.HOME; render()
        })
        val status = alertBox(t("🛰️ Locating you via GPS...", "🛰️ جاري تحديد موقعك الحالي عبر GPS..."), "info")
        saveStatusText = status
        card.addView(status)

        val badgeRow = row()
        val badgeView = badge(t("Accuracy: --", "الدقة: --"),
            if (isDark()) Color.parseColor("#17263f") else Color.parseColor("#dbeafe"), primaryLight())
        badgeView.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        saveBadgeText = badgeView
        badgeRow.addView(badgeView)
        badgeRow.addView(outlineBtn(t("🔄 Update GPS", "🔄 تحديث GPS"), 13f) {
            draftManual = false
            detectSaveGPS()
        })
        val brlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        brlp.bottomMargin = dp(10)
        badgeRow.layoutParams = brlp
        card.addView(badgeRow)

        val map = makeMap(230, { lat, lng ->
            draftLat = lat; draftLng = lng; draftManual = true; draftAccuracy = null
            updateSaveBadge()
            saveStatusText?.text = t("Pin moved manually ✓", "تم تعديل موقع الدبوس يدويًا ✓")
        }) { wv ->
            js(wv, "setPin($draftLat, $draftLng, true)")
            detectSaveGPS()
        }
        saveMap = map
        card.addView(map)
        card.addView(tv(
            t("💡 Inside a mall or garage GPS gets weak — drag the pin or tap the car's spot on the map, write the floor and spot number; that's more accurate than GPS indoors. The blue dot is your current GPS location, the pin is the car's spot.",
                "💡 جوه المول أو الجراج الـ GPS بيضعف — اسحب الدبوس أو اضغط على مكان العربية على الخريطة، واكتب الدور ورقم الموقف، وده أدق من الـ GPS جوه المبنى. النقطة الزرقاء على الخريطة هي موقعك الحالي حسب GPS، والدبوس هو مكان العربية."),
            12.5f, muted()
        ))

        card.addView(label(t("Place name (mall, street, garage...)", "اسم المكان (مول، شارع، جراج...)")))
        val placeInput = input(t("e.g. City Stars / Abbas El Akkad St", "مثال: سيتي ستارز / شارع عباس العقاد"), draftPlace)
        card.addView(placeInput)

        card.addView(label(t("Floor number", "رقم الدور")))
        val floors = listOf("B1", "B2", "B3", "الأرضي", "الأول", "الثاني", "السطح")
        val chipsRow = LinearLayout(this)
        chipsRow.orientation = LinearLayout.HORIZONTAL
        chipsRow.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        // wrap manually: two rows
        val chipsBox = LinearLayout(this)
        chipsBox.orientation = LinearLayout.VERTICAL
        var currentRow = row()
        chipsBox.addView(currentRow)
        val floorChips = mutableListOf<Button>()
        floors.forEachIndexed { index, floor ->
            if (index == 4) {
                currentRow = row()
                chipsBox.addView(currentRow)
            }
            val labelText = if (lang == "en") floorName(floor) else floor
            val c = chip(labelText, selectedFloor == floor) {
                selectedFloor = if (selectedFloor == floor) "" else floor
                floorChips.forEachIndexed { i, b ->
                    val active = floors[i] == selectedFloor
                    b.background = if (active) roundedBg(primary(), 999) else roundedBg(surface2(), 999, border())
                    b.setTextColor(if (active) Color.WHITE else textColor())
                }
            }
            floorChips.add(c)
            currentRow.addView(c)
        }
        card.addView(chipsBox)
        val floorCustom = input(t("Or type the floor manually...", "أو اكتب الدور يدويًا..."), draftFloorCustom)
        card.addView(floorCustom)

        val zoneSpotRow = row(Gravity.TOP)
        val zoneBox = LinearLayout(this)
        zoneBox.orientation = LinearLayout.VERTICAL
        zoneBox.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        zoneBox.addView(label(t("Zone / Area", "القطاع / المنطقة")))
        val zoneInput = input(t("e.g. Blue zone / A", "مثال: القطاع الأزرق / A"), draftZone)
        zoneBox.addView(zoneInput)
        zoneSpotRow.addView(zoneBox)
        val spotBox = LinearLayout(this)
        spotBox.orientation = LinearLayout.VERTICAL
        val sblp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        sblp.marginStart = dp(10)
        spotBox.layoutParams = sblp
        spotBox.addView(label(t("Spot / Pillar number", "رقم الموقف / العمود")))
        val spotInput = input(t("e.g. 42", "مثال: 42"), draftSpot)
        spotBox.addView(spotInput)
        zoneSpotRow.addView(spotBox)
        card.addView(zoneSpotRow)

        card.addView(label(t("Extra notes", "ملاحظات إضافية")))
        val notesInput = input(t("e.g. next to gate 3 or the east elevator", "مثال: بجانب بوابة 3 أو المصعد الشرقي"), draftNotes, multi = true)
        card.addView(notesInput)

        card.addView(label(t("📷 Photo of the car's spot or nearby pillar", "📷 صورة لمكان السيارة أو العمود القريب")))
        val photoRow = row()
        photoRow.addView(outlineBtn(t("📷 Take / choose a photo", "📷 التقاط / اختيار صورة"), 13f) {
            val options = arrayOf(t("Camera", "الكاميرا"), t("Gallery", "المعرض"))
            AlertDialog.Builder(this)
                .setItems(options) { _, which ->
                    if (which == 0) {
                        try {
                            startActivityForResult(Intent(MediaStore.ACTION_IMAGE_CAPTURE), REQ_PHOTO_CAMERA)
                        } catch (e: Exception) { toast(t("Camera unavailable", "الكاميرا غير متاحة")) }
                    } else {
                        val intent = Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" }
                        startActivityForResult(intent, REQ_PHOTO_GALLERY)
                    }
                }.show()
        })
        if (selectedPhoto != null) {
            val removeBtn = dangerBtn(t("🗑️ Remove photo", "🗑️ إزالة الصورة"), 13f) {
                selectedPhoto = null; render()
            }
            val rlp2 = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            rlp2.marginStart = dp(8)
            removeBtn.layoutParams = rlp2
            photoRow.addView(removeBtn)
        }
        card.addView(photoRow)
        selectedPhoto?.let { photo ->
            photoBitmap(photo)?.let { bmp ->
                val img = ImageView(this)
                img.setImageBitmap(bmp)
                img.scaleType = ImageView.ScaleType.CENTER_CROP
                val ilp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(200))
                ilp.topMargin = dp(10)
                img.layoutParams = ilp
                img.setOnClickListener { showPhotoDialog(bmp) }
                card.addView(img)
            }
        }

        card.addView(label(t("⏱️ Smart parking reminder (optional)", "⏱️ تذكير ذكي بوقت الركن (اختياري)")))
        var timerMins = draftTimerMins
        val timerOptions = listOf(
            0 to t("No reminder", "بدون تذكير"),
            30 to t("After 30 minutes", "بعد 30 دقيقة"),
            60 to t("After 1 hour", "بعد ساعة"),
            120 to t("After 2 hours", "بعد ساعتين"),
            180 to t("After 3 hours", "بعد 3 ساعات")
        )
        val timerRow1 = row(); val timerRow2 = row()
        val timerChips = mutableListOf<Button>()
        timerOptions.forEachIndexed { index, (mins, labelText) ->
            val c = chip(labelText, mins == draftTimerMins) {
                timerMins = mins
                draftTimerMins = mins
                timerChips.forEachIndexed { i, b ->
                    val active = timerOptions[i].first == mins
                    b.background = if (active) roundedBg(primary(), 999) else roundedBg(surface2(), 999, border())
                    b.setTextColor(if (active) Color.WHITE else textColor())
                }
            }
            timerChips.add(c)
            if (index < 3) timerRow1.addView(c) else timerRow2.addView(c)
        }
        card.addView(timerRow1); card.addView(timerRow2)

        card.addView(label(t("💰 Hourly rate (optional — to estimate parking cost)", "💰 سعر الساعة (اختياري — لحساب تكلفة الركن)")))
        val rateInput = input(t("e.g. 20", "مثال: 20"), draftRate, numeric = true)
        card.addView(rateInput)
        fun watch(e: EditText, set: (String) -> Unit) {
            e.addTextChangedListener(object : TextWatcher {
                override fun afterTextChanged(s: Editable?) { set(s?.toString() ?: "") }
                override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { }
                override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { }
            })
        }
        watch(placeInput) { draftPlace = it }
        watch(floorCustom) { draftFloorCustom = it }
        watch(zoneInput) { draftZone = it }
        watch(spotInput) { draftSpot = it }
        watch(notesInput) { draftNotes = it }
        watch(rateInput) { draftRate = it }

        val saveBtn = Button(this)
        saveBtn.text = t("💾 Save car location now", "💾 حفظ موقع السيارة الآن")
        saveBtn.setTextSize(TypedValue.COMPLEX_UNIT_DIP, 17f * uiFactor())
        saveBtn.setTextColor(Color.WHITE)
        saveBtn.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        saveBtn.isAllCaps = false
        saveBtn.background = gradientBg("#1d4ed8", "#2563eb", 15)
        saveBtn.setPadding(dp(20), dp(16), dp(20), dp(16))
        val saveLp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        saveLp.topMargin = dp(16)
        saveBtn.layoutParams = saveLp
        saveBtn.setOnClickListener {
            val record = CarRecord(
                id = "park_" + System.currentTimeMillis(),
                placeName = placeInput.text.toString().trim()
                    .ifEmpty { t("Parking location", "موقع ركن السيارة") },
                floor = floorCustom.text.toString().trim().ifEmpty { selectedFloor },
                zone = zoneInput.text.toString().trim(),
                spot = spotInput.text.toString().trim(),
                notes = notesInput.text.toString().trim(),
                photo = selectedPhoto,
                lat = draftLat,
                lng = draftLng,
                accuracy = draftAccuracy,
                hourlyRate = rateInput.text.toString().trim().toDoubleOrNull(),
                address = null,
                timestamp = System.currentTimeMillis()
            )
            currentCar = record
            historyItems.add(0, record)
            if (timerMins > 0) startParkingTimer(timerMins)
            saveAll()
            toast(t("✅ Your car's location was saved!", "✅ تم حفظ موقع سيارتك بنجاح!"))
            screen = Screen.HOME
            render()
            fetchStreetAddress(record)
        }
        card.addView(saveBtn)
        content.addView(card)
    }

    // ---------- RETURN ----------
    private fun openReturn(record: CarRecord?) {
        val target = record ?: currentCar
        if (target == null) {
            toast(t("⚠️ No saved car location yet!", "⚠️ لا يوجد موقع محفوظ للسيارة بعد!"))
            return
        }
        returnTarget = target
        arrivedShown = false
        screen = Screen.RETURN
        render()
    }

    inner class CompassView(context: Context) : View(context) {
        var needleDeg: Float = 0f
        var carDeg: Float = 0f
        var dark: Boolean = false
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG)

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val cx = width / 2f
            val cy = height / 2f
            val radius = min(width, height) / 2f - dpRaw(6)
            paint.style = Paint.Style.FILL
            paint.color = if (dark) Color.parseColor("#1e293b") else Color.parseColor("#eef2ff")
            canvas.drawCircle(cx, cy, radius, paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpRaw(3).toFloat()
            paint.color = Color.parseColor("#2563eb")
            canvas.drawCircle(cx, cy, radius, paint)
            paint.strokeWidth = dpRaw(2).toFloat()
            paint.color = Color.parseColor("#93c5fd")
            canvas.drawCircle(cx, cy, radius - dpRaw(14), paint)
            // needle
            canvas.save()
            canvas.rotate(needleDeg, cx, cy)
            paint.style = Paint.Style.FILL
            paint.color = Color.parseColor("#2563eb")
            val arrowSize = dpRaw(16).toFloat()
            val path = android.graphics.Path()
            path.moveTo(cx, cy - radius + dpRaw(18))
            path.lineTo(cx - arrowSize / 2, cy - radius + dpRaw(18) + arrowSize)
            path.lineTo(cx + arrowSize / 2, cy - radius + dpRaw(18) + arrowSize)
            path.close()
            canvas.drawPath(path, paint)
            paint.strokeWidth = dpRaw(3).toFloat()
            paint.style = Paint.Style.STROKE
            canvas.drawLine(cx, cy - radius + dpRaw(40), cx, cy + radius - dpRaw(40), paint)
            canvas.restore()
            // car marker on the dial edge
            val angleRad = Math.toRadians(carDeg.toDouble() - 90)
            val mx = cx + (radius - dpRaw(30)) * cos(angleRad).toFloat()
            val my = cy + (radius - dpRaw(30)) * sin(angleRad).toFloat()
            paint.style = Paint.Style.FILL
            paint.color = Color.WHITE
            canvas.drawCircle(mx, my, dpRaw(26).toFloat(), paint)
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = dpRaw(3).toFloat()
            paint.color = Color.parseColor("#2563eb")
            canvas.drawCircle(mx, my, dpRaw(26).toFloat(), paint)
            paint.style = Paint.Style.FILL
            paint.textSize = dpRaw(26).toFloat()
            paint.textAlign = Paint.Align.CENTER
            canvas.drawText("🚗", mx, my + dpRaw(9), paint)
            paint.textSize = dpRaw(24).toFloat()
            canvas.drawText("📍", cx, cy + dpRaw(8), paint)
        }
    }

    private fun updateCompass() {
        val target = returnTarget ?: return
        val lat = myLat; val lng = myLng
        val view = compassView ?: return
        if (lat == null || lng == null) return
        val bearing = bearingDeg(lat, lng, target.lat, target.lng)
        val heading = gpsCourse ?: azimuth ?: 0f
        val relative = ((bearing - heading) + 360) % 360
        view.needleDeg = relative.toFloat()
        view.carDeg = relative.toFloat()
        view.invalidate()
        val dist = distanceMeters(lat, lng, target.lat, target.lng)
        compassDirText?.text = when {
            dist < 10 -> t("🎉 You've arrived! Your car is near you", "🎉 وصلت! العربية قريبة منك")
            gpsCourse != null -> t(
                "🚶 Your car is in your walking direction: ${directionName(bearing)}",
                "🚶 سيارتك باتجاه مشيك: ${directionName(bearing)}"
            )
            else -> t("Your car is towards: ${directionName(bearing)}", "سيارتك باتجاه: ${directionName(bearing)}")
        }
    }

    private fun buildReturn(content: LinearLayout) {
        val target = returnTarget ?: currentCar
        if (target == null) {
            content.addView(alertBox(t("⚠️ No saved car location yet!", "⚠️ لا يوجد موقع محفوظ للسيارة بعد!"), "warning"))
            return
        }
        val card = card()
        card.addView(cardHeader(t("🚗 Back to my car", "🚗 العودة إلى سيارتي"), t("Back", "رجوع")) {
            screen = Screen.HOME; render()
        })

        val hero = LinearLayout(this)
        hero.orientation = LinearLayout.HORIZONTAL
        hero.background = gradientBg("#0f172a", "#1d4ed8", 16)
        hero.setPadding(dp(16), dp(16), dp(16), dp(16))
        val hlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        hlp.bottomMargin = dp(14)
        hero.layoutParams = hlp
        fun heroCell(labelText: String): TextView {
            val cell = LinearLayout(this)
            cell.orientation = LinearLayout.VERTICAL
            cell.gravity = Gravity.CENTER
            cell.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            val value = tv("--", 24f, Color.WHITE, true)
            value.gravity = Gravity.CENTER
            val lbl = tv(labelText, 12.5f, Color.parseColor("#cbd5e1"))
            lbl.gravity = Gravity.CENTER
            cell.addView(value); cell.addView(lbl)
            hero.addView(cell)
            return value
        }
        distValText = heroCell(t("Approximate distance", "المسافة التقريبية"))
        walkValText = heroCell(t("Expected walking time", "وقت المشي المتوقع"))
        card.addView(hero)

        val map = makeMap(270, { _, _ -> }) { wv ->
            js(wv, "setCar(${target.lat}, ${target.lng}); center(${target.lat}, ${target.lng}, 16)")
            startReturnTracking(target)
        }
        returnMap = map
        card.addView(map)
        val routeInfo = tv("", 13f, muted())
        routeInfo.gravity = Gravity.CENTER
        routeInfoText = routeInfo
        card.addView(routeInfo)

        val navRow = row()
        navRow.setPadding(0, dp(12), 0, 0)
        val walkBtn = btn(t("🚶 Walk (Google Maps)", "🚶 مشي (Google Maps)"), primary(), Color.WHITE, 14f) {
            openUrl(googleMapsLink(target.lat, target.lng, "walking"))
        }
        walkBtn.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        navRow.addView(walkBtn)
        val driveBtn = btn(t("🗺️ Drive (Google Maps)", "🗺️ قيادة (Google Maps)"),
            Color.parseColor("#10b981"), Color.WHITE, 14f) {
            openUrl(googleMapsLink(target.lat, target.lng, "driving"))
        }
        val dlp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        dlp.marginStart = dp(10)
        driveBtn.layoutParams = dlp
        navRow.addView(driveBtn)
        card.addView(navRow)

        val wazeBtn = btn(t("🧭 Open navigation in Waze", "🧭 فتح الملاحة عبر Waze"),
            Color.parseColor("#33ccff"), Color.parseColor("#0f172a"), 14.5f) {
            openUrl(wazeLink(target.lat, target.lng))
        }
        val wlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        wlp.topMargin = dp(10)
        wazeBtn.layoutParams = wlp
        card.addView(wazeBtn)
        content.addView(card)

        // Compass card
        val compassCard = card()
        val cHeader = row()
        val cTitle = tv(t("📍 Car direction", "📍 اتجاه السيارة"), 16f, textColor(), true)
        cTitle.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        cHeader.addView(cTitle)
        val cBadge = badge(t("Distance: --", "المسافة: --"),
            if (isDark()) Color.parseColor("#17263f") else Color.parseColor("#dbeafe"), primaryLight())
        compassDistText = cBadge
        cHeader.addView(cBadge)
        compassCard.addView(cHeader)
        val dial = CompassView(this)
        dial.dark = isDark()
        val dialLp = LinearLayout.LayoutParams(dp(230), dp(230))
        dialLp.gravity = Gravity.CENTER_HORIZONTAL
        dialLp.topMargin = dp(10)
        dialLp.bottomMargin = dp(6)
        dial.layoutParams = dialLp
        compassView = dial
        compassCard.addView(dial)
        val dirText = tv("—", 14.5f, textColor(), true)
        dirText.gravity = Gravity.CENTER
        compassDirText = dirText
        compassCard.addView(dirText)
        val accText = tv(t("Location accuracy: --", "دقة الموقع: --"), 13f, muted())
        accText.gravity = Gravity.CENTER
        compassAccText = accText
        compassCard.addView(accText)
        val status = tv(
            t("Turn your phone around — the arrow will keep pointing at your car.",
                "لفّ بموبايلك — السهم هيفضل مشاور على العربية."),
            13f, muted()
        )
        status.gravity = Gravity.CENTER
        status.setPadding(0, dp(8), 0, 0)
        compassCard.addView(status)
        content.addView(compassCard)

        // Details card
        val detailsCard = card()
        detailsCard.addView(tv(t("📋 Parking details & notes", "📋 تفاصيل وملاحظات الركن"), 16f, textColor(), true))
        detailsCard.addView(spacer(8))
        detailsCard.addView(carDetails(target, showParked = true))
        val actions = row()
        actions.addView(outlineBtn(t("🔗 Share car location", "🔗 مشاركة موقع السيارة"), 13f) { shareCar(target) })
        val copyBtn = outlineBtn(t("📋 Copy coordinates", "📋 نسخ الإحداثيات"), 13f) {
            copyText("${target.lat}, ${target.lng}", t("📋 Coordinates copied", "📋 تم نسخ الإحداثيات"))
        }
        val clp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        clp.marginStart = dp(8)
        copyBtn.layoutParams = clp
        actions.addView(copyBtn)
        detailsCard.addView(actions)
        content.addView(detailsCard)
    }

    private var routeFetchedFor: String? = null
    private fun startReturnTracking(target: CarRecord) {
        if (!hasLocationPermission()) {
            requestLocationPermission()
            compassAccText?.text = t(
                "⚠️ Location permission denied. Enable location permission to see the distance, or open Google Maps directly.",
                "⚠️ تم رفض إذن الموقع. فعّل إذن الموقع لحساب المسافة، أو افتح Google Maps مباشرة."
            )
            return
        }
        var fixes = 0
        startTracking { loc ->
            myLat = loc.latitude; myLng = loc.longitude; myAcc = loc.accuracy
            fixes++
            if (loc.hasBearing() && loc.speed > 0.5f) gpsCourse = loc.bearing
            val dist = distanceMeters(loc.latitude, loc.longitude, target.lat, target.lng)
            distValText?.text = formatDistance(dist)
            walkValText?.text = formatWalkTime(dist)
            compassDistText?.text = t("Distance: ${formatDistance(dist)}", "المسافة: ${formatDistance(dist)}")
            val acc = loc.accuracy.roundToInt()
            var accLine = t(
                "Location accuracy: ±$acc m (average of last $fixes readings)",
                "دقة الموقع: ±$acc م (متوسط آخر $fixes قراءات)"
            )
            if (acc > 100) accLine += t(
                " — very poor, the arrow is paused until accuracy improves",
                " — ضعيفة جداً، السهم متوقف لحد ما الدقة تتحسن"
            ) else if (acc > 50) accLine += t(
                " — poor, the arrow may move", " — ضعيفة، السهم ممكن يتحرك"
            )
            compassAccText?.text = accLine
            js(returnMap, "setMe(${loc.latitude}, ${loc.longitude}, ${loc.accuracy}); " +
                "setLine(${loc.latitude}, ${loc.longitude}, ${target.lat}, ${target.lng})")
            if (fixes == 1) {
                js(returnMap, "fit(${loc.latitude}, ${loc.longitude}, ${target.lat}, ${target.lng})")
            }
            if (routeFetchedFor != target.id) {
                routeFetchedFor = target.id
                fetchWalkingRoute(loc.latitude, loc.longitude, target)
            }
            if (dist < 10 && !arrivedShown) {
                arrivedShown = true
                toast(t("🎉 You've arrived! Your car is near you", "🎉 وصلت! العربية قريبة منك"))
                try {
                    val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
                    if (Build.VERSION.SDK_INT >= 26) {
                        vibrator.vibrate(VibrationEffect.createOneShot(400, VibrationEffect.DEFAULT_AMPLITUDE))
                    } else {
                        @Suppress("DEPRECATION") vibrator.vibrate(400)
                    }
                } catch (e: Exception) { }
            }
            updateCompass()
        }
    }

    // ---------- FAVORITES ----------
    private fun favoriteItem(fav: Favorite, compact: Boolean): View {
        val item = itemCard()
        item.addView(tv("${fav.icon} ${fav.name}", 15.5f, textColor(), true))
        if (fav.address.isNotEmpty()) item.addView(tv(fav.address, 13f, muted()))
        item.addView(tv(
            "🌐 ${String.format(Locale.US, "%.5f", fav.lat)}, ${String.format(Locale.US, "%.5f", fav.lng)}",
            13f, muted()
        ))
        if (fav.notes.isNotEmpty()) item.addView(tv(fav.notes, 13f, muted()))
        val actions = row()
        actions.setPadding(0, dp(10), 0, 0)
        actions.addView(btn("🗺️ Google Maps", primary(), Color.WHITE, 13f) {
            openUrl(googleMapsLink(fav.lat, fav.lng, "driving"))
        })
        val wazeBtn = btn("🧭 Waze", Color.parseColor("#33ccff"), Color.parseColor("#0f172a"), 13f) {
            openUrl(wazeLink(fav.lat, fav.lng))
        }
        val wlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        wlp.marginStart = dp(7)
        wazeBtn.layoutParams = wlp
        actions.addView(wazeBtn)
        if (!compact) {
            val editBtn = outlineBtn(t("✏️ Edit", "✏️ تعديل"), 13f) { openFavEdit(fav) }
            val elp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            elp.marginStart = dp(7)
            editBtn.layoutParams = elp
            actions.addView(editBtn)
            val delBtn = dangerBtn(t("🗑️ Delete", "🗑️ حذف"), 13f) {
                confirmDialog(t("Do you want to delete this place from favorites?", "هل تريد حذف هذا المكان من المفضلة؟")) {
                    favoriteItems.removeAll { it.id == fav.id }
                    saveAll()
                    toast(t("🗑️ Place deleted", "🗑️ تم حذف المكان"))
                    render()
                }
            }
            val dlp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            dlp.marginStart = dp(7)
            delBtn.layoutParams = dlp
            actions.addView(delBtn)
        }
        item.addView(actions)
        return item
    }

    private fun buildFavorites(content: LinearLayout) {
        val card = card()
        val headerRow = row()
        val titleView = tv(t("⭐ Favorite places", "⭐ الأماكن المفضلة"), 16f, textColor(), true)
        titleView.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        headerRow.addView(titleView)
        headerRow.addView(btn(t("➕ Add a place", "➕ إضافة مكان"), primary(), Color.WHITE, 13.5f) {
            openFavEdit(null)
        })
        val hlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        hlp.bottomMargin = dp(10)
        headerRow.layoutParams = hlp
        card.addView(headerRow)
        card.addView(tv(
            t("Save your important places (home, work...) to reach them in one tap via maps.",
                "احفظ أماكنك المهمة (البيت، العمل، بيت أختي...) للوصول إليها بضغطة واحدة عبر الخرائط."),
            13f, muted()
        ))
        card.addView(spacer(10))
        if (favoriteItems.isEmpty()) {
            val empty = LinearLayout(this)
            empty.orientation = LinearLayout.VERTICAL
            empty.gravity = Gravity.CENTER
            empty.setPadding(0, dp(26), 0, dp(26))
            val ico = tv("⭐", 40f, textColor()); ico.gravity = Gravity.CENTER
            val msg = tv(t("No favorite places saved yet.", "لا توجد أماكن مفضلة محفوظة بعد."), 14f, muted())
            msg.gravity = Gravity.CENTER
            empty.addView(ico); empty.addView(msg)
            card.addView(empty)
        } else {
            favoriteItems.forEach { fav -> card.addView(favoriteItem(fav, compact = false)) }
        }
        content.addView(card)
    }

    private fun openFavEdit(fav: Favorite?) {
        favEditId = fav?.id
        favLat = fav?.lat ?: (myLat ?: 30.0444)
        favLng = fav?.lng ?: (myLng ?: 31.2357)
        screen = Screen.FAV_EDIT
        render()
    }

    private fun buildFavEdit(content: LinearLayout) {
        val existing = favoriteItems.find { it.id == favEditId }
        val card = card()
        card.addView(cardHeader(
            if (existing == null) t("➕ Add a favorite place", "➕ إضافة مكان مفضل")
            else t("✏️ Edit a favorite place", "✏️ تعديل مكان مفضل"),
            t("Close", "إغلاق")
        ) {
            screen = Screen.FAVORITES; render()
        })

        card.addView(label(t("Quick presets", "اختصارات سريعة")))
        val iconInput = input(t("Icon", "الأيقونة"), existing?.icon ?: "⭐")
        val nameInput = input(t("e.g. Home", "مثال: البيت"), existing?.name ?: "")
        val presets = listOf(
            Triple("🏠", t("🏠 Home", "🏠 البيت"), t("Home", "البيت")),
            Triple("🏢", t("🏢 Work", "🏢 العمل"), t("Work", "العمل")),
            Triple("🏡", t("🏡 Second home", "🏡 البيت الثاني"), t("Second home", "البيت الثاني")),
            Triple("🏠", t("🏠 My sister's house", "🏠 بيت أختي"), t("My sister's house", "بيت أختي")),
            Triple("⭐", t("⭐ Another place", "⭐ مكان آخر"), "")
        )
        val presetRow1 = row(); val presetRow2 = row()
        presets.forEachIndexed { index, (icon, labelText, name) ->
            val c = chip(labelText, false) {
                iconInput.setText(icon)
                nameInput.setText(name)
            }
            if (index < 3) presetRow1.addView(c) else presetRow2.addView(c)
        }
        card.addView(presetRow1); card.addView(presetRow2)

        val iconNameRow = row(Gravity.TOP)
        val iconBox = LinearLayout(this)
        iconBox.orientation = LinearLayout.VERTICAL
        iconBox.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        iconBox.addView(label(t("Icon", "الأيقونة")))
        iconBox.addView(iconInput)
        iconNameRow.addView(iconBox)
        val nameBox = LinearLayout(this)
        nameBox.orientation = LinearLayout.VERTICAL
        val nblp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2f)
        nblp.marginStart = dp(10)
        nameBox.layoutParams = nblp
        nameBox.addView(label(t("Place name *", "اسم المكان *")))
        nameBox.addView(nameInput)
        iconNameRow.addView(nameBox)
        card.addView(iconNameRow)

        card.addView(label(t("Address (optional)", "العنوان (اختياري)")))
        val addressInput = input(t("e.g. Heliopolis, Cairo", "مثال: مصر الجديدة، القاهرة"), existing?.address ?: "")
        card.addView(addressInput)

        val mapLabelRow = row()
        val mapLbl = tv(t("Location on the map", "الموقع على الخريطة"), 13.5f, textColor(), true)
        mapLbl.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        mapLabelRow.addView(mapLbl)
        mapLabelRow.addView(outlineBtn(t("🛰️ My current location", "🛰️ موقعي الحالي"), 12.5f) {
            detectFavGPS()
        })
        val improveBtn = outlineBtn(t("🔄 Refresh GPS", "🔄 تحديث GPS"), 12.5f) {
            detectFavGPS()
        }
        val ilp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        ilp.marginStart = dp(6)
        improveBtn.layoutParams = ilp
        mapLabelRow.addView(improveBtn)
        val mlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        mlp.topMargin = dp(10)
        mlp.bottomMargin = dp(6)
        mapLabelRow.layoutParams = mlp
        card.addView(mapLabelRow)

        val map = makeMap(190, { lat, lng ->
            favLat = lat; favLng = lng
            favLatInput?.setText(String.format(Locale.US, "%.6f", lat))
            favLngInput?.setText(String.format(Locale.US, "%.6f", lng))
        }) { wv ->
            js(wv, "setPin($favLat, $favLng, true)")
            if (existing == null) detectFavGPS()
        }
        favMap = map
        card.addView(map)
        val status = tv("", 13f, muted())
        favStatusText = status
        card.addView(status)

        val coordRow = row(Gravity.TOP)
        val latIn = input(t("Latitude (Lat)", "خط العرض (Lat)"),
            String.format(Locale.US, "%.6f", favLat), numeric = true)
        latIn.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        favLatInput = latIn
        coordRow.addView(latIn)
        val lngIn = input(t("Longitude (Lng)", "خط الطول (Lng)"),
            String.format(Locale.US, "%.6f", favLng), numeric = true)
        val llp2 = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        llp2.marginStart = dp(10)
        lngIn.layoutParams = llp2
        favLngInput = lngIn
        coordRow.addView(lngIn)
        card.addView(coordRow)

        card.addView(label(t("Extra notes", "ملاحظات إضافية")))
        val notesInput = input(t("Flat number, a landmark...", "رقم الشقة، علامة مميزة..."),
            existing?.notes ?: "", multi = true)
        card.addView(notesInput)

        val saveBtn = btn(t("💾 Save place", "💾 حفظ المكان"), primary(), Color.WHITE, 15.5f) {
            val name = nameInput.text.toString().trim()
            if (name.isEmpty()) {
                toast(t("⚠️ Please enter the place name", "⚠️ يرجى إدخال اسم المكان"))
                return@btn
            }
            val lat = latIn.text.toString().trim().toDoubleOrNull()
            val lng = lngIn.text.toString().trim().toDoubleOrNull()
            if (lat == null || lng == null) {
                toast(t("⚠️ Please set valid coordinates", "⚠️ يرجى تحديد إحداثيات صحيحة"))
                return@btn
            }
            val item = Favorite(
                id = existing?.id ?: ("fav_" + System.currentTimeMillis()),
                icon = iconInput.text.toString().trim().ifEmpty { "⭐" },
                name = name,
                address = addressInput.text.toString().trim(),
                notes = notesInput.text.toString().trim(),
                lat = lat, lng = lng,
                updatedAt = System.currentTimeMillis()
            )
            val idx = favoriteItems.indexOfFirst { it.id == item.id }
            if (idx >= 0) favoriteItems[idx] = item else favoriteItems.add(0, item)
            saveAll()
            toast(t("✅ Place saved to favorites", "✅ تم حفظ المكان في المفضلة"))
            screen = Screen.FAVORITES
            render()
        }
        val sblp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        sblp.topMargin = dp(16)
        saveBtn.layoutParams = sblp
        card.addView(saveBtn)
        content.addView(card)
    }

    private fun detectFavGPS() {
        favStatusText?.text = t("🛰️ Locating you via GPS...", "🛰️ جاري تحديد موقعك الحالي عبر GPS...")
        getBestGPS({ loc, _ ->
            favLat = loc.latitude; favLng = loc.longitude
            js(favMap, "setPin($favLat, $favLng, true); setMe($favLat, $favLng, ${loc.accuracy})")
            favLatInput?.setText(String.format(Locale.US, "%.6f", favLat))
            favLngInput?.setText(String.format(Locale.US, "%.6f", favLng))
        }) { loc ->
            if (loc != null) {
                favStatusText?.text = t("✅ Your current location was determined", "✅ تم تحديد موقعك الحالي")
                toast(t("✅ Your current location was determined", "✅ تم تحديد موقعك الحالي"))
            } else {
                favStatusText?.text = t(
                    "⚠️ Couldn't determine your current location. Drag the pin on the map.",
                    "⚠️ تعذر تحديد موقعك الحالي. اسحب الدبوس على الخريطة."
                )
            }
        }
    }

    // ---------- HISTORY ----------
    private fun historyItem(rec: CarRecord, compact: Boolean): View {
        val item = itemCard()
        item.addView(tv(
            displayPlaceName(rec.placeName, "Parking spot", "موقع ركن"),
            15.5f, textColor(), true
        ))
        item.addView(tv(formatDateTime(rec.timestamp), 13f, muted()))
        val meta = mutableListOf<String>()
        if (rec.floor.isNotEmpty()) meta.add(t("Floor: ${floorName(rec.floor)}", "الدور: ${rec.floor}"))
        if (rec.zone.isNotEmpty()) meta.add(t("Zone: ${rec.zone}", "القطاع: ${rec.zone}"))
        if (rec.spot.isNotEmpty()) meta.add(t("Spot: ${rec.spot}", "الموقف: ${rec.spot}"))
        if (meta.isNotEmpty()) item.addView(tv(meta.joinToString("  •  "), 13f, muted()))
        rec.address?.let { if (it.isNotEmpty()) item.addView(tv("📍 $it", 13f, muted())) }
        if (rec.notes.isNotEmpty()) item.addView(tv(rec.notes, 13f, muted()))
        rec.photo?.let { photo ->
            photoBitmap(photo)?.let { bmp ->
                val img = ImageView(this)
                img.setImageBitmap(bmp)
                img.scaleType = ImageView.ScaleType.CENTER_CROP
                val ilp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(160))
                ilp.topMargin = dp(8)
                img.layoutParams = ilp
                img.setOnClickListener { showPhotoDialog(bmp) }
                item.addView(img)
            }
        }
        val actions = row()
        actions.setPadding(0, dp(10), 0, 0)
        actions.addView(btn(t("🧭 Show on map", "🧭 عرض على الخريطة"), primary(), Color.WHITE, 13f) {
            openReturn(rec)
        })
        val goBtn = outlineBtn(t("🗺️ Go", "🗺️ اذهب"), 13f) {
            openUrl(googleMapsLink(rec.lat, rec.lng, "walking"))
        }
        val glp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        glp.marginStart = dp(7)
        goBtn.layoutParams = glp
        actions.addView(goBtn)
        if (!compact) {
            val delBtn = dangerBtn(t("🗑️ Delete", "🗑️ حذف"), 13f) {
                confirmDialog(t("Do you want to delete this record?", "هل تريد حذف هذا السجل؟")) {
                    historyItems.removeAll { it.id == rec.id }
                    saveAll()
                    toast(t("🗑️ Record deleted", "🗑️ تم حذف السجل"))
                    render()
                }
            }
            val dlp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            dlp.marginStart = dp(7)
            delBtn.layoutParams = dlp
            actions.addView(delBtn)
        }
        item.addView(actions)
        return item
    }

    private fun buildHistory(content: LinearLayout) {
        val card = card()
        val headerRow = row()
        val titleView = tv(t("🕒 Car parking history", "🕒 سجل مواقف السيارة"), 16f, textColor(), true)
        titleView.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        headerRow.addView(titleView)
        headerRow.addView(dangerBtn(t("🗑️ Clear history", "🗑️ مسح السجل"), 13f) {
            confirmDialog(t("Are you sure you want to clear the entire parking history?", "هل أنت متأكد من مسح سجل المواقف بالكامل؟")) {
                historyItems.clear()
                saveAll()
                toast(t("🗑️ History cleared completely", "🗑️ تم مسح السجل بالكامل"))
                render()
            }
        })
        val hlp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        hlp.bottomMargin = dp(12)
        headerRow.layoutParams = hlp
        card.addView(headerRow)

        val searchInput = input(
            t("🔍 Search by place, zone or notes...", "🔍 ابحث باسم المكان أو القطاع أو الملاحظات..."),
            historySearch
        )
        card.addView(searchInput)

        val filterRow = row()
        filterRow.setPadding(0, dp(12), 0, dp(6))
        val filters = listOf(
            "all" to t("All", "الكل"),
            "photo" to t("📷 With photos only", "📷 بصور فقط"),
            "week" to t("📅 Last 7 days", "📅 آخر 7 أيام")
        )
        filters.forEach { (key, labelText) ->
            filterRow.addView(chip(labelText, historyFilter == key) {
                historyFilter = key
                historySearch = searchInput.text.toString()
                render()
            })
        }
        card.addView(filterRow)

        val listBox = LinearLayout(this)
        listBox.orientation = LinearLayout.VERTICAL
        card.addView(listBox)

        fun renderList(query: String) {
            listBox.removeAllViews()
            val now = System.currentTimeMillis()
            val filtered = historyItems.filter { rec ->
                val matchesFilter = when (historyFilter) {
                    "photo" -> rec.photo != null
                    "week" -> now - rec.timestamp <= 7L * 24 * 3600 * 1000
                    else -> true
                }
                val q = query.trim().lowercase()
                val matchesSearch = q.isEmpty() ||
                    rec.placeName.lowercase().contains(q) ||
                    rec.zone.lowercase().contains(q) ||
                    rec.notes.lowercase().contains(q) ||
                    (rec.address ?: "").lowercase().contains(q)
                matchesFilter && matchesSearch
            }
            if (filtered.isEmpty()) {
                val empty = LinearLayout(this)
                empty.orientation = LinearLayout.VERTICAL
                empty.gravity = Gravity.CENTER
                empty.setPadding(0, dp(26), 0, dp(26))
                val ico = tv("🕒", 40f, textColor()); ico.gravity = Gravity.CENTER
                val msg = tv(t("No matching records.", "لا توجد سجلات مطابقة."), 14f, muted())
                msg.gravity = Gravity.CENTER
                empty.addView(ico); empty.addView(msg)
                listBox.addView(empty)
            } else {
                filtered.forEach { rec -> listBox.addView(historyItem(rec, compact = false)) }
            }
        }
        renderList(historySearch)
        searchInput.addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                historySearch = s?.toString() ?: ""
                renderList(historySearch)
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { }
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) { }
        })
        content.addView(card)
    }

    // ---------- SETTINGS ----------
    private fun buildSettings(content: LinearLayout) {
        val card = card()
        card.addView(tv(t("⚙️ Settings & backup", "⚙️ الإعدادات والنسخ الاحتياطي"), 16f, textColor(), true))
        card.addView(spacer(12))

        // Language
        val langCard = itemCard()
        langCard.addView(tv(t("🌐 Language", "🌐 اللغة"), 15.5f, textColor(), true))
        langCard.addView(tv(
            t("Choose the app language. Your choice is saved on this device.",
                "اختر لغة التطبيق. اختيارك بيتحفظ على جهازك."),
            13f, muted()
        ))
        val langRow = row()
        langRow.setPadding(0, dp(10), 0, 0)
        val enBtn = if (lang == "en") btn("English", primary(), Color.WHITE, 13.5f) { }
        else outlineBtn("English", 13.5f) { lang = "en"; saveAll(); render() }
        langRow.addView(enBtn)
        val arBtn = if (lang == "ar") btn("العربية", primary(), Color.WHITE, 13.5f) { }
        else outlineBtn("العربية", 13.5f) { lang = "ar"; saveAll(); render() }
        val alp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        alp.marginStart = dp(8)
        arBtn.layoutParams = alp
        langRow.addView(arBtn)
        langCard.addView(langRow)
        card.addView(langCard)

        // Appearance
        val themeCard = itemCard()
        themeCard.addView(tv(t("🎨 Appearance", "🎨 المظهر"), 15.5f, textColor(), true))
        themeCard.addView(tv(
            t("Choose between light mode and eye-friendly dark mode.",
                "اختر بين الوضع النهاري والوضع الليلي المريح للعين."),
            13f, muted()
        ))
        val themeRow = row()
        themeRow.setPadding(0, dp(10), 0, 0)
        themeRow.addView(outlineBtn(t("Switch dark / light mode", "تبديل الوضع الليلي / النهاري"), 13.5f) {
            theme = if (isDark()) "light" else "dark"
            saveAll(); render()
        })
        themeCard.addView(themeRow)
        card.addView(themeCard)

        // Font & card size (Captain Pro lesson)
        val sizeCard = itemCard()
        sizeCard.addView(tv(t("🔤 Font & card size", "🔤 حجم الخط والكروت"), 15.5f, textColor(), true))
        sizeCard.addView(tv(
            t("Pick the size that's easy on your eyes — it applies right away on every screen.",
                "اختر الحجم اللي يريح عينك، وهيتطبق على طول في كل الشاشات."),
            13f, muted()
        ))
        val sizeRow = row()
        sizeRow.setPadding(0, dp(10), 0, 0)
        val sizes = listOf(
            "small" to t("Small", "صغير"),
            "medium" to t("Medium", "متوسط"),
            "large" to t("Large", "كبير")
        )
        sizes.forEach { (key, labelText) ->
            sizeRow.addView(chip(labelText, uiSize == key) {
                uiSize = key
                saveAll()
                toast(t("Font & card size: $labelText ✅", "حجم الخط والكروت: $labelText ✅"))
                render()
            })
        }
        sizeCard.addView(sizeRow)
        val preview = itemCard()
        preview.addView(tv(t("🚘 Last saved car location", "🚘 آخر موقع محفوظ للسيارة"), 15.5f, textColor(), true))
        preview.addView(tv(
            t("This is how text and cards will look.", "كده هيبقى شكل الخط والكروت."),
            13f, muted()
        ))
        sizeCard.addView(preview)
        card.addView(sizeCard)

        // Backup
        val backupCard = itemCard()
        backupCard.addView(tv(t("💾 Backup & restore", "💾 النسخ الاحتياطي والاستعادة"), 15.5f, textColor(), true))
        backupCard.addView(tv(
            t("Export all your favorite places, parking history and photos in a backup file, or restore them later.",
                "تصدير جميع مواقعك المفضلة وسجل المواقف والصور في ملف نسخة احتياطية، أو استعادتها لاحقًا."),
            13f, muted()
        ))
        val backupRow = row()
        backupRow.setPadding(0, dp(10), 0, 0)
        backupRow.addView(btn(t("⬇️ Export backup", "⬇️ تصدير نسخة احتياطية"), primary(), Color.WHITE, 13.5f) {
            val intent = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "application/json"
                putExtra(Intent.EXTRA_TITLE, "my-car-location-backup.json")
            }
            try {
                startActivityForResult(intent, REQ_EXPORT)
            } catch (e: Exception) {
                copyText(backupJson().toString(2), t("⬇️ Backup downloaded successfully", "⬇️ تم تنزيل النسخة الاحتياطية بنجاح"))
            }
        })
        val importBtn = outlineBtn(t("⬆️ Import backup", "⬆️ استيراد نسخة"), 13.5f) {
            val intent = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type = "*/*"
            }
            try {
                startActivityForResult(intent, REQ_IMPORT)
            } catch (e: Exception) {
                toast(t("⚠️ Couldn't read the backup file.", "⚠️ تعذر قراءة ملف النسخة الاحتياطية."))
            }
        }
        val ilp = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT
        )
        ilp.marginStart = dp(8)
        importBtn.layoutParams = ilp
        backupRow.addView(importBtn)
        backupCard.addView(backupRow)
        card.addView(backupCard)

        // Privacy
        val privacyCard = itemCard()
        privacyCard.addView(tv(t("🔒 Privacy & local storage", "🔒 الخصوصية والتخزين المحلي"), 15.5f, textColor(), true))
        privacyCard.addView(tv(
            t("All your data, coordinates and photos are stored 100% locally on your device only, and are never sent or shared with any external server.",
                "جميع بياناتك وإحداثياتك وصورك محفوظة محليًا 100% على جهازك فقط، ولا يتم إرسالها أو مشاركتها مع أي خادم خارجي."),
            13f, muted()
        ))
        val privacyRow = row()
        privacyRow.setPadding(0, dp(10), 0, 0)
        privacyRow.addView(outlineBtn(t("View the full privacy policy", "عرض سياسة الخصوصية كاملة"), 13.5f) {
            openUrl("https://aymankhalel1-ux.github.io/my-carlocation/privacy-policy.html")
        })
        privacyCard.addView(privacyRow)
        card.addView(privacyCard)

        // About (developer details copied from the published original)
        val aboutCard = itemCard()
        aboutCard.addView(tv(t("ℹ️ About the app", "ℹ️ عن التطبيق"), 15.5f, textColor(), true))
        aboutCard.addView(tv(t("Developer: Ayman Khalil", "المطوّر: Ayman Khalil"), 13.5f, muted()))
        val tel1 = tv(t("Tel: +20 115 435 9994", "تليفون: +20 115 435 9994"), 13.5f, primaryLight())
        tel1.setOnClickListener { openUrl("tel:+201154359994") }
        aboutCard.addView(tel1)
        val tel2 = tv("+20 103 026 0626", 13.5f, primaryLight())
        tel2.setOnClickListener { openUrl("tel:+201030260626") }
        aboutCard.addView(tel2)
        val email1 = tv(t("Email: aymankhalel@hotmail.com", "إيميل: aymankhalel@hotmail.com"), 13.5f, primaryLight())
        email1.setOnClickListener { openUrl("mailto:aymankhalel@hotmail.com") }
        aboutCard.addView(email1)
        val email2 = tv("aymankhalel1@gmail.com", 13.5f, primaryLight())
        email2.setOnClickListener { openUrl("mailto:aymankhalel1@gmail.com") }
        aboutCard.addView(email2)
        aboutCard.addView(tv(t("Version: $VERSION", "الإصدار: $VERSION"), 13.5f, muted()))
        card.addView(aboutCard)

        content.addView(card)
    }
}
