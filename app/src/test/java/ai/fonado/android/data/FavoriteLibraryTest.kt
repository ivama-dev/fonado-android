package ai.fonado.android.data

import ai.fonado.android.model.Favorite
import ai.fonado.android.model.FavoriteGroup
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class FavoriteLibraryTest {
    private val teamId = "d1e489a4-917f-45cf-8ba7-09c8248cb8a2"
    private val otherId = "81eba7bd-339c-4eca-ad23-e55e0ead85f8"
    private val person = Favorite("contact-1", "Alex Beispiel", "+431234567", "Büro", GENERAL_GROUP)
    private fun library(vararg contacts: Favorite) = FavoriteLibrary(FavoriteLibrary.empty.groups, contacts.toList())
    private fun snapshot(owner: String, version: Long, library: FavoriteLibrary): JSONObject = JSONObject()
        .put("schema_version", 1).put("user_id", owner).put("revision", version).put("library", library.toJson())

    @Test fun `concurrent field changes preserve both devices edits`() {
        val base = library(person)
        val local = library(person.copy(name = "Alex Neu"))
        val remote = library(person.copy(number = "+439876543"))
        val merged = local.merging(remote, base, emptySet(), emptySet())
        assertEquals("Alex Neu", merged.contacts.single().name)
        assertEquals("+439876543", merged.contacts.single().number)
    }
    @Test fun `remote deletion wins over unchanged local copy`() {
        val base = library(person)
        assertTrue(base.merging(FavoriteLibrary.empty, base, emptySet(), emptySet()).contacts.isEmpty())
    }
    @Test fun `offline tombstone survives lost upload response`() {
        val local = FavoriteLibrary.empty
        val remote = library(person)
        val merged = local.merging(remote, FavoriteLibrary.empty, setOf(person.id), emptySet())
        assertTrue(merged.contacts.isEmpty())
    }
    @Test fun `deleting group moves its contacts into general`() {
        val grouped = FavoriteLibrary(FavoriteLibrary.empty.groups + FavoriteGroup(teamId, "Team"), listOf(person.copy(groupId = teamId)))
        val local = library(person)
        val remote = grouped.copy(contacts = listOf(person.copy(groupId = teamId, number = "104")))
        val merged = local.merging(remote, grouped, emptySet(), setOf(teamId))
        assertEquals(GENERAL_GROUP, merged.contacts.single().groupId)
        assertEquals("104", merged.contacts.single().number)
        assertEquals(1, merged.groups.size)
    }
    @Test fun `equal independently created groups consolidate without losing contacts`() {
        val local = FavoriteLibrary(FavoriteLibrary.empty.groups + FavoriteGroup(teamId, "Team"), listOf(person.copy(groupId = teamId)))
        val remote = FavoriteLibrary(FavoriteLibrary.empty.groups + FavoriteGroup(otherId, "TEAM"), listOf(person.copy(id = "other", groupId = otherId)))
        val merged = local.merging(remote, FavoriteLibrary.empty, emptySet(), emptySet())
        assertEquals(2, merged.groups.size)
        assertEquals(2, merged.contacts.size)
        assertEquals(1, merged.contacts.map { it.groupId }.distinct().size)
    }
    @Test fun `acknowledgement preserves a change made during upload`() {
        val sent = library(person)
        val cache = FavoriteCache("owner", library(person.copy(name = "Neue Änderung")), 2, sent, true, sent)
        cache.acknowledged(snapshot("owner", 3, sent), sent)
        assertTrue(cache.dirty)
        assertEquals("Neue Änderung", cache.library.contacts.single().name)
        assertEquals(3L, cache.revision)
    }
    @Test fun `durable cache round trip preserves offline deletion and pending upload`() {
        val cache = FavoriteCache("owner", FavoriteLibrary.empty, 1, library(person), true, library(person), mutableSetOf(person.id), mutableSetOf(teamId))
        val loaded = FavoriteCache.fromJson(JSONObject(cache.toJson().toString()), "owner")
        assertEquals(cache, loaded)
    }
    @Test fun `different account response is rejected`() {
        val cache = FavoriteCache("owner-a")
        assertThrows(IllegalArgumentException::class.java) { cache.observe(snapshot("owner-b", 1, library(person))) }
        assertEquals(FavoriteLibrary.empty, cache.library)
    }
    @Test fun `stale cloud revision is rejected`() {
        val cache = FavoriteCache("owner", library(person), 3, library(person))
        assertThrows(IllegalArgumentException::class.java) { cache.observe(snapshot("owner", 2, FavoriteLibrary.empty)) }
    }
    @Test fun `general group is required and duplicates invalid`() {
        assertThrows(IllegalArgumentException::class.java) { FavoriteLibrary(emptyList(), emptyList()).checked() }
        assertThrows(IllegalArgumentException::class.java) { library(person, person).checked() }
        assertThrows(IllegalArgumentException::class.java) { FavoriteLibrary(FavoriteLibrary.empty.groups + FavoriteGroup(teamId, "allgemein"), emptyList()).checked() }
    }
}
