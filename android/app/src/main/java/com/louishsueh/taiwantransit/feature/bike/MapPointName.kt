package com.louishsueh.taiwantransit.feature.bike

import android.content.Context
import android.location.Address
import android.location.Geocoder
import android.os.Build
import com.louishsueh.taiwantransit.model.GeoPoint
import com.louishsueh.taiwantransit.ui.components.PlaceResult
import com.louishsueh.taiwantransit.ui.components.PlaceSearch
import com.louishsueh.taiwantransit.util.attempt
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** 長按地圖選的點：用系統的地址服務反查地名，沒有時改用 OpenStreetMap（查不到就用「地圖上的位置」） */
object MapPointName {
    const val placeholder = "地圖上的位置"

    /** 最多等這麼久（毫秒），查不到就用預設名稱，不讓使用者一直等 */
    private const val timeout = 2_000L

    suspend fun lookup(context: Context, point: GeoPoint): PlaceResult? = withTimeoutOrNull(timeout) {
        attempt { system(context, point) } ?: attempt { PlaceSearch.reverse(point) }
    }

    /** Android 內建的地址服務（大多由 Google Play 服務提供，不一定每支手機都有） */
    private suspend fun system(context: Context, point: GeoPoint): PlaceResult? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(context, Locale.TAIWAN)
        val found = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            suspendCancellableCoroutine { result ->
                geocoder.getFromLocation(point.lat, point.lon, 1, object : Geocoder.GeocodeListener {
                    override fun onGeocode(addresses: MutableList<Address>) {
                        if (result.isActive) result.resume(addresses.firstOrNull())
                    }

                    override fun onError(message: String?) {
                        if (result.isActive) result.resume(null)
                    }
                })
            }
        } else {
            @Suppress("DEPRECATION")
            withContext(Dispatchers.IO) { geocoder.getFromLocation(point.lat, point.lon, 1)?.firstOrNull() }
        } ?: return null
        val number = found.subThoroughfare?.takeIf { found.thoroughfare != null }?.let { if (it.endsWith("號")) it else "${it}號" }
        val street = listOfNotNull(found.thoroughfare, number).joinToString("")
        // 沒有地標時系統給的名稱只是門牌號碼（「4號」）：改用路名加門牌
        val name = found.featureName?.trim()?.takeIf { n -> n.any { it.isLetter() && it !in "號之樓" } && n != found.thoroughfare } ?: street
        val address = listOfNotNull(found.adminArea, found.locality?.takeIf { it != found.adminArea }, found.subLocality, street).filter { it.isNotEmpty() }.joinToString("")
        return if (name.isNotEmpty()) PlaceResult(name, address, point) else if (address.isNotEmpty()) PlaceResult(address, address, point) else null
    }
}
