package edu.swun.aci.app.data

import android.content.Context
import edu.swun.aci.campus.ecard.EcardReader

/**
 * release 构建的演示课表空实现：不写任何偏好 / 缓存，也不包含任何合成课表常量。
 *
 * 与 `src/debug` 的同名对象共用一份 MainActivity 调用签名，正式安装包只编译这一份。
 */
object DebugScheduleSeed {

    @Suppress("UNUSED_PARAMETER")
    fun seed(context: Context): Boolean = false

    @Suppress("UNUSED_PARAMETER")
    fun seedEcard(reader: EcardReader) = Unit

    @Suppress("UNUSED_PARAMETER")
    fun applyPendingEcard(reader: EcardReader) = Unit
}
