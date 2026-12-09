package edu.swun.aci.app.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context

/**
 * 这台机器上四个组件各放了几个、能不能由应用直接发起固定。
 *
 * 界面不再直接问系统：读一次得到这份快照，之后「入口行显示几个」「每一行是不是已添加」
 * 都从它推出来。唯一碰 `AppWidgetManager` 的地方是 [read]。
 *
 * [placed] 以 provider 为键，同一个组件在桌面放两次算两个。
 */
data class WidgetInventory(
    val forms: List<WidgetForm>,
    val placed: Map<Class<out BaseWidgetProvider>, Int>,
    val pinSupported: Boolean,
) {
    /** 四个组件一共放了几个。 */
    val total: Int = placed.values.sum()

    fun placedOf(form: WidgetForm): Int = placed[form.provider] ?: 0

    /**
     * 乐观叠加：刚刚请求成功、系统还没回报的形态，先按 +1 显示。
     *
     * 只给「系统里还是 0」的形态加，已经在桌面上的不会被重复计数。
     * 「入口行」与弹层消费同一份结果，两处才不会一个说「已添加」一个说「未添加」。
     */
    fun withPending(pending: Set<WidgetForm>): WidgetInventory {
        if (pending.isEmpty()) return this
        return of(
            forms = forms,
            counts = forms.map { form ->
                placedOf(form) + if (form in pending && placedOf(form) == 0) 1 else 0
            },
            pinSupported = pinSupported,
        )
    }

    /** 系统回报之后，把已经真实落地的从乐观集合里拿走；还没落地的留着继续等超时。 */
    fun unsettledPending(pending: Set<WidgetForm>): Set<WidgetForm> =
        pending.filter { placedOf(it) == 0 }.toSet()

    companion object {
        /** 纯构造：测试摆事实用，不碰系统服务。 */
        fun of(forms: List<WidgetForm>, counts: List<Int>, pinSupported: Boolean): WidgetInventory {
            require(forms.size == counts.size) { "forms 与 counts 必须一一对应" }
            return WidgetInventory(
                forms = forms,
                placed = forms.mapIndexed { index, form -> form.provider to counts[index] }.toMap(),
                pinSupported = pinSupported,
            )
        }

        /** 适配器：从系统读一次真实库存。调用方在进入应用、回到前台、固定回调时各读一次。 */
        fun read(context: Context): WidgetInventory {
            val manager = AppWidgetManager.getInstance(context)
            val counts = BaseWidgetProvider.FORMS.map { form ->
                manager?.getAppWidgetIds(ComponentName(context, form.provider))?.size ?: 0
            }
            return of(
                forms = BaseWidgetProvider.FORMS,
                counts = counts,
                pinSupported = manager?.isRequestPinAppWidgetSupported == true,
            )
        }
    }
}
