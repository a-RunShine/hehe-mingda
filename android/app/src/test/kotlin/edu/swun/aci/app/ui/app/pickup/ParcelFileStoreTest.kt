package edu.swun.aci.app.ui.app.pickup

import java.io.File
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 本机加密包裹记录存储（纯 JVM）。
 *
 * 用可逆的测试替身密码器验证「写入 → 新实例读回」「损坏回退」「清空」，
 * 并确认落盘文件里不出现取件码明文。真实 Keystore + Tink 适配器在
 * `platform/KeystoreParcelCipher.kt`，需要 Android 运行时，不在这里测。
 */
class ParcelFileStoreTest {

    /** 测试替身：反转字节，足够证明「落盘的是密文而不是明文」。 */
    private class ReversingCipher : ParcelCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain.reversedArray()
        override fun decrypt(sealed: ByteArray): ByteArray = sealed.reversedArray()
    }

    /** 测试替身：原样透传，用来伪造「解密成功但内容坏掉」的密文。 */
    private class IdentityCipher : ParcelCipher {
        override fun encrypt(plain: ByteArray): ByteArray = plain
        override fun decrypt(sealed: ByteArray): ByteArray = sealed
    }

    private fun record(code: String, status: ParcelStatus = ParcelStatus.PENDING): ParcelRecord =
        ParcelRecord.create(
            platform = ParcelPlatform.TAOBAO,
            pickupCode = code,
            station = "南区驿站",
            courier = "顺丰",
            atMillis = 1_000L,
        ).copy(status = status, updatedAtMillis = 1_500L)

    private fun withTempDir(block: (File) -> Unit) {
        val dir = createTempDirectory("pickup-store-test").toFile()
        try {
            block(dir)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `写入后新实例能读回同样的记录`() = withTempDir { dir ->
        runBlocking {
            val records = listOf(
                record("1-2-3456"),
                record("0000", ParcelStatus.PICKED_UP),
            )
            val writer = ParcelFileStore(dir, ReversingCipher())
            assertEquals(ParcelSaveResult.Saved, writer.save(records))

            val readerAfterRestart = ParcelFileStore(dir, ReversingCipher())
            assertEquals(ParcelLoad.Loaded(records), readerAfterRestart.load())
        }
    }

    @Test
    fun `落盘文件不包含取件码明文`() = withTempDir { dir ->
        runBlocking {
            ParcelFileStore(dir, ReversingCipher()).save(listOf(record("1-2-3456")))
            val bytes = File(dir, ParcelFileStore.DEFAULT_FILE_NAME).readBytes()
            val text = bytes.toString(Charsets.UTF_8)
            assertFalse("密文文件里出现了取件码明文", text.contains("1-2-3456"))
            assertFalse("密文文件里出现了站点明文", text.contains("南区驿站"))
        }
    }

    @Test
    fun `没有文件时返回Absent而不是空列表`() = withTempDir { dir ->
        runBlocking {
            assertEquals(ParcelLoad.Absent, ParcelFileStore(dir, ReversingCipher()).load())
        }
    }

    @Test
    fun `密文损坏或无法解密时返回Corrupt`() = withTempDir { dir ->
        File(dir, ParcelFileStore.DEFAULT_FILE_NAME).writeBytes(byteArrayOf(1, 2, 3, 4))
        runBlocking {
            val load = ParcelFileStore(dir, ReversingCipher()).load()
            assertTrue(load is ParcelLoad.Corrupt)
            assertTrue((load as ParcelLoad.Corrupt).reason.isNotBlank())
        }
    }

    @Test
    fun `解密成功但内容不是有效负载时也返回Corrupt`() = withTempDir { dir ->
        File(dir, ParcelFileStore.DEFAULT_FILE_NAME).writeText("not-a-valid-payload")
        runBlocking {
            val load = ParcelFileStore(dir, IdentityCipher()).load()
            assertTrue(load is ParcelLoad.Corrupt)
        }
    }

    @Test
    fun `再次保存会覆盖旧记录`() = withTempDir { dir ->
        runBlocking {
            val store = ParcelFileStore(dir, ReversingCipher())
            store.save(listOf(record("0000")))
            store.save(listOf(record("0001"), record("0002")))

            val loaded = ParcelFileStore(dir, ReversingCipher()).load() as ParcelLoad.Loaded
            assertEquals(listOf("0001", "0002"), loaded.records.map { it.pickupCode })
        }
    }

    @Test
    fun `清空会删除文件并回到Absent`() = withTempDir { dir ->
        runBlocking {
            val store = ParcelFileStore(dir, ReversingCipher())
            store.save(listOf(record("0000")))

            assertEquals(ParcelClearResult.Cleared, store.clear())
            assertFalse(File(dir, ParcelFileStore.DEFAULT_FILE_NAME).exists())
            assertEquals(ParcelLoad.Absent, store.load())
        }
    }
}
