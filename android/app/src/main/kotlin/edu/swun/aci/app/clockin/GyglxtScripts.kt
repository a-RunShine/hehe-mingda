package edu.swun.aci.app.clockin

import edu.swun.aci.clockin.ClockInPoint

/**
 * 晚打卡页面脚本。
 *
 * 三条约束写在最前面：
 *  1. 全部在页面上下文里发请求（优先页面自己的 axios，退回 fetch），复用页面写入的
 *     token 与瑞数环境；不硬编码 token、不硬编码 AES 密钥。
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
var call = async function (path, body) {
  try {
    if (window.axios && typeof window.axios.post === 'function') {
      var resp = await window.axios.post(path, body || {}, { headers: headers });
      return { status: (resp && resp.status) || 200, json: (resp && resp.data) || null, raw: null };
    }
  } catch (e) {}
  try {
    var r = await fetch(path, {
      method: 'POST', headers: headers, credentials: 'include', body: JSON.stringify(body || {})
    });
    var text = await r.text();
    var json = null;
    try { json = JSON.parse(text); } catch (e) {}
    return { status: r.status, json: json, raw: text };
  } catch (e) {
    return { error: String(e) };
  }
};
"""
    }

    fun status(rid: String): String = """
(async function () {
${common(rid)}
  var r = await call('/appao/appApi/getNeedClockStatus', {});
  post(r);
})();
"""

    fun window(rid: String): String = """
(async function () {
${common(rid)}
  var r = await call('/appao/appApi/getClockTimeRange', {});
  post(r);
})();
"""

    fun verify(rid: String): String = """
(async function () {
${common(rid)}
  var real = await call('/appao/appApi/getStudentRealClock', {});
  var status = await call('/appao/appApi/getNeedClockStatus', {});
  post({ real: real, status: status });
})();
"""

    /**
     * 提交。明文与页面同款：`clockTime / lat / lng / personId / location / type / imgUrl`。
     *
     * AES-128-ECB/PKCS7 使用页面环境里的 `CryptoJS` 与 `/appsys/sys/config/listAll`
     * 下发的 `interfaceParam` 密钥；两者缺一就明确返回 `page_contract_broken`，
     * 不退回硬编码密钥、不伪造成功。
     */
    fun trigger(rid: String, point: ClockInPoint): String = """
(async function () {
${common(rid)}
  var cfg = await call('/appsys/sys/config/listAll', {});
  var findKey = function (o) {
    if (!o || typeof o !== 'object') return '';
    if (Array.isArray(o)) {
      for (var i = 0; i < o.length; i++) {
        var k = findKey(o[i]);
        if (k) return k;
      }
      return '';
    }
    var label = o.label || o.name || o.key || '';
    if (String(label) === 'interfaceParam') {
      return o.value || o.configValue || o.val || '';
    }
    for (var key in o) {
      if (Object.prototype.hasOwnProperty.call(o, key)) {
        var found = findKey(o[key]);
        if (found) return found;
      }
    }
    return '';
  };
  var aesKey = findKey(cfg && cfg.json);
  if (!aesKey) {
    try { aesKey = localStorage.getItem('interfaceParam') || ''; } catch (e) {}
  }
  if (!aesKey) { post({ error: 'page_contract_broken', detail: 'AES 密钥未下发' }); return; }

  var personId = '';
  try {
    personId = localStorage.getItem('personId') || localStorage.getItem('person_id') ||
      localStorage.getItem('userId') || '';
  } catch (e) {}
  if (!personId) {
    var m = String(location.href).match(/personId=([0-9]+)/);
    if (m) personId = m[1];
  }
  if (!personId) { post({ error: 'page_contract_broken', detail: '缺少 personId' }); return; }

  if (!window.CryptoJS || !window.CryptoJS.AES) {
    post({ error: 'page_contract_broken', detail: '页面 CryptoJS 不可用' });
    return;
  }
  var pad = function (n) { return (n < 10 ? '0' : '') + n; };
  var d = new Date();
  var clockTime = d.getFullYear() + '-' + pad(d.getMonth() + 1) + '-' + pad(d.getDate()) + ' ' +
    pad(d.getHours()) + ':' + pad(d.getMinutes()) + ':' + pad(d.getSeconds());
  var plain = JSON.stringify({
    clockTime: clockTime,
    lat: ${point.latitude},
    lng: ${point.longitude},
    personId: personId,
    location: '定位成功',
    type: 'gcj02',
    imgUrl: null
  });
  var data = window.CryptoJS.AES.encrypt(
    plain,
    window.CryptoJS.enc.Utf8.parse(aesKey),
    { mode: window.CryptoJS.mode.ECB, padding: window.CryptoJS.pad.Pkcs7 }
  ).toString();
  var r = await call('/appao/appApi/saveClockRecordByMobileAction', {
    userId: personId, clockTime: clockTime, data: data, t: Date.now()
  });
  post(r);
})();
"""

    private fun jsQuote(text: String): String =
        "'" + text.replace("\\", "\\\\").replace("'", "\\'") + "'"
}
