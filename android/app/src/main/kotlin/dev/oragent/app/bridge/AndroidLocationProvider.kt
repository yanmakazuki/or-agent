package dev.oragent.app.bridge

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import uniffi.or_core.CoreException
import uniffi.or_core.DeviceLocation
import uniffi.or_core.LocationProvider
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

object LocationPermissionGate {
    private const val REQUEST_TIMEOUT_SECONDS = 20L

    @Volatile
    private var requester: ((Array<String>, (Map<String, Boolean>) -> Unit) -> Unit)? = null

    fun attach(handler: (Array<String>, (Map<String, Boolean>) -> Unit) -> Unit) {
        requester = handler
    }

    fun detach() {
        requester = null
    }

    private val requestLock = Any()

    fun ensureLocationPermission(context: Context, highAccuracy: Boolean): Boolean {
        val appContext = context.applicationContext
        val hasFine = hasPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION)
        val hasCoarse = hasPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (hasFine) return true
        if (!highAccuracy && hasCoarse) return true

        // Serialize permission requests so concurrent location tool calls cannot overwrite
        // MainActivity's single pendingPermissionCallback slot.
        synchronized(requestLock) {
            if (hasPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION)) return true
            if (!highAccuracy && hasPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION)) {
                return true
            }

            val handler = requester ?: return false
            val permissions = if (highAccuracy) {
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
            } else {
                arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION)
            }

            val latch = CountDownLatch(1)
            val callbackInvoked = AtomicBoolean(false)
            val grantResults = AtomicReference<Map<String, Boolean>>(emptyMap())
            val onResult: (Map<String, Boolean>) -> Unit = { result ->
                if (callbackInvoked.compareAndSet(false, true)) {
                    grantResults.set(result)
                    latch.countDown()
                }
            }

            val mainHandler = Handler(Looper.getMainLooper())
            mainHandler.post {
                try {
                    handler(permissions, onResult)
                } catch (_: Throwable) {
                    onResult(emptyMap())
                }
            }

            val completed = try {
                latch.await(REQUEST_TIMEOUT_SECONDS, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return false
            }
            if (!completed) return false

            val results = grantResults.get()
            if (results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
                results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
            ) {
                return true
            }
            return hasPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) ||
                hasPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION)
        }
    }

    private fun hasPermission(context: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
}

class AndroidLocationProvider(context: Context) : LocationProvider {
    private val appContext = context.applicationContext

    @SuppressLint("MissingPermission")
    override fun getCurrentLocation(highAccuracy: Boolean): DeviceLocation {
        if (!LocationPermissionGate.ensureLocationPermission(appContext, highAccuracy)) {
            throw CoreException.Location(
                "Location permission was not granted. Please allow location access when prompted."
            )
        }

        val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: throw CoreException.Location("Location services are unavailable on this device.")

        val candidates = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(LocationManager.FUSED_PROVIDER)
            }
            if (highAccuracy) {
                add(LocationManager.GPS_PROVIDER)
                add(LocationManager.NETWORK_PROVIDER)
            } else {
                add(LocationManager.NETWORK_PROVIDER)
                add(LocationManager.GPS_PROVIDER)
            }
        }
        val enabledProviders = candidates.filter { provider ->
            runCatching { locationManager.isProviderEnabled(provider) }.getOrDefault(false)
        }
        if (enabledProviders.isEmpty()) {
            throw CoreException.Location("Location services are turned off on this device.")
        }

        val location = findFreshLocation(locationManager, enabledProviders)
            ?: findLastKnownLocation(locationManager, enabledProviders)
            ?: throw CoreException.Location("Unable to obtain a location fix right now.")

        val address = resolveAddress(location.latitude, location.longitude)
        return DeviceLocation(
            latitude = location.latitude,
            longitude = location.longitude,
            accuracyMeters = if (location.hasAccuracy()) location.accuracy else null,
            address = address,
            capturedAtUnixMs = location.time.takeIf { it > 0L } ?: System.currentTimeMillis(),
        )
    }

    private fun findFreshLocation(
        locationManager: LocationManager,
        providers: List<String>,
    ): Location? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val deadlineNanos = System.nanoTime() + TimeUnit.SECONDS.toNanos(FRESH_FIX_TIMEOUT_SECONDS)
        for (provider in providers) {
            val remainingNanos = deadlineNanos - System.nanoTime()
            if (remainingNanos <= 0L) break
            val attemptNanos = minOf(
                remainingNanos,
                TimeUnit.SECONDS.toNanos(PER_PROVIDER_TIMEOUT_SECONDS),
            )
            requestFreshLocation(locationManager, provider, attemptNanos)?.let { return it }
        }
        return null
    }

    @SuppressLint("MissingPermission")
    private fun requestFreshLocation(
        locationManager: LocationManager,
        provider: String,
        timeoutNanos: Long,
    ): Location? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val signal = CancellationSignal()
        val latch = CountDownLatch(1)
        val result = AtomicReference<Location?>(null)
        try {
            locationManager.getCurrentLocation(
                provider,
                signal,
                appContext.mainExecutor,
            ) { location ->
                if (location != null) {
                    result.set(location)
                }
                latch.countDown()
            }
        } catch (_: Throwable) {
            return null
        }
        val completed = try {
            latch.await(timeoutNanos, TimeUnit.NANOSECONDS)
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            signal.cancel()
            return null
        }
        if (!completed) {
            signal.cancel()
            return null
        }
        return result.get()
    }

    @SuppressLint("MissingPermission")
    private fun findLastKnownLocation(
        locationManager: LocationManager,
        providers: List<String>,
    ): Location? =
        providers
            .mapNotNull { provider ->
                runCatching { locationManager.getLastKnownLocation(provider) }.getOrNull()
            }
            .maxByOrNull { it.time }

    private fun resolveAddress(latitude: Double, longitude: Double): String? {
        if (!Geocoder.isPresent()) return null
        return runCatching {
            val geocoder = Geocoder(appContext, Locale.getDefault())
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val latch = CountDownLatch(1)
                val result = AtomicReference<Address?>(null)
                geocoder.getFromLocation(latitude, longitude, 1) { addresses ->
                    result.set(addresses.firstOrNull())
                    latch.countDown()
                }
                val completed = try {
                    latch.await(GEOCODE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return@runCatching null
                }
                if (!completed) return@runCatching null
                formatAddress(result.get())
            } else {
                @Suppress("DEPRECATION")
                val addresses = geocoder.getFromLocation(latitude, longitude, 1)
                formatAddress(addresses?.firstOrNull())
            }
        }.getOrNull()
    }

    private fun formatAddress(address: Address?): String? {
        if (address == null) return null
        val line0 = address.getAddressLine(0)?.trim()
        if (!line0.isNullOrBlank()) return line0
        val parts = listOf(
            address.adminArea,
            address.locality,
            address.subLocality,
            address.thoroughfare,
        ).mapNotNull { it?.trim()?.takeIf(String::isNotEmpty) }
            .distinct()
        return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    companion object {
        private const val FRESH_FIX_TIMEOUT_SECONDS = 8L
        private const val PER_PROVIDER_TIMEOUT_SECONDS = 4L
        private const val GEOCODE_TIMEOUT_SECONDS = 3L
    }
}
