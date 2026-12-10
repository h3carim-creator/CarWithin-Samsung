
package com.cfmoto.carwithin

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import android.os.SystemClock
import org.json.JSONArray
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale

data class SearchPlace(
    val name: String,
    val displayName: String,
    val latitude: Double,
    val longitude: Double
)

object PlaceSearch {

    private const val BASE_URL =
        "https://nominatim.openstreetmap.org"

    private const val USER_AGENT =
        "CarWithin-Samsung/1.3.1 (https://github.com/h3carim-creator/CarWithin-Samsung)"

    private val requestMutex = Mutex()

    private var lastRequestTime = 0L

    private val cache =
        object : LinkedHashMap<String, List<SearchPlace>>(
            32, 0.75f, true
        ) {
            override fun removeEldestEntry(
                eldest: MutableMap.MutableEntry<String, List<SearchPlace>>?
            ): Boolean {
                return size > 100
            }
        }

    suspend fun search(
        query: String
    ): List<SearchPlace> = withContext(Dispatchers.IO) {

        val keyword = query.trim()

        if (keyword.length < 2) {
            return@withContext emptyList()
        }

        requestMutex.withLock {

            val cacheKey =
                keyword.lowercase(Locale.ROOT)

            cache[cacheKey]?.let {
                return@withLock it
            }

            val elapsed =
                SystemClock.elapsedRealtime() - lastRequestTime

            if (elapsed < 1100L) {
                delay(1100L - elapsed)
            }

            val encodedQuery =
                URLEncoder.encode(keyword, "UTF-8")

            val requestUrl =
                "$BASE_URL/search" +
                "?q=$encodedQuery" +
                "&format=jsonv2" +
                "&countrycodes=my" +
                "&addressdetails=1" +
                "&limit=8"

            val connection =
                URL(requestUrl).openConnection()
                    as HttpURLConnection

            try {

                connection.requestMethod = "GET"
                connection.connectTimeout = 15000
                connection.readTimeout = 15000

                connection.setRequestProperty(
                    "User-Agent",
                    USER_AGENT
                )

                connection.setRequestProperty(
                    "Accept",
                    "application/json"
                )

                connection.setRequestProperty(
                    "Accept-Language",
                    "en,ms,zh"
                )

                lastRequestTime =
                    SystemClock.elapsedRealtime()

                val responseCode =
                    connection.responseCode

                if (responseCode != 200) {
                    throw IllegalStateException(
                        "搜尋服務錯誤：HTTP $responseCode"
                    )
                }

                val response =
                    connection.inputStream
                        .bufferedReader(Charsets.UTF_8)
                        .use { it.readText() }

                val json = JSONArray(response)

                val results =
                    mutableListOf<SearchPlace>()

                for (i in 0 until json.length()) {

                    val item = json.getJSONObject(i)

                    val displayName =
                        item.optString("display_name")

                    val name =
                        item.optString("name")
                            .ifBlank {
                                displayName.substringBefore(",")
                            }

                    val latitude =
                        item.optString("lat")
                            .toDoubleOrNull()
                            ?: continue

                    val longitude =
                        item.optString("lon")
                            .toDoubleOrNull()
                            ?: continue

                    results.add(
                        SearchPlace(
                            name = name,
                            displayName = displayName,
                            latitude = latitude,
                            longitude = longitude
                        )
                    )
                }

                val finalResults = results.toList()

                cache[cacheKey] = finalResults

                finalResults

            } finally {

                connection.disconnect()
            }
        }
    }
}
