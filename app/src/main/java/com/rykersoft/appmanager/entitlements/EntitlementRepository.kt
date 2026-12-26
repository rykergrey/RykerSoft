package com.rykersoft.appmanager.entitlements

import android.content.Context
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthUserCollisionException
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.auth.GoogleAuthProvider
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.tasks.await

internal fun providerKeyPackage(packageId: String): String = when (packageId) {
    "com.rykersoft.hyperscribedesktop" -> "com.rykersoft.hyperscribemobile"
    else -> packageId
}

internal val HYPERSCRIBE_CREDENTIAL_FIELDS: List<AdminCredentialField> = listOf(
    AdminCredentialField("gemini", "Google Gemini API key", "gemini", required = false),
    AdminCredentialField("openai", "OpenAI API key", "openai", required = false),
    AdminCredentialField("groq", "Groq API key", "groq", required = false),
    AdminCredentialField("elevenlabs", "ElevenLabs API key", "elevenlabs", required = false),
    AdminCredentialField("voicehouseConnection", "Story Engine connection code", "voicehouse", required = false),
    AdminCredentialField("scribehouseUrl", "ScribeHouse URL", "scribehouse", required = false),
    AdminCredentialField("scribehouseApiKey", "ScribeHouse API key", "scribehouse", required = false)
)

internal val INDEX_ASSISTANT_CREDENTIAL_FIELDS: List<AdminCredentialField> = HYPERSCRIBE_CREDENTIAL_FIELDS

internal val SHARED_VOICEHOUSE_AND_SCRIBEHOUSE_FIELDS: List<AdminCredentialField> = listOf(
    AdminCredentialField("voicehouseConnection", "Story Engine connection code", "voicehouse", required = false),
    AdminCredentialField("scribehouseUrl", "ScribeHouse URL", "scribehouse", required = false),
    AdminCredentialField("scribehouseApiKey", "ScribeHouse API key", "scribehouse", required = false)
)

internal val SHARED_SCRIBEHOUSE_FIELDS: List<AdminCredentialField> = listOf(
    AdminCredentialField("scribehouseUrl", "ScribeHouse URL", "scribehouse", required = false),
    AdminCredentialField("scribehouseApiKey", "ScribeHouse API key", "scribehouse", required = false)
)

internal val SHARED_SPEECH_CAPABILITY_ADDITIONS: Map<String, List<AdminCredentialField>> = linkedMapOf(
    "com.rykersoft.superthinking" to SHARED_VOICEHOUSE_AND_SCRIBEHOUSE_FIELDS,
    "com.superstorycraft.ing" to listOf(
        AdminCredentialField("groq", "Groq API key", "groq", required = false)
    ) + SHARED_VOICEHOUSE_AND_SCRIBEHOUSE_FIELDS,
    "com.rykersoft.bettertracking" to SHARED_SCRIBEHOUSE_FIELDS,
    "com.rykersoft.photocrafting" to SHARED_SCRIBEHOUSE_FIELDS,
    "com.rykersoft.yoink" to SHARED_VOICEHOUSE_AND_SCRIBEHOUSE_FIELDS,
    "com.rykersoft.fieldrecorder" to SHARED_SCRIBEHOUSE_FIELDS
)

internal fun parseCredentialFields(raw: Any?): List<AdminCredentialField> =
    (raw as? List<*>)
        .orEmpty()
        .mapNotNull { entry ->
            val map = entry as? Map<*, *> ?: return@mapNotNull null
            val field = (map["field"] as? String)?.trim()?.takeIf(String::isNotBlank) ?: return@mapNotNull null
            AdminCredentialField(
                field = field,
                label = (map["label"] as? String).orEmpty().ifBlank { field },
                provider = (map["provider"] as? String).orEmpty().ifBlank { field },
                required = map["required"] as? Boolean ?: true
            )
        }

/**
 * Merges declared manifest fields into the existing Firestore field list without stripping any
 * custom fields already stored in Firestore.
 */
internal fun mergeCredentialFields(
    existing: List<AdminCredentialField>,
    declared: List<AdminCredentialField>
): List<AdminCredentialField> {
    val merged = LinkedHashMap<String, AdminCredentialField>()
    existing.forEach { field -> merged.putIfAbsent(field.field, field) }
    declared.forEach { field -> merged.putIfAbsent(field.field, field) }
    return merged.values.toList()
}

internal fun hasAllDeclaredFields(
    existing: List<AdminCredentialField>,
    declared: List<AdminCredentialField>
): Boolean {
    val existingNames = existing.mapTo(hashSetOf(), AdminCredentialField::field)
    return declared.all { it.field in existingNames }
}

private fun AdminCredentialField.toFirestoreMap(): Map<String, Any> = mapOf(
    "field" to field,
    "label" to label,
    "provider" to provider,
    "required" to required
)

internal val ALLOWED_APP_CAPABILITY_KEYS: Set<String> = setOf(
    "packageName",
    "displayName",
    "proEnabled",
    "providerModel",
    "credentialFields",
    "providerKeysPackage",
    "updatedAt"
)

internal fun buildSharedSpeechCapabilityPayload(
    packageId: String,
    existingDisplayName: String?,
    existingProviderModel: String?,
    existingProviderKeysPackage: String?,
    mergedFields: List<AdminCredentialField>,
    updatedAt: Any = FieldValue.serverTimestamp()
): Map<String, Any> {
    val payload = linkedMapOf<String, Any>(
        "packageName" to packageId,
        "displayName" to existingDisplayName?.trim().orEmpty().ifBlank { AiUnlockPackages.displayName(packageId) },
        "proEnabled" to true,
        "providerModel" to existingProviderModel?.trim().orEmpty().ifBlank { "trusted-family" },
        "credentialFields" to mergedFields.map(AdminCredentialField::toFirestoreMap),
        "updatedAt" to updatedAt
    )
    existingProviderKeysPackage?.trim()?.takeIf(String::isNotBlank)?.let { sharedPkg ->
        payload["providerKeysPackage"] = sharedPkg
    }
    return payload
}

private const val ADMIN_EMAIL = "heavensounds@gmail.com"

data class HubAccountState(
    val configured: Boolean,
    val googleConfigured: Boolean,
    val user: FirebaseUser?,
    val email: String?,
    val hasGoogleProvider: Boolean = false,
    val hasPasswordProvider: Boolean = false,
    val entitlements: Map<String, Boolean> = emptyMap(),
    val isAdmin: Boolean = false
)

data class AdminManagedUser(
    val uid: String,
    val email: String,
    val displayName: String = "",
    val createdAtMillis: Long? = null,
    val entitlements: Map<String, Boolean> = emptyMap()
)

data class AdminCredentialField(
    val field: String,
    val label: String,
    val provider: String,
    val required: Boolean = true
)

data class AdminManagedApp(
    val packageId: String,
    val displayName: String,
    val credentialFields: List<AdminCredentialField> = emptyList(),
    val configuredFields: Set<String> = emptySet()
)

class EntitlementRepository(private val context: Context) {

    fun isConfigured(): Boolean = RykerSoftFirebase.isConfigured()

    fun isGoogleConfigured(): Boolean = RykerSoftFirebase.isGoogleConfigured()

    fun isAdminEmail(email: String?): Boolean = email?.lowercase() == ADMIN_EMAIL.lowercase()

    fun accountState(): Flow<HubAccountState> = callbackFlow {
        if (!RykerSoftFirebase.ensureInitialized(context)) {
            trySend(
                HubAccountState(
                    configured = false,
                    googleConfigured = false,
                    user = null,
                    email = null
                )
            )
            awaitClose { }
            return@callbackFlow
        }

        val auth = RykerSoftFirebase.auth(context)!!
        val db = RykerSoftFirebase.db(context)!!
        var entitlementReg: ListenerRegistration? = null

        fun listenEntitlements(user: FirebaseUser?) {
            entitlementReg?.remove()
            entitlementReg = null
            if (user == null) {
                trySend(
                    HubAccountState(
                        configured = true,
                        googleConfigured = RykerSoftFirebase.isGoogleConfigured(),
                        user = null,
                        email = null,
                        isAdmin = false
                    )
                )
                return
            }
            val isAdmin = isAdminEmail(user.email)
            val providers = user.providerData.map { it.providerId }.toSet()
            val doc = db.collection("users").document(user.uid)
                .collection("entitlements").document("apps")
            entitlementReg = doc.addSnapshotListener { snap, error ->
                if (error != null) {
                    trySend(
                        HubAccountState(
                            configured = true,
                            googleConfigured = RykerSoftFirebase.isGoogleConfigured(),
                            user = user,
                            email = user.email,
                            hasGoogleProvider = GoogleAuthProvider.PROVIDER_ID in providers,
                            hasPasswordProvider = "password" in providers,
                            isAdmin = isAdmin,
                            entitlements = emptyMap()
                        )
                    )
                    return@addSnapshotListener
                }
                val map = mutableMapOf<String, Boolean>()
                snap?.data?.forEach { (key, value) ->
                    if (value is Boolean) map[key] = value
                }
                trySend(
                    HubAccountState(
                        configured = true,
                        googleConfigured = RykerSoftFirebase.isGoogleConfigured(),
                        user = user,
                        email = user.email,
                        hasGoogleProvider = GoogleAuthProvider.PROVIDER_ID in providers,
                        hasPasswordProvider = "password" in providers,
                        isAdmin = isAdmin,
                        entitlements = map
                    )
                )
            }
        }

        val authListener = FirebaseAuth.IdTokenListener { firebaseAuth ->
            listenEntitlements(firebaseAuth.currentUser)
        }
        auth.addIdTokenListener(authListener)
        listenEntitlements(auth.currentUser)

        awaitClose {
            auth.removeIdTokenListener(authListener)
            entitlementReg?.remove()
        }
    }.distinctUntilChanged()

    suspend fun listUsersForAdmin(): List<AdminManagedUser> {
        val auth = RykerSoftFirebase.auth(context) ?: return emptyList()
        if (!isAdminEmail(auth.currentUser?.email)) return emptyList()
        val db = RykerSoftFirebase.db(context) ?: return emptyList()

        val usersSnap = db.collection("users").get().await()
        return usersSnap.documents.mapNotNull { userDoc ->
            val uid = userDoc.id
            val email = userDoc.getString("email")?.trim().orEmpty()
                .ifBlank { "Unknown" }
            val entitlementSnap = db.collection("users")
                .document(uid)
                .collection("entitlements")
                .document("apps")
                .get()
                .await()

            val entitlements = mutableMapOf<String, Boolean>()
            entitlementSnap.data?.forEach { (key, value) ->
                if (value is Boolean) entitlements[key] = value
            }
            AdminManagedUser(
                uid = uid,
                email = email,
                displayName = userDoc.getString("displayName").orEmpty(),
                createdAtMillis = userDoc.getTimestamp("createdAt")?.toDate()?.time,
                entitlements = entitlements
            )
        }.sortedWith(
            compareBy<AdminManagedUser> { it.email.lowercase() }.thenBy { it.uid }
        )
    }

    fun observeAdminUserDirectory(): Flow<List<AdminManagedUser>> = callbackFlow {
        val auth = RykerSoftFirebase.auth(context)
        val db = RykerSoftFirebase.db(context)
        if (auth == null || db == null || !isAdminEmail(auth.currentUser?.email)) {
            trySend(emptyList())
            awaitClose { }
            return@callbackFlow
        }
        val registration = db.collection("users").addSnapshotListener { snapshot, error ->
            if (error != null) {
                close(error)
                return@addSnapshotListener
            }
            val users = snapshot?.documents.orEmpty().map { document ->
                AdminManagedUser(
                    uid = document.id,
                    email = document.getString("email").orEmpty().ifBlank { "Unknown" },
                    displayName = document.getString("displayName").orEmpty(),
                    createdAtMillis = document.getTimestamp("createdAt")?.toDate()?.time
                )
            }
            trySend(users)
        }
        awaitClose { registration.remove() }
    }.distinctUntilChanged()

    /** Observe deployed capability metadata, independent of user-directory changes. */
    fun observeProCapabilities(): Flow<Map<String, Boolean>> = callbackFlow {
        val db = RykerSoftFirebase.db(context)
        if (db == null) {
            trySend(emptyMap())
            awaitClose { }
            return@callbackFlow
        }
        val registration = db.collection("appCapabilities").addSnapshotListener { snapshot, error ->
            if (error != null) {
                trySend(emptyMap())
            } else {
                trySend(snapshot?.documents.orEmpty().associate { document ->
                    document.id to (document.get("proEnabled") == true)
                })
            }
        }
        awaitClose { registration.remove() }
    }.distinctUntilChanged()

    suspend fun listAppsForAdmin(): List<AdminManagedApp> {
        requireAdmin()
        val db = RykerSoftFirebase.db(context) ?: throw IllegalStateException("Firestore unavailable.")
        ensureInformantCapabilityManifest()
        ensureHyperscribeCapabilityManifests()
        ensureSharedSpeechCapabilityManifests()
        val capabilityDocs = db.collection("appCapabilities").get().await().documents
        val apps = capabilityDocs.mapNotNull { document ->
            if (document.getBoolean("proEnabled") != true) return@mapNotNull null
            val storedFields = parseCredentialFields(document.get("credentialFields"))
            val requiredShared = SHARED_SPEECH_CAPABILITY_ADDITIONS[document.id]
            val credentialFields = if (requiredShared.isNullOrEmpty()) {
                storedFields
            } else {
                mergeCredentialFields(storedFields, requiredShared)
            }
            val configured = db.collection("providerKeys").document(providerKeyPackage(document.id)).get().await()
                .data.orEmpty()
                .filterValues { it is String && it.isNotBlank() }
                .keys
            AdminManagedApp(
                packageId = document.id,
                displayName = document.getString("displayName").orEmpty().ifBlank {
                    AiUnlockPackages.displayName(document.id)
                },
                credentialFields = credentialFields,
                configuredFields = configured
            )
        }
        if (apps.isNotEmpty()) return apps.sortedBy { it.displayName.lowercase() }
        return AiUnlockPackages.ORDERED.map {
            AdminManagedApp(packageId = it, displayName = AiUnlockPackages.displayName(it))
        }
    }

    /**
     * Keep INFORMANT's provider declaration current without replacing secrets or
     * unrelated manifest fields. The verified administrator is the only client
     * permitted by hub rules to perform this merge.
     */
    private suspend fun ensureInformantCapabilityManifest() {
        requireAdmin()
        val db = RykerSoftFirebase.db(context) ?: throw IllegalStateException("Firestore unavailable.")
        val ref = db.collection("appCapabilities").document(AiUnlockPackages.INFORMANT)
        val current = ref.get().await()
        val existingFields = parseCredentialFields(current.get("credentialFields"))
        if (current.exists() && hasAllDeclaredFields(existingFields, AiUnlockPackages.INFORMANT_CREDENTIAL_FIELDS)) return
        val mergedFields = mergeCredentialFields(existingFields, AiUnlockPackages.INFORMANT_CREDENTIAL_FIELDS)
            .map(AdminCredentialField::toFirestoreMap)

        ref.set(
            mapOf(
                "packageName" to AiUnlockPackages.INFORMANT,
                "displayName" to AiUnlockPackages.displayName(AiUnlockPackages.INFORMANT),
                "proEnabled" to true,
                "providerModel" to "trusted-family",
                "credentialFields" to mergedFields,
                "updatedAt" to FieldValue.serverTimestamp()
            ),
            SetOptions.merge()
        ).await()
    }

    /** Publish Mobile and Desktop trusted-family Pro capability records, preserving custom fields. */
    private suspend fun ensureHyperscribeCapabilityManifests() {
        requireAdmin()
        val db = RykerSoftFirebase.db(context) ?: throw IllegalStateException("Firestore unavailable.")
        val manifests = listOf(
            Triple("com.rykersoft.hyperscribemobile", "Hyperscribe Mobile", HYPERSCRIBE_CREDENTIAL_FIELDS),
            Triple("com.rykersoft.hyperscribedesktop", "Hyperscribe Desktop", HYPERSCRIBE_CREDENTIAL_FIELDS),
            Triple("com.rykersoft.indexassistant", "Operator", INDEX_ASSISTANT_CREDENTIAL_FIELDS)
        )

        for ((packageId, displayName, fields) in manifests) {
            val proEnabled = fields.isNotEmpty()
            val providerModel = if (proEnabled) "trusted-family" else "none"
            val ref = db.collection("appCapabilities").document(packageId)
            val current = ref.get().await()
            val existingFields = parseCredentialFields(current.get("credentialFields"))
            val alreadyCurrent = current.exists() &&
                current.getString("packageName") == packageId &&
                current.getString("displayName") == displayName &&
                current.getBoolean("proEnabled") == proEnabled &&
                current.getString("providerModel") == providerModel &&
                current.getString("providerKeysPackage") == providerKeyPackage(packageId) &&
                hasAllDeclaredFields(existingFields, fields)
            if (alreadyCurrent) continue

            val mergedFields = mergeCredentialFields(existingFields, fields)
                .map(AdminCredentialField::toFirestoreMap)
            ref.set(
                mapOf(
                    "packageName" to packageId,
                    "displayName" to displayName,
                    "proEnabled" to proEnabled,
                    "providerModel" to providerModel,
                    "providerKeysPackage" to providerKeyPackage(packageId),
                    "credentialFields" to mergedFields,
                    "updatedAt" to FieldValue.serverTimestamp()
                ),
                SetOptions.merge()
            ).await()
        }
    }

    /** Ensure Story Engine and ScribeHouse fields exist on already-registered Pro apps without clobbering existing fields. */
    private suspend fun ensureSharedSpeechCapabilityManifests() {
        requireAdmin()
        val db = RykerSoftFirebase.db(context) ?: throw IllegalStateException("Firestore unavailable.")
        for ((packageId, requiredFields) in SHARED_SPEECH_CAPABILITY_ADDITIONS) {
            runCatching {
                val ref = db.collection("appCapabilities").document(packageId)
                val current = ref.get().await()
                if (!current.exists() || current.getBoolean("proEnabled") != true) return@runCatching
                val existingFields = parseCredentialFields(current.get("credentialFields"))
                if (hasAllDeclaredFields(existingFields, requiredFields)) return@runCatching
                val mergedFields = mergeCredentialFields(existingFields, requiredFields)
                val payload = buildSharedSpeechCapabilityPayload(
                    packageId = packageId,
                    existingDisplayName = current.getString("displayName"),
                    existingProviderModel = current.getString("providerModel"),
                    existingProviderKeysPackage = current.getString("providerKeysPackage"),
                    mergedFields = mergedFields
                )
                ref.set(payload).await()
            }.onFailure { error ->
                if (error is CancellationException) throw error
            }
        }
    }

    suspend fun setProviderKeys(packageId: String, values: Map<String, String>) {
        requireAdmin()
        val db = RykerSoftFirebase.db(context) ?: throw IllegalStateException("Firestore unavailable.")
        val capability = db.collection("appCapabilities").document(packageId).get().await()
        if (!capability.exists() || capability.getBoolean("proEnabled") != true) {
            throw IllegalArgumentException("No deployed Pro capability manifest exists for $packageId.")
        }
        val storedFields = parseCredentialFields(capability.get("credentialFields"))
        val allowedFields = mergeCredentialFields(
            storedFields,
            SHARED_SPEECH_CAPABILITY_ADDITIONS[packageId].orEmpty()
        ).mapTo(hashSetOf(), AdminCredentialField::field)
        val cleanValues = values.mapValues { it.value.trim() }
            .filterValues { it.isNotBlank() }
        if (cleanValues.isEmpty()) throw IllegalArgumentException("Enter at least one credential value.")
        if (!allowedFields.containsAll(cleanValues.keys)) {
            throw IllegalArgumentException("Credential fields do not match the deployed manifest for $packageId.")
        }
        val update = mutableMapOf<String, Any>()
        update.putAll(cleanValues)
        update["updatedAt"] = FieldValue.serverTimestamp()
        db.collection("providerKeys").document(providerKeyPackage(packageId))
            .set(update, SetOptions.merge())
            .await()
    }

    suspend fun setUserAppProAccess(targetUid: String, packageId: String, enabled: Boolean) {
        val auth = RykerSoftFirebase.auth(context) ?: throw IllegalStateException("Firebase Auth unavailable.")
        if (!isAdminEmail(auth.currentUser?.email)) {
            throw IllegalStateException("Only the RykerSoft administrator can grant pro access.")
        }
        if (targetUid.isBlank()) {
            throw IllegalArgumentException("Missing target user UID.")
        }
        val db = RykerSoftFirebase.db(context) ?: throw IllegalStateException("Firestore unavailable.")
        val capability = db.collection("appCapabilities").document(packageId).get().await()
        if ((!capability.exists() || capability.getBoolean("proEnabled") != true) && packageId !in AiUnlockPackages.ALL) {
            throw IllegalArgumentException("This package does not support pro access: $packageId")
        }
        val targetUserDoc = db.collection("users").document(targetUid).get().await()
        if (!targetUserDoc.exists()) {
            throw IllegalArgumentException("No RykerSoft account exists for UID $targetUid.")
        }
        db.collection("users")
            .document(targetUid)
            .collection("entitlements")
            .document("apps")
            .set(mapOf(packageId to enabled), SetOptions.merge())
            .await()
    }

    suspend fun signInLegacy(email: String, password: String) {
        val auth = requireAuth()
        auth.signInWithEmailAndPassword(email.trim(), password).await()
        ensureUserProfile()
    }

    suspend fun signInWithGoogle(idToken: String) {
        val auth = requireAuth()
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        try {
            auth.signInWithCredential(credential).await()
        } catch (error: FirebaseAuthUserCollisionException) {
            throw IllegalStateException(
                "This email belongs to a legacy RykerSoft account. Use the migration panel, sign in with its password, then link Google.",
                error
            )
        }
        ensureUserProfile()
    }

    suspend fun linkGoogleAccount(idToken: String) {
        val auth = requireAuth()
        val user = auth.currentUser
            ?: throw IllegalStateException("Sign in to the legacy account before linking Google.")
        if (user.providerData.any { it.providerId == GoogleAuthProvider.PROVIDER_ID }) return
        val credential = GoogleAuthProvider.getCredential(idToken, null)
        try {
            user.linkWithCredential(credential).await()
            user.reload().await()
        } catch (error: FirebaseAuthUserCollisionException) {
            throw IllegalStateException(
                "That Google account is already linked to another RykerSoft account. No accounts were merged; contact support to resolve ownership safely.",
                error
            )
        }
        ensureUserProfile()
    }

    suspend fun sendPasswordReset(email: String) {
        if (email.isBlank()) throw IllegalArgumentException("Enter the legacy account email.")
        requireAuth().sendPasswordResetEmail(email.trim()).await()
    }

    fun signOut() {
        RykerSoftFirebase.auth(context)?.signOut()
    }

    private suspend fun ensureUserProfile() {
        val auth = RykerSoftFirebase.auth(context) ?: return
        val user = auth.currentUser ?: return
        val db = RykerSoftFirebase.db(context) ?: return
        val profile = db.collection("users").document(user.uid)
        db.runTransaction { transaction ->
            val existing = transaction.get(profile)
            val values = mutableMapOf<String, Any>(
                "email" to (user.email ?: ""),
                "displayName" to (user.displayName ?: ""),
                "updatedAt" to Timestamp.now()
            )
            if (!existing.exists() || existing.getTimestamp("createdAt") == null) {
                values["createdAt"] = Timestamp.now()
            }
            transaction.set(profile, values, SetOptions.merge())
        }.await()
    }

    private fun requireAdmin() {
        val auth = RykerSoftFirebase.auth(context) ?: throw IllegalStateException("Firebase Auth unavailable.")
        if (!isAdminEmail(auth.currentUser?.email)) {
            throw IllegalStateException("Only the RykerSoft administrator can perform this operation.")
        }
    }

    private fun requireAuth(): FirebaseAuth {
        if (!RykerSoftFirebase.ensureInitialized(context)) {
            throw IllegalStateException("Add RykerSoft Firebase keys to .env (see firebase/SEED.md).")
        }
        return RykerSoftFirebase.auth(context)
            ?: throw IllegalStateException("Firebase Auth unavailable.")
    }
}
