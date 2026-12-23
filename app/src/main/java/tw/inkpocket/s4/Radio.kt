package tw.inkpocket.s4

import androidx.datastore.preferences.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

const val RADIO = "網路電台"
private const val RADIO_PREFIX = "radio:"
fun String?.isStationId() = this != null && startsWith(RADIO_PREFIX) && '/' !in this

data class Station(val id: String, val name: String, val url: String) {
    val mediaId get() = RADIO_PREFIX + id
}

val presetStations = listOf(
    Station("bcc", "中廣音樂網", "https://stream.rcs.revma.com/ks4vsmg3qtzuv"),
    Station("icrt", "ICRT FM100", "https://stream.rcs.revma.com/x27mfpztxp3vv"),
    Station("hao", "96.3 好FM", "https://playerservices.streamtheworld.com/api/livestream-redirect/HAO_963AAC.aac"),
    Station("ufm", "UFM100.3", "https://playerservices.streamtheworld.com/api/livestream-redirect/UFM_1003AAC.aac"),
    Station("90s", "西洋 90s", "https://stream.antenne.de/90er-hits/stream/mp3"),
    Station("00s", "西洋 2000s", "https://stream.antenne.de/2000er-hits/stream/mp3")
)

val radioStars = stringSetPreferencesKey("radio.favorites")
private val stationList = stringPreferencesKey("radio.custom")

fun Preferences.stations(): List<Station> {
    val raw = this[stationList] ?: return presetStations
    val entries = runCatching { JSONArray(raw) }.getOrNull() ?: return presetStations
    return presetStations + (0 until entries.length()).mapNotNull { i ->
        val item = entries.optJSONObject(i) ?: return@mapNotNull null
        val id = item.optString("id")
        val name = item.optString("name")
        val url = https(item.optString("url")) ?: return@mapNotNull null
        if (id.isBlank() || '/' in id || name.isBlank()) null else Station(id, name, url)
    }
}

private fun MutablePreferences.storeStations(all: List<Station>) {
    val custom = all.filterNot { station -> presetStations.any { it.id == station.id } }
    this[stationList] = JSONArray().apply {
        for (station in custom) put(JSONObject().put("id", station.id)
            .put("name", station.name).put("url", station.url))
    }.toString()
}

fun MutablePreferences.saveStation(name: String, address: String, id: String? = null): Station {
    val title = name.trim()
    require(title.length in 1..40 && title.none { it.isISOControl() }) { "請輸入 1 至 40 字的電台名稱" }
    val url = https(address.trim())
    require(url != null && url.length <= 2048 && address.none { it.isISOControl() }) { "請輸入 HTTPS 音訊直連網址" }
    val all = stations()
    require(id == null || all.drop(presetStations.size).any { it.id == id }) { "此電台無法修改" }
    require(all.none { it.id != id && it.url == url }) { "已加入這個電台網址" }
    val station = Station(id ?: UUID.randomUUID().toString(), title, url)
    storeStations(if (id == null) all + station else all.map { if (it.id == id) station else it })
    return station
}

fun MutablePreferences.removeStation(id: String) {
    require(presetStations.none { it.id == id })
    storeStations(stations().filterNot { it.id == id })
    this[radioStars] = this[radioStars].orEmpty() - id
}

fun MutablePreferences.toggleStation(id: String) {
    val stars = this[radioStars].orEmpty()
    this[radioStars] = if (id in stars) stars - id else stars + id
}

// A short reconnect followed by another failure must not reset the retry budget.
class ReconnectBudget {
    private var attempt = 0
    private var startedAt: Long? = null
    fun playing(now: Long) { startedAt = now }
    fun reset() { startedAt = null; attempt = 0 }
    fun nextDelay(now: Long): Long? {
        if (startedAt?.let { now - it >= 30000L } == true) reset()
        startedAt = null
        return when (attempt++) {
            0 -> 2000L
            1 -> 5000L
            2 -> 10000L
            else -> null
        }
    }
}
