package cl.mont.thinlic.app.data

import android.content.Context
import cl.mont.thinlic.transport.ServerProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The saved servers, and the one place that writes them.
 *
 * Profiles go to a JSON file in app-private storage; they hold no secrets.
 * Passwords go to [SecretStore], keyed by profile id.
 */
class ProfileStore(context: Context, private val secrets: SecretStore) {
    private val file = File(context.filesDir, "profiles.json")
    private val _profiles = MutableStateFlow(load())
    val profiles: StateFlow<List<ServerProfile>> = _profiles.asStateFlow()

    fun profile(id: String): ServerProfile? = _profiles.value.firstOrNull { it.id == id }

    /** Adds a profile, or replaces the one with the same id. */
    fun save(profile: ServerProfile) {
        val list = _profiles.value.toMutableList()
        val index = list.indexOfFirst { it.id == profile.id }
        if (index >= 0) list[index] = profile else list += profile
        persist(list)
    }

    /**
     * Deletes a profile and its password: an orphaned secret would stay on the
     * device with nothing able to reach or clear it.
     */
    fun delete(profile: ServerProfile) {
        secrets.remove(profile.id)
        persist(_profiles.value.filterNot { it.id == profile.id })
    }

    fun password(profile: ServerProfile): String? = secrets.password(profile.id)
    fun setPassword(profile: ServerProfile, password: String) = secrets.setPassword(profile.id, password)

    private fun persist(list: List<ServerProfile>) {
        _profiles.value = list
        val array = JSONArray()
        list.forEach { p ->
            array.put(
                JSONObject()
                    .put("id", p.id).put("name", p.name).put("host", p.host).put("port", p.port)
                    .put("username", p.username).put("hostKey", p.hostKey).put("jpegQuality", p.jpegQuality),
            )
        }
        // Write then rename, so a crash mid-write cannot lose every server.
        val tmp = File(file.parentFile, "profiles.json.tmp")
        tmp.writeText(array.toString())
        tmp.renameTo(file)
    }

    private fun load(): List<ServerProfile> {
        if (!file.exists()) return emptyList()
        val array = runCatching { JSONArray(file.readText()) }.getOrNull() ?: return emptyList()
        return (0 until array.length()).map { i ->
            val o = array.getJSONObject(i)
            ServerProfile(
                id = o.getString("id"),
                name = o.optString("name"),
                host = o.optString("host"),
                port = o.optInt("port", ServerProfile.DEFAULT_PORT),
                username = o.optString("username"),
                hostKey = o.optString("hostKey"),
                jpegQuality = o.optInt("jpegQuality", ServerProfile.DEFAULT_JPEG_QUALITY),
            )
        }
    }
}
