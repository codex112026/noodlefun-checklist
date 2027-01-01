package com.lotus.homedrop

import java.io.*
import java.time.Instant
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class R5Test {
    private val id = "a".repeat(32)

    private fun rejected(block: () -> Unit) = assertTrue(runCatching(block).isFailure)

    @Test
    fun genericGrantAndCategoryAreBoundToApplicationIdentity() {
        val j = JSONObject("""{"checklist":false,"backup":false,"applications":[{"id":"future","name":"Future App"}],"jobs":[{"Role":"app:future","ID":"$id","Name":"file.txt","Size":3,"SHA256":"${fingerprint("abc")}","Target":"target","Task":"doc-1","Attempt":1,"Created":"2026-12-30T12:00:00Z","State":"waiting","Category":"ls"}]}""")
        val feed = Feed.parse(j,"target")
        val app = feed.appSpaces.single()
        assertEquals("Future App",app.title)
        assertTrue(feed.permits(app.forCategory("ls")))
        assertFalse(feed.permits(Space.app("unbound","Other")))
        assertEquals("ls",feed.jobs.single().category)
        assertEquals(app,Space.valueOf(app.name))
        assertEquals(app.forCategory("ls"),Space.valueOf(app.forCategory("ls").name))
        rejected { Feed.parse(j,"other-device") }
        rejected { app.forCategory("../escape") }
    }

    @Test
    fun noNestedDirectories() {
        assertTrue(overlaps("primary:", "primary:Folder"))
        assertTrue(overlaps("id/a", "id/A/B"))
        assertTrue(overlaps("id/a/b", "id/a"))
        assertFalse(overlaps("id/a", "id/ab"))
    }

    @Test
    fun noTraversal() {
        listOf("", ".", "..", "a/b", "a\\b", "%2f", "test\u0000", "file:1", "demo.").forEach {
            rejected { segment(it) }
        }
        assertEquals("供货方 02", segment("供货方 02"))
    }

    @Test
    fun integrityBeforeCommit() {
        val j = Inbound(id, "ok", 3, fingerprint("abc"), "")
        val out = ByteArrayOutputStream()
        j.copyChecked("abc".byteInputStream(), out)
        assertEquals("abc", out.toString())
        listOf("ab", "abcd", "bad").forEach { rejected { j.copyChecked(it.byteInputStream()) } }
        rejected { checkEnvelope("not encrypted".byteInputStream()) }
    }

    private fun backup(n: Int): Receipt {
        val key = n.toString().padStart(8, '0') + "0".repeat(24)
        val j =
            Inbound(
                key,
                "HomeDrop-20261228-122300-${key.take(8)}.enc",
                1000,
                fingerprint("test"),
                "backup",
                Space.BACKUP,
                created = Instant.ofEpochSecond(n.toLong()).toString(),
            )
        return Receipt(j, "tree", LocalDoc(key, j.name, false), "", "done")
    }

    @Test
    fun rotateOnlyAcknowledgedOwnedCiphertexts() {
        val new = backup(20)
        val rows =
            listOf(
                backup(1),
                backup(2),
                new,
                backup(3).copy(tree = "other"),
                backup(4).copy(phase = "saved"),
            )
        assertEquals(listOf(backup(1)), rotationCandidates(rows, new, 2))
        assertTrue(rotationCandidates(rows, new.copy(phase = "saved"), 1).isEmpty())
        assertTrue(rotationCandidates(rows, new, 0).isEmpty())
        assertTrue(rotationCandidates(rows, backup(1), 1).isEmpty())
    }

    @Test
    fun restartRetainsAttemptAndReceipt() {
        val r = backup(7).copy(phase = "saved", proof = "e".repeat(48))
        assertEquals(r, Receipt.parse(r.json()))
        assertNotEquals(r.job.key, r.job.copy(attempt = 2).key)
    }

    @Test
    fun roleAndTargetCheckedBeforeDownload() {
        val j =
            JSONObject(
                """{"checklist":true,"backup":false,"jobs":[{"Role":"checklist","ID":"$id","Name":"bill.pdf",
            "Task":"bill","Target":"target","Created":"2026-12-28T01:03:00Z","Folder":"2026/12","State":"retry","Size":3,"SHA256":"${fingerprint("abc")}","Attempt":1}]}"""
            )
        assertEquals(listOf("2026", "12"), Feed.parse(j, "target").jobs.single().dirs)
        rejected { Feed.parse(j, "elsewhere") }
        rejected { Feed.parse(j.put("checklist", false), "target") }
        rejected { R5.feed("http://localhost", "unused", "target") }
        rejected { R5.request("http://192.168.100.1:8789", "/api/v1/devices/me", "unused") }
        rejected { R5.request("http://192.168.100.1:8789", "/api/v1/devices/register", null, "POST", "{}") }
    }

    @Test
    fun recoveryNeverChangesId() {
        val row = JSONObject().put("deviceId", "aaa")
        assertEquals("aaa", R5.identity(row, "aaa"))
        rejected { R5.identity(row, "bbb") }
    }

    @Test
    fun upgradeIsBoundToCurrentSignerAndCode() {
        val app = "com.lotus.homedrop"
        val meta = UpdateInfo("0.5.0", 25, 1, "a".repeat(64), "")
        fun test(
            code: Long = 25,
            cert: String = "original",
            pkg: String = app,
            installed: Long = 24,
        ) = verifyUpgrade(app, installed, "original", pkg, code, "0.5.0", cert, meta)
        test()
        rejected { test(26) }
        rejected { test(cert = "different") }
        rejected { test(pkg = "other") }
        rejected { test(installed = 25) }
    }

    @Test
    fun partialFailureRetry() = runBlocking {
        val a = RegisteredDevice("a", "A", "android", false, false, null, false)
        val b = a.copy(deviceId = "b")
        val result =
            linkBatch(listOf(a, a, b, a.copy(isSelf = true)), true) {
                if (it == b) throw ApiFailure(404)
            }
        assertEquals(2, result.size)
        val retry = result.filter { it.failure != null }.map { it.device }
        assertEquals(listOf(b), retry)
        assertNull(linkBatch(retry, true) {}.single().failure)
    }

    /** Test fixture created in a disposable private directory by the loopback harness. */
    @Test
    fun realR5TLS() {
        val dir = System.getenv("R5_FIXTURE")
        assumeTrue(dir != null)
        val fixture = JSONObject(File(dir, "live.json").readText())
        val base = fixture.getString("root")
        require(base.startsWith("https://127.0.0.1:"))
        val target = fixture.getString("id")
        val t = fixture.getString("token")
        fun json(path: String, auth: String? = null, method: String = "GET", data: String? = null) =
            JSONObject(R5.call(base, "/api/v1/" + path, auth, method, data))
        assertEquals("0.6.0-alpha.8", json("health").getString("version"))
        assertEquals(
            401,
            (runCatching { json("devices/me", fixture.getString("old")) }.exceptionOrNull()
                    as ApiFailure)
                .code,
        )
        assertEquals(
            fixture.getString("stable"),
            R5.identity(json("devices/me", fixture.getString("new")), fixture.getString("stable")),
        )
        fun register() =
            json("devices/register", null, "POST", """{"name":"Kotlin","platform":"android"}""")
        val auth = register().getString("token")
        assertEquals(409, (runCatching { register() }.exceptionOrNull() as ApiFailure).code)
        json("devices/me", auth, "PATCH", """{"name":"Kotlin2"}""")
        assertEquals("Kotlin2", json("devices/me", auth).getString("name"))
        val path = "devices/$target/link"
        assertTrue(json(path, auth, "POST").getBoolean("linked"))
        val input = "abc123"
        val u =
            json(
                    "uploads",
                    auth,
                    "POST",
                    """{"target":"device","deviceId":"$target","size":6,"name":"test.bin"}""",
                )
                .getString("id")
        val client = OkHttpClient()
        for (i in listOf(0, 3)) {
            val request =
                R5.request(base, "/api/v1/uploads/$u?offset=$i", auth)
                    .newBuilder()
                    .put(input.substring(i, i + 3).toRequestBody())
                    .build()
            client.newCall(request).execute().use { assertTrue(it.isSuccessful) }
            assertEquals(i + 3, json("uploads/$u", auth).getInt("received"))
        }
        repeat(2) {
            assertEquals(
                u,
                json(
                        "uploads/$u/finish",
                        auth,
                        "POST",
                        JSONObject().put("sha256", fingerprint(input)).toString(),
                    )
                    .getString("id"),
            )
        }
        assertFalse(json(path, auth, "DELETE").getBoolean("linked"))
        val normal = Inbound(u, "test.bin", 6, fingerprint(input), "Kotlin2")
        R5.download(base, "/api/v1/transfers/$u/download", t, false) {
            normal.copyChecked(it.body!!.byteStream())
        }
        repeat(2) { R5.receipt(base, t, normal, "", true) }
        val feed = R5.feed(base, t, target)
        assertTrue(feed.backup && feed.check && feed.keep == 3)
        assertEquals(setOf(Space.CHECK, Space.BACKUP), feed.jobs.map { it.space }.toSet())
        for (job in feed.jobs) {
            val url = "/api/v1/delivery/${job.id}/file"
            rejected { R5.download(base, url, t, false) {} }
            rejected { R5.download(base, url, auth, true) {} }
            var proof = ""
            R5.download(base, url, t, true) {
                proof = it.header("X-Receipt")!!
                assertEquals(job.hash, it.header("X-Content-SHA256"))
                val bytes = it.body!!.bytes()
                job.copyChecked(bytes.inputStream())
                if (job.space == Space.BACKUP) checkEnvelope(bytes.inputStream())
            }
            R5.receipt(base, t, job, proof, false)
            R5.download(base, url, t, true) { assertEquals(proof, it.header("X-Receipt")) }
            repeat(2) { R5.receipt(base, t, job, proof, true) }
        }
        assertTrue(R5.feed(base, t, target).jobs.isEmpty())
    }
}
