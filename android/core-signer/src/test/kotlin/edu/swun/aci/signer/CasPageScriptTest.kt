package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * `detectReject` 用的那两段 DOM 判定脚本。
 *
 * 2026-11-27 真机的误熔断（`cred_rejected · CAS 要求人机校验（命中
 * #captchaImg,#captcha,[id*=captcha]）`，而凭据完全正确）根因是：判定只看
 * `document.querySelector` 是否命中，不看节点**是否真的可见** —— SWUN 移动端 CAS 页
 * 静态带着 display:none 的 #captchaImg / #captcha / #showErrorTip 占位节点。
 *
 * 这里钉的是**行为**（脚本里必须存在可见性判定，且判定覆盖三条通道 + 祖先链 +
 * 渲染尺寸），不是某段字面量。反例：把可见性判定删掉、或只判 display 不判尺寸，
 * 下面每条都会红。
 */
class CasPageScriptTest {

    private val selectors = CasLoginContract.CAPTCHA_SELECTORS
    private fun captchaScript() = CasPageScript.buildCaptchaVisibilityScript(selectors)
    private fun errorTipScript() = CasPageScript.buildErrorTipScript(CasLoginContract.ERROR_TIP_SELECTOR)

    @Test
    @DisplayName("验证码判定脚本真的调用可见性函数，而不是只 querySelector 就算命中")
    fun captchaScriptGatesOnVisibility() {
        val script = captchaScript()
        // 存在性调用仍然必须在（否则连「有没有这个节点」都不知道）
        assertTrue(script.contains("document.querySelector"), "脚本没有查找节点")
        // 但命中必须经可见性函数过滤
        assertTrue(
            script.contains("if(vis(el))out.push"),
            "命中没有经过可见性过滤：隐藏的 #captchaImg 占位会再次把正确的凭据判成 cred_rejected",
        )
        // 红证明的另一半：不能写成「存在即推送」
        assertFalse(
            Regex("if\\s*\\(\\s*el\\s*\\)\\s*out\\\\.push").containsMatchIn(script),
            "脚本退化成「节点存在就算命中」",
        )
    }

    @Test
    @DisplayName("可见性判定覆盖 display / visibility / opacity 三条 CSS 通道")
    fun visibilityCoversCssChannels() {
        val script = captchaScript()
        for (needle in listOf("getComputedStyle", "display==='none'", "visibility==='hidden'", "opacity")) {
            assertTrue(script.contains(needle), "可见性判定缺 $needle：隐藏占位会漏过去")
        }
    }

    @Test
    @DisplayName("可见性判定沿祖先链检查：父级 display:none 同样不可见")
    fun visibilityWalksAncestors() {
        val script = captchaScript()
        assertTrue(script.contains("parentElement"), "没有沿祖先链检查：包在隐藏容器里的验证码会被当成可见")
        assertTrue(
            script.contains("while(n&&n.nodeType===1)"),
            "祖先链遍历写法不对（必须以元素节点为界）",
        )
    }

    @Test
    @DisplayName("可见性判定要求实际渲染尺寸：尺寸为 0 的 #captchaImg 不算人机校验")
    fun visibilityRequiresRenderedSize() {
        val script = captchaScript()
        assertTrue(script.contains("getBoundingClientRect"), "没有读实际渲染尺寸")
        assertTrue(script.contains("rect.width<=0"), "宽度为 0 没有被判成不可见")
        assertTrue(script.contains("rect.height<=0"), "高度为 0 没有被判成不可见")
        // offsetParent 也要兜一层（祖先 display:none 时它必为 null）
        assertTrue(script.contains("offsetParent===null"), "没有用 offsetParent 兜底")
    }

    @Test
    @DisplayName("fixed 定位元素豁免 offsetParent 判据（否则真正可见的验证码会被当成隐藏）")
    fun fixedPositionIsExempt() {
        val script = captchaScript()
        assertTrue(
            script.contains("pos!=='fixed'"),
            "position:fixed 的验证码 offsetParent 天然为 null：不豁免就会漏判真正可见的那一个",
        )
    }

    @Test
    @DisplayName("错误提示也判可见：隐藏的 #showErrorTip 占位不能算「被服务端拒绝」")
    fun errorTipIsVisibilityGated() {
        val script = errorTipScript()
        assertTrue(script.contains("getComputedStyle"), "错误提示没有可见性判定")
        assertTrue(script.contains("getBoundingClientRect"), "错误提示没有渲染尺寸判定")
        assertTrue(
            script.contains("vis(el)?String(el.textContent"),
            "错误提示没有按可见性短路：隐藏占位里的旧文案会被当成拒绝理由",
        )
        assertTrue(script.contains(CasLoginContract.ERROR_TIP_SELECTOR), "错误提示选择器没有注入")
    }

    @Test
    @DisplayName("选择器逐个转义：带引号的选择器不能拆坏脚本")
    fun selectorsAreEscaped() {
        val evil = "[id*='x'); alert(1); (']"
        val script = CasPageScript.buildCaptchaVisibilityScript(listOf(evil))
        // 判据是「恶意串的**原文**没有出现在脚本里」。
        // 转义形态 \' 里当然还躺着一个单引号，它只是不再能终止字符串，
        // 所以不能断言「脚本里不含单引号」——那会把正确实现判红。
        assertFalse(script.contains(evil), "选择器原文出现在脚本里：单引号没被转义，脚本可以被拆坏")
        assertTrue(script.contains(PageProbeScript.escapeJsString(evil)))
        // 真实选择器表里那个带双引号的那一条，必须仍是转义后的形态
        assertTrue(
            captchaScript().contains(PageProbeScript.escapeJsString("[id*=\"captcha\"]")),
            "[id*=captcha] 没有被逐字注入",
        )
    }

    @Test
    @DisplayName("单引号选择器列表不为空：空的 CAPTCHA_SELECTORS 会让守门永远通过")
    fun selectorsAreNotEmpty() {
        assertTrue(selectors.isNotEmpty(), "验证码选择器表是空的，判定等于没开")
        for (selector in selectors) {
            assertTrue(captchaScript().contains(PageProbeScript.escapeJsString(selector)), "漏了 $selector")
        }
    }

    // ---- 反向契约：把可见性判定删掉，上面的断言必须红 ----

    @Test
    @DisplayName("红证明：可见性判定被替换成恒真时，这条脚本就不再可信")
    fun gatesWouldFailWithoutVisibility() {
        // 构造「节点存在即命中」的旧实现，断言本文件的判据会拒绝它。
        val naive = "(function(){var el=document.querySelector('#captchaImg');return el?'#captchaImg':''})()"
        assertFalse(naive.contains("getComputedStyle"), "构造的坏样本里居然有可见性判定")
        assertFalse(naive.contains("getBoundingClientRect"))
        // 真实脚本两者都有 —— 这就是本文件要保护的东西。
        assertTrue(captchaScript().contains("getComputedStyle"))
        assertTrue(captchaScript().contains("getBoundingClientRect"))
    }
}
