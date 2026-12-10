package edu.swun.aci.app.ui.app.pickup.platform

import android.content.Context
import android.util.Log
import com.google.crypto.tink.Aead
import kotlinx.coroutines.CancellationException
import com.google.crypto.tink.KeyTemplates
import com.google.crypto.tink.aead.AeadConfig
import com.google.crypto.tink.integration.android.AndroidKeysetManager
import edu.swun.aci.app.cred.KeysetRecovery
import edu.swun.aci.app.ui.app.pickup.ParcelCipher

/**
 * 包裹记录的 Android 加解密：Android Keystore 保管主密钥 + Tink AEAD。
 *
 * 约定与 [edu.swun.aci.app.cred.CredentialVault] 一致，但使用**独立**的
 * Keyset 名 / 主密钥别名 / SharedPreferences 文件，和教务凭据互不牵连：
 * 清包裹记录不会影响教务账号，反过来也一样。
 *
 * 只记异常类型，绝不把取件码、明文或密文写进日志。
 */
class KeystoreParcelCipher(context: Context) : ParcelCipher {

    private val appContext = context.applicationContext

    @Volatile
    private var aeadCache: Aead? = null

    private fun aead(): Aead = aeadCache ?: buildAead().also { aeadCache = it }

    private fun buildAead(): Aead {
        AeadConfig.register()
        val manager = AndroidKeysetManager.Builder()
            .withSharedPref(appContext, KEYSET_NAME, KEYSET_PREF_FILE)
            .withKeyTemplate(KeyTemplates.get("AES256_GCM"))
            .withMasterKeyUri(MASTER_KEY_URI)
            .build()
        return manager.keysetHandle.getPrimitive(Aead::class.java)
    }

    /** 主密钥失效（换机 / 清数据 / 卸载重装）时丢掉坏 Keyset，下次重建。 */
    private fun resetKeyset() {
        aeadCache = null
        try {
            appContext.getSharedPreferences(KEYSET_PREF_FILE, Context.MODE_PRIVATE)
                .edit()
                .clear()
                .commit()
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "清理包裹记录 Keyset 失败：${e.javaClass.simpleName}")
        }
        try {
            val keyStore = java.security.KeyStore.getInstance("AndroidKeyStore")
            keyStore.load(null)
            if (keyStore.containsAlias(MASTER_KEY_ALIAS)) keyStore.deleteEntry(MASTER_KEY_ALIAS)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.w(TAG, "删除包裹记录主密钥失败：${e.javaClass.simpleName}")
        }
    }

    override fun encrypt(plain: ByteArray): ByteArray =
        KeysetRecovery().run(::resetKeyset) { aead().encrypt(plain, ASSOCIATED_DATA) }

    /**
     * 解密不做「坏 Keyset 就重建」——重建只会让旧密文永远解不开。
     * 解不开时由 [edu.swun.aci.app.ui.app.pickup.ParcelFileStore] 返回 Corrupt，
     * 界面提示用户一键清空后重新导入。
     */
    override fun decrypt(sealed: ByteArray): ByteArray =
        aead().decrypt(sealed, ASSOCIATED_DATA)

    private companion object {
        const val TAG = "KeystoreParcelCipher"
        const val KEYSET_NAME = "swun_aci_pickup_keyset"
        const val KEYSET_PREF_FILE = "pickup_master_key"
        const val MASTER_KEY_URI = "android-keystore://swun_aci_pickup_master_key"
        const val MASTER_KEY_ALIAS = "swun_aci_pickup_master_key"
        val ASSOCIATED_DATA = "swun-aci-pickup-parcels".toByteArray(Charsets.UTF_8)
    }
}
