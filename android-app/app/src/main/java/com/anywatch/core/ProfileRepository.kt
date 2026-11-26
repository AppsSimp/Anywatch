package com.anywatch.core

import android.content.Context
import android.util.Log
import io.ktor.client.HttpClient
import io.ktor.client.engine.cio.CIO
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ProfileRepository(
    private val context: Context,
    private val settings: AnywatchSettings
) {
    private val cacheDir = File(context.filesDir, "profiles").apply { mkdirs() }
    private val bundledFiles = listOf("youtube.json", "kinopoisk.json", "browser_generic.json")

    private val _profiles = MutableStateFlow<List<AppProfile>>(emptyList())
    val profiles: StateFlow<List<AppProfile>> = _profiles.asStateFlow()

    private var refreshJob: Job? = null

    private val httpClient = HttpClient(CIO) {
        install(HttpTimeout) {
            connectTimeoutMillis = 5000
            requestTimeoutMillis = 10000
        }
    }

    fun initialize(scope: CoroutineScope) {
        loadProfilesFromDiskOrAssets()
        refreshJob?.cancel()
        refreshJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val now = System.currentTimeMillis()
                val elapsed = now - settings.lastProfileRefreshMs
                if (elapsed >= REFRESH_INTERVAL_MS) {
                    refreshFromRemote()
                }
                delay(CHECK_INTERVAL_MS)
            }
        }
    }

    fun stop() {
        refreshJob?.cancel()
        refreshJob = null
        httpClient.close()
    }

    private fun loadProfilesFromDiskOrAssets() {
        val loaded = mutableListOf<AppProfile>()
        for (fileName in bundledFiles) {
            val cachedFile = File(cacheDir, fileName)
            val rawJson = if (cachedFile.exists()) {
                cachedFile.readText(Charsets.UTF_8)
            } else {
                context.assets.open("profiles/$fileName").bufferedReader(Charsets.UTF_8).use {
                    val text = it.readText()
                    cachedFile.writeText(text, Charsets.UTF_8)
                    text
                }
            }
            runCatching {
                ProtocolConstants.json.decodeFromString<AppProfile>(rawJson)
            }.onSuccess { loaded.add(it) }
                .onFailure { Log.w(TAG, "Failed to parse profile $fileName: ${it.message}") }
        }
        _profiles.value = loaded
    }

    suspend fun refreshFromRemote(): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val baseUrl = settings.profileRepoBaseUrl.trimEnd('/')
            var updatedCount = 0
            for (fileName in bundledFiles) {
                val url = "$baseUrl/$fileName"
                val response = httpClient.get(url)
                if (response.status.isSuccess()) {
                    val body = response.bodyAsText()
                    // Validate JSON against AppProfile before persisting
                    ProtocolConstants.json.decodeFromString<AppProfile>(body)
                    File(cacheDir, fileName).writeText(body, Charsets.UTF_8)
                    updatedCount++
                }
            }
            if (updatedCount > 0) {
                settings.lastProfileRefreshMs = System.currentTimeMillis()
                loadProfilesFromDiskOrAssets()
            }
            updatedCount
        }
    }

    fun findByAppIdOrPackage(appIdOrPackage: String): AppProfile? {
        return _profiles.value.firstOrNull { profile ->
            profile.app_id == appIdOrPackage ||
                profile.package_android == appIdOrPackage ||
                profile.package_tv == appIdOrPackage
        }
    }

    fun findByUrl(url: String): AppProfile? {
        val lower = url.lowercase()
        return _profiles.value.firstOrNull { profile ->
            profile.web_domains.any { domain -> domain != "*" && lower.contains(domain.lowercase()) }
        } ?: _profiles.value.firstOrNull { it.web_domains.contains("*") }
    }

    companion object {
        private const val TAG = "ProfileRepository"
        private const val REFRESH_INTERVAL_MS = 24L * 60L * 60L * 1000L
        private const val CHECK_INTERVAL_MS = 60L * 60L * 1000L
    }
}
