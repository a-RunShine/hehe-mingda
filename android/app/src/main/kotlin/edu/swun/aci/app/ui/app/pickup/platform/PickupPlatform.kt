package edu.swun.aci.app.ui.app.pickup.platform

import android.content.Context
import edu.swun.aci.app.ui.app.pickup.DefaultPickupCoordinator
import edu.swun.aci.app.ui.app.pickup.OfficialPickupWebBridge
import edu.swun.aci.app.ui.app.pickup.ParcelFileStore
import edu.swun.aci.app.ui.app.pickup.PickupCoordinator
import java.io.File

/**
 * 把纯 Kotlin 协调器接上 Android 能力的地方。
 *
 * 页面只拿 [PickupCoordinator]；存储目录与 Keystore 加解密、CookieManager
 * 都留在这一层。存储放在 `noBackupFilesDir/pickup`，不参与系统备份，
 * 和 `DataStoreStateStore` / `SignerConfig` 完全隔离。
 */
object PickupPlatform {

    fun coordinator(
        context: Context,
        officialBridge: OfficialPickupWebBridge? = null,
    ): PickupCoordinator {
        val appContext = context.applicationContext
        return DefaultPickupCoordinator(
            store = ParcelFileStore(
                directory = File(appContext.noBackupFilesDir, DIRECTORY_NAME),
                cipher = KeystoreParcelCipher(appContext),
            ),
            sessionCleaner = AndroidScopedSessionCleaner(),
            officialBridge = officialBridge,
        )
    }

    const val DIRECTORY_NAME = "pickup"
}
