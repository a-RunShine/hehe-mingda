package edu.swun.aci.signer

/**
 * CAS 登录页的**DOM 判定脚本**构造器（纯 Kotlin，可 JVM 单测）。
 *
 * 为什么单独成一处：2026-11-27 真机实测里，一次**凭据完全正确**的自动重登被误熔断成
 * cred_rejected · CAS 要求人机校验（命中 #captchaImg,#captcha,[id*=captcha]）。
 * 根因不是判断写错了，而是判断**只看节点存在、不看节点是否可见** —— SWUN 移动端 CAS
 * 页里静态躺着 display:none 的隐藏占位节点。把这些判定从
 * [edu.swun.aci.app.web.OffscreenWebViewProbe] 里挪出来，才可能给「假装不存在的坏实现」
 * 写一条会红的单测（CODING_STANDARDS 第 1 条）。
 *
 * 三条判据缺一不可：
 *  1. getComputedStyle 读 display / visibility / opacity；
 *  2. **沿祖先链**检查（自己 visible、父级 display:none 的节点同样不可见）；
 *  3. 用 getBoundingClientRect() 确认**实际渲染尺寸**（#captchaImg 的图片没加载完时
 *     尺寸为 0，也不算「要求人机校验」）。
 *
 * offsetParent === null 单独兜一层：祖先链里有人 display:none 时它必为 null。
 * 但 position:fixed 元素的 offsetParent 天然是 null，所以要豁免 —— 直接把 fixed
 * 判成不可见，会让真正可见的验证码再漏一次（方向相反的同一个 bug）。
 */
object CasPageScript {

    /**
     * 可见性判定函数（注入到页面里的 JS 片段）。
     *
     * 用 var 而不是箭头函数：WebView 的 V8 版本跨度很大，这条路径在锁屏、低内存时
     * 由 Chromium 的最简解释器执行，函数表达式最稳。
     */
    private val VISIBILITY_JS: String = """
        var vis=function(el){
        if(!el||el.nodeType!==1)return false;
        var n=el;
        while(n&&n.nodeType===1){
        var cs=null;
        try{cs=window.getComputedStyle(n);}catch(e){cs=null;}
        if(cs){
        if(cs.display==='none')return false;
        if(cs.visibility==='hidden'||cs.visibility==='collapse')return false;
        var op=parseFloat(cs.opacity||'1');
        if(!isNaN(op)&&op<=0)return false;
        }
        n=n.parentElement;
        }
        var pos='';
        try{pos=window.getComputedStyle(el).position;}catch(e){pos='';}
        if(el.offsetParent===null&&pos!=='fixed')return false;
        var rect=null;
        try{rect=el.getBoundingClientRect();}catch(e){rect=null;}
        if(!rect||rect.width<=0||rect.height<=0)return false;
        return true;
        };
    """.trimIndent()

    /** 生成「哪些选择器命中了**可见**节点」的脚本：返回以竖线分隔的选择器串。 */
    fun buildCaptchaVisibilityScript(selectors: List<String>): String =
        "(function(){" + VISIBILITY_JS +
            "var s=" + jsStringArray(selectors) + ";" +
            "var out=[];" +
            "for(var i=0;i<s.length;i++){" +
            "var el=null;try{el=document.querySelector(s[i]);}catch(e){el=null;}" +
            "if(vis(el))out.push(s[i]);" +
            "}" +
            "return out.join('|');" +
            "})()"

    /**
     * 生成「读取**可见**错误提示文本」的脚本：不可见就返回空串。
     *
     * 为什么要判可见：CAS 页同样静态带着一份 display:none 的 #showErrorTip 占位。
     * 只看 textContent 会把占位里的旧文案当成「这一次被服务端拒绝」。
     */
    fun buildErrorTipScript(selector: String): String =
        "(function(){" + VISIBILITY_JS +
            "var el=null;try{el=document.querySelector(" +
            PageProbeScript.escapeJsString(selector) + ");}catch(e){el=null;}" +
            "return vis(el)?String(el.textContent||'').trim():'';" +
            "})()"

    /** 可见性判定的 JS 函数名：单测用它证明脚本里真的有这一层过滤。 */
    const val VISIBILITY_FN: String = "vis"

    /** 选择器数组的 JS 字面量：**每个**都必须过转义，否则一个引号就能拆坏整段脚本。 */
    private fun jsStringArray(values: List<String>): String =
        values.joinToString(",", "[", "]") { PageProbeScript.escapeJsString(it) }
}
