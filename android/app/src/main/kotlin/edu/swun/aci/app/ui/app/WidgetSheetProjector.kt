package edu.swun.aci.app.ui.app

import edu.swun.aci.app.widget.WidgetFamily
import edu.swun.aci.app.widget.WidgetForm
import edu.swun.aci.app.widget.WidgetInventory

/**
 * 「我的 · 桌面小组件」弹层的纯投影（#252）。
 *
 * 输入是系统事实（[WidgetInventory]），输出是「分几组、每组几行、每行写什么、
 * 是不是已添加、顶部还报不报计数」。Compose 只负责画，不再自己判断哪一行算加过。
 */
object WidgetSheetProjector {

    /** 两组的顺序就是枚举顺序：新增一个族不会在这里被静默漏掉。 */
    val FAMILIES: List<WidgetFamily> = WidgetFamily.entries

    fun project(inventory: WidgetInventory): WidgetSheetModel {
        val groups = FAMILIES.mapNotNull { family ->
            val rows = inventory.forms
                .filter { it.family == family }
                .map { form ->
                    val placed = inventory.placedOf(form)
                    WidgetRow(
                        form = form,
                        name = form.sizeName,
                        fullName = form.fullName,
                        added = placed > 0,
                    )
                }
            if (rows.isEmpty()) null else WidgetGroup(title = family.title, rows = rows)
        }
        return WidgetSheetModel(
            groups = groups,
            countLine = MeRowProjector.widgetCountLine(inventory.total),
        )
    }
}

data class WidgetRow(
    val form: WidgetForm,
    /** 行里只写「小 / 大」，类别由分组标题承担。 */
    val name: String,
    /** 读屏与预览层标题用的全名「签到 · 小」。 */
    val fullName: String,
    val added: Boolean,
)

data class WidgetGroup(val title: String, val rows: List<WidgetRow>)

data class WidgetSheetModel(
    val groups: List<WidgetGroup>,
    /** 0 个时不显示。 */
    val countLine: String?,
)
