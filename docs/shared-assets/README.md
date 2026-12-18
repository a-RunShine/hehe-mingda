# docs/shared-assets — 跨原型 / 客户端共用的原始资产

这里放**不随某一版原型退场而删除**的原始素材。原型页面本身按 `AGENTS.md` 的
「一版原型对应一版实际产品」约定，在真机验收后打 `prototype-<版本>` 标签并删除；
底图、图标母版和楼栋坐标属于长期资产，留在本目录继续给后续版本与 Android 构建使用。

| 文件 | 是什么 | 谁在用 |
|---|---|---|
| `campus-map.jpg` | 中大尺寸校园底图（5344×4080） | `android/app/src/main/assets/campus-map.jpg` 必须与它逐字节一致（`tests/test_shared_assets.py` 守门） |
| `app-icon.png` | 1024×1024 高清启动图标母版（红底 `#C2433C` + 白色图形，满幅方图） | 生成 Android 各密度启动图标与 `swun_app_icon.png` 的母版，不直接打包 |
| `buildings.js` | 22 个楼栋 / 场馆点位（`window.SWUN_BUILDINGS`） | `CampusMap.points` 与 `BuildingRegistry` 的坐标基准；`tests/test_shared_assets.py` 逐字段对拍 |

`buildings.js` 里的 `x` / `y` 是底图上的百分比坐标，`lon` / `lat` 是地图标注原始点；
经 2026-12-04 实签反证与 #188 统一，Android 侧内置楼栋与手动选点都把这些数字当作
教务接受的 WGS-84 **原样提交**，不再统一做 `CoordTransform.gcjToWgs` 纠偏。
旧版本已经落盘、且能精确识别为某个标注点纠偏值的坐标，由 `CampusMap.restoreStoredPick`
在读配置时还原；识别不出的值原样保留。

资产来源与脱敏口径见 `prototype-0.1.0` 标签里的原型 README。
