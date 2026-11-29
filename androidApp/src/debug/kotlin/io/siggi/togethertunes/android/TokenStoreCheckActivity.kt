package io.siggi.togethertunes.android

import android.app.Activity
import android.os.Bundle
import android.util.Log
import io.siggi.togethertunes.shared.auth.AndroidTokenStore
import io.siggi.togethertunes.shared.auth.TokenStorageKind
import kotlinx.coroutines.runBlocking
import java.io.File
import java.util.UUID

/**
 * Debug builds only: checks the Android Keystore-backed token store on a device or emulator, where the Keystore
 * exists (host tests have none). Run it with
 * `adb shell am start -W -n io.siggi.togethertunes/io.siggi.togethertunes.android.TokenStoreCheckActivity`
 * and read `adb logcat -d -s TokenStoreCheck` (one line: `OK …` or `FAILED …`). It uses random server ids and
 * deletes what it stored.
 */
class TokenStoreCheckActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Thread {
            val result = try {
                runBlocking { check() }
                "OK"
            } catch (e: Throwable) {
                "FAILED $e"
            }
            Log.i(TAG, "$result (API ${android.os.Build.VERSION.SDK_INT})") // not-ui
            runOnUiThread { finish() }
        }.start()
    }

    private suspend fun check() {
        val server = "check-" + UUID.randomUUID() // not-ui
        val other = "check-" + UUID.randomUUID() // not-ui
        val store = AndroidTokenStore.create(this)
        try {
            expect(store.kind == TokenStorageKind.SYSTEM, "kind") // not-ui
            expect(store.get(server, "alice") == null, "empty at first") // not-ui
            store.put(server, "alice", "plaintext-token-one") // not-ui
            store.put(server, "alice", "plaintext-token-two") // not-ui
            store.put(server, "bob", "token-bob") // not-ui
            store.put(other, "alice", "token-other") // not-ui
            expect(store.get(server, "alice") == "plaintext-token-two", "put replaces") // not-ui

            val file = File(noBackupFilesDir, "tokens.json") // not-ui
            expect(file.exists() && "plaintext-token" !in file.readText(), "file holds only ciphertext") // not-ui
            // A new store object (as after an app restart) decrypts with the Keystore key.
            expect(AndroidTokenStore.create(this).get(server, "alice") == "plaintext-token-two", "persists") // not-ui

            store.delete(server, "alice") // not-ui
            expect(store.get(server, "alice") == null, "delete") // not-ui
            expect(store.get(server, "bob") == "token-bob", "delete keeps other accounts") // not-ui
            store.deleteServer(server)
            expect(store.get(server, "bob") == null, "deleteServer") // not-ui
            expect(store.get(other, "alice") == "token-other", "deleteServer keeps other servers") // not-ui
        } finally {
            store.deleteServer(server)
            store.deleteServer(other)
        }
    }

    private fun expect(condition: Boolean, what: String) {
        if (!condition) throw AssertionError(what)
    }

    private companion object {
        const val TAG = "TokenStoreCheck" // not-ui
    }
}
