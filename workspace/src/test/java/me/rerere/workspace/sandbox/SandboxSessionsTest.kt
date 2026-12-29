package me.rerere.workspace.sandbox

import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.workspace.WorkspaceStorageArea
import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.Dns
import okhttp3.Headers.Companion.headersOf
import okhttp3.OkHttpClient
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetAddress
import java.util.Base64
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** 用假的 E2B 服务验证 sandbox 的创建、续期、唤醒和丢失处理 */
class SandboxSessionsTest {
    private val server = MockWebServer()
    private val http = OkHttpClient.Builder()
        // sandbox 的地址带 ID 前缀, 都解析到本机
        .dns(object : Dns {
            override fun lookup(hostname: String) = listOf(InetAddress.getLoopbackAddress())
        })
        .build()
    private val store = FakeStore()
    private val requests = CopyOnWriteArrayList<Pair<String, String>>()

    /** 每个控制面请求的 Authorization 和 X-API-KEY */
    private val credentials = CopyOnWriteArrayList<Pair<String?, String?>>()
    private var returnedDomain: String? = null
    private var time = 0L

    /** 接下来几次终止请求返回 500 */
    private var failedDeletes = 0
    private var redirectTo: String? = null
    private var beforeCreate: () -> Unit = {}
    private var beforeCommand: () -> Unit = {}
    private var beforeUpload: () -> Unit = {}
    private var onCommand: (String) -> Unit = {}

    private var pausedCode = 502

    /** 终端的输出流以 shell 退出结束, 否则中途断开 */
    @Volatile
    private var terminalExits = false
    private val envdCalls = CopyOnWriteArrayList<String>()

    private var commandError: Int? = null
    private lateinit var config: SandboxConnectionConfig

    /** 服务端现有的 sandbox, 值为是否在运行 */
    private val sandboxes = ConcurrentHashMap<String, Boolean>()

    @Before
    fun setUp() {
        server.dispatcher = FakeE2b()
        server.start()
        config = SandboxConnectionConfig(
            apiUrl = "http://localhost:${server.port}",
            domain = "sandbox.test:${server.port}",
            apiKey = "key",
            template = "base",
            workspaceDir = "/home/user",
            idleTimeoutSeconds = 300,
        )
    }

    @After
    fun tearDown() = server.close()

    @Test
    fun `creates one sandbox and reuses it`() {
        val backend = backend()

        assertEquals("hi", backend.run("echo hi").stdout)
        backend.run("echo hi")

        assertEquals("sbx1", store.id)
        assertEquals(1, count("POST /v2/sandboxes"))
        assertEquals(0, count("POST /v2/sandboxes/sbx1/connect"))
        val body = SandboxJson.parseToJsonElement(requests.first().second).jsonObject
        assertTrue(body.getValue("autoPause").jsonPrimitive.boolean)
        // 命令时间加上空闲时间
        assertTrue(body.getValue("timeout").jsonPrimitive.int >= 330)
    }

    @Test
    fun `qwen uses bearer auth, legacy paths and the returned domain`() {
        returnedDomain = config.domain
        config = config.copy(domain = "", dialect = SandboxDialect.QWEN)
        val backend = backend()
        backend.run("a")
        time += 200_000

        assertEquals("hi", backend.run("b").stdout)
        assertEquals(1, count("POST /sandboxes"))
        assertEquals(1, count("POST /sandboxes/sbx1/connect"))
        val body = SandboxJson.parseToJsonElement(requests.first().second).jsonObject
        assertTrue(body.getValue("secure").jsonPrimitive.boolean)
        assertTrue(!body.getValue("network").jsonObject.getValue("allowPublicTraffic").jsonPrimitive.boolean)
        assertEquals(setOf("Bearer key" to null), credentials.toSet())
    }

    @Test
    fun `e2b uses the api key header`() {
        backend().run("a")
        assertEquals(setOf(null to "key"), credentials.toSet())
    }

    @Test
    fun `never sends credentials to a redirect target`() {
        val target = MockWebServer().apply { start() }
        val sessions = SandboxSessions(http, store) { time }
        val backend = backend(sessions)
        backend.run("a")
        redirectTo = "http://other.test:${target.port}/x"

        val calls = listOf<() -> Unit>(
            { sessions.verify(config) },
            { sessions.status("w", config) },
            { sessions.pause("w", config) },
            { sessions.kill("w", config) },
            { backend.run("b") },
            { backend.listFiles(WorkspaceStorageArea.FILES, "") },
            { backend.readText("/home/user/a.txt") },
        )
        calls.forEach { call ->
            val error = assertThrows(SandboxException::class.java) { call() }
            assertTrue(error.message, error.message!!.contains("http://other.test"))
        }
        assertEquals(0, target.requestCount)
        assertEquals("sbx1", store.id)
        target.close()
    }

    @Test
    fun `ports are private unless public access is on`() {
        fun publicTraffic() = SandboxJson.parseToJsonElement(requests.last { it.first == "POST /v2/sandboxes" }.second)
            .jsonObject.getValue("network").jsonObject.getValue("allowPublicTraffic").jsonPrimitive.boolean
        backend().run("a")
        assertTrue(!publicTraffic())

        store.id = null
        config = config.copy(publicAccess = true)
        backend().run("a")
        assertTrue(publicTraffic())
    }

    @Test
    fun `renews before the countdown runs out`() {
        val backend = backend()
        backend.run("a")
        time += 200_000
        backend.run("b")

        assertEquals(1, count("POST /v2/sandboxes/sbx1/connect"))
    }

    @Test
    fun `reconnects when the sandbox was paused elsewhere`() {
        val backend = backend()
        backend.run("a")
        sandboxes["sbx1"] = false

        assertEquals("hi", backend.run("b").stdout)
        assertEquals(1, count("POST /v2/sandboxes/sbx1/connect"))
    }

    @Test
    fun `a 500 from a paused sandbox reconnects`() {
        pausedCode = 500
        val backend = backend()
        backend.run("a")
        sandboxes["sbx1"] = false

        assertEquals("hi", backend.run("b").stdout)
        assertEquals(1, count("POST /v2/sandboxes/sbx1/connect"))
    }

    @Test
    fun `a 500 from a running sandbox is not retried`() {
        val backend = backend()
        backend.run("a")
        var attempts = 0
        beforeCommand = { attempts++ }
        commandError = 500

        assertThrows(SandboxRequestException::class.java) { backend.run("b") }
        assertEquals(1, attempts)
        assertEquals(0, count("POST /v2/sandboxes/sbx1/connect"))
    }

    @Test
    fun `an upload is not repeated after the sandbox was paused`() {
        val backend = backend()
        for (code in listOf(500, 502)) {
            backend.run("a")
            pausedCode = code
            var uploads = 0
            beforeUpload = {
                uploads++
                sandboxes["sbx1"] = false
            }
            assertThrows(SandboxException::class.java) {
                backend.importFile(WorkspaceStorageArea.FILES, "", "a.txt", "text".byteInputStream())
            }
            assertEquals(1, uploads)
            beforeUpload = {}
        }
    }

    @Test
    fun `commands can read the public host of the sandbox`() {
        returnedDomain = config.domain
        config = config.copy(domain = "")
        var command = ""
        onCommand = { command = it }
        backend().run("a")
        assertTrue(command, command.contains(""""SANDBOX_HOST":"sbx1.$returnedDomain""""))
    }

    @Test
    fun `reports a lost sandbox once and then starts a new one`() {
        val backend = backend()
        backend.run("a")
        sandboxes.clear()

        assertThrows(SandboxLostException::class.java) { backend.run("b") }
        assertNull(store.id)
        assertEquals("hi", backend.run("c").stdout)
        assertEquals("sbx2", store.id)
    }

    @Test
    fun `shortens the countdown after a long command`() {
        backend().run("a", timeoutMillis = 600_000)

        waitUntil { count("POST /sandboxes/sbx1/timeout") == 1 }
        assertEquals("""{"timeout":300}""", requests.last { it.first.endsWith("/timeout") }.second)
    }

    @Test
    fun `qwen cannot shorten the countdown`() {
        config = config.copy(dialect = SandboxDialect.QWEN)
        backend().run("a", timeoutMillis = 600_000)
        Thread.sleep(200)
        assertEquals(0, count("POST /sandboxes/sbx1/timeout"))
    }

    @Test
    fun `creates nothing for a deleted or changed workspace`() {
        store.revision = null
        assertThrows(SandboxException::class.java) { backend().run("a") }
        store.revision = "changed"
        assertThrows(SandboxException::class.java) { backend().run("a") }
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `kills the new sandbox when it cannot be saved`() {
        store.rejectSave = true
        failedDeletes = 1

        assertThrows(SandboxException::class.java) { backend().run("a") }
        assertEquals(2, count("DELETE /sandboxes/sbx1"))
        assertTrue(sandboxes.isEmpty())
    }

    @Test
    fun `reports the id of a sandbox that could not be cleaned up`() {
        store.rejectSave = true
        failedDeletes = 2

        val error = assertThrows(SandboxException::class.java) { backend().run("a") }
        assertTrue(error.message!!.contains("sbx1"))
    }

    @Test
    fun `delete waits for a sandbox being created and terminates it`() {
        val sessions = SandboxSessions(http, store) { time }
        val creating = blockCreation()
        val run = async { runCatching { backend(sessions).run("a") } }
        creating.awaitStarted()
        val delete = async { sessions.delete("w", { config }) { store.revision = null } }
        Thread.sleep(200)
        assertTrue(!delete.isDone)

        creating.release.countDown()
        delete.get(5, TimeUnit.SECONDS)
        run.get(5, TimeUnit.SECONDS)
        assertTrue(sandboxes.isEmpty())
        assertEquals(1, count("POST /v2/sandboxes"))
    }

    @Test
    fun `changing settings waits for a sandbox being created`() {
        val sessions = SandboxSessions(http, store) { time }
        val creating = blockCreation()
        val run = async { backend(sessions).run("a") }
        creating.awaitStarted()
        val idSeenBySave = async { sessions.exclusive("w") { store.id } }
        Thread.sleep(200)
        assertTrue(!idSeenBySave.isDone)

        creating.release.countDown()
        assertEquals("sbx1", idSeenBySave.get(5, TimeUnit.SECONDS))
        assertEquals("hi", run.get(5, TimeUnit.SECONDS).stdout)
    }

    @Test
    fun `keeps the workspace when its sandbox cannot be terminated`() {
        val sessions = SandboxSessions(http, store) { time }
        backend(sessions).run("a")
        failedDeletes = 1
        var removed = false

        assertThrows(SandboxException::class.java) { sessions.delete("w", { config }) { removed = true } }
        assertTrue(!removed)
        sessions.delete("w", { null }) { removed = true }
        assertTrue(removed)
        assertEquals(setOf("sbx1"), sandboxes.keys)
    }

    @Test
    fun `an operation interrupted by a reset is not rerun in a new sandbox`() {
        val sessions = SandboxSessions(http, store) { time }
        val backend = backend(sessions)
        backend.run("a")
        beforeCommand = {
            beforeCommand = {}
            sessions.kill("w", config)
        }

        assertThrows(SandboxLostException::class.java) { backend.run("b") }
        assertEquals(1, count("POST /v2/sandboxes"))
        assertEquals("hi", backend.run("c").stdout)
        assertEquals("sbx2", store.id)
    }

    @Test
    fun `status and pause never create a sandbox`() {
        val sessions = SandboxSessions(http, store) { time }
        assertEquals(SandboxStatus.NONE, sessions.status("w", config))
        sessions.pause("w", config)
        sessions.kill("w", config)
        assertTrue(requests.isEmpty())
    }

    @Test
    fun `reports pause and kill to the service`() {
        val sessions = SandboxSessions(http, store) { time }
        backend(sessions).run("a")
        assertEquals(SandboxStatus.RUNNING, sessions.status("w", config))

        sessions.pause("w", config)
        assertEquals(SandboxStatus.PAUSED, sessions.status("w", config))

        sessions.kill("w", config)
        assertTrue(sandboxes.isEmpty())
        assertEquals(SandboxStatus.NONE, sessions.status("w", config))
    }

    @Test
    fun `lists nothing before the workspace directory exists`() {
        val backend = backend()
        assertEquals(emptyList<Any>(), backend.listFiles(WorkspaceStorageArea.FILES, ""))
        assertTrue(requests.isEmpty())

        backend.run("a")
        assertEquals(emptyList<Any>(), backend.listFiles(WorkspaceStorageArea.FILES, ""))
    }

    @Test
    fun `a disconnected terminal reconnects to the same shell on key press`() {
        val shell = backend().openShell(80, 24)
        val output = shell.collectOutput()
        waitUntil { "Press any key to reconnect" in output() }
        assertTrue(output().startsWith("hi"))
        // 没有按键时不唤醒 sandbox
        assertEquals(0, count("POST /v2/sandboxes/sbx1/connect"))

        sandboxes["sbx1"] = false
        time += 400_000
        terminalExits = true
        shell.outputStream.write("x".toByteArray())

        assertEquals(3, async { shell.waitFor() }.get(5, TimeUnit.SECONDS))
        assertNull(shell.lostReason)
        assertEquals(1, count("POST /v2/sandboxes/sbx1/connect"))
        assertEquals(1, envdCalls.count { it.endsWith("/Connect") })
        // 用来重连的按键不发给 shell
        assertEquals(0, envdCalls.count { it.endsWith("/SendInput") })
    }

    @Test
    fun `a terminal does not move to a new sandbox after a reset`() {
        val sessions = SandboxSessions(http, store) { time }
        val shell = backend(sessions).openShell(80, 24)
        val output = shell.collectOutput()
        waitUntil { "Press any key to reconnect" in output() }
        sessions.kill("w", config)
        shell.outputStream.write("x".toByteArray())

        assertNull(async { shell.waitFor() }.get(5, TimeUnit.SECONDS))
        assertEquals("The sandbox no longer exists", shell.lostReason)
        assertEquals(1, count("POST /v2/sandboxes"))
    }

    @Test
    fun `terminal activity renews a running sandbox but never wakes a paused one`() {
        val sessions = SandboxSessions(http, store) { time }
        backend(sessions).run("a")
        sessions.keepAlive("w", "sbx1")
        assertEquals(0, count("POST /v2/sandboxes/sbx1/connect"))

        time += 200_000
        sessions.keepAlive("w", "other")
        sessions.keepAlive("w", "sbx1")
        waitUntil { count("POST /v2/sandboxes/sbx1/connect") == 1 }

        sessions.pause("w", config)
        time += 200_000
        sessions.keepAlive("w", "sbx1")
        Thread.sleep(200)
        assertEquals(1, count("POST /v2/sandboxes/sbx1/connect"))
    }

    @Test
    fun `compares envd versions`() {
        assertTrue("0.3.9".isOlderThan(listOf(0, 4, 0)))
        assertTrue(!"0.4.0".isOlderThan(listOf(0, 4, 0)))
        assertTrue(!"0.10.1".isOlderThan(listOf(0, 4, 0)))
        assertTrue(!"".isOlderThan(listOf(0, 4, 0)))
    }

    private fun backend(sessions: SandboxSessions = SandboxSessions(http, store) { time }) =
        SandboxWorkspaceBackend(sessions, "w", config)

    private fun SandboxWorkspaceBackend.run(command: String, timeoutMillis: Long = 30_000) =
        executeCommand(command, cwd = "", timeoutMillis = timeoutMillis, stdin = null)

    /** 在后台读取终端输出, 返回目前为止的内容 */
    private fun SandboxShell.collectOutput(): () -> String {
        val text = StringBuffer()
        async {
            val buffer = ByteArray(1024)
            while (true) {
                val count = inputStream.read(buffer)
                if (count < 0) break
                text.append(String(buffer, 0, count))
            }
        }
        return text::toString
    }

    private class BlockedCreation {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)

        fun awaitStarted() = assertTrue(started.await(5, TimeUnit.SECONDS))
    }

    private fun blockCreation() = BlockedCreation().also { blocked ->
        beforeCreate = {
            blocked.started.countDown()
            blocked.release.await(5, TimeUnit.SECONDS)
        }
    }

    private fun <T> async(block: () -> T): CompletableFuture<T> = CompletableFuture.supplyAsync { block() }

    private fun count(request: String) = requests.count { it.first == request }

    private fun waitUntil(condition: () -> Boolean) {
        val deadline = System.nanoTime() + 5_000_000_000
        while (!condition() && System.nanoTime() < deadline) Thread.sleep(10)
        assertTrue(condition())
    }

    private class FakeStore : SandboxIdStore {
        @Volatile
        var id: String? = null

        @Volatile
        var revision: String? = ""
        var rejectSave = false

        override fun load(workspaceId: String) = id

        override fun save(workspaceId: String, sandboxId: String?): Boolean {
            if (rejectSave) return false
            id = sandboxId
            return true
        }

        override fun revision(workspaceId: String) = revision
    }

    private inner class FakeE2b : Dispatcher() {
        private var created = 0

        override fun dispatch(request: RecordedRequest): MockResponse {
            redirectTo?.let { return MockResponse(code = 307, headers = headersOf("Location", it)) }
            val path = request.url.encodedPath
            val host = request.url.host
            if (host != "localhost") return envd(host.substringAfter('-').substringBefore('.'), request)
            requests += "${request.method} $path" to request.body?.utf8().orEmpty()
            credentials += request.headers["Authorization"] to request.headers["X-API-KEY"]
            if (path == "/v2/sandboxes" || path == "/sandboxes") {
                beforeCreate()
                val id = "sbx${++created}"
                sandboxes[id] = true
                return sandbox(201, id)
            }
            val id = path.removePrefix("/v2").split('/')[2]
            val running = sandboxes[id] ?: return MockResponse(code = 404)
            return when {
                request.method == "DELETE" && failedDeletes-- > 0 -> MockResponse(code = 500)
                request.method == "DELETE" -> MockResponse(code = 204).also { sandboxes.remove(id) }
                path.endsWith("/connect") -> sandbox(200, id).also { sandboxes[id] = true }
                path.endsWith("/pause") -> MockResponse(code = 204).also { sandboxes[id] = false }
                path.endsWith("/timeout") -> MockResponse(code = 204)
                else -> MockResponse(body = """{"state":"${if (running) "running" else "paused"}"}""")
            }
        }

        private fun sandbox(code: Int, id: String) =
            MockResponse(
                code = code,
                body = """{"sandboxID":"$id","envdVersion":"0.6.0","envdAccessToken":"t",""" +
                    """"domain":${returnedDomain?.let { "\"$it\"" }}}""",
            )

        private fun envd(id: String, request: RecordedRequest): MockResponse {
            val path = request.url.encodedPath
            envdCalls += path
            beforeCommand()
            if (path == "/files") beforeUpload()
            if (sandboxes[id] != true) return MockResponse(code = pausedCode, body = """{"message":"not found"}""")
            commandError?.let { return MockResponse(code = it) }
            if (path.endsWith("/Update")) return MockResponse(body = "{}")
            val command = request.body?.utf8().orEmpty()
            if (path.endsWith("/Connect") || "\"pty\"" in command) return terminal()
            if (path.endsWith("/Start")) onCommand(command)
            if (path.endsWith("/ListDir") || path.endsWith("/Stat")) {
                return MockResponse(code = 404, body = """{"code":"not_found","message":"no such dir"}""")
            }
            val stdout = Base64.getEncoder().encodeToString("hi".toByteArray())
            val body = Buffer()
                .frame(0, """{"event":{"start":{"pid":7}}}""")
                .frame(0, """{"event":{"data":{"stdout":"$stdout"}}}""")
                .frame(0, """{"event":{"end":{"exited":true,"status":"exit status 0"}}}""")
                .frame(2, "{}")
            return MockResponse.Builder().body(body).build()
        }

        private fun terminal(): MockResponse {
            val output = Base64.getEncoder().encodeToString("hi".toByteArray())
            val body = Buffer()
                .frame(0, """{"event":{"start":{"pid":7}}}""")
                .frame(0, """{"event":{"data":{"pty":"$output"}}}""")
            if (terminalExits) {
                body.frame(0, """{"event":{"end":{"exitCode":3,"exited":true}}}""").frame(2, "{}")
            }
            return MockResponse.Builder().body(body).build()
        }

        private fun Buffer.frame(flags: Int, json: String): Buffer =
            writeByte(flags).writeInt(json.length).writeUtf8(json)
    }
}
