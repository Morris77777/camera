package com.example.multicamera.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/**
 * 位置信息助手：获取经纬度及反查城市名，用于水印。
 */
class LocationHelper(private val context: Context) {

    private val fusedClient = LocationServices.getFusedLocationProviderClient(context)

    @SuppressLint("MissingPermission")
    suspend fun getLastLocation(timeoutMs: Long = 4000L): LocationInfo? {
        if (!hasLocationPermission()) return null

        // 1. 优先取 fused last location
        val last = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                fusedClient.lastLocation
                    .addOnSuccessListener { cont.resume(it) }
                    .addOnFailureListener { cont.resume(null) }
            }
        }
        if (last != null) return toLocationInfo(last)

        // 2. 备选：直接读系统 LocationManager
        val sys = readFromSystemManager()
        if (sys != null) return toLocationInfo(sys)

        // 3. 主动请求一次
        val fresh = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                fusedClient.getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, null)
                    .addOnSuccessListener { cont.resume(it) }
                    .addOnFailureListener { cont.resume(null) }
            }
        }
        return fresh?.let { toLocationInfo(it) }
    }

    @SuppressLint("MissingPermission")
    private fun readFromSystemManager(): Location? {
        if (!hasLocationPermission()) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            lm.getProviders(true)
        } else {
            @Suppress("DEPRECATION")
            lm.allProviders
        }
        for (p in providers) {
            try {
                lm.getLastKnownLocation(p)?.let { return it }
            } catch (_: SecurityException) {
            }
        }
        return null
    }

    private suspend fun toLocationInfo(loc: Location): LocationInfo {
        val address: String? = runCatching {
            val geo = Geocoder(context, Locale.getDefault())
            val list: List<android.location.Address> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { cont ->
                    val listener = object : Geocoder.GeocodeListener {
                        override fun onGeocode(addresses: MutableList<android.location.Address>) {
                            cont.resume(addresses.toList())
                        }

                        override fun onError(errorMessage: String?) {
                            cont.resume(emptyList())
                        }
                    }
                    geo.getFromLocation(loc.latitude, loc.longitude, 1, listener)
                }
            } else {
                @Suppress("DEPRECATION")
                geo.getFromLocation(loc.latitude, loc.longitude, 1).orEmpty()
            }
            list.firstOrNull()?.let { addr ->
                listOfNotNull(addr.locality, addr.subLocality, addr.thoroughfare)
                    .joinToString("")
            }
        }.getOrNull()

        return LocationInfo(
            latitude = loc.latitude,
            longitude = loc.longitude,
            address = address ?: String.format(Locale.getDefault(), "%.4f, %.4f", loc.latitude, loc.longitude)
        )
    }

    fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED
    }

    data class LocationInfo(
        val latitude: Double,
        val longitude: Double,
        val address: String
    )
}
