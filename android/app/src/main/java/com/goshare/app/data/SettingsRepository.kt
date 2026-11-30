package com.goshare.app.data

import android.content.Context
import android.content.SharedPreferences
import com.goshare.app.utils.StoragePermissionHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Single source of truth for all persistent user preferences and configurations.
 * Backed by Android SharedPreferences with reactive StateFlow streams.
 */
class SettingsRepository private constructor(private val context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _serverSettings = MutableStateFlow(loadServerSettings())
    val serverSettings: StateFlow<ServerSettings> = _serverSettings.asStateFlow()

    private val _smbSettings = MutableStateFlow(loadSmbSettings())
    val smbSettings: StateFlow<SmbSettings> = _smbSettings.asStateFlow()

    private val _sftpSettings = MutableStateFlow(loadSftpSettings())
    val sftpSettings: StateFlow<SftpSettings> = _sftpSettings.asStateFlow()

    private val _webdavSettings = MutableStateFlow(loadWebdavSettings())
    val webdavSettings: StateFlow<WebdavSettings> = _webdavSettings.asStateFlow()

    private val _clientSettings = MutableStateFlow(loadClientSettings())
    val clientSettings: StateFlow<ClientSettings> = _clientSettings.asStateFlow()

    private val _savedProfiles = MutableStateFlow(loadSavedProfiles())
    val savedProfiles: StateFlow<List<ServerProfile>> = _savedProfiles.asStateFlow()

    private val _remoteBookmarks = MutableStateFlow(loadRemoteBookmarks())
    val remoteBookmarks: StateFlow<List<RemoteBookmark>> = _remoteBookmarks.asStateFlow()

    private val _quickTileProtocol = MutableStateFlow(loadQuickTileProtocol())
    val quickTileProtocol: StateFlow<String> = _quickTileProtocol.asStateFlow()

    fun loadQuickTileProtocol(): String {
        val raw = prefs.getString(KEY_QUICK_TILE_PROTOCOL, "smb").orEmpty().lowercase()
        return when (raw) {
            "ftp", "sftp", "smb", "webdav" -> raw
            else -> "smb"
        }
    }

    fun updateQuickTileProtocol(protocol: String) {
        val normalized = when (protocol.lowercase()) {
            "ftp", "sftp", "smb", "webdav" -> protocol.lowercase()
            else -> "smb"
        }
        prefs.edit().putString(KEY_QUICK_TILE_PROTOCOL, normalized).apply()
        _quickTileProtocol.value = normalized
    }

    fun loadServerSettings(): ServerSettings {
        val defaultRoot = StoragePermissionHelper.getDefaultRootDirectory(context)
        return ServerSettings(
            port = prefs.getInt(KEY_SERVER_PORT, 2121),
            rootDir = prefs.getString(KEY_SERVER_ROOT_DIR, defaultRoot).orEmpty().ifEmpty { defaultRoot },
            username = prefs.getString(KEY_SERVER_USERNAME, "admin").orEmpty(),
            password = prefs.getString(KEY_SERVER_PASSWORD, "123456").orEmpty(),
            enableFTPS = prefs.getBoolean(KEY_SERVER_ENABLE_FTPS, true),
            anonymousAllowed = prefs.getBoolean(KEY_SERVER_ANON_LOGIN, false),
            readOnly = prefs.getBoolean(KEY_SERVER_READ_ONLY, false),
            bufferSizeKB = prefs.getInt(KEY_SERVER_BUFFER_SIZE_KB, 128),
            idleTimeoutSec = prefs.getInt(KEY_SERVER_INACTIVITY_SEC, 300),
            connectionTimeoutSec = prefs.getInt(KEY_SERVER_CONN_TIMEOUT_SEC, 30),
            pasvPortStart = prefs.getInt(KEY_SERVER_PASV_START, 2122),
            pasvPortEnd = prefs.getInt(KEY_SERVER_PASV_END, 2141),
            disableMLSD = !prefs.getBoolean(KEY_SERVER_MLSD, true),
            deflateCompression = prefs.getBoolean(KEY_SERVER_DEFLATE, false),
            keepCpuAwake = prefs.getBoolean(KEY_SERVER_KEEP_CPU_AWAKE, true),
            keepWifiHighPerf = prefs.getBoolean(KEY_SERVER_KEEP_WIFI_HIGH_PERF, true)
        )
    }

    fun updateServerSettings(newSettings: ServerSettings) {
        prefs.edit()
            .putInt(KEY_SERVER_PORT, newSettings.port)
            .putString(KEY_SERVER_ROOT_DIR, newSettings.rootDir)
            .putString(KEY_SERVER_USERNAME, newSettings.username)
            .putString(KEY_SERVER_PASSWORD, newSettings.password)
            .putBoolean(KEY_SERVER_ENABLE_FTPS, newSettings.enableFTPS)
            .putBoolean(KEY_SERVER_ANON_LOGIN, newSettings.anonymousAllowed)
            .putBoolean(KEY_SERVER_READ_ONLY, newSettings.readOnly)
            .putInt(KEY_SERVER_BUFFER_SIZE_KB, newSettings.bufferSizeKB)
            .putInt(KEY_SERVER_INACTIVITY_SEC, newSettings.idleTimeoutSec)
            .putInt(KEY_SERVER_CONN_TIMEOUT_SEC, newSettings.connectionTimeoutSec)
            .putInt(KEY_SERVER_PASV_START, newSettings.pasvPortStart)
            .putInt(KEY_SERVER_PASV_END, newSettings.pasvPortEnd)
            .putBoolean(KEY_SERVER_MLSD, !newSettings.disableMLSD)
            .putBoolean(KEY_SERVER_DEFLATE, newSettings.deflateCompression)
            .putBoolean(KEY_SERVER_KEEP_CPU_AWAKE, newSettings.keepCpuAwake)
            .putBoolean(KEY_SERVER_KEEP_WIFI_HIGH_PERF, newSettings.keepWifiHighPerf)
            .apply()
        _serverSettings.value = newSettings
    }

    fun loadSmbSettings(): SmbSettings {
        val defaultRoot = StoragePermissionHelper.getDefaultRootDirectory(context)
        return SmbSettings(
            port = prefs.getInt(KEY_SMB_PORT, 4450),
            shareDir = prefs.getString(KEY_SMB_SHARE_DIR, defaultRoot).orEmpty().ifEmpty { defaultRoot },
            username = prefs.getString(KEY_SMB_USERNAME, "admin").orEmpty(),
            password = prefs.getString(KEY_SMB_PASSWORD, "123456").orEmpty(),
            shareName = prefs.getString(KEY_SMB_SHARE_NAME, "share").orEmpty(),
            serverName = prefs.getString(KEY_SMB_SERVER_NAME, "GOSHARE-SMB").orEmpty(),
            workgroup = prefs.getString(KEY_SMB_WORKGROUP, "WORKGROUP").orEmpty(),
            discoveryEnabled = prefs.getBoolean(KEY_SMB_DISCOVERY_ENABLED, true)
        )
    }

    fun updateSmbSettings(newSettings: SmbSettings) {
        prefs.edit()
            .putInt(KEY_SMB_PORT, newSettings.port)
            .putString(KEY_SMB_SHARE_DIR, newSettings.shareDir)
            .putString(KEY_SMB_USERNAME, newSettings.username)
            .putString(KEY_SMB_PASSWORD, newSettings.password)
            .putString(KEY_SMB_SHARE_NAME, newSettings.shareName)
            .putString(KEY_SMB_SERVER_NAME, newSettings.serverName)
            .putString(KEY_SMB_WORKGROUP, newSettings.workgroup)
            .putBoolean(KEY_SMB_DISCOVERY_ENABLED, newSettings.discoveryEnabled)
            .apply()
        _smbSettings.value = newSettings
    }

    fun loadSftpSettings(): SftpSettings {
        val defaultRoot = StoragePermissionHelper.getDefaultRootDirectory(context)
        return SftpSettings(
            port = prefs.getInt(KEY_SFTP_PORT, 2222),
            rootDir = prefs.getString(KEY_SFTP_ROOT_DIR, defaultRoot).orEmpty().ifEmpty { defaultRoot },
            username = prefs.getString(KEY_SFTP_USERNAME, "admin").orEmpty(),
            password = prefs.getString(KEY_SFTP_PASSWORD, "123456").orEmpty(),
            readOnly = prefs.getBoolean(KEY_SFTP_READ_ONLY, false)
        )
    }

    fun updateSftpSettings(newSettings: SftpSettings) {
        prefs.edit()
            .putInt(KEY_SFTP_PORT, newSettings.port)
            .putString(KEY_SFTP_ROOT_DIR, newSettings.rootDir)
            .putString(KEY_SFTP_USERNAME, newSettings.username)
            .putString(KEY_SFTP_PASSWORD, newSettings.password)
            .putBoolean(KEY_SFTP_READ_ONLY, newSettings.readOnly)
            .apply()
        _sftpSettings.value = newSettings
    }

    fun loadWebdavSettings(): WebdavSettings {
        val defaultRoot = StoragePermissionHelper.getDefaultRootDirectory(context)
        return WebdavSettings(
            port = prefs.getInt(KEY_WEBDAV_PORT, 8080),
            rootDir = prefs.getString(KEY_WEBDAV_ROOT_DIR, defaultRoot).orEmpty().ifEmpty { defaultRoot },
            username = prefs.getString(KEY_WEBDAV_USERNAME, "admin").orEmpty(),
            password = prefs.getString(KEY_WEBDAV_PASSWORD, "123456").orEmpty(),
            readOnly = prefs.getBoolean(KEY_WEBDAV_READ_ONLY, false),
            enableHttps = prefs.getBoolean(KEY_WEBDAV_ENABLE_HTTPS, false)
        )
    }

    fun updateWebdavSettings(newSettings: WebdavSettings) {
        prefs.edit()
            .putInt(KEY_WEBDAV_PORT, newSettings.port)
            .putString(KEY_WEBDAV_ROOT_DIR, newSettings.rootDir)
            .putString(KEY_WEBDAV_USERNAME, newSettings.username)
            .putString(KEY_WEBDAV_PASSWORD, newSettings.password)
            .putBoolean(KEY_WEBDAV_READ_ONLY, newSettings.readOnly)
            .putBoolean(KEY_WEBDAV_ENABLE_HTTPS, newSettings.enableHttps)
            .apply()
        _webdavSettings.value = newSettings
    }

    fun loadClientSettings(): ClientSettings {
        val defaultDownload = StoragePermissionHelper.getDefaultDownloadDirectory(context)
        val rawPolicy = prefs.getString(KEY_CLIENT_CONFLICT_POLICY, null)
        val policy = if (rawPolicy != null) {
            runCatching { ConflictPolicy.valueOf(rawPolicy) }.getOrDefault(ConflictPolicy.KEEP_BOTH)
        } else if (prefs.getBoolean(KEY_CLIENT_OVERWRITE, false)) {
            ConflictPolicy.OVERWRITE
        } else {
            ConflictPolicy.KEEP_BOTH
        }
        return ClientSettings(
            downloadDirectory = prefs.getString(KEY_CLIENT_DOWNLOAD_DIR, defaultDownload).orEmpty()
                .ifEmpty { defaultDownload },
            connectionTimeoutSec = prefs.getInt(KEY_CLIENT_CONN_TIMEOUT_SEC, 15),
            conflictPolicy = policy,
            showHiddenFiles = prefs.getBoolean(KEY_CLIENT_SHOW_HIDDEN, false)
        )
    }

    fun updateClientSettings(newSettings: ClientSettings) {
        prefs.edit()
            .putString(KEY_CLIENT_DOWNLOAD_DIR, newSettings.downloadDirectory)
            .putInt(KEY_CLIENT_CONN_TIMEOUT_SEC, newSettings.connectionTimeoutSec)
            .putBoolean(KEY_CLIENT_OVERWRITE, newSettings.overwriteExisting)
            .putString(KEY_CLIENT_CONFLICT_POLICY, newSettings.conflictPolicy.name)
            .putBoolean(KEY_CLIENT_SHOW_HIDDEN, newSettings.showHiddenFiles)
            .apply()
        _clientSettings.value = newSettings
    }

    fun resetClientSettings() {
        val defaultDownload = StoragePermissionHelper.getDefaultDownloadDirectory(context)
        updateClientSettings(ClientSettings(downloadDirectory = defaultDownload))
    }

    fun resetServerSettings() {
        val defaultRoot = StoragePermissionHelper.getDefaultRootDirectory(context)
        updateServerSettings(ServerSettings(rootDir = defaultRoot))
    }

    fun loadSavedProfiles(): List<ServerProfile> {
        val raw = prefs.getString(KEY_CLIENT_PROFILES, "[]").orEmpty()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<ServerProfile>()
            for (i in 0 until arr.length()) {
                list.add(ClientProfile.fromJson(arr.getJSONObject(i)))
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveProfile(profile: ServerProfile) {
        val current = loadSavedProfiles().toMutableList()
        val index = current.indexOfFirst { it.id == profile.id }
        if (index >= 0) {
            current[index] = profile
        } else {
            current.add(profile)
        }
        persistProfiles(current)
    }

    fun deleteProfile(profileId: String) {
        val current = loadSavedProfiles().toMutableList()
        current.removeAll { it.id == profileId }
        persistProfiles(current)
    }

    fun loadClientProfiles(): List<ClientProfile> = loadSavedProfiles()
    fun saveClientProfile(profile: ClientProfile) = saveProfile(profile)
    fun deleteClientProfile(profileId: String) = deleteProfile(profileId)

    private fun persistProfiles(profiles: List<ServerProfile>) {
        val arr = JSONArray()
        profiles.forEach { p ->
            arr.put(p.toJson())
        }
        prefs.edit().putString(KEY_CLIENT_PROFILES, arr.toString()).apply()
        _savedProfiles.value = profiles
    }

    fun loadRemoteBookmarks(): List<RemoteBookmark> {
        val raw = prefs.getString(KEY_CLIENT_BOOKMARKS, "[]").orEmpty()
        return try {
            val arr = JSONArray(raw)
            val list = mutableListOf<RemoteBookmark>()
            for (i in 0 until arr.length()) {
                list.add(RemoteBookmark.fromJson(arr.getJSONObject(i)))
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun saveRemoteBookmark(bookmark: RemoteBookmark) {
        val current = loadRemoteBookmarks().toMutableList()
        val existingIdx = current.indexOfFirst {
            it.id == bookmark.id || (
                    it.matchesConnection(bookmark.protocol, bookmark.host, bookmark.port, bookmark.shareOrPath) &&
                            it.remotePath.trimEnd('/').ifEmpty { "/" } == bookmark.remotePath.trimEnd('/')
                        .ifEmpty { "/" }
                    )
        }
        if (existingIdx >= 0) {
            current[existingIdx] = bookmark
        } else {
            current.add(0, bookmark)
        }
        persistBookmarks(current)
    }

    fun deleteRemoteBookmark(bookmarkId: String) {
        val current = loadRemoteBookmarks().toMutableList()
        current.removeAll { it.id == bookmarkId }
        persistBookmarks(current)
    }

    private fun persistBookmarks(bookmarks: List<RemoteBookmark>) {
        val arr = JSONArray()
        bookmarks.forEach { b -> arr.put(b.toJson()) }
        prefs.edit().putString(KEY_CLIENT_BOOKMARKS, arr.toString()).apply()
        _remoteBookmarks.value = bookmarks
    }

    companion object {
        private const val PREFS_NAME = "goshare_preferences"

        // App / Quick Tile keys
        private const val KEY_QUICK_TILE_PROTOCOL = "pref_quick_tile_protocol"

        // Server keys
        private const val KEY_SERVER_PORT = "pref_server_port"
        private const val KEY_SERVER_ROOT_DIR = "pref_server_root_dir"
        private const val KEY_SERVER_USERNAME = "pref_server_username"
        private const val KEY_SERVER_PASSWORD = "pref_server_password"
        private const val KEY_SERVER_ENABLE_FTPS = "pref_server_enable_ftps"
        private const val KEY_SERVER_ANON_LOGIN = "pref_server_anon_login"
        private const val KEY_SERVER_READ_ONLY = "pref_server_read_only"
        private const val KEY_SERVER_BUFFER_SIZE_KB = "pref_server_buffer_size_kb"
        private const val KEY_SERVER_INACTIVITY_SEC = "pref_server_inactivity_sec"
        private const val KEY_SERVER_CONN_TIMEOUT_SEC = "pref_server_conn_timeout_sec"
        private const val KEY_SERVER_PASV_START = "pref_server_pasv_start"
        private const val KEY_SERVER_PASV_END = "pref_server_pasv_end"
        private const val KEY_SERVER_MLSD = "pref_server_mlsd"
        private const val KEY_SERVER_DEFLATE = "pref_server_deflate"
        private const val KEY_SERVER_KEEP_CPU_AWAKE = "pref_server_keep_cpu_awake"
        private const val KEY_SERVER_KEEP_WIFI_HIGH_PERF = "pref_server_keep_wifi_high_perf"

        // SMB keys
        private const val KEY_SMB_PORT = "pref_smb_port"
        private const val KEY_SMB_SHARE_DIR = "pref_smb_share_dir"
        private const val KEY_SMB_USERNAME = "pref_smb_username"
        private const val KEY_SMB_PASSWORD = "pref_smb_password"
        private const val KEY_SMB_SHARE_NAME = "pref_smb_share_name"
        private const val KEY_SMB_SERVER_NAME = "pref_smb_server_name"
        private const val KEY_SMB_WORKGROUP = "pref_smb_workgroup"
        private const val KEY_SMB_DISCOVERY_ENABLED = "pref_smb_discovery_enabled"

        // SFTP keys
        private const val KEY_SFTP_PORT = "pref_sftp_port"
        private const val KEY_SFTP_ROOT_DIR = "pref_sftp_root_dir"
        private const val KEY_SFTP_USERNAME = "pref_sftp_username"
        private const val KEY_SFTP_PASSWORD = "pref_sftp_password"
        private const val KEY_SFTP_READ_ONLY = "pref_sftp_read_only"

        // WebDAV keys
        private const val KEY_WEBDAV_PORT = "pref_webdav_port"
        private const val KEY_WEBDAV_ROOT_DIR = "pref_webdav_root_dir"
        private const val KEY_WEBDAV_USERNAME = "pref_webdav_username"
        private const val KEY_WEBDAV_PASSWORD = "pref_webdav_password"
        private const val KEY_WEBDAV_READ_ONLY = "pref_webdav_read_only"
        private const val KEY_WEBDAV_ENABLE_HTTPS = "pref_webdav_enable_https"

        // Client keys
        private const val KEY_CLIENT_DOWNLOAD_DIR = "pref_client_download_dir"
        private const val KEY_CLIENT_CONN_TIMEOUT_SEC = "pref_client_conn_timeout_sec"
        private const val KEY_CLIENT_OVERWRITE = "pref_client_overwrite"
        private const val KEY_CLIENT_CONFLICT_POLICY = "pref_client_conflict_policy"
        private const val KEY_CLIENT_SHOW_HIDDEN = "pref_client_show_hidden"
        private const val KEY_CLIENT_PROFILES = "pref_client_profiles"
        private const val KEY_CLIENT_BOOKMARKS = "pref_client_bookmarks"

        @Volatile
        private var INSTANCE: SettingsRepository? = null

        fun getInstance(context: Context): SettingsRepository {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: SettingsRepository(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
