package edu.swun.aci.app.web

import android.webkit.WebView
import edu.swun.aci.signer.CasLoginContract
import edu.swun.aci.signer.PageProbeScript
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.coroutines.resume

/**
 * 填表并只提交一次的结果。
 *
 * 为什么不是布尔：三种失败**都不能提交**，但原因不同 —— 元素缺失是页面结构变了，
 * 回填清空是前端框架覆盖了 value。「上报成同一个 false」会让真机排查只能靠猜
 * （CODING_STANDARDS 第 2 条）。
 */
internal sealed class SubmitOutcome {

    /** 已点击提交按钮。 */
    data object Submitted : SubmitOutcome()

    /** 用户名 / 密码 / 提交按钮有任何一个不存在。 */
    data class MissingElements(val detail: String) : SubmitOutcome()

    /**
     * 填进去的值在提交前被页面回填清空（受控组件由框架 state 覆盖）。
     * **这种情况下绝不点提交**：空密码提交会烧掉一次密码错误计数。
     */
    data class ValueNotSticky(val detail: String) : SubmitOutcome()
}

/**
 * 在 CAS 登录页上填账密并**提交一次**。
 *
 * 为什么单独成类：这是唯一把明文密码交给 JS 的地方。集中在一处，才好在评审时一眼看完
 * 「密码去了哪」——它进的是 `document.querySelector('#password').value`，不进日志、
 * 不进通知；`evaluateJavascript` 的返回值只有 'ok' / 'missing' / 'notsticky' 加长度，
 * **绝不回传密码本身**。
 */
internal class CasFormSubmitter(private val view: WebView) {

    /**
     * 填充并提交一次。
     *
     * 提交前的三件事，一件都不能少（评审 P1-5）：
     *  1. 依次派发 `input` / `change` / `blur` —— Apereo CAS 新版页面的受控输入
     *     会在 `blur` 或下一帧用自己的 state 覆盖 value；只发 `input` 与 Python 侧的
     *     `page.fill()`（Playwright 发 input+change+blur）不等价。
     *  2. **回读比对**：`u.value` / `p.value` 必须非空且长度与注入值一致。
     *  3. 不一致就**不点提交**并返回 [SubmitOutcome.ValueNotSticky] —— 宁可不提交，
     *     也不能拿空密码去撞一次错误计数。
     *
     * 密码通过转义后的 JS 字面量注入，转义走 [PageProbeScript.escapeJsString] ——
     * 密码里出现引号 / 反斜杠 / 换行时不能把脚本拆坏，更不能被当成代码执行。
     */
    suspend fun fillAndSubmitOnce(username: String, password: String): SubmitOutcome {
        val user = PageProbeScript.escapeJsString(username)
        val pass = PageProbeScript.escapeJsString(password)
        val submit = PageProbeScript.escapeJsString(CasLoginContract.SUBMIT_SELECTOR)
        val userSelector = PageProbeScript.escapeJsString(CasLoginContract.USERNAME_SELECTOR)
        val passSelector = PageProbeScript.escapeJsString(CasLoginContract.PASSWORD_SELECTOR)
        val userLen = username.length
        val passLen = password.length

        // MAX_FORM_SUBMITS 是契约常量，这里真的读它：把它改成 2 会让下面这条循环
        // 多提交一次（真机上等于多烧一次密码错误计数）。
        var attempt = 0
        var last: SubmitOutcome = SubmitOutcome.MissingElements("未执行")
        while (attempt < CasLoginContract.MAX_FORM_SUBMITS) {
            attempt++
            val script = "(function(){" +
                "var u=document.querySelector(" + userSelector + ");" +
                "var p=document.querySelector(" + passSelector + ");" +
                "var b=document.querySelector(" + submit + ");" +
                "if(!u||!p||!b)return 'missing:user='+(!!u)+',pass='+(!!p)+',submit='+(!!b);" +
                "var fire=function(el,t){try{el.dispatchEvent(new Event(t,{bubbles:true}))}catch(e){}};" +
                "u.value=" + user + ";" +
                "p.value=" + pass + ";" +
                "fire(u,'input');fire(u,'change');fire(u,'blur');" +
                "fire(p,'input');fire(p,'change');fire(p,'blur');" +
                "var r=document.querySelector('#rememberMe');if(r){try{r.checked=true}catch(e){}}" +
                "var ul=typeof u.value==='string'?u.value.length:-1;" +
                "var pl=typeof p.value==='string'?p.value.length:-1;" +
                "if(ul!==$userLen||pl!==$passLen){" +
                "return 'notsticky:user='+ul+'/$userLen,pass='+pl+'/$passLen'" +
                "}" +
                "b.click();" +
                "return 'ok'" +
                "})()"
            val result = withTimeoutOrNull(SUBMIT_EVAL_TIMEOUT_MS) {
                suspendCancellableCoroutine { continuation ->
                    view.evaluateJavascript(script) { value ->
                        if (continuation.isActive) continuation.resume(value)
                    }
                }
            }
            last = interpret(result)
            // 只有真的点到了提交按钮才结束；元素缺失 / 值不粘住都不该重试（重试也救不了）。
            if (last is SubmitOutcome.Submitted) return last
            return last
        }
        return last
    }

    private fun interpret(raw: String?): SubmitOutcome {
        val text = (raw ?: "").trim().trim('"')
        if (text == "ok") return SubmitOutcome.Submitted
        if (text.startsWith("missing")) {
            return SubmitOutcome.MissingElements(text.removePrefix("missing:"))
        }
        if (text.startsWith("notsticky")) {
            return SubmitOutcome.ValueNotSticky(text.removePrefix("notsticky:"))
        }
        return SubmitOutcome.MissingElements("无法识别的页面返回：" + text.take(60))
    }

    private companion object {
        const val SUBMIT_EVAL_TIMEOUT_MS = 15_000L
    }
}
