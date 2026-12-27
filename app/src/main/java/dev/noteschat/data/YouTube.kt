package dev.noteschat.data

import java.net.HttpURLConnection
import java.net.URI
import org.json.JSONException
import org.json.JSONObject

/** Reads from the user's YouTube account through Google's official API. It can't change anything. */
class YouTube(private val get: (url: String, token: String) -> Pair<Int, String> = ::request) {
    data class Playlist(val id: String, val title: String, val songs: Int, val privacy: String)

    /** What went wrong, for the user. Never holds the token. */
    class Problem(message: String) : Exception(message)

    /** The newest ones, and how many there are in all. */
    fun playlists(token: String): Pair<List<Playlist>, Int> {
        val (code, body) = try {
            get("$BASE/playlists?part=snippet,contentDetails,status&mine=true&maxResults=50", token)
        } catch (e: java.io.IOException) {
            throw Problem("YouTube could not be reached. Check the internet connection.")
        }
        val json = try { JSONObject(body) } catch (_: JSONException) { throw Problem("YouTube sent an answer that the app does not understand (code $code).") }
        if (code != 200) throw Problem(explain(code, json))
        val items = json.optJSONArray("items")
        // A list that comes without its name is left out.
        val found = (0 until (items?.length() ?: 0)).mapNotNull { items!!.optJSONObject(it) }.mapNotNull {
            val title = it.optJSONObject("snippet")?.optString("title").orEmpty().ifEmpty { return@mapNotNull null }
            Playlist(it.optString("id"), title, it.optJSONObject("contentDetails")?.optInt("itemCount") ?: 0, it.optJSONObject("status")?.optString("privacyStatus").orEmpty())
        }
        return found to maxOf(found.size, json.optJSONObject("pageInfo")?.optInt("totalResults") ?: 0)
    }

    private fun explain(code: Int, json: JSONObject): String {
        val error = json.optJSONObject("error")
        val reason = error?.optJSONArray("errors")?.optJSONObject(0)?.optString("reason").orEmpty()
        return when {
            reason == "accessNotConfigured" || error?.toString()?.contains("SERVICE_DISABLED") == true -> "The YouTube Data API v3 is not switched on in your Google Cloud project yet. After switching it on, wait a few minutes."
            reason == "quotaExceeded" -> "The daily limit of YouTube is used up. Try again tomorrow."
            reason == "youtubeSignupRequired" || reason == "channelNotFound" -> "This Google account has no YouTube channel, and YouTube needs one for playlists."
            code == 401 -> "The sign-in has expired. Connect again."
            else -> "YouTube refused this (code $code${if (reason.isEmpty()) "" else ", $reason"})."
        }
    }

    private companion object {
        const val BASE = "https://www.googleapis.com/youtube/v3"

        fun request(url: String, token: String): Pair<Int, String> {
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15_000
                connection.readTimeout = 20_000
                connection.setRequestProperty("Authorization", "Bearer $token")
                val code = connection.responseCode
                return code to (if (code < 400) connection.inputStream else connection.errorStream)?.use { it.readBytes().decodeToString() }.orEmpty()
            } finally {
                connection.disconnect()
            }
        }
    }
}
