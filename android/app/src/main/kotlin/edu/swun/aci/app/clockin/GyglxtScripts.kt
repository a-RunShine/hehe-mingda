package edu.swun.aci.app.clockin

import edu.swun.aci.clockin.ClockInPoint

/**
 * 晚打卡页面脚本。
 *
 * 三条约束写在最前面：
 *  1. 全部在页面上下文里发请求（优先页面自己的 axios，退回 fetch），复用页面写入的
 *     token 与瑞数环境；不硬编码 token。`saveClockRecordByMobileAction` 的 AES 加密
 *     已移到 Kotlin 侧，用公寓系统前端公开固定常量完成，页面脚本只传明文准备与密文提交。
 *  2. 回传只走 `SwunProbeBridge`（`evaluateJavascript` 的返回值是 Promise，拿不到结果）。
 *  3. 脚本里没有 `$`，避免 Kotlin 字符串插值把 JS 弄坏。
 */
internal object GyglxtScripts {

    /** 页面内统一的请求包装 + 回传函数。 */
    private fun common(rid: String): String {
        val quoted = jsQuote(rid)
        return """
var post = function (p) {
  try { window.SwunProbeBridge.onProbeResult($quoted, JSON.stringify(p)); } catch (e) {}
};
var token = '';
try { token = localStorage.getItem('token') || localStorage.getItem('TOKEN') || ''; } catch (e) {}
var headers = { 'Content-Type': 'application/json' };
if (token) { headers['token'] = token; }
var call = async function (path, body, method) {
  var m = method || 'POST';
  try {
    if (window.axios && typeof window.axios[m.toLowerCase()] === 'function') {
      var resp = m === 'GET'
        ? await window.axios.get(path, { headers: headers })
        : await window.axios.post(path, body || {}, { headers: headers });
      return { status: (resp && resp.status) || 200, json: (resp && resp.data) || null, raw: null };
    }
  } catch (e) {}
  try {
    var opts = { method: m, headers: headers, credentials: 'include' };
    if (m !== 'GET') { opts.body = JSON.stringify(body || {}); }
    var r = await fetch(path, opts);
    var text = await r.text();
    var json = null;
    try { json = JSON.parse(text); } catch (e) {}
    return { status: r.status, json: json, raw: text };
  } catch (e) {
    return { error: String(e) };
  }
};
var resolveUserId = async function () {
  var id = '';
  try {
    id = localStorage.getItem('personId') || localStorage.getItem('person_id') ||
      localStorage.getItem('userId') || '';
  } catch (e) {}
  if (!id) {
    var m = String(location.href).match(/personId=([0-9]+)/);
    if (m) id = m[1];
  }
  if (id) return id;
  var ui = await call('/appsys/sys/user/info?t=' + Date.now(), null, 'GET');
  var root = (ui && ui.json) || {};
  var u = root.user || root.data || root;
  if (u && typeof u === 'object') {
    id = u.personsn || u.personId || u.person_id || u.username || u.userId || u.id || '';
  }
  return id ? String(id) : '';
};
var userQuery = async function () {
  var id = await resolveUserId();
  return 't=' + Date.now() + (id ? '&userId=' + encodeURIComponent(id) : '');
};
"""
    }

    fun status(rid: String): String = """
(async function () {
${common(rid)}
  var r = await call('/appao/appApi/getNeedClockStatus?t=' + Date.now(), {});
  post(r);
})();
"""

    fun window(rid: String): String = """
(async function () {
${common(rid)}
  var r = await call('/appao/appApi/getClockTimeRange?' + (await userQuery()), {});
  post(r);
})();
"""

    fun verify(rid: String): String = """
(async function () {
${common(rid)}
  var real = await call('/appao/appApi/getStudentRealClock?' + (await userQuery()), {});
  var status = await call('/appao/appApi/getNeedClockStatus?t=' + Date.now(), {});
  post({ real: real, status: status });
})();
"""

    /**
     * 准备提交所需的动态学号 `personId` 与明文载荷（保持 `type: 'gcj02'` 与 `imgUrl: null`）。
     * AES-128-ECB/PKCS7 加密在 Kotlin 侧完成，不依赖页面是否把 `CryptoJS` 挂到 `window`。
     */
    fun prepareTrigger(rid: String, point: ClockInPoint): String = """
(async function () {
${common(rid)}
  var personId = await resolveUserId();
  if (!personId) { post({ error: 'page_contract_broken', detail: '缺少 personId' }); return; }
  var pad = function (n) { return (n < 10 ? '0' : '') + n; };
  var d = new Date();
  var clockTime = d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()) + ' ' +
    pad(d.getHours()) + ':' + pad(d.getMinutes()) + ':' + pad(d.getSeconds());
  var plain = JSON.stringify({
    clockTime: clockTime,
    lat: ${point.latitude},
    lng: ${point.longitude},
    personId: String(personId),
    location: '定位成功',
    type: 'gcj02',
    imgUrl: null
  });
  post({ personId: String(personId), clockTime: clockTime, plain: plain });
})();
"""

    fun submitEncrypted(
        rid: String,
        personId: String,
        clockTime: String,
        encryptedData: String,
    ): String = """
(async function () {
${common(rid)}
  var r = await call('/appao/appApi/saveClockRecordByMobileAction', {
    userId: ${jsQuote(personId)},
    clockTime: ${jsQuote(clockTime)},
    data: ${jsQuote(encryptedData)},
    t: Date.now()
  });
  post(r);
})();
"""

    private fun jsQuote(text: String): String =
        "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'"
}
