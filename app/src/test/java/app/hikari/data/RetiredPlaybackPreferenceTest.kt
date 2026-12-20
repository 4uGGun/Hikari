package app.hikari.data

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class RetiredPlaybackPreferenceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun upgradeAndBackupIgnoreTheRetiredKeyWithoutResettingOtherSettings() = runBlocking {
        val files = folder.newFolder()
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir() = files
        }
        val legacyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val currentScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            withTimeout(15_000L) {
                val legacy = PreferenceDataStoreFactory.create(scope = legacyScope) {
                    context.preferencesDataStoreFile("settings")
                }
                legacy.edit {
                    it[stringPreferencesKey("player_engine")] = "mpv"
                    it[intPreferencesKey("resize_mode")] = 1
                }
                checkNotNull(legacyScope.coroutineContext[Job]).cancelAndJoin()

                val repo = SettingsRepository(context, currentScope)
                repo.awaitLoaded()
                assertEquals(1, repo.current.resizeMode)
                assertFalse("retired key must not leave the device in a backup",
                    "player_engine" in repo.exportJson())

                val backup = buildJsonObject {
                    put("player_engine", buildJsonObject { put("t", "string"); put("v", "mpv") })
                    put("resize_mode", buildJsonObject { put("t", "int"); put("v", 2) })
                }
                assertEquals(1, repo.importJson(backup))
                assertEquals(2, repo.state.first { it.resizeMode == 2 }.resizeMode)
                assertFalse("player_engine" in repo.exportJson())
            }
        } finally {
            legacyScope.cancel()
            currentScope.cancel()
        }
    }
}
