package uk.co.aaronburt.rtsp.storage

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "cameras")
data class CameraEntity(
    @PrimaryKey val id: String,
    val name: String,
    @ColumnInfo(name = "mainUrl") val mainUrlCipher: String,
    @ColumnInfo(name = "subUrl") val subUrlCipher: String?,
    val username: String,
    val passwordCipher: String?,
    val transport: String,
    val latencyMs: Int,
    val autoReconnect: Boolean,
    val startMuted: Boolean,
    val favourite: Boolean,
    val createdAt: Long,
    @ColumnInfo(defaultValue = "Auto") val recorderType: String = "Auto",
    val recorderChannel: Int? = null,
    val recorderPort: Int? = null,
    /** Position in the camera list, set by dragging; lower comes first. */
    @ColumnInfo(defaultValue = "0") val sortOrder: Int = 0,
    @ColumnInfo(name = "remoteUrl") val remoteUrlCipher: String? = null,
    @ColumnInfo(name = "remoteSubUrl") val remoteSubUrlCipher: String? = null,
    @ColumnInfo(defaultValue = "0") val useRemote: Boolean = false,
)

internal fun mainUrlContext(cameraId: String): String = "$cameraId/main"

internal fun subUrlContext(cameraId: String): String = "$cameraId/sub"
