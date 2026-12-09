package edu.swun.aci.app.ui.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.BuildingLocationProjection
import edu.swun.aci.app.ui.LocationRowTone

/**
 * 「我的 › 教学楼位置」正文（#162 / #164）。
 *
 * 主界面和截图夹具共用这一份：上方意外地点（未匹配琥珀、已手动绑定淡绿），
 * 下方本学期实际用到的内置楼栋只读。某一段没有内容时那张卡不占高度。
 * 地图弹层仍由调用方在点选后打开；回调同时交出这一行的焦点句柄，关闭后焦点回到原处。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BuildingLocationSubContent(
    projection: BuildingLocationProjection,
    onPick: (name: String, triggerFocus: FocusRequester) -> Unit,
    /** 功能引导的锚点等修饰符；页面只挂锚点，不画遮罩。 */
    modifier: Modifier = Modifier,
    /** 内置楼栋行点击回调：打开手动输入坐标覆盖弹层（#345）。 */
    onPickBuilding: ((buildingName: String, triggerFocus: FocusRequester) -> Unit)? = null,
    /** 内置楼栋恢复默认回调（仅当该楼栋已有用户覆盖时可用）。 */
    onRestoreBuilding: ((buildingName: String) -> Unit)? = null,
) {
    Column(modifier.fillMaxWidth()) {
        if (projection.showUnexpectedCard) {
            SubSection("意外地点")
            SubCard {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 13.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    projection.unexpected.forEach { row ->
                        // 地图弹层关掉后焦点回到被点的这一行。
                        val pickFocus = remember(row.originalName) { FocusRequester() }
                        Column {
                            Box(
                                Modifier
                                    .focusRequester(pickFocus)
                                    .clickable { onPick(row.originalName, pickFocus) },
                            ) {
                                SubBadge(row.originalName, ok = row.tone == LocationRowTone.GREEN)
                            }
                            if (row.detail.isNotBlank()) {
                                Text(
                                    row.detail,
                                    color = AppColors.Ink3,
                                    fontSize = 12.sp,
                                    modifier = Modifier.padding(top = 2.dp, start = 2.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
        if (projection.showMatchedCard) {
            SubSection("本学期已自动匹配教学楼")
            SubCard {
                projection.matchedBuildings.forEachIndexed { index, row ->
                    val buildingFocus = remember(row.buildingName) { FocusRequester() }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .focusRequester(buildingFocus)
                            .then(
                                if (onPickBuilding != null) {
                                    Modifier.clickable { onPickBuilding(row.buildingName, buildingFocus) }
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        SubRow(row.buildingName, row.detail, divider = index > 0) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                if (row.overridden && onRestoreBuilding != null) {
                                    Text(
                                        "恢复默认",
                                        color = AppColors.PrimaryInk,
                                        fontSize = 12.sp,
                                        modifier = Modifier
                                            .clickable { onRestoreBuilding(row.buildingName) }
                                            .padding(horizontal = 4.dp, vertical = 2.dp),
                                    )
                                }
                                SubBadge(
                                    if (row.overridden) "手动改点" else "已自动匹配",
                                    ok = true,
                                )
                            }
                        }
                    }
                }
            }
        }
        if (!projection.showUnexpectedCard && !projection.showMatchedCard) {
            SubNote("同步整学期课表后，这里只列出本学期实际用到的教学楼。")
        } else {
            SubNote("已自动匹配的教学楼不用再点。意外地点点一下就会记住，点错了可以再改。")
        }
        SubGap(24)
    }
}
