package com.mobiagent.ai

import android.speech.SpeechRecognizer
import com.mobiagent.ai.accessibility.AccessibilitySafety
import com.mobiagent.ai.agent.ApprovalNotifier
import com.mobiagent.ai.apps.AppDiscoveryLogic
import com.mobiagent.ai.apps.AppFilterMode
import com.mobiagent.ai.apps.LaunchableApp
import com.mobiagent.ai.data.AllowlistPolicy
import com.mobiagent.ai.service.AssistantForegroundService
import com.mobiagent.ai.service.ScreenCaptureForegroundService
import com.mobiagent.ai.session.ConversationSessionManager
import com.mobiagent.ai.tools.OpenAppTool
import com.mobiagent.ai.voice.VoiceController
import com.mobiagent.ai.wake.WakeWordMatcher
import com.mobiagent.ai.wake.WakeWordModelProvisioner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class V2FullAuditRepairTest {

    @Test
    fun wakeWordMatcherMatchesTrailingPhraseAndRespectsWordBoundaries() {
        assertTrue(WakeWordMatcher.matches("okay hey mobi"))
        assertTrue(WakeWordMatcher.matches("um hi moby"))
        assertTrue(WakeWordMatcher.matches("hey mobi please open whatsapp"))
        assertFalse(WakeWordMatcher.matches("hey mobilephone"))
        assertNull(WakeWordMatcher.commandAfterWake("hey mobilephone"))
        assertEquals("open whatsapp", WakeWordMatcher.commandAfterWake("okay hey mobi open whatsapp"))
    }

    @Test
    fun voskSpecRejectsPartialExtractionWithOnlyModelConf() {
        val temp = Files.createTempDirectory("vosk-partial-test").toFile()
        try {
            val confDir = File(temp, "conf").apply { mkdirs() }
            File(confDir, "model.conf").writeText("partial")
            assertFalse(
                "Partial extraction containing only conf/model.conf must be rejected",
                WakeWordModelProvisioner.isModelDirectoryValid(temp, WakeWordModelProvisioner.SPEC)
            )
            // Populate all required files -> valid.
            WakeWordModelProvisioner.SPEC.requiredPaths.forEach { rel ->
                val f = File(temp, rel)
                f.parentFile?.mkdirs()
                f.writeText("ok")
            }
            assertTrue(WakeWordModelProvisioner.isModelDirectoryValid(temp, WakeWordModelProvisioner.SPEC))
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test
    fun sttAndVoiceErrorMessagesHandleLanguageUnavailableAndRemovePttText() {
        val stt12 = ConversationSessionManager.sttErrorMessage(SpeechRecognizer.ERROR_LANGUAGE_NOT_SUPPORTED)
        val stt13 = ConversationSessionManager.sttErrorMessage(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        assertTrue(stt12.contains("language", ignoreCase = true))
        assertTrue(stt13.contains("language", ignoreCase = true))

        val vcTimeout = VoiceController.speechErrorMessage(SpeechRecognizer.ERROR_SPEECH_TIMEOUT)
        assertFalse("PTT text must be removed", vcTimeout.contains("Push to talk", ignoreCase = true))
        val vcLang = VoiceController.speechErrorMessage(SpeechRecognizer.ERROR_LANGUAGE_UNAVAILABLE)
        assertTrue(vcLang.contains("language", ignoreCase = true))
    }

    @Test
    fun appDiscoveryHandlesLargeInventoryDuplicatesAndWhatsAppPastIndex40() {
        val raw = mutableListOf<LaunchableApp>()
        for (i in 1..60) {
            raw += LaunchableApp(label = "App %02d".format(i), packageName = "com.example.app$i")
        }
        // Add WhatsApp (alphabetically past 40!), duplicate WhatsApp entry with raw package label,
        // WhatsApp Business, Chrome, blank label, and self package.
        raw += LaunchableApp(label = "com.whatsapp", packageName = "com.whatsapp")
        raw += LaunchableApp(label = "WhatsApp", packageName = "com.whatsapp")
        raw += LaunchableApp(label = "WhatsApp Business", packageName = "com.whatsapp.w4b")
        raw += LaunchableApp(label = "Chrome", packageName = "com.android.chrome")
        raw += LaunchableApp(label = "  ", packageName = "com.example.blank")
        raw += LaunchableApp(label = "MobiAgent", packageName = "com.mobiagent.ai")

        val discovered = AppDiscoveryLogic.deduplicateAndSort(raw, excludePackage = "com.mobiagent.ai")
        // 60 + com.whatsapp + com.whatsapp.w4b + chrome + blank = 64 (self excluded, duplicate merged)
        assertEquals(64, discovered.size)
        val wa = discovered.single { it.packageName == "com.whatsapp" }
        assertEquals("WhatsApp", wa.label)
        assertTrue(discovered.indexOf(wa) >= 40)
        assertEquals("com.example.blank", discovered.single { it.packageName == "com.example.blank" }.label)
        assertTrue(discovered.none { it.packageName == "com.mobiagent.ai" })

        val allow = setOf("com.whatsapp", "com.android.chrome")
        assertEquals(2, AppDiscoveryLogic.filter(discovered, "", allow, AppFilterMode.SELECTED).size)
        assertEquals(62, AppDiscoveryLogic.filter(discovered, "", allow, AppFilterMode.UNSELECTED).size)
        assertEquals(
            listOf("com.whatsapp", "com.whatsapp.w4b"),
            AppDiscoveryLogic.filter(discovered, "whats", allow, AppFilterMode.ALL).map { it.packageName }
        )
        assertEquals(
            listOf("com.android.chrome"),
            AppDiscoveryLogic.filter(discovered, "android.chrome", allow, AppFilterMode.ALL).map { it.packageName }
        )
    }

    @Test
    fun accessibilityGateDistinguishesDisabledVsNotConnectedVsAllowlist() {
        val allow = setOf("com.whatsapp")

        val disabled = AccessibilitySafety.gate(
            packageName = "com.whatsapp",
            allowlist = allow,
            settingsEnabled = false,
            serviceConnected = false
        )
        assertNotNull(disabled)
        assertTrue(disabled!!.contains("not enabled", ignoreCase = true))

        val enabledNotConnected = AccessibilitySafety.gate(
            packageName = "com.whatsapp",
            allowlist = allow,
            settingsEnabled = true,
            serviceConnected = false
        )
        assertNotNull(enabledNotConnected)
        assertTrue(enabledNotConnected!!.contains("enabled in Settings", ignoreCase = true))
        assertTrue(enabledNotConnected.contains("not connected", ignoreCase = true))

        val notAllowlisted = AccessibilitySafety.gate(
            packageName = "com.example.other",
            allowlist = allow,
            settingsEnabled = true,
            serviceConnected = true
        )
        assertNotNull(notAllowlisted)
        assertTrue(notAllowlisted!!.contains("Apps tab", ignoreCase = true))

        assertNull(
            AccessibilitySafety.gate(
                packageName = "com.whatsapp",
                allowlist = allow,
                settingsEnabled = true,
                serviceConnected = true
            )
        )
    }

    @Test
    fun accessibilitySettingParserMatchesExactComponentNamesOnly() {
        val pkg = "com.mobiagent.ai"
        val cls = "com.mobiagent.ai.accessibility.MobiAccessibilityService"
        assertTrue(AccessibilitySafety.isServiceEnabledInSettingString("$pkg/$cls", pkg, cls))
        assertTrue(AccessibilitySafety.isServiceEnabledInSettingString("com.other/.Svc:$pkg/.accessibility.MobiAccessibilityService", pkg, cls))
        assertFalse(AccessibilitySafety.isServiceEnabledInSettingString("com.evil/com.evil.MobiAccessibilityService", pkg, cls))
        assertFalse(AccessibilitySafety.isServiceEnabledInSettingString(null, pkg, cls))
        assertFalse(AccessibilitySafety.isServiceEnabledInSettingString("", pkg, cls))
    }

    @Test
    fun allowlistPolicySupportsLargePhoneWithoutDroppingWhatsApp() {
        val many = (1..250).map { "com.app.item$it" } + "com.whatsapp"
        val parsed = AllowlistPolicy.parse(many.joinToString(","))
        assertEquals(251, parsed.size)
        assertTrue("com.whatsapp" in parsed)
    }

    @Test
    fun openAppToolIncludesUrduAndWhatsAppBusinessAliases() {
        assertEquals("whatsapp", OpenAppTool.APP_ALIASES["واٹس ایپ"])
        assertEquals("chrome", OpenAppTool.APP_ALIASES["کروم"])
        assertEquals("com.whatsapp.w4b", OpenAppTool.ALLOWED_APPS["whatsapp business"])
    }

    @Test
    fun foregroundAndApprovalNotificationIdsDoNotCollide() {
        val ids = setOf(
            AssistantForegroundService.NOTIFICATION_ID,
            ScreenCaptureForegroundService.NOTIFICATION_ID,
            ApprovalNotifier.NOTIFICATION_ID
        )
        assertEquals("Notification IDs must be unique across services and approvals", 3, ids.size)
    }
}
