package com.voxyn.execution.capabilities

import android.content.Context
import android.content.Intent
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.voxyn.core.ActionStep
import com.voxyn.core.PhaseResult
import com.voxyn.core.VerificationOutcome
import com.voxyn.execution.Capability
import com.voxyn.execution.CapabilityRisk
import com.voxyn.utils.VoxynLogger
import com.voxyn.web.DistanceProvider
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

class NavigationCapability(
    private val context: Context,
    private val distanceProvider: DistanceProvider? = null
) : Capability {

    override val id: String = "navigation"

    override val supportedActions: Set<String> = setOf(
        "NAVIGATE",
        "GOOGLE_SEARCH",
        "MAPS_DISTANCE",
        "PLAN_MULTI_STOP",
        "BOOK_MOVIE"
    )

    override val riskLevel: CapabilityRisk = CapabilityRisk.LOW

    override val requiredPermissions: Set<String> = emptySet()

    override val requiresNetwork: Boolean = true

    override suspend fun execute(step: ActionStep): PhaseResult<String> {
        return when (step.actionType) {
            "GOOGLE_SEARCH" -> openGoogleSearch(step.params["query"].orEmpty())
            "MAPS_DISTANCE" -> openMapsDistance(
                destination = step.params["destination"].orEmpty(),
                origin = step.params["origin"]?.takeIf { it.isNotBlank() }
            )
            "PLAN_MULTI_STOP" -> openMultiStopMaps(step.params["places"].orEmpty())
            "BOOK_MOVIE" -> openMovieBooking(step.params["movie"].orEmpty())
            else -> navigateTo(step.params["destination"] ?: step.params["destinations"] ?: "")
        }
    }

    private fun openGoogleSearch(query: String): PhaseResult<String> {
        val clean = query.trim()
        if (clean.isEmpty()) return PhaseResult.Failure("Search query is missing")
        return try {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=${Uri.encode(clean)}")).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            if (!canStart(intent)) return PhaseResult.Failure("No browser app installed to handle search")
            context.startActivity(intent)
            PhaseResult.Success("Searching Google for $clean")
        } catch (e: Exception) {
            VoxynLogger.e("Google search failed: ${e.message}", e, "CAPABILITY")
            PhaseResult.Failure(e.message ?: "Could not open Google search")
        }
    }

    private suspend fun openMapsDistance(destination: String, origin: String? = null): PhaseResult<String> {
        val clean = destination.trim()
        if (clean.isEmpty()) return PhaseResult.Failure("Destination is missing")
        val locationEnabled = isLocationEnabled()
        val computed = if (!origin.isNullOrBlank() && distanceProvider != null) {
            withTimeoutOrNull(2_500L) {
                runCatching { distanceProvider.distance(origin, clean) }.getOrNull()
            }
        } else null
        return try {
            if (!locationEnabled) {
                runCatching {
                    context.startActivity(Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            val uriBuilder = Uri.parse("https://www.google.com/maps/dir/?api=1").buildUpon()
                .appendQueryParameter("destination", clean)
            if (!origin.isNullOrBlank()) {
                uriBuilder.appendQueryParameter("origin", origin)
            }
            val intent = Intent(Intent.ACTION_VIEW, uriBuilder.build()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            if (!canStart(intent)) return PhaseResult.Failure("No Maps or browser app installed")
            context.startActivity(intent)
            when {
                computed != null -> PhaseResult.Success("${computed.text} Opened Maps route.")
                locationEnabled -> PhaseResult.Success("Checking distance to $clean in Maps")
                else -> PhaseResult.Success("Opened Location settings and Maps for distance to $clean")
            }
        } catch (e: Exception) {
            VoxynLogger.e("Maps distance failed: ${e.message}", e, "CAPABILITY")
            PhaseResult.Failure(e.message ?: "Could not open Maps")
        }
    }

    private suspend fun openMultiStopMaps(placesRaw: String): PhaseResult<String> {
        val stops = placesRaw.split(Regex("\\s*(?:,|\\band\\b|\\bthen\\b)\\s*", RegexOption.IGNORE_CASE))
            .map { it.trim() }
            .filter { it.isNotEmpty() }
        if (stops.size < 2) {
            return openMapsDistance(placesRaw)
        }
        var totalKm = 0.0
        var totalSec = 0L
        var countedLegs = 0
        if (distanceProvider != null) {
            val legCount = minOf(stops.size - 1, 5)
            for (i in 0 until legCount) {
                val res = withTimeoutOrNull(2_000L) {
                    runCatching { distanceProvider.distance(stops[i], stops[i + 1]) }.getOrNull()
                }
                if (res != null) {
                    totalKm += res.km
                    res.seconds?.let { totalSec += it }
                    countedLegs++
                }
            }
        }
        return try {
            val destination = stops.last()
            val waypoints = stops.dropLast(1).joinToString("|") { Uri.encode(it) }
            val uri = Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${Uri.encode(destination)}&waypoints=$waypoints")
            val intent = Intent(Intent.ACTION_VIEW, uri).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            if (!canStart(intent)) return PhaseResult.Failure("No Maps or browser app installed")
            context.startActivity(intent)
            val estimateSuffix = if (countedLegs > 0) {
                val mins = (totalSec / 60.0).roundToInt()
                val timePart = if (mins > 0) ", about $mins min" else ""
                " Estimated ${totalKm.roundToInt()} km across $countedLegs leg(s)$timePart."
            } else ""
            PhaseResult.Success("Opened Maps route for ${stops.size} places: ${stops.joinToString(" -> ")}.$estimateSuffix Check live hours in Maps.")
        } catch (e: Exception) {
            VoxynLogger.e("Multi-stop Maps failed: ${e.message}", e, "CAPABILITY")
            PhaseResult.Failure(e.message ?: "Could not open multi-stop Maps route")
        }
    }

    private fun canStart(intent: Intent): Boolean = runCatching {
        val pm = context.packageManager ?: return@runCatching true
        intent.resolveActivity(pm) != null
    }.getOrDefault(false)

    private fun openMovieBooking(movie: String): PhaseResult<String> {
        val clean = movie.trim()
        return try {
            val bmsIntent = context.packageManager.getLaunchIntentForPackage("com.bt.bms")?.apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            if (bmsIntent != null) {
                context.startActivity(bmsIntent)
                PhaseResult.Success(
                    if (clean.isEmpty()) "Opened BookMyShow. Tell me which movie, theater, or button to tap up to payment."
                    else "Opened BookMyShow for $clean. Tell me which showtime, seat, or button to tap up to payment."
                )
            } else {
                val query = if (clean.isEmpty()) "book movie tickets" else "book $clean movie tickets"
                val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=${Uri.encode(query)}")).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(webIntent)
                PhaseResult.Success("Opened movie ticket search for ${clean.ifEmpty { "movies" }}")
            }
        } catch (e: Exception) {
            VoxynLogger.e("Movie booking launch failed: ${e.message}", e, "CAPABILITY")
            PhaseResult.Failure(e.message ?: "Could not open movie booking")
        }
    }

    private fun isLocationEnabled(): Boolean {
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            lm.isLocationEnabled
        } else {
            @Suppress("DEPRECATION")
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) || lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
    }

    private fun navigateTo(destination: String): PhaseResult<String> {
        VoxynLogger.i("NavigationCapability navigating to: '$destination'", "CAPABILITY")

        if (destination.isBlank()) {
            return PhaseResult.Failure("Destination is missing")
        }

        return try {
            val navUri = Uri.parse("google.navigation:q=${Uri.encode(destination)}")
            val mapIntent = Intent(Intent.ACTION_VIEW, navUri).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }

            if (mapIntent.resolveActivity(context.packageManager) != null) {
                context.startActivity(mapIntent)
                PhaseResult.Success("Navigating to $destination")
            } else {
                val geoUri = Uri.parse("geo:0,0?q=${Uri.encode(destination)}")
                val fallbackIntent = Intent(Intent.ACTION_VIEW, geoUri).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                if (fallbackIntent.resolveActivity(context.packageManager) != null) {
                    context.startActivity(fallbackIntent)
                    PhaseResult.Success("Opening maps to $destination")
                } else {
                    PhaseResult.Failure("No maps app installed to handle navigation")
                }
            }
        } catch (e: Exception) {
            VoxynLogger.e("Navigation capability failed: ${e.message}", e, "CAPABILITY")
            PhaseResult.Failure(e.message ?: "Navigation failed", canFallback = true)
        }
    }

    override suspend fun verify(step: ActionStep, executionResult: String): VerificationOutcome {
        return VerificationOutcome.Unverified
    }
}
