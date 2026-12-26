package com.rykersoft.appmanager.entitlements

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HyperscribeProviderKeysTest {
    @Test fun `desktop and mobile administration share one provider record`() {
        val mobile = "com.rykersoft.hyperscribemobile"
        assertEquals(mobile, providerKeyPackage("com.rykersoft.hyperscribedesktop"))
        assertEquals(mobile, providerKeyPackage(mobile))
        assertEquals("other.app", providerKeyPackage("other.app"))
    }

    @Test fun `hyperscribe, index assistant, and informant manifests include voicehouse and scribehouse fields`() {
        val expectedShared = setOf("voicehouseConnection", "scribehouseUrl", "scribehouseApiKey")
        val hyperscribeNames = HYPERSCRIBE_CREDENTIAL_FIELDS.map(AdminCredentialField::field).toSet()
        val indexAssistantNames = INDEX_ASSISTANT_CREDENTIAL_FIELDS.map(AdminCredentialField::field).toSet()
        val informantNames = AiUnlockPackages.INFORMANT_CREDENTIAL_FIELDS.map(AdminCredentialField::field).toSet()

        assertTrue(hyperscribeNames.containsAll(expectedShared))
        assertTrue(indexAssistantNames.containsAll(expectedShared))
        assertTrue(informantNames.containsAll(expectedShared))
        HYPERSCRIBE_CREDENTIAL_FIELDS.filter { it.field in expectedShared }.forEach {
            assertFalse("${it.field} should be optional", it.required)
        }
        INDEX_ASSISTANT_CREDENTIAL_FIELDS.filter { it.field in expectedShared }.forEach {
            assertFalse("${it.field} should be optional", it.required)
        }
        AiUnlockPackages.INFORMANT_CREDENTIAL_FIELDS.filter { it.field in expectedShared }.forEach {
            assertFalse("${it.field} should be optional", it.required)
        }
        val yoinkFields = SHARED_SPEECH_CAPABILITY_ADDITIONS["com.rykersoft.yoink"].orEmpty()
        assertTrue(yoinkFields.map(AdminCredentialField::field).toSet().containsAll(expectedShared))
        yoinkFields.filter { it.field in expectedShared }.forEach {
            assertFalse("${it.field} should be optional for yoink", it.required)
        }
    }

    @Test fun `manifest merge adds missing fields without stripping existing custom firestore fields`() {
        val existingFromFirestore = listOf(
            AdminCredentialField("gemini", "Custom Gemini Label", "gemini", required = false),
            AdminCredentialField("openai", "OpenAI API key", "openai", required = false),
            AdminCredentialField("customProvider", "Custom endpoint key", "custom", required = false)
        )

        assertFalse(hasAllDeclaredFields(existingFromFirestore, HYPERSCRIBE_CREDENTIAL_FIELDS))

        val merged = mergeCredentialFields(existingFromFirestore, HYPERSCRIBE_CREDENTIAL_FIELDS)
        val mergedNames = merged.map(AdminCredentialField::field)

        assertEquals(mergedNames.distinct(), mergedNames)
        assertTrue("custom field must survive merge", "customProvider" in mergedNames)
        assertEquals("Custom Gemini Label", merged.first { it.field == "gemini" }.label)
        assertTrue(hasAllDeclaredFields(merged, HYPERSCRIBE_CREDENTIAL_FIELDS))
        assertTrue("voicehouseConnection" in mergedNames)
        assertTrue("scribehouseUrl" in mergedNames)
        assertTrue("scribehouseApiKey" in mergedNames)
    }

    @Test fun `parseCredentialFields tolerates missing optional properties and skips malformed entries`() {
        val parsed = parseCredentialFields(
            listOf(
                mapOf("field" to "voicehouseConnection", "label" to "Story Engine code", "provider" to "voicehouse", "required" to false),
                mapOf("field" to "customKey"),
                mapOf("field" to "   "),
                "not-a-map"
            )
        )

        assertEquals(2, parsed.size)
        assertEquals(AdminCredentialField("voicehouseConnection", "Story Engine code", "voicehouse", false), parsed[0])
        assertEquals(AdminCredentialField("customKey", "customKey", "customKey", true), parsed[1])
    }

    @Test fun `shared speech capability payload only includes firestore-rule-allowed keys`() {
        val merged = mergeCredentialFields(
            listOf(AdminCredentialField("gemini", "Gemini", "gemini", required = false)),
            SHARED_SPEECH_CAPABILITY_ADDITIONS.getValue("com.rykersoft.yoink")
        )
        val payload = buildSharedSpeechCapabilityPayload(
            packageId = "com.rykersoft.yoink",
            existingDisplayName = "  ",
            existingProviderModel = null,
            existingProviderKeysPackage = "  ",
            mergedFields = merged,
            updatedAt = "server-ts"
        )

        assertTrue(ALLOWED_APP_CAPABILITY_KEYS.containsAll(payload.keys))
        assertEquals("com.rykersoft.yoink", payload["packageName"])
        assertEquals(AiUnlockPackages.displayName("com.rykersoft.yoink"), payload["displayName"])
        assertEquals(true, payload["proEnabled"])
        assertEquals("trusted-family", payload["providerModel"])
        assertFalse("blank providerKeysPackage should be omitted", payload.containsKey("providerKeysPackage"))

        val withSharedPkg = buildSharedSpeechCapabilityPayload(
            packageId = "com.rykersoft.yoink",
            existingDisplayName = "Yoink",
            existingProviderModel = "custom-model",
            existingProviderKeysPackage = " com.rykersoft.shared ",
            mergedFields = merged,
            updatedAt = "server-ts"
        )
        assertTrue(ALLOWED_APP_CAPABILITY_KEYS.containsAll(withSharedPkg.keys))
        assertEquals("Yoink", withSharedPkg["displayName"])
        assertEquals("custom-model", withSharedPkg["providerModel"])
        assertEquals("com.rykersoft.shared", withSharedPkg["providerKeysPackage"])
    }
}
