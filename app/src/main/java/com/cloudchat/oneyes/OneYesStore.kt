package com.cloudchat.oneyes

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.oneYesDataStore: DataStore<Preferences> by preferencesDataStore(name = "cloudchat_oneyes_config")

data class OneYesConfig(
    val serverUrl: String = "http://192.168.10.66:8890",
    val email: String = "",
    val password: String = "",
    val rememberPassword: Boolean = true,
    val lastSyncTime: Long = 0L,
    val lastSyncVersion: Int = 0
)

class OneYesStore(private val context: Context) {
    private object Keys {
        val SERVER_URL = stringPreferencesKey("server_url")
        val EMAIL = stringPreferencesKey("email")
        val PASSWORD = stringPreferencesKey("password")
        val REMEMBER_PWD = booleanPreferencesKey("remember_pwd")
        val LAST_SYNC_TIME = longPreferencesKey("last_sync_time")
        val LAST_SYNC_VERSION = intPreferencesKey("last_sync_version")
    }

    val config: Flow<OneYesConfig> = context.oneYesDataStore.data.map { p ->
        OneYesConfig(
            serverUrl = p[Keys.SERVER_URL] ?: "http://192.168.10.66:8890",
            email = p[Keys.EMAIL] ?: "",
            password = p[Keys.PASSWORD] ?: "",
            rememberPassword = p[Keys.REMEMBER_PWD] ?: true,
            lastSyncTime = p[Keys.LAST_SYNC_TIME] ?: 0L,
            lastSyncVersion = p[Keys.LAST_SYNC_VERSION] ?: 0
        )
    }

    suspend fun saveCredentials(serverUrl: String, email: String, password: String, rememberPassword: Boolean) {
        context.oneYesDataStore.edit { p ->
            p[Keys.SERVER_URL] = serverUrl.trim().trimEnd('/')
            p[Keys.EMAIL] = email.trim().lowercase()
            p[Keys.REMEMBER_PWD] = rememberPassword
            if (rememberPassword) {
                p[Keys.PASSWORD] = password
            } else {
                p.remove(Keys.PASSWORD)
            }
        }
    }

    suspend fun updateSyncRecord(version: Int, time: Long = System.currentTimeMillis()) {
        context.oneYesDataStore.edit { p ->
            p[Keys.LAST_SYNC_VERSION] = version
            p[Keys.LAST_SYNC_TIME] = time
        }
    }
}
