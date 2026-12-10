package ai.fonado.android.data

import ai.fonado.android.model.Favorite
import ai.fonado.android.model.FavoriteGroup
import org.json.JSONArray
import org.json.JSONObject
import java.text.Normalizer
import java.util.Locale
import java.util.UUID

internal const val GENERAL_GROUP = "ungrouped"
internal data class FavoriteLibrary(val groups: List<FavoriteGroup>, val contacts: List<Favorite>) {
    fun checked(): FavoriteLibrary {
        require(groups.size in 1..50 && groups.count { it.id == GENERAL_GROUP } == 1 && contacts.size <= 500) { INVALID }
        require(groups.map { it.id }.distinct().size == groups.size && contacts.map { it.id }.distinct().size == contacts.size) { INVALID }
        require(groups.map { it.name.lowercase(Locale.ROOT) }.distinct().size == groups.size) { "Eine Gruppe mit diesem Namen gibt es bereits." }
        groups.forEach {
            require(it.id == GENERAL_GROUP || runCatching { UUID.fromString(it.id).toString() == it.id }.getOrDefault(false)) { INVALID }
            require(safe(it.name, 80) && cleanName(it.name) == it.name) { INVALID }
        }
        val ids = groups.map { it.id }.toSet()
        contacts.forEach {
            require(it.groupId in ids && safe(it.id, 256) && safe(it.name, 256) && safe(it.number, 128) && safe(it.role, 128, true)) { INVALID }
        }
        require(toJson().toString().toByteArray(Charsets.UTF_8).size <= 60_000) { INVALID }
        return this
    }
    fun toJson(): JSONObject = JSONObject().put("groups", JSONArray(groups.map { group ->
        JSONObject().put("id", group.id).put("name", group.name).put("contacts", JSONArray(contacts.filter { it.groupId == group.id }.map {
            JSONObject().put("id", it.id).put("name", it.name).put("number", it.number).put("role", it.role)
        }))
    }))
    /** Same three-way merge policy as iOS: pending fields win, deletions win over stale copies. */
    fun merging(remote: FavoriteLibrary, base: FavoriteLibrary?, deletedContacts: Set<String>, deletedGroups: Set<String>): FavoriteLibrary {
        checked(); remote.checked()
        val ancestor = (base ?: empty).checked()
        val b = ancestor.groups.associateBy { it.id }; val l = groups.associateBy { it.id }; val r = remote.groups.associateBy { it.id }
        val removedGroups = (b.keys.filter { it != GENERAL_GROUP && (l[it] == null || r[it] == null) } + deletedGroups).toSet() - GENERAL_GROUP
        val groupIds = (l.keys + r.keys) - removedGroups
        val order = mergedOrder(ancestor.groups.map { it.id }, groups.map { it.id }, remote.groups.map { it.id }, groupIds)
        val aliases = mutableMapOf<String, String>(); val names = mutableMapOf<String, String>(); val mergedGroups = mutableListOf<FavoriteGroup>()
        order.forEach { id ->
            val local = l[id]
            val name = if (local != null) { if (b[id]?.name != local.name) local.name else r[id]?.name ?: local.name } else r.getValue(id).name
            val equal = names[name.lowercase(Locale.ROOT)]
            if (equal != null) aliases[id] = equal else {
                names[name.lowercase(Locale.ROOT)] = id; aliases[id] = id; mergedGroups += FavoriteGroup(id, name)
            }
        }
        val bc = ancestor.contacts.associateBy { it.id }; val lc = contacts.associateBy { it.id }; val rc = remote.contacts.associateBy { it.id }
        val removedContacts = (bc.keys.filter { lc[it] == null || rc[it] == null } + deletedContacts).toSet()
        val contactIds = (lc.keys + rc.keys) - removedContacts
        val merged = contactIds.associateWith { id ->
            val local = lc[id]; val other = rc[id]; val old = bc[id]; val chosen = local ?: requireNotNull(other)
            fun field(value: String, remoteValue: String?, baseValue: String?): String = if (value != baseValue) value else remoteValue ?: value
            val parent = if (local != null) { if (old?.groupId != local.groupId) local.groupId else other?.groupId ?: local.groupId } else requireNotNull(other).groupId
            chosen.copy(name = field(chosen.name, other?.name, old?.name), number = field(chosen.number, other?.number, old?.number),
                role = field(chosen.role, other?.role, old?.role), groupId = aliases[parent] ?: GENERAL_GROUP)
        }
        val mergedContacts = mergedGroups.flatMap { group ->
            val members = contactIds.filter { merged.getValue(it).groupId == group.id }.toSet()
            mergedOrder(ancestor.contacts.map { it.id }, contacts.map { it.id }, remote.contacts.map { it.id }, members).map { merged.getValue(it) }
        }
        return FavoriteLibrary(mergedGroups, mergedContacts).checked()
    }
    companion object {
        val empty = FavoriteLibrary(listOf(FavoriteGroup(GENERAL_GROUP, "Allgemein")), emptyList())
        private const val INVALID = "Ungültige Favoriten. Maximal 50 Gruppen und 500 Favoriten sind erlaubt."
        fun cleanName(name: String): String = Normalizer.normalize(name.trim(), Normalizer.Form.NFC)
        fun fromJson(value: JSONObject): FavoriteLibrary {
            val groups = mutableListOf<FavoriteGroup>(); val contacts = mutableListOf<Favorite>()
            val raw = value.getJSONArray("groups")
            for (i in 0 until raw.length()) {
                val group = raw.getJSONObject(i); val id = group.getString("id")
                groups += FavoriteGroup(id, group.getString("name"))
                val entries = group.getJSONArray("contacts")
                for (j in 0 until entries.length()) {
                    val c = entries.getJSONObject(j)
                    contacts += Favorite(c.getString("id"), c.getString("name"), c.getString("number"), c.getString("role"), id)
                }
            }
            return FavoriteLibrary(groups, contacts).checked()
        }
        private fun safe(value: String, maximum: Int, empty: Boolean = false): Boolean = value.length <= maximum && (empty || value.isNotBlank()) && value.none { Character.isISOControl(it) }
        private fun mergedOrder(base: List<String>, local: List<String>, remote: List<String>, surviving: Set<String>): List<String> {
            val common = base.toSet().intersect(local.toSet()).intersect(surviving)
            val reordered = local.filter { it in common } != base.filter { it in common }
            val primary = if (reordered) local else remote; val secondary = if (reordered) remote else local
            val result = primary.filter { it in surviving }.toMutableList()
            secondary.forEachIndexed { index, id ->
                if (id !in surviving || id in result) return@forEachIndexed
                val previous = secondary.take(index).lastOrNull { it in result }
                val next = secondary.drop(index + 1).firstOrNull { it in result }
                when { previous != null -> result.add(result.indexOf(previous) + 1, id); next != null -> result.add(result.indexOf(next), id); else -> result.add(id) }
            }
            return result
        }
    }
}

internal data class FavoriteCache(
    val owner: String, var library: FavoriteLibrary = FavoriteLibrary.empty, var revision: Long? = null,
    var base: FavoriteLibrary? = null, var dirty: Boolean = false, var attempt: FavoriteLibrary? = null,
    val deletedContacts: MutableSet<String> = mutableSetOf(), val deletedGroups: MutableSet<String> = mutableSetOf()
) {
    fun observe(snapshot: JSONObject) {
        require(snapshot.getInt("schema_version") == 1 && snapshot.getString("user_id") == owner) { "Die Favoriten gehören zu einem anderen Konto." }
        val version = snapshot.getLong("revision"); require(version >= (revision ?: 0)) { "Ungültige Favoritenrevision." }
        val remote = FavoriteLibrary.fromJson(snapshot.getJSONObject("library"))
        if (!dirty || library == remote) { library = remote; dirty = false }
        else if (base != remote && attempt != remote && !(revision == null && remote == FavoriteLibrary.empty)) {
            library = library.merging(remote, base, deletedContacts, deletedGroups); dirty = library != remote
        }
        revision = version; base = remote; attempt = null
        if (!dirty) { deletedContacts.clear(); deletedGroups.clear() }
    }
    fun acknowledged(snapshot: JSONObject, sent: FavoriteLibrary) {
        require(snapshot.getInt("schema_version") == 1 && snapshot.getString("user_id") == owner) { "Ungültige Favoritenbestätigung." }
        val remote = FavoriteLibrary.fromJson(snapshot.getJSONObject("library")); require(remote == sent)
        val version = snapshot.getLong("revision"); require(version >= (revision ?: 0))
        revision = version; base = remote; attempt = null; dirty = library != remote
        if (!dirty) { deletedContacts.clear(); deletedGroups.clear() }
    }
    fun toJson(): JSONObject = JSONObject().put("version", 1).put("owner", owner).put("library", library.toJson())
        .put("revision", revision ?: JSONObject.NULL).put("base", base?.toJson() ?: JSONObject.NULL).put("dirty", dirty)
        .put("attempt", attempt?.toJson() ?: JSONObject.NULL).put("deleted_contacts", JSONArray(deletedContacts.toList())).put("deleted_groups", JSONArray(deletedGroups.toList()))
    companion object {
        fun fromJson(value: JSONObject, owner: String): FavoriteCache {
            require(value.getInt("version") == 1 && value.getString("owner") == owner)
            val revision = if (value.isNull("revision")) null else value.getLong("revision")
            val base = value.optJSONObject("base")?.let { FavoriteLibrary.fromJson(it) }
            require((revision == null) == (base == null) && (revision == null || revision >= 0))
            fun ids(key: String): MutableSet<String> = (value.optJSONArray(key) ?: JSONArray()).let { a -> (0 until a.length()).map { a.getString(it) }.toMutableSet() }
            return FavoriteCache(owner, FavoriteLibrary.fromJson(value.getJSONObject("library")), revision, base, value.getBoolean("dirty"),
                value.optJSONObject("attempt")?.let { FavoriteLibrary.fromJson(it) }, ids("deleted_contacts"), ids("deleted_groups"))
        }
    }
}
