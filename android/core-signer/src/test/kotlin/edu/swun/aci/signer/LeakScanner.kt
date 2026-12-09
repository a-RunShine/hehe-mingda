package edu.swun.aci.signer

/** 测试用身份泄漏扫描器（以已知敏感值精确子串匹配，避免正则漏检）。 */
object LeakScanner {

    /** 返回每一处泄漏的可读描述（空列表 = 干净）。 */
    fun scan(texts: List<String>, forbiddenValues: List<String>): List<String> {
        val problems = ArrayList<String>()
        for (text in texts) {
            for (needle in forbiddenValues) {
                if (needle.isBlank()) continue
                if (text.contains(needle)) {
                    problems.add("文案里出现了身份值 " + needle + "：" + text)
                }
            }
        }
        return problems
    }
}
