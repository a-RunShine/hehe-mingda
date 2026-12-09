package edu.swun.aci.app.ui.app.guide

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 功能引导存储的解析与序列化。
 *
 * 只断言外部事实（三个值 + mark 方法），不把字符串格式暴露给调用方；需要构造
 * 脏数据的用例，先把存储写出一份，再在本测试自己的假键值里改坏原始串——这是
 * 存储模块的内部测试，不是调用方的用法。
 */
class FunctionGuideStoreTest {

    private class FakeKeyValue : GuideKeyValue {
        val values = mutableMapOf<String, Any>()

        override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
            values[key] as? Boolean ?: defaultValue

        override fun putBoolean(key: String, value: Boolean) {
            values[key] = value
        }

        override fun getString(key: String): String? = values[key] as? String

        override fun putString(key: String, value: String) {
            values[key] = value
        }
    }

    private fun rawCompletedKey(fake: FakeKeyValue): String =
        fake.values.entries.single { it.value is String }.key

    @Test
    fun 空存储读出默认值() {
        val store = FunctionGuideStore(FakeKeyValue())
        assertFalse(store.seen)
        assertFalse(store.pending)
        assertEquals(emptySet<GuideStep>(), store.completedSteps)
    }

    @Test
    fun 单步完成后只读回那一步() {
        val store = FunctionGuideStore(FakeKeyValue())
        store.markCompleted(GuideStep.INTRO)
        assertEquals(setOf(GuideStep.INTRO), store.completedSteps)
    }

    @Test
    fun 多步完成后全部读回() {
        val store = FunctionGuideStore(FakeKeyValue())
        store.markCompleted(GuideStep.DUTY)
        store.markCompleted(GuideStep.LOCATION)
        assertEquals(setOf(GuideStep.LOCATION, GuideStep.DUTY), store.completedSteps)
    }

    @Test
    fun 重复标记同一步是幂等的() {
        val store = FunctionGuideStore(FakeKeyValue())
        store.markCompleted(GuideStep.INTRO)
        store.markCompleted(GuideStep.INTRO)
        assertEquals(setOf(GuideStep.INTRO), store.completedSteps)
    }

    @Test
    fun 未知标识被忽略且不影响已知项() {
        val fake = FakeKeyValue()
        val store = FunctionGuideStore(fake)
        store.markCompleted(GuideStep.INTRO)
        fake.values[rawCompletedKey(fake)] = "INTRO,GHOST,location"
        assertEquals(setOf(GuideStep.INTRO), store.completedSteps)
    }

    @Test
    fun 空串与损坏串都读成空集合() {
        val fake = FakeKeyValue()
        val store = FunctionGuideStore(fake)
        store.markCompleted(GuideStep.INTRO)
        val key = rawCompletedKey(fake)

        fake.values[key] = ""
        assertEquals(emptySet<GuideStep>(), store.completedSteps)

        fake.values[key] = " , ,"
        assertEquals(emptySet<GuideStep>(), store.completedSteps)

        fake.values[key] = "NOT_A_STEP"
        assertEquals(emptySet<GuideStep>(), store.completedSteps)
    }

    @Test
    fun 待播放标记可写可清() {
        val store = FunctionGuideStore(FakeKeyValue())
        assertFalse(store.pending)
        store.markPending()
        assertTrue(store.pending)
        store.clearPending()
        assertFalse(store.pending)
    }

    @Test
    fun 已播放标记写入后一直为真() {
        val store = FunctionGuideStore(FakeKeyValue())
        assertFalse(store.seen)
        store.markSeen()
        assertTrue(store.seen)
        store.markSeen()
        assertTrue(store.seen)
    }
}
