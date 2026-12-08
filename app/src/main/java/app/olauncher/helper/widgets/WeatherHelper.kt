package app.olauncher.helper.widgets

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import app.olauncher.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.resume

data class WeatherInfo(
    val temperature: Double,
    val feelsLike: Double,
    val humidity: Int,
    val windSpeed: Double,
    val weatherCode: Int,
    val isDay: Boolean,
    val high: Double?,
    val low: Double?,
    val rainChance: Int?,
    val sunrise: String?, // local time, "HH:mm"
    val sunset: String?,
    val fahrenheit: Boolean,
    val hourly: List<HourForecast> = emptyList(), // from the current hour on
    val daily: List<DayForecast> = emptyList(), // today first
) {
    val condition: WeatherCondition get() = WeatherCondition.fromWmoCode(weatherCode)

    @get:DrawableRes
    val iconRes: Int
        get() = WeatherCondition.iconFor(weatherCode, isDay)

    fun formatTemp(value: Double): String = "${Math.round(value)}°"

    fun formatWind(): String = "${Math.round(windSpeed)} ${if (fahrenheit) "mph" else "km/h"}"

    companion object {
        fun fromJson(json: String): WeatherInfo? = try {
            val root = JSONObject(json)
            val current = root.getJSONObject("current")
            val daily = root.optJSONObject("daily")
            val units = root.optJSONObject("current_units")
            WeatherInfo(
                temperature = current.getDouble("temperature_2m"),
                feelsLike = current.optDouble("apparent_temperature", current.getDouble("temperature_2m")),
                humidity = current.optInt("relative_humidity_2m", 0),
                windSpeed = current.optDouble("wind_speed_10m", 0.0),
                weatherCode = current.optInt("weather_code", 0),
                isDay = current.optInt("is_day", 1) == 1,
                high = daily?.optJSONArray("temperature_2m_max")?.optDoubleOrNull(0),
                low = daily?.optJSONArray("temperature_2m_min")?.optDoubleOrNull(0),
                rainChance = daily?.optJSONArray("precipitation_probability_max")?.optDoubleOrNull(0)?.let { Math.round(it).toInt() },
                sunrise = daily?.optJSONArray("sunrise")?.optString(0)?.substringAfter('T', "")?.takeIf { it.isNotEmpty() },
                sunset = daily?.optJSONArray("sunset")?.optString(0)?.substringAfter('T', "")?.takeIf { it.isNotEmpty() },
                fahrenheit = units?.optString("temperature_2m")?.contains("F") == true,
                hourly = parseHourly(root.optJSONObject("hourly"), current.optString("time")),
                daily = parseDaily(daily),
            )
        } catch (e: Exception) {
            e.printStackTrace()
            null
        }

        private fun parseHourly(hourly: JSONObject?, currentTime: String): List<HourForecast> {
            hourly ?: return emptyList()
            val times = hourly.optJSONArray("time") ?: return emptyList()
            val temps = hourly.optJSONArray("temperature_2m") ?: return emptyList()
            val codes = hourly.optJSONArray("weather_code") ?: return emptyList()
            val isDay = hourly.optJSONArray("is_day")
            // Times are local "yyyy-MM-ddTHH:mm", so string order is time order
            val currentHour = currentTime.take(13)
            val result = mutableListOf<HourForecast>()
            for (i in 0 until times.length()) {
                val time = times.optString(i)
                if (time.take(13) < currentHour) continue
                val temp = temps.optDoubleOrNull(i) ?: continue
                result += HourForecast(
                    time = time.substringAfter('T'),
                    temperature = temp,
                    weatherCode = codes.optInt(i),
                    isDay = isDay?.optInt(i, 1) != 0,
                )
            }
            return result
        }

        private fun parseDaily(daily: JSONObject?): List<DayForecast> {
            daily ?: return emptyList()
            val dates = daily.optJSONArray("time") ?: return emptyList()
            val codes = daily.optJSONArray("weather_code") ?: return emptyList()
            return (0 until dates.length()).map { i ->
                DayForecast(
                    date = dates.optString(i),
                    weatherCode = codes.optInt(i),
                    high = daily.optJSONArray("temperature_2m_max")?.optDoubleOrNull(i),
                    low = daily.optJSONArray("temperature_2m_min")?.optDoubleOrNull(i),
                    rainChance = daily.optJSONArray("precipitation_probability_max")?.optDoubleOrNull(i)?.let { Math.round(it).toInt() },
                )
            }
        }

        private fun org.json.JSONArray.optDoubleOrNull(index: Int): Double? =
            if (length() > index && !isNull(index)) optDouble(index).takeIf { !it.isNaN() } else null
    }
}

data class HourForecast(
    val time: String, // local "HH:mm"
    val temperature: Double,
    val weatherCode: Int,
    val isDay: Boolean,
) {
    @get:DrawableRes
    val iconRes: Int get() = WeatherCondition.iconFor(weatherCode, isDay)
}

data class DayForecast(
    val date: String, // local "yyyy-MM-dd"
    val weatherCode: Int,
    val high: Double?,
    val low: Double?,
    val rainChance: Int?,
) {
    @get:DrawableRes
    val iconRes: Int get() = WeatherCondition.iconFor(weatherCode, true)
}

enum class WeatherCondition(@DrawableRes val iconRes: Int, @StringRes val labelRes: Int) {
    CLEAR(R.drawable.ic_weather_sun, R.string.weather_clear),
    PARTLY_CLOUDY(R.drawable.ic_weather_partly_cloudy, R.string.weather_partly_cloudy),
    CLOUDY(R.drawable.ic_weather_cloud, R.string.weather_cloudy),
    FOG(R.drawable.ic_weather_fog, R.string.weather_fog),
    DRIZZLE(R.drawable.ic_weather_drizzle, R.string.weather_drizzle),
    RAIN(R.drawable.ic_weather_rain, R.string.weather_rain),
    SNOW(R.drawable.ic_weather_snow, R.string.weather_snow),
    STORM(R.drawable.ic_weather_storm, R.string.weather_storm);

    companion object {
        // WMO weather interpretation codes, as returned by Open-Meteo
        fun fromWmoCode(code: Int): WeatherCondition = when (code) {
            0 -> CLEAR
            1, 2 -> PARTLY_CLOUDY
            3 -> CLOUDY
            45, 48 -> FOG
            51, 53, 55, 56, 57 -> DRIZZLE
            61, 63, 65, 66, 67, 80, 81, 82 -> RAIN
            71, 73, 75, 77, 85, 86 -> SNOW
            95, 96, 99 -> STORM
            else -> CLOUDY
        }

        /** Like [fromWmoCode]'s icon, but a moon for clear nights. */
        @DrawableRes
        fun iconFor(code: Int, isDay: Boolean): Int {
            val condition = fromWmoCode(code)
            return if (condition == CLEAR && !isDay) R.drawable.ic_weather_moon else condition.iconRes
        }
    }
}

object WeatherHelper {

    private val FAHRENHEIT_COUNTRIES = setOf("US", "LR", "MM", "BS", "BZ", "KY", "PW")

    fun hasLocationPermission(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Returns the raw JSON response, or null when anything fails. */
    suspend fun fetchWeather(latitude: Double, longitude: Double): String? = withContext(Dispatchers.IO) {
        val fahrenheit = Locale.getDefault().country in FAHRENHEIT_COUNTRIES
        val url = String.format(
            Locale.US,
            "https://api.open-meteo.com/v1/forecast?latitude=%.3f&longitude=%.3f" +
                    "&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code,wind_speed_10m,is_day" +
                    "&hourly=temperature_2m,weather_code,is_day" +
                    "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max,sunrise,sunset" +
                    "&timezone=auto&forecast_days=5%s",
            latitude,
            longitude,
            if (fahrenheit) "&temperature_unit=fahrenheit&wind_speed_unit=mph" else ""
        )
        var connection: HttpURLConnection? = null
        try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 10_000
                readTimeout = 10_000
                requestMethod = "GET"
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) return@withContext null
            val body = connection.inputStream.bufferedReader().use { it.readText() }
            // Only keep responses we can actually parse
            if (WeatherInfo.fromJson(body) != null) body else null
        } catch (e: Exception) {
            e.printStackTrace()
            null
        } finally {
            connection?.disconnect()
        }
    }

    /** Best effort city name for the details line. */
    suspend fun getLocationName(context: Context, location: Location): String = withContext(Dispatchers.IO) {
        try {
            if (!Geocoder.isPresent()) return@withContext ""
            @Suppress("DEPRECATION")
            val address = Geocoder(context, Locale.getDefault())
                .getFromLocation(location.latitude, location.longitude, 1)
                ?.firstOrNull()
            address?.locality ?: address?.subAdminArea ?: address?.adminArea ?: ""
        } catch (e: Exception) {
            ""
        }
    }

    /** Last known location if recent enough, otherwise asks for a fresh one (coarse is plenty). */
    @SuppressLint("MissingPermission")
    suspend fun getLocation(context: Context): Location? {
        if (!hasLocationPermission(context)) return null
        val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null

        val lastKnown = try {
            locationManager.getProviders(true)
                .mapNotNull { provider -> runCatching { locationManager.getLastKnownLocation(provider) }.getOrNull() }
                .maxByOrNull { it.time }
        } catch (e: Exception) {
            null
        }
        val threeHours = 3 * 60 * 60 * 1000L
        if (lastKnown != null && System.currentTimeMillis() - lastKnown.time < threeHours) return lastKnown

        val provider = when {
            locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> return lastKnown
        }
        val fresh = withTimeoutOrNull(15_000) { requestSingleLocation(context, locationManager, provider) }
        return fresh ?: lastKnown
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingleLocation(context: Context, locationManager: LocationManager, provider: String): Location? =
        suspendCancellableCoroutine { continuation ->
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                    val signal = android.os.CancellationSignal()
                    continuation.invokeOnCancellation { signal.cancel() }
                    locationManager.getCurrentLocation(provider, signal, ContextCompat.getMainExecutor(context)) { location ->
                        if (continuation.isActive) continuation.resume(location)
                    }
                } else {
                    val listener = object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            if (continuation.isActive) continuation.resume(location)
                        }

                        // Must be implemented on API < 30, where these are not default methods
                        @Deprecated("Deprecated in Java")
                        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {
                        }

                        override fun onProviderEnabled(provider: String) {}
                        override fun onProviderDisabled(provider: String) {
                            if (continuation.isActive) continuation.resume(null)
                        }
                    }
                    continuation.invokeOnCancellation { locationManager.removeUpdates(listener) }
                    @Suppress("DEPRECATION")
                    locationManager.requestSingleUpdate(provider, listener, Looper.getMainLooper())
                }
            } catch (e: Exception) {
                e.printStackTrace()
                if (continuation.isActive) continuation.resume(null)
            }
        }
}
