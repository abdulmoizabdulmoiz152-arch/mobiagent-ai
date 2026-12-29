package com.mobiagent.ai

import com.mobiagent.ai.accessibility.AccessibilitySafety
import com.mobiagent.ai.agent.ApprovalCoordinator
import com.mobiagent.ai.agent.PendingApproval
import com.mobiagent.ai.data.AllowlistPolicy
import com.mobiagent.ai.memory.AesGcmBox
import com.mobiagent.ai.memory.CloudMemoryAdapter
import com.mobiagent.ai.memory.CloudSyncResult
import com.mobiagent.ai.memory.InMemoryAesCipher
import com.mobiagent.ai.memory.MemoryDao
import com.mobiagent.ai.memory.MemoryEntity
import com.mobiagent.ai.memory.MemoryExtraction
import com.mobiagent.ai.memory.MemoryPolicy
import com.mobiagent.ai.memory.MemoryRepository
import com.mobiagent.ai.performance.PerformanceFormat
import com.mobiagent.ai.performance.PerformanceSnapshot
import com.mobiagent.ai.performance.BatterySnapshot
import com.mobiagent.ai.performance.StorageBreakdown
import com.mobiagent.ai.policy.PolicyEngine
import com.mobiagent.ai.project.ProjectArchive
import com.mobiagent.ai.project.ProjectFile
import com.mobiagent.ai.project.ProjectPaths
import com.mobiagent.ai.providers.AiProvider
import com.mobiagent.ai.providers.ProviderCapabilities
import com.mobiagent.ai.providers.ProviderError
import com.mobiagent.ai.providers.ProviderErrorCode
import com.mobiagent.ai.providers.ProviderManager
import com.mobiagent.ai.providers.ProviderResult
import com.mobiagent.ai.screen.ScreenAnalysisResult
import com.mobiagent.ai.screen.ScreenSharePolicy
import com.mobiagent.ai.screen.ScreenUnderstandingManager
import com.mobiagent.ai.tools.MessagingDuplicateGuard
import com.mobiagent.ai.tools.RiskLevel
import com.mobiagent.ai.voice.UrduGender
import com.mobiagent.ai.voice.UrduVoiceIdentity
import com.mobiagent.ai.wake.WakeWordArchive
import com.mobiagent.ai.wake.WakeWordMatcher
import com.mobiagent.ai.wake.WakeWordModelProvisioner
import com.mobiagent.ai.wake.WakeWordModelSpec
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.crypto.KeyGenerator

class V2CoreUnitTest {

    // ---------- Memory ----------

    private class FakeMemoryDao : MemoryDao {
        val rows = mutableListOf<MemoryEntity>()
        private var nextId = 1L
        override suspend fun insert(entity: MemoryEntity): Long {
            val stored = entity.copy(id = nextId)
            rows += stored
            return nextId++
        }
        override suspend fun update(entity: MemoryEntity) {
            val i = rows.indexOfFirst { it.id == entity.id }
            if (i >= 0) rows[i] = entity
        }
        override suspend fun delete(entity: MemoryEntity) { rows.removeAll { it.id == entity.id } }
        override suspend fun all(): List<MemoryEntity> = rows.sortedByDescending { it.updatedAt }
        override suspend fun getById(id: Long): MemoryEntity? = rows.firstOrNull { it.id == id }
        override suspend fun byCategory(category: String): List<MemoryEntity> = rows.filter { it.category == category }
        override suspend fun search(q: String): List<MemoryEntity> = rows.filter { it.content.contains(q) }
        override suspend fun deleteById(id: Long) { rows.removeAll { it.id == id } }
        override suspend fun clearAll() { rows.clear() }
        override suspend fun count(): Int = rows.size
    }

    private fun testRepository(dao: FakeMemoryDao, now: () -> Long = { 1_700_000_000_000L }): MemoryRepository {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return MemoryRepository(dao, InMemoryAesCipher(key), now)
    }

    @Test
    fun aesGcmEnvelopeRoundTripsWithFreshIvAndRejectsTamper() {
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val a = AesGcmBox.encrypt(key, "hello memory")
        val b = AesGcmBox.encrypt(key, "hello memory")
        assertFalse(a == b)
        assertEquals("hello memory", AesGcmBox.decrypt(key, a))
        val tampered = a.dropLast(4) + "AAAA"
        assertNull(AesGcmBox.decrypt(key, tampered))
        assertNull(AesGcmBox.decrypt(key, "not-base64"))
    }

    @Test
    fun memoryRepositoryEncryptsAtRestRecallsAndFiltersSecrets() = runBlocking {
        val dao = FakeMemoryDao()
        val repo = testRepository(dao)
        val id = repo.save("preference", "I prefer dark mode", "low", "chat", 0.9f)
        assertNotNull(id)
        val stored = dao.rows.single()
        assertTrue(stored.encrypted)
        assertFalse(stored.content.contains("dark mode"))
        assertEquals("I prefer dark mode", repo.all().single().content)
        assertEquals(1, repo.search("dark").size)

        // Secrets rejected outright.
        assertNull(repo.save("fact", "my password is hunter2"))
        assertNull(repo.save("fact", "api_key=AIza1234567890abcdefghij"))
        assertNull(repo.save("fact", "card 4111111111111111"))
        assertNull(repo.save("fact", "   "))
        assertNull(repo.save("fact", "x".repeat(4001)))

        // Duplicate merge updates confidence instead of duplicating.
        repo.save("preference", "I prefer dark mode", "low", "chat", 0.99f)
        assertEquals(1, repo.all().size)
        assertEquals(0.99f, repo.all().single().confidence, 0.0001f)
    }

    @Test
    fun memoryLegacyPlaintextMigrationPreservesRowsAndEncrypts() = runBlocking {
        val dao = FakeMemoryDao()
        dao.rows += MemoryEntity(
            id = 5, category = "fact", content = "legacy plaintext", sensitivity = "low",
            source = "chat", confidence = 0.5f, createdAt = 1, updatedAt = 1, retentionDays = 365, encrypted = false
        )
        val repo = testRepository(dao)
        assertTrue(repo.migrateLegacyIfNeeded())
        val migrated = dao.rows.single()
        assertEquals(5, migrated.id)
        assertTrue(migrated.encrypted)
        assertFalse(migrated.content.contains("legacy plaintext"))
        assertEquals("legacy plaintext", repo.all().single().content)
    }

    @Test
    fun memoryContextExcludesHighSensitivityAndIrrelevantRows() = runBlocking {
        val dao = FakeMemoryDao()
        val repo = testRepository(dao)
        repo.save("preference", "I like jasmine tea", "low", "chat", 0.9f)
        repo.save("fact", "I like jasmine tea but secret bank password", "high", "chat", 0.9f, localOnly = true)
        repo.save("fact", "My project uses Kotlin", "low", "chat", 0.9f)
        val context = repo.contextFor("jasmine tea")
        assertTrue(context.contains("I like jasmine tea"))
        assertFalse(context.contains("bank password"))
        assertTrue(repo.contextFor("quantum physics").isEmpty() || !repo.contextFor("quantum physics").contains("jasmine"))
    }

    @Test
    fun memoryUpdatePinDeleteExportAndCloudGuardWork() = runBlocking {
        val dao = FakeMemoryDao()
        val repo = testRepository(dao)
        val id = repo.save("fact", "old fact", "low", "manual", 1f)!!
        assertTrue(repo.updateContent(id, "new fact"))
        assertFalse(repo.updateContent(id, "contains api_key=secret"))
        assertTrue(repo.setPinned(id, true))
        assertTrue(repo.all().single().pinned)
        assertTrue(repo.exportJson().contains("new fact"))

        var uploads = 0
        val configured = object : CloudMemoryAdapter {
            override val providerName = "fake"
            override val isConfigured = true
            override suspend fun upload(items: List<MemoryEntity>): CloudSyncResult {
                uploads += items.size
                return CloudSyncResult(true, items.size, "ok")
            }
        }
        val disabled = repo.syncToCloud(configured, cloudOptIn = false, localOnlyMode = false)
        assertFalse(disabled.success)
        assertEquals(0, uploads)
        val localOnly = repo.syncToCloud(configured, cloudOptIn = true, localOnlyMode = true)
        assertFalse(localOnly.success)
        // Default save marks pinned localOnly=false only when asked; create a cloud-eligible low memory.
        repo.save("preference", "Likes green tea", "low", "manual", 1f, localOnly = false)
        val synced = repo.syncToCloud(configured, cloudOptIn = true, localOnlyMode = false)
        assertTrue(synced.success)
        assertEquals(1, uploads)

        assertTrue(repo.delete(id))
        assertTrue(repo.deleteAll().let { repo.count() == 0 })
    }

    @Test
    fun memoryExtractionAndPolicyAreConservative() {
        val candidate = MemoryExtraction.extract("Remember that my name is Ali")
        assertNotNull(candidate)
        assertEquals("my name is Ali", candidate!!.content)
        assertNull(MemoryExtraction.extract("Remember my password is 1234"))
        assertNull(MemoryExtraction.extract("What is the weather?"))
        assertEquals("high", MemoryPolicy.classifySensitivity("my password is x"))
        assertEquals("medium", MemoryPolicy.classifySensitivity("my bank account details"))
        assertEquals("low", MemoryPolicy.classifySensitivity("I like apples"))
        assertFalse(MemoryPolicy.isProviderEligible(
            MemoryEntity(1, "fact", "x", "high", "chat", 1f, 0, 0, 30), "plain"
        ))
    }

    // ---------- Approval editing + duplicate guard ----------

    @Test
    fun approvalDraftEditBindsNewPayloadAndIgnoresUnknownFields() = runBlocking {
        val coordinator = ApprovalCoordinator()
        val original = JSONObject().put("recipient", "+923001234567").put("text", "hi")
        val pending = PendingApproval(
            approvalId = "a1", taskId = 1, stepId = "s1", toolId = "whatsapp_send",
            toolName = "WhatsApp send", risk = RiskLevel.R3_EXTERNAL_SIDE_EFFECT,
            target = "WhatsApp", payloadSummary = original.toString(),
            reason = "Send draft", payloadHash = PolicyEngine.payloadHash("whatsapp_send", original),
            editableKeys = listOf("recipient", "text")
        )
        var result: Boolean? = null
        val job = launch { result = coordinator.request(pending) }
        yield()
        val edit = JSONObject().put("recipient", "+923009999999").put("text", "edited text").put("unexpected", "x")
        assertTrue(coordinator.updateDraft("a1", edit))
        val updated = coordinator.pending.value!!
        val expectedArgs = JSONObject().put("recipient", "+923009999999").put("text", "edited text")
        assertEquals(PolicyEngine.payloadHash("whatsapp_send", expectedArgs), updated.payloadHash)
        assertFalse(updated.payloadSummary.contains("unexpected"))
        assertTrue(coordinator.resolve("a1", true))
        job.join()
        assertEquals(true, result)
        val approved = coordinator.takeEditedArguments("a1")!!
        assertEquals("+923009999999", approved.getString("recipient"))
        assertEquals("edited text", approved.getString("text"))
        assertNull(coordinator.takeEditedArguments("a1"))
    }

    @Test
    fun duplicateDraftGuardBlocksRepeatedHandoffWithinWindowAndPersists() {
        var now = 1_000_000L
        val persisted = mutableMapOf<String, String>()
        val guard = MessagingDuplicateGuard(
            now = { now },
            windowMs = 60_000L,
            persistence = { persisted[it] },
            persist = { entry -> persisted[entry.substringBefore("=")] = entry.substringAfter("=") }
        )
        assertFalse(guard.checkAndRecord("+923001234567", "Hello  there"))
        assertTrue(guard.checkAndRecord("+92300 1234567", " hello there "))
        // New instance reads persisted timestamp.
        val guard2 = MessagingDuplicateGuard(
            now = { now },
            windowMs = 60_000L,
            persistence = { persisted[it] },
            persist = { entry -> persisted[entry.substringBefore("=")] = entry.substringAfter("=") }
        )
        assertTrue(guard2.checkAndRecord("+923001234567", "Hello there"))
        now += 61_000L
        assertFalse(guard2.checkAndRecord("+923001234567", "Hello there"))
        assertFalse(guard2.checkAndRecord("+923001234567", "Different message"))
    }

    // ---------- Wake word ----------

    @Test
    fun wakeWordMatcherHandlesPunctuationAndInlineCommand() {
        assertTrue(WakeWordMatcher.matches("Hey, Mobi!"))
        assertTrue(WakeWordMatcher.matches("hey mobi open chrome"))
        assertTrue(WakeWordMatcher.matches("hey mobile")) // common recognizer spelling of "Mobi"
        assertTrue(WakeWordMatcher.matches("Hi Mobi"))
        assertEquals("open chrome", WakeWordMatcher.commandAfterWake("Hey Mobi, open Chrome!"))
        assertNull(WakeWordMatcher.commandAfterWake("hello"))
    }

    @Test
    fun wakeWordArchiveVerifiesChecksumsAndRejectsUnsafePaths() {
        val dir = Files.createTempDirectory("wake-test").toFile()
        try {
            val zip = File(dir, "model.zip")
            ZipOutputStream(zip.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("vosk-model-small-en-us-0.15/conf/model.conf"))
                zos.write("model config".toByteArray())
                zos.closeEntry()
            }
            val md5 = WakeWordArchive.checksum(zip, "MD5")
            val sha = WakeWordArchive.checksum(zip, "SHA-256")
            val spec = WakeWordModelSpec(
                name = "vosk-model-small-en-us-0.15", url = "https://example.invalid/model.zip",
                expectedMd5 = md5, expectedSha256 = sha, sizeBytes = zip.length(),
                licenseName = "Apache-2.0", licenseUrl = "https://example.invalid/license"
            )
            assertNull(WakeWordArchive.verifyZipSafe(zip, spec))
            val wrong = spec.copy(expectedSha256 = "0".repeat(64))
            assertNotNull(WakeWordArchive.verifyZipSafe(zip, wrong))

            val dest = File(dir, "extract")
            assertNull(WakeWordArchive.extractSafe(zip, dest, spec))
            assertTrue(WakeWordModelProvisioner.isModelDirectoryValid(File(dest, spec.name), spec))
            assertFalse(WakeWordModelProvisioner.isModelDirectoryValid(File(dest, "missing"), spec))

            val unsafe = File(dir, "unsafe.zip")
            ZipOutputStream(unsafe.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("vosk-model-small-en-us-0.15/../../evil.txt"))
                zos.write("x".toByteArray())
                zos.closeEntry()
            }
            val unsafeSpec = spec.copy(sizeBytes = unsafe.length(), expectedMd5 = "", expectedSha256 = "")
            assertNotNull(WakeWordArchive.verifyZipSafe(unsafe, unsafeSpec))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------- Project workspace ----------

    @Test
    fun projectPathsRejectTraversalAndInvalidNames() {
        assertEquals("index.html", ProjectPaths.normalize("index.html"))
        assertEquals("src/app.js", ProjectPaths.normalize("src\\app.js"))
        assertNull(ProjectPaths.normalize("../secret"))
        assertNull(ProjectPaths.normalize("/absolute"))
        assertNull(ProjectPaths.normalize("a b.txt"))
        assertNull(ProjectPaths.normalize(".git/config"))
        assertNull(ProjectPaths.normalize("a/./b"))
        assertNull(ProjectPaths.normalize(""))
    }

    @Test
    fun projectArchiveRoundTripsAndRejectsUnsafeImport() {
        val out = ByteArrayOutputStream()
        val error = ProjectArchive.write(
            listOf(ProjectFile("index.html", "<h1>Hi</h1>"), ProjectFile("src/app.js", "console.log(1)")),
            out
        )
        assertNull(error)
        val read = ProjectArchive.read(ByteArrayInputStream(out.toByteArray()))
        assertNull(read.error)
        assertEquals(2, read.entries.size)
        assertEquals("<h1>Hi</h1>", read.entries.first { it.first == "index.html" }.second)

        val unsafeOut = ByteArrayOutputStream()
        ProjectArchive.write(listOf(ProjectFile("../evil.txt", "x")), unsafeOut).let { assertNotNull(it) }

        val malicious = ByteArrayOutputStream()
        ZipOutputStream(malicious).use { zos ->
            zos.putNextEntry(ZipEntry("../escape.txt"))
            zos.write("boom".toByteArray())
            zos.closeEntry()
        }
        assertNotNull(ProjectArchive.read(ByteArrayInputStream(malicious.toByteArray())).error)

        val duplicate = ByteArrayOutputStream()
        ZipOutputStream(duplicate).use { zos ->
            zos.putNextEntry(ZipEntry("dir\\same.txt"))
            zos.write("x".toByteArray())
            zos.closeEntry()
            zos.putNextEntry(ZipEntry("dir/same.txt"))
            zos.write("y".toByteArray())
            zos.closeEntry()
        }
        assertNotNull(ProjectArchive.read(ByteArrayInputStream(duplicate.toByteArray())).error)

        val binary = ByteArrayOutputStream()
        ZipOutputStream(binary).use { zos ->
            zos.putNextEntry(ZipEntry("bin.dat"))
            zos.write(byteArrayOf(0, 1, 2, 3))
            zos.closeEntry()
        }
        assertNotNull(ProjectArchive.read(ByteArrayInputStream(binary.toByteArray())).error)
    }

    // ---------- Screen share & understanding ----------

    @Test
    fun screenSharePolicyAllowsOnlyExactDurationsAndFormatsTime() {
        assertEquals(120, ScreenSharePolicy.DEFAULT_DURATION_SEC)
        assertEquals(setOf(120, 300, 600), ScreenSharePolicy.ALLOWED_DURATIONS)
        assertEquals(120, ScreenSharePolicy.normalizeDurationSeconds(999))
        assertEquals(600, ScreenSharePolicy.normalizeDurationSeconds(600))
        assertEquals("2:00", ScreenSharePolicy.formatRemaining(120))
        assertEquals("0:15", ScreenSharePolicy.formatRemaining(15))
        assertEquals("0:00", ScreenSharePolicy.formatRemaining(-5))
    }

    private class FakeVisionProvider(
        override val capabilities: ProviderCapabilities = ProviderCapabilities(
            text = true, streaming = false, toolCalls = false, structuredOutput = false,
            vision = true, audioInput = false, tts = false, stt = false, searchGrounding = false
        )
    ) : AiProvider {
        var calls = 0
        var result: (String) -> ProviderResult<String> = { ProviderResult.Success("A settings screen") }
        override val providerId = "fake"
        override val displayName = "Fake Vision"
        override val defaultModelId = "fake-vision"
        override val privacyPolicyUrl = "https://example.invalid/privacy"
        override suspend fun validateKey(apiKey: String): ProviderResult<Unit> = ProviderResult.Success(Unit)
        override suspend fun generateText(apiKey: String, modelId: String, prompt: String, systemInstruction: String?): ProviderResult<String> =
            ProviderResult.Failure(ProviderError(ProviderErrorCode.INVALID_REQUEST, "not used"))
        override suspend fun generateWithImage(apiKey: String, modelId: String, prompt: String, imageJpeg: ByteArray, systemInstruction: String?): ProviderResult<String> {
            calls++
            return result(prompt)
        }
    }

    @Test
    fun screenUnderstandingThrottlesSingleFlightAndHonoursSessionStop() = runBlocking {
        var now = 10_000L
        val provider = FakeVisionProvider()
        val manager = ScreenUnderstandingManager(provider, minIntervalMs = 1_000L, now = { now })
        assertEquals(ScreenAnalysisResult.Skipped, manager.analyze(byteArrayOf(1), "key", "model"))
        manager.setSessionActive(true)
        val noKey = manager.analyze(byteArrayOf(1), null, "model")
        assertTrue(noKey is ScreenAnalysisResult.Failure)
        assertEquals(0, provider.calls)

        val first = manager.analyze(byteArrayOf(1), "key", "model")
        assertTrue(first is ScreenAnalysisResult.Success)
        assertEquals("A settings screen", (first as ScreenAnalysisResult.Success).description)
        assertEquals(1, provider.calls)
        assertEquals(ScreenAnalysisResult.Skipped, manager.analyze(byteArrayOf(1), "key", "model"))
        now += 1_001L
        assertTrue(manager.analyze(byteArrayOf(1), "key", "model") is ScreenAnalysisResult.Success)
        assertEquals(2, provider.calls)
        manager.setSessionActive(false)
        now += 5_000L
        assertEquals(ScreenAnalysisResult.Skipped, manager.analyze(byteArrayOf(1), "key", "model"))
        assertEquals(2, provider.calls)
    }

    @Test
    fun screenUnderstandingReportsVisionUnsupported() = runBlocking {
        val provider = FakeVisionProvider(
            capabilities = ProviderCapabilities(true, false, false, false, false, false, false, false, false)
        )
        val manager = ScreenUnderstandingManager(provider)
        manager.setSessionActive(true)
        val result = manager.analyze(byteArrayOf(1), "key", "model")
        assertTrue(result is ScreenAnalysisResult.Failure)
        assertTrue((result as ScreenAnalysisResult.Failure).message.contains("vision"))
    }

    // ---------- Accessibility safety & allowlist ----------

    @Test
    fun accessibilityGateEnforcesServiceAllowlistAndRestrictedApps() {
        val allow = setOf("com.whatsapp", "com.android.chrome")
        assertNotNull(AccessibilitySafety.gate("com.whatsapp", allow, serviceEnabled = false))
        assertNotNull(AccessibilitySafety.gate("com.bank.app", allow + "com.bank.app", true))
        assertNotNull(AccessibilitySafety.gate("com.other.app", allow, true))
        assertNotNull(AccessibilitySafety.gate(null, allow, true))
        assertNull(AccessibilitySafety.gate("com.whatsapp", allow, true))
        assertTrue(AccessibilitySafety.isRestrictedPackage("com.example.payment"))
        assertFalse(AccessibilitySafety.isRestrictedPackage("com.android.chrome"))
        assertFalse(AccessibilitySafety.isRestrictedPackage(null))
    }

    @Test
    fun allowlistPolicyNormalizesAndValidates() {
        assertEquals(setOf("a.b", "c.d"), AllowlistPolicy.parse(" a.b ,, c.d , a.b "))
        assertEquals("a.b,c.d", AllowlistPolicy.normalize("c.d,a.b,a.b"))
        assertTrue(AllowlistPolicy.isAllowed(setOf("a.b"), "a.b"))
        assertFalse(AllowlistPolicy.isAllowed(setOf("a.b"), null))
        assertFalse(AllowlistPolicy.isAllowed(emptySet(), "a.b"))
    }

    // ---------- Urdu voice identity ----------

    @Test
    fun urduVoiceIdentityAppliesFirstPersonGenderAndLeavesThirdPersonAlone() {
        val masculine = UrduVoiceIdentity(UrduGender.MASCULINE)
        val feminine = UrduVoiceIdentity(UrduGender.FEMININE)
        assertEquals("میں کر رہا ہوں۔", masculine.transform("میں کر رہی ہوں۔"))
        assertEquals("میں کر رہی ہوں۔", feminine.transform("میں کر رہا ہوں۔"))
        assertEquals("میں کروں گا۔", masculine.transform("میں کروں گی۔"))
        assertEquals("میں کروں گی۔", feminine.transform("میں کروں گا۔"))
        val thirdPerson = "وہ جا رہی ہے۔"
        assertEquals(thirdPerson, masculine.transform(thirdPerson))
        assertEquals(thirdPerson, feminine.transform(thirdPerson))
        val english = "I am going."
        assertEquals(english, feminine.transformIfNeeded(english))
        assertEquals("neutral", UrduVoiceIdentity.fromPreference(null).gender.name.lowercase())
        assertEquals(UrduGender.FEMININE, UrduVoiceIdentity.fromPreference("feminine").gender)
        assertEquals("Puck", UrduVoiceIdentity.voiceNameFor("masculine"))
        assertEquals("Kore", UrduVoiceIdentity.voiceNameFor("neutral"))
        assertTrue(UrduVoiceIdentity(UrduGender.NEUTRAL).transform("میں کر رہی ہوں۔") == "میں کر رہی ہوں۔")
    }

    // ---------- Performance formatting ----------

    @Test
    fun performanceSnapshotReportIsHonestAndFormatsUnits() {
        assertEquals("unavailable", PerformanceFormat.formatBytes(-1))
        assertEquals("1.0 KB", PerformanceFormat.formatBytes(1024))
        assertEquals("1.0 MB", PerformanceFormat.formatBytes(1024 * 1024))
        assertEquals("1m 1s", PerformanceFormat.formatDuration(61_000))
        assertEquals("1h 0m 0s", PerformanceFormat.formatDuration(3_600_000))
        val snapshot = PerformanceSnapshot(
            pssKb = 1024, rssKb = -1, nativeHeapKb = 512, javaHeapKb = 512,
            cpuCores = 4, lowRamDevice = false, maxMemoryClassMb = 128, uptimeMs = 61_000,
            storage = StorageBreakdown(100, 200, 300, 600, -1, 1024),
            battery = BatterySnapshot(55, false, 31.5f, 4000, "good", false, true)
        )
        val report = snapshot.report()
        assertTrue(report.contains("PSS: 1.0 MB"))
        assertTrue(report.contains("RSS: unavailable"))
        assertTrue(report.contains("Battery: 55%"))
        assertTrue(report.contains("health=good"))
        assertTrue(report.contains("free unavailable"))
    }

    // ---------- Screen policy already covered; helper for filesystem cleanup ----------
    @Suppress("unused")
    private fun File.tempDir(prefix: String): File = Files.createTempDirectory(prefix).toFile()
}
