package edu.swun.aci.app.ui.app.pickup

import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * 包裹记录的本地加密文件存储（纯 JVM，只依赖 `java.io` + 序列化）。
 *
 * 结构照 `CredentialVault` 的约定：密文落在应用私有目录，密钥由平台侧的
 * [ParcelCipher] 提供（Android 用 Keystore + Tink），这里不接触任何 Android 类，
 * 所以轮转读写、损坏回退与清空都能在 JVM 单测里真实跑。
 *
 * 与 `DataStoreStateStore` / `SignerConfig` 完全隔离：清课堂配置不会动包裹记录，
 * 清包裹记录也不会动校园会话。
 */
class ParcelFileStore(
    private val directory: File,
    private val cipher: ParcelCipher,
) : ParcelStore {

    private val file: File get() = File(directory, DEFAULT_FILE_NAME)

    // 文件与加解密 IO 一律走 Dispatchers.IO：调用方在主线程同步/清空时
    // 不会把界面卡住；取消必须向上传，不能吞成损坏或失败结果。
    override suspend fun load(): ParcelLoad = withContext(Dispatchers.IO) {
        val target = file
        if (!target.isFile) return@withContext ParcelLoad.Absent
        try {
            val plain = cipher.decrypt(target.readBytes())
            val payload = json.decodeFromString(
                ParcelPayload.serializer(),
                plain.toString(Charsets.UTF_8),
            )
            if (payload.version != FORMAT_VERSION) {
                return@withContext ParcelLoad.Corrupt("unsupported-version")
            }
            ParcelLoad.Loaded(payload.records.map { it.toRecord() })
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // 只记异常类型，不把密文或明文写进日志。
            ParcelLoad.Corrupt(e.javaClass.simpleName)
        }
    }

    override suspend fun save(records: List<ParcelRecord>): ParcelSaveResult =
        withContext(Dispatchers.IO) {
            try {
                if (!directory.isDirectory && !directory.mkdirs()) {
                    return@withContext ParcelSaveResult.Failed("mkdir-failed")
                }
                val payload = ParcelPayload(FORMAT_VERSION, records.map(ParcelDto::from))
                val plain = json
                    .encodeToString(ParcelPayload.serializer(), payload)
                    .toByteArray(Charsets.UTF_8)
                val sealed = cipher.encrypt(plain)
                writeAtomically(sealed)
                ParcelSaveResult.Saved
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                ParcelSaveResult.Failed(e.javaClass.simpleName)
            }
        }

    override suspend fun clear(): ParcelClearResult = withContext(Dispatchers.IO) {
        try {
            val temp = tempFile()
            if (temp.exists()) temp.delete()
            if (file.exists() && !file.delete()) {
                ParcelClearResult.Failed("delete-failed")
            } else {
                ParcelClearResult.Cleared
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            ParcelClearResult.Failed(e.javaClass.simpleName)
        }
    }

    /** 先写临时文件再改名，避免半写文件把上一次的完整记录顶掉。 */
    private fun writeAtomically(sealed: ByteArray) {
        val temp = tempFile()
        temp.writeBytes(sealed)
        if (temp.renameTo(file)) return
        // 某些文件系统不允许 rename 覆盖已存在文件。
        if (file.exists() && !file.delete()) {
            temp.delete()
            error("delete-existing-failed")
        }
        if (!temp.renameTo(file)) {
            temp.delete()
            error("rename-failed")
        }
    }

    private fun tempFile(): File = File(directory, "$DEFAULT_FILE_NAME.tmp")

    @Serializable
    private data class ParcelPayload(
        val version: Int,
        val records: List<ParcelDto>,
    )

    @Serializable
    private data class ParcelDto(
        val id: String,
        val platform: String,
        val pickupCode: String,
        val station: String? = null,
        val courier: String? = null,
        val status: String,
        val importedAtMillis: Long,
        val updatedAtMillis: Long,
    ) {
        fun toRecord(): ParcelRecord = ParcelRecord(
            id = id,
            platform = ParcelPlatform.valueOf(platform),
            pickupCode = pickupCode,
            station = station,
            courier = courier,
            status = ParcelStatus.valueOf(status),
            importedAtMillis = importedAtMillis,
            updatedAtMillis = updatedAtMillis,
        )

        companion object {
            fun from(record: ParcelRecord): ParcelDto = ParcelDto(
                id = record.id,
                platform = record.platform.name,
                pickupCode = record.pickupCode,
                station = record.station,
                courier = record.courier,
                status = record.status.name,
                importedAtMillis = record.importedAtMillis,
                updatedAtMillis = record.updatedAtMillis,
            )
        }
    }

    companion object {
        const val DEFAULT_FILE_NAME = "parcels.enc"
        const val FORMAT_VERSION = 1

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
