package com.barelyhuman.kamal.models

import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import okhttp3.HttpUrl.Companion.toHttpUrl

class ModelsTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun client(server: MockWebServer, token: String? = null) =
        HuggingFaceClient(token = { token }, base = server.url("/"))

    @Test fun `search asks for gguf repos sorted by downloads and parses them`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""[{"id":"unsloth/Qwen3-4B-GGUF","downloads":900,"likes":5,"pipeline_tag":"text-generation","tags":["gguf"],"extra":1}]"""))
            val found = client(server).search("qwen 4b")
            assertEquals(listOf("unsloth/Qwen3-4B-GGUF"), found.map { it.id })
            assertEquals(900, found.single().downloads)
            val req = server.takeRequest()
            assertEquals("/api/models", req.requestUrl!!.encodedPath)
            assertEquals("gguf", req.requestUrl!!.queryParameter("filter"))
            assertEquals("downloads", req.requestUrl!!.queryParameter("sort"))
            assertEquals("qwen 4b", req.requestUrl!!.queryParameter("search"))
        }
    }

    @Test fun `files lists only gguf files with sizes, hashes and quant labels, smallest first`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody("""[
              {"type":"file","path":"README.md","size":10},
              {"type":"file","path":"Qwen3-4B-Q8_0.gguf","size":134,"lfs":{"oid":"bb","size":4300000000}},
              {"type":"file","path":"Qwen3-4B-Q4_K_M.gguf","size":134,"lfs":{"oid":"aa","size":2500000000}},
              {"type":"directory","path":"sub"}
            ]"""))
            val files = client(server).ggufFiles("unsloth/Qwen3-4B-GGUF")
            assertEquals(listOf("Qwen3-4B-Q4_K_M.gguf", "Qwen3-4B-Q8_0.gguf"), files.map { it.path })
            assertEquals(listOf("Q4_K_M", "Q8_0"), files.map { it.quant })
            assertEquals("aa", files.first().sha256)
            assertEquals(2_500_000_000, files.first().sizeBytes)
        }
    }

    @Test fun `errors are explained and odd repository ids are refused`() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(403))
            val e = runCatching { client(server).ggufFiles("meta-llama/Llama-3.2-3B") }.exceptionOrNull() as HuggingFaceException
            assertEquals(403, e.status)
            assertTrue(e.message!!.contains("gated"))
            assertTrue(runCatching { client(server).ggufFiles("../etc/passwd") }.exceptionOrNull() is IllegalArgumentException)
        }
    }

    @Test fun `the token goes only to the hub host`() {
        MockWebServer().use { server ->
            val c = client(server, token = "hf_secret")
            val hub = c.authorized(server.url("/x")).build()
            assertEquals("Bearer hf_secret", hub.header("Authorization"))
            val other = c.authorized("https://example.com/file.gguf".toHttpUrl()).build()
            assertNull(other.header("Authorization"))
        }
    }

    @Test fun `download writes the file, checks the hash and removes the part file`() = runTest {
        val data = ByteArray(300_000) { (it % 251).toByte() }
        val target = tmp.newFile("m.gguf").also { it.delete() }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(Buffer().write(data)))
            val sha = sha(data)
            val progress = Downloader(client(server)).download(server.url("/f"), target, data.size.toLong(), sha).toList()
            assertEquals(data.size.toLong(), target.length())
            assertFalse(java.io.File(target.path + ".part").exists())
            assertEquals(1f, progress.last().fraction, 0f)
        }
    }

    @Test fun `a partial file is resumed with a range request`() = runTest {
        val data = ByteArray(300_000) { (it % 251).toByte() }
        val target = tmp.newFile("m.gguf").also { it.delete() }
        java.io.File(target.path + ".part").writeBytes(data.copyOfRange(0, 100_000))
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(206).setBody(Buffer().write(data.copyOfRange(100_000, data.size))))
            Downloader(client(server)).download(server.url("/f"), target, data.size.toLong(), sha(data)).toList()
            assertEquals("bytes=100000-", server.takeRequest().getHeader("Range"))
            assertTrue(data.contentEquals(target.readBytes()))
        }
    }

    @Test fun `a server that ignores range restarts instead of corrupting the file`() = runTest {
        val data = ByteArray(200_000) { (it % 199).toByte() }
        val target = tmp.newFile("m.gguf").also { it.delete() }
        java.io.File(target.path + ".part").writeBytes(data.copyOfRange(0, 50_000))
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(data)))
            Downloader(client(server)).download(server.url("/f"), target, data.size.toLong(), sha(data)).toList()
            assertTrue(data.contentEquals(target.readBytes()))
        }
    }

    @Test fun `a wrong checksum deletes the download`() = runTest {
        val data = ByteArray(10_000) { 7 }
        val target = tmp.newFile("m.gguf").also { it.delete() }
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setBody(Buffer().write(data)))
            val e = runCatching { Downloader(client(server)).download(server.url("/f"), target, data.size.toLong(), "0".repeat(64)).toList() }.exceptionOrNull()
            assertTrue(e!!.message, e.message!!.contains("checksum"))
            assertFalse(target.exists())
            assertFalse(java.io.File(target.path + ".part").exists())
        }
    }

    @Test fun `not enough free space fails before downloading`() = runTest {
        val target = tmp.newFile("m.gguf").also { it.delete() }
        MockWebServer().use { server ->
            val e = runCatching { Downloader(client(server), freeSpace = { 1_000 }).download(server.url("/f"), target, 5_000_000_000, null).toList() }.exceptionOrNull()
            assertTrue(e!!.message!!.contains("storage"))
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun `the store lists gguf files fresh and refuses paths outside its folder`() {
        val store = ModelStore(tmp.newFolder("models"))
        java.io.File(store.dir, "b.gguf").writeText("xx")
        java.io.File(store.dir, "a.gguf").writeText("x")
        java.io.File(store.dir, "a.gguf.part").writeText("x")
        assertEquals(listOf("a.gguf", "b.gguf"), store.list().map { it.fileName })
        assertNull(store.file("../secret.gguf"))
        assertFalse(store.delete("../secret.gguf"))
        assertTrue(store.delete("a.gguf"))
        assertEquals(listOf("b.gguf"), store.list().map { it.fileName })
        assertEquals("unsloth__Qwen3-4B-GGUF__Qwen3-4B-Q4_K_M.gguf", ModelStore.localName("unsloth/Qwen3-4B-GGUF", "sub/Qwen3-4B-Q4_K_M.gguf"))
    }

    @Test fun `fit follows the share of RAM the file takes`() {
        val ram = 8_000_000_000L
        assertEquals(Fit.Good, fitFor(2_500_000_000, ram))
        assertEquals(Fit.Tight, fitFor(3_800_000_000, ram))
        assertEquals(Fit.TooBig, fitFor(4_800_000_000, ram))
    }

    private fun sha(data: ByteArray) =
        java.security.MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
}

class FileKindTest {
    @org.junit.Test fun `chat models, add-ons and shards are told apart`() {
        assertEquals(FileKind.Model, fileKind("Qwen3-4B-Q4_K_M.gguf"))
        assertEquals(FileKind.Model, fileKind("UD-Q4_K_M/Qwen4-8B-UD-Q4_K_M.gguf"))
        assertEquals(FileKind.Projector, fileKind("mmproj-F16.gguf"))
        assertEquals(FileKind.Helper, fileKind("MTP/mtp-Qwen4-35B-A3B-Q6_K.gguf"))
        assertEquals(FileKind.Helper, fileKind("mtp-Qwen4-35B-A3B-BF16.gguf"))
        assertEquals(FileKind.Helper, fileKind("MTP/dflash-Qwen4-35B-A3B-Q4_K_M.gguf"))
        assertEquals(FileKind.Helper, fileKind("drafter/small-Q8_0.gguf"))
        assertEquals(FileKind.SplitPart, fileKind("UD-Q4_K_M/Qwen4-35B-A3B-UD-Q4_K_M-00001-of-00002.gguf"))
        assertEquals(1 to 2, splitPart("Qwen4-35B-A3B-UD-Q4_K_M-00001-of-00002.gguf"))
        assertNull(splitPart("Qwen3-4B-Q4_K_M.gguf"))
    }

    @org.junit.Test fun `a downloaded file keeps its kind through the local name`() {
        val local = ModelStore.localName("unsloth/Qwen4-35B-A3B-GGUF", "MTP/mtp-Qwen4-35B-A3B-Q6_K.gguf")
        assertEquals(FileKind.Helper, LocalModel(local, 1).kind)
        assertEquals(FileKind.Model, LocalModel(ModelStore.localName("a/b", "m-Q4_K_M.gguf"), 1).kind)
        assertEquals(FileKind.Helper, HfFile("MTP/mtp-x.gguf", 1, null).kind)
        assertTrue(!HfFile("mmproj-F16.gguf", 1, null).kind.isChatModel)
    }
}

class DownloadRetryTest {
    @get:Rule val tmp = TemporaryFolder()
    private val data = ByteArray(400_000) { (it % 211).toByte() }
    private val sha = java.security.MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }

    private fun downloader(server: MockWebServer, maxRetries: Int = 3, freeSpace: (java.io.File) -> Long = { Long.MAX_VALUE }) =
        Downloader(HuggingFaceClient(base = server.url("/")), freeSpace = freeSpace, maxRetries = maxRetries, backoffMs = { 0 })

    /** Serves the file honoring Range, except that the first [dropFirst] requests lose the connection part way through. */
    private fun serving(dropFirst: Int, status: Int? = null) = object : okhttp3.mockwebserver.Dispatcher() {
        var requests = 0
        val ranges = mutableListOf<String?>()
        override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
            requests++
            ranges += request.getHeader("Range")
            if (status != null && requests <= dropFirst) return MockResponse().setResponseCode(status)
            val from = request.getHeader("Range")?.removePrefix("bytes=")?.removeSuffix("-")?.toInt() ?: 0
            val body = Buffer().write(data.copyOfRange(from, data.size))
            val r = MockResponse().setResponseCode(if (from > 0) 206 else 200).setBody(body)
            if (status == null && requests <= dropFirst) r.setSocketPolicy(okhttp3.mockwebserver.SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY)
            return r
        }
    }

    @Test fun `a connection that drops part way is retried and resumes where it stopped`() = runTest {
        MockWebServer().use { server ->
            val d = serving(dropFirst = 2).also { server.dispatcher = it }
            val target = tmp.newFile("m.gguf").also { it.delete() }
            val progress = downloader(server).download(server.url("/f"), target, data.size.toLong(), sha).toList()
            assertTrue(data.contentEquals(target.readBytes()))
            assertEquals(3, d.requests)
            assertTrue("later attempts ask for the rest", d.ranges.drop(1).all { it != null && it.startsWith("bytes=") })
            assertEquals(2, progress.count { it.note?.startsWith("Connection lost. Retrying") == true })
        }
    }

    @Test fun `a busy server is retried too`() = runTest {
        MockWebServer().use { server ->
            val d = serving(dropFirst = 2, status = 503).also { server.dispatcher = it }
            val target = tmp.newFile("m.gguf").also { it.delete() }
            val progress = downloader(server).download(server.url("/f"), target, data.size.toLong(), sha).toList()
            assertEquals(3, d.requests)
            assertTrue(progress.any { it.note?.startsWith("The server is busy") == true })
            assertTrue(data.contentEquals(target.readBytes()))
        }
    }

    @Test fun `it gives up after the retries are used and keeps the partial file`() = runTest {
        MockWebServer().use { server ->
            val d = serving(dropFirst = 100).also { server.dispatcher = it }
            val target = tmp.newFile("m.gguf").also { it.delete() }
            val e = runCatching { downloader(server, maxRetries = 2).download(server.url("/f"), target, data.size.toLong(), sha).toList() }.exceptionOrNull()
            assertTrue(e is java.io.IOException)
            assertEquals(3, d.requests) // the first try and two retries
            assertTrue(!target.exists())
        }
    }

    @Test fun `errors that retrying cannot fix are not retried`() = runTest {
        MockWebServer().use { server ->
            server.dispatcher = serving(dropFirst = 100, status = 403)
            val target = tmp.newFile("m.gguf").also { it.delete() }
            val e = runCatching { downloader(server).download(server.url("/f"), target, data.size.toLong(), sha).toList() }.exceptionOrNull() as HuggingFaceException
            assertEquals(403, e.status)
            assertEquals(1, server.requestCount)

            val noSpace = runCatching { downloader(server, freeSpace = { 1_000 }).download(server.url("/f"), target, data.size.toLong(), sha).toList() }.exceptionOrNull()
            assertTrue(noSpace!!.message!!.contains("storage"))
            assertEquals(1, server.requestCount) // no new request at all
        }
    }

    @Test fun `unfinished downloads are listed and can be deleted`() {
        val store = ModelStore(tmp.newFolder("m"))
        java.io.File(store.dir, "o__r__a.gguf.part").writeBytes(ByteArray(10))
        java.io.File(store.dir, "o__r__b.gguf").writeBytes(ByteArray(5))
        assertEquals(listOf("o__r__a.gguf" to 10L), store.partials().map { it.fileName to it.sizeBytes })
        assertEquals(listOf("o__r__b.gguf"), store.list().map { it.fileName })
        assertTrue(store.deletePartial("o__r__a.gguf"))
        assertTrue(store.partials().isEmpty())
        assertTrue(!store.deletePartial("../x.gguf"))
    }
}
