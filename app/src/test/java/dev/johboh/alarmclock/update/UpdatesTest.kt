package dev.johboh.alarmclock.update

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import mockwebserver3.MockResponse
import mockwebserver3.junit4.MockWebServerRule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class UpdatesTest {
    @get:Rule val serverRule = MockWebServerRule()
    private val server get() = serverRule.server
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    @Volatile private var mayLook = true
    @Volatile private var wantsBeta = false
    @Volatile private var now = 1_800_000_000_000L
    private val installed = mutableListOf<Release>()
    private var event: InstallEvent = InstallEvent.Confirming

    private val installer = object : Installer {
        override suspend fun install(release: Release, onProgress: (Float) -> Unit, onEvent: (InstallEvent) -> Unit) {
            installed += release
            onEvent(event)
        }
    }

    @After fun stop() = scope.cancel()

    private fun updates(installer: Installer? = this.installer, version: String = "0.1.0") = Updates(
        InstalledApp("dev.johboh.alarmclock", 100, version),
        GitHubReleases(server.url("/latest.json").toString(), server.url("/beta.json").toString()),
        installer, scope, log = {}, mayLook = { mayLook }, wantsBeta = { wantsBeta }, now = { now },
    )

    private fun respond(versionCode: Long, packageName: String = "dev.johboh.alarmclock") = respond(
        200,
        """{"package": "$packageName", "version_code": $versionCode, "version_name": "v$versionCode", "size": 1, "sha256": "ab",
            "url": "https://example.com/a.apk", "published_at": "2026-12-24T17:00:00Z",
            "changes": [{"version_code": $versionCode, "note": "New"}, {"version_code": 100, "note": "Had it"}]}""",
    )

    private fun respond(code: Int, body: String) = server.enqueue(MockResponse.Builder().code(code).body(body).build())

    private fun Updates.after(start: Updates.() -> Unit): UpdateState = runBlocking {
        start()
        withTimeout(5_000) { awaitCheck() }
        state.value
    }

    @Test fun `a newer release is offered with what is new since this version`() {
        respond(200L)
        val state = updates().after { opened() }
        assertTrue(state.prompt)
        assertEquals("Version v200 is available", state.status)
        assertEquals(listOf("New"), state.available?.changes?.map { it.note })
    }

    @Test fun `the same version, an older one and another app are not offered`() {
        for ((code, name) in listOf(100L to "dev.johboh.alarmclock", 99L to "dev.johboh.alarmclock", 200L to "com.example")) {
            respond(code, name)
            val state = updates().after { opened() }
            assertNull(state.available)
            assertFalse(state.prompt)
            assertEquals("You have the latest version", state.status)
        }
    }

    @Test fun `asks at most once an hour, and offers what was put off after a day`() {
        val updates = updates()
        respond(200L)
        updates.after { opened() }
        updates.dismiss()
        assertFalse(updates.after { opened() }.prompt)
        assertEquals(1, server.requestCount)

        now += Updates.CHECK_EVERY_MS
        respond(200L)
        val putOff = updates.after { opened() }
        assertEquals(2, server.requestCount)
        assertFalse(putOff.prompt)
        assertEquals(200L, putOff.available?.versionCode)

        now += Updates.LATER_MS
        respond(200L)
        assertTrue(updates.after { opened() }.prompt)
    }

    @Test fun `a release after the one put off is offered`() {
        val updates = updates()
        respond(200L)
        updates.after { opened() }
        updates.dismiss()
        now += Updates.CHECK_EVERY_MS
        respond(300)
        assertTrue(updates.after { opened() }.prompt)
    }

    @Test fun `the button offers what was put off, at once`() {
        val updates = updates()
        respond(200L)
        updates.after { opened() }
        updates.dismiss()
        updates.showPrompt()
        assertTrue(updates.state.value.prompt)
    }

    @Test fun `turned off, only the button asks`() {
        val updates = updates()
        mayLook = false
        updates.after { opened() }
        assertEquals(0, server.requestCount)
        respond(200)
        assertTrue(updates.after { checkNow() }.prompt)
    }

    @Test fun `without an answer the next opening asks again`() {
        val updates = updates()
        respond(503, "")
        assertTrue(updates.after { opened() }.status!!.startsWith("Could not reach GitHub"))
        respond(200L)
        assertTrue(updates.after { opened() }.prompt)
    }

    @Test fun `no release and an unreadable one`() {
        val updates = updates()
        respond(404, "Not Found")
        assertEquals("There is no update on GitHub", updates.after { checkNow() }.status)
        respond(200, "<html>")
        assertEquals("Could not read GitHub's answer about updates", updates.after { checkNow() }.status)
    }

    @Test fun `betas are only looked for when they are wanted`() {
        respond(100)
        updates().after { checkNow() }
        assertEquals(1, server.requestCount)
        assertEquals("/latest.json", server.takeRequest().target)
    }

    @Test fun `with betas, the newest of both is offered`() {
        wantsBeta = true
        respond(200)
        respond(203)
        assertEquals(203L, updates().after { opened() }.available?.versionCode)
        respond(300)
        respond(203)
        assertEquals(300L, updates().after { opened() }.available?.versionCode)
    }

    @Test fun `with betas, one of the two is enough when it is newer`() {
        wantsBeta = true
        respond(404, "Not Found")
        respond(203)
        assertEquals(203L, updates().after { opened() }.available?.versionCode)
        respond(200)
        respond(200, "<html>")
        assertEquals(200L, updates().after { opened() }.available?.versionCode)
        respond(100)
        respond(503, "")
        assertTrue(updates().after { opened() }.status!!.startsWith("Could not reach GitHub"))
    }

    @Test fun `choosing Beta asks at once, and choosing Stable takes the offer back`() {
        val updates = updates()
        respond(100)
        updates.after { opened() }
        wantsBeta = true
        respond(100)
        respond(103)
        assertEquals(103L, updates.after { channelChanged() }.available?.versionCode)
        wantsBeta = false
        respond(100)
        val state = updates.after { channelChanged() }
        assertNull(state.available)
        assertFalse(state.prompt)
        assertEquals("You have the latest version", state.status)
    }

    @Test fun `on a beta, Stable says that it stays until the next release`() {
        val updates = updates(version = "0.1.0-dev.3")
        respond(99)
        assertEquals("You keep this beta until a newer stable version is released", updates.after { checkNow() }.status)
        respond(200)
        assertTrue(updates.after { checkNow() }.prompt)
    }

    @Test fun `Update hands the release to the installer and says what became of it`() = runBlocking {
        val updates = updates()
        respond(200L)
        updates.after { opened() }
        event = InstallEvent.Cancelled
        updates.install()
        val state = withTimeout(5_000) { updates.state.first { it.status == "The update was cancelled" } }
        assertNull(state.progress)
        assertEquals(listOf(200L), installed.map { it.versionCode })
    }

    @Test fun `a debug build asks nothing`() {
        val updates = updates(installer = null)
        updates.after { opened() }
        updates.after { checkNow() }
        assertEquals(0, server.requestCount)
        assertFalse(updates.supported)
    }
}
