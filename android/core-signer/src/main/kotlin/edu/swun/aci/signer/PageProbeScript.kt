package edu.swun.aci.signer

/**
 * 注入 WebView 的**同源探针** JS 契约。
 *
 * 两条脚本，形态完全一致（`{status, json, raw, exc}` 四字段 + 桥接回传），区别只有方法：
 *  1. [buildFetchAllScript]：本页**只读 GET**，探 `user/info` 与 `schedule/school/time`；
 *  2. [buildScheduleQueryScript]：本页**只读 POST**，探 `schedule/querySchedule`。
 *
 * 为什么 POST 必须单独一条而不是塞进第 1 条：`querySchedule` 的请求体要 `xnxqdm`（学期）
 * 与 `skzc`（周次），而这两个值**只有先拿到 `school/time` 的响应才知道**。
 * 2018-11-27 真机的「全屏页今天有课却空白」正是缺这一层：GET 全通，POST 从未验证。
 *
 * `querySchedule` 严格只读（没有任何写操作），请求体与 `cloud/login.py:270` 逐字对齐：
 * `Content-Type: application/json`、`{"xnxqdm": term, "skzc": week}`。
 *
 * 四态分类、节拍、去重全在 Kotlin 侧，所以这段 JS 必须保持「无逻辑」——它一旦开始判断，
 * 就会与 Python 侧漂移。
 *
 * **回传通道是 [BRIDGE_NAME] 的 `JavascriptInterface`，不是 `evaluateJavascript` 的返回值。**
 * 这是本文件最重要的一条：脚本里只有一个 `async function`，它的返回值是一个
 * **Promise**；`evaluateJavascript` 不做 await，Promise 会被 V8 的值转换器序列化成
 * `"{}"` 回传。于是「靠返回值回传」的实现每一轮都拿不到结果，而失败形态是安静的
 * （表现为 `api_error: 探针回传缺少 user 段`）。`#72` §3 也明确要求经
 * `JavascriptInterface` 回传，所以这里把通道写死成桥接。
 */
object PageProbeScript {

    /** user/info 不在 v410 前缀下，必须按绝对路径请求。 */
    const val USER_INFO_PATH: String = "/jwmobile/biz/user/info"

    /** 校历/周次，走 v410 短名。 */
    const val SCHOOL_TIME_PATH: String = "schedule/school/time"

    /** 本周课表（POST，只读）。与 `cloud/login.py:270` 同一个端点。 */
    const val SCHEDULE_QUERY_PATH: String = "schedule/querySchedule"

    /** 注入到离屏 WebView 的桥接对象名（`window.<name>`）。 */
    const val BRIDGE_NAME: String = "SwunProbeBridge"

    /** 桥接对象上接结果的方法名，带 `@JavascriptInterface`。 */
    const val BRIDGE_METHOD: String = "onProbeResult"

    /** JS 侧一次探针只保留 300 字符原文，与 `tools/signer.py` 一致。 */
    const val RAW_TRUNCATE: Int = 300

    /** 绝对路径前缀：命中时原样请求（user/info 不在 v410 之下）。 */
    private const val ABSOLUTE_PATH_PREFIX: String = "/jwmobile/"

    /** 相对路径的固定前缀，与 `cloud/login.py` 的 api() 一致。 */
    private const val V410_PREFIX: String = "/jwmobile/biz/v410/"

    /**
     * 共享的「回传 + 单次 fetch」包装。
     *
     * 抽出来只有一个理由：GET 与 POST 两条脚本的**回传结构必须逐字相同**。
     * 各写一份的结果是某天只改了其中一份的截断长度，于是同一份分类器在两条路径上
     * 判出不同结论 —— 那正是双端漂移的形态。
     */
    private val FETCH_HELPER: String =
        "const post=function(payload){" +
            "try{window." + BRIDGE_NAME + "." + BRIDGE_METHOD + "(rid,JSON.stringify(payload));}" +
            "catch(e){}" +
            "};" +
            "const g=async function(u,opt){" +
            "try{" +
            "const r=await fetch(u,opt);" +
            "const t=await r.text();" +
            "let j=null;try{j=JSON.parse(t)}catch(e){}" +
            "return {status:r.status,json:(j&&typeof j==='object'&&!Array.isArray(j))?j:null," +
            "raw:(j&&typeof j==='object'&&!Array.isArray(j))?null:t.slice(0," + RAW_TRUNCATE + "),exc:null};" +
            "}catch(e){return {status:-1,json:null,raw:null,exc:String(e)}}" +
            "};"

    /**
     * 生成批量只读 GET 探针脚本。
     *
     * @param calls 有序的 (name, path) 对；path 以 `/jwmobile/` 开头时按绝对路径用，
     *              否则按 api() 的约定拼 `/jwmobile/biz/v410/` 前缀。
     * @param requestId 本次调用的唯一标识；桥接回调把它原样带回，Kotlin 侧据此认领结果。
     */
    fun buildFetchAllScript(
        calls: List<Pair<String, String>>,
        requestId: String,
    ): String {
        val items = calls.joinToString(",") { (name, path) ->
            "{\"name\":" + escapeJsString(name) + ",\"path\":" + escapeJsString(path) + "}"
        }
        return "(async function(items,rid){" +
            FETCH_HELPER +
            "const out={};" +
            "for(let i=0;i<items.length;i++){" +
            "const it=items[i];" +
            "const url=it.path.indexOf('/jwmobile/')===0?it.path:'/jwmobile/biz/v410/'+it.path;" +
            "out[it.name]=await g(url,{credentials:'include',method:'GET'});" +
            "}" +
            "post(out);" +
            "})(" + "[" + items + "]," + escapeJsString(requestId) + ");void 0"
    }

    /**
     * 生成**只读** POST `querySchedule` 脚本（与 `cloud/login.py:270` 逐字对齐）。
     *
     * 参数用非空类型而不是 `String?` / `Int?`：调用点必须自己确认「term 与 week 都拿到了」
     * 才允许发这一次请求。给可空参数加兜底，等于把「上下文没拿到」静默降级成
     * 「发一个 xnxqdm=空串 的请求」—— 那会得到一份看着像「本周没课」的空课表
     * （CODING_STANDARDS 第 3 条：静默降级必须升级成显式失败）。
     */
    fun buildScheduleQueryScript(term: String, week: Int, requestId: String): String =
        "(async function(term,week,rid){" +
            FETCH_HELPER +
            "const out={};" +
            "out[" + escapeJsString(SEGMENT_SCHEDULE) + "]=await g('/jwmobile/biz/v410/'+" +
            escapeJsString(SCHEDULE_QUERY_PATH) + "," +
            "{credentials:'include',method:'POST'," +
            "headers:{'Content-Type':'application/json'}," +
            "body:JSON.stringify({xnxqdm:term,skzc:week})});" +
            "post(out);" +
            "})(" + escapeJsString(term) + "," + week + "," + escapeJsString(requestId) + ");void 0"

    /**
     * 生成**单次**通用 API 探针脚本（[PageTransport.fetch] 的唯一注入源）。
     *
     * 与上面两条的区别只有「结果不带分段名」：调用方一次只问一个端点，它自己就是那个段。
     * 回传包装仍是 [FETCH_HELPER]，所以四字段结构与分类器口径完全一致。
     *
     * @param path 相对路径按 [apiUrl] 规则补 v410 前缀；以 `/jwmobile/` 开头时原样使用。
     * @param bodyJson 非空时带 `Content-Type: application/json` 与 `body`；GET 传 null。
     */
    fun buildApiCallScript(
        path: String,
        method: String = "GET",
        bodyJson: String? = null,
        requestId: String,
    ): String {
        val options = StringBuilder("{credentials:'include',method:").append(escapeJsString(method))
        if (bodyJson != null) {
            options.append(",headers:{'Content-Type':'application/json'}")
            options.append(",body:").append(escapeJsString(bodyJson))
        }
        options.append('}')
        return "(async function(url,opt,rid){" +
            FETCH_HELPER +
            "post(await g(url,opt));" +
            "})(" + escapeJsString(apiUrl(path)) + "," + options + "," +
            escapeJsString(requestId) + ");void 0"
    }

    /**
     * 端点 URL 归一：`/jwmobile/` 开头是绝对路径，其余一律补 `/jwmobile/biz/v410/`。
     *
     * 抽成函数而不是继续内联在 JS 里：脚本一旦开始判断，就会与 Python 侧漂移。
     */
    fun apiUrl(path: String): String =
        if (path.startsWith(ABSOLUTE_PATH_PREFIX)) path else V410_PREFIX + path

    /**
     * 默认探针集合：先 user/info（判定业务会话），再 school/time（判定上下文可用）。
     *
     * 两段都必须探：只探 user/info 的话，「会话在但校历接口挂了」会被判成健康，
     * 而那正是签到提交前必须知道的上下文状态。
     */
    fun defaultCalls(): List<Pair<String, String>> = listOf(
        "user" to USER_INFO_PATH,
        "cal" to SCHOOL_TIME_PATH,
    )

    /** 桥接回调里的分段名：user/info。 */
    const val SEGMENT_USER: String = "user"

    /** 桥接回调里的分段名：schedule/school/time。 */
    const val SEGMENT_CAL: String = "cal"

    /** 桥接回调里的分段名：schedule/querySchedule（只读 POST）。 */
    const val SEGMENT_SCHEDULE: String = "qs"

    /**
     * JS 单引号字符串转义。
     *
     * 为什么需要它：`evaluateJavascript` 拼的是源码，不是参数。一个带引号的
     * localStorage key 就能把整段脚本拆坏（甚至注入）。所以凡是进 JS 的字符串
     * 一律过这里：反斜杠、单引号、换行、回车、`</script>` 分隔符全部转义。
     */
    fun escapeJsString(value: String): String {
        val out = StringBuilder("'")
        for (ch in value) {
            when (ch) {
                '\\' -> out.append("\\\\")
                '\'' -> out.append("\\'")
                '\n' -> out.append("\\n")
                '\r' -> out.append("\\r")
                '\u2028' -> out.append("\\u2028")
                '\u2029' -> out.append("\\u2029")
                '<' -> out.append("\\u003c")
                '>' -> out.append("\\u003e")
                '&' -> out.append("\\u0026")
                else -> out.append(ch)
            }
        }
        out.append("'")
        return out.toString()
    }
}
