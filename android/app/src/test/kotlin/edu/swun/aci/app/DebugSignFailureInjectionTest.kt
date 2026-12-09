package edu.swun.aci.app

import edu.swun.aci.app.data.CredentialLoadSource
import edu.swun.aci.app.data.DataStoreStateStore
import edu.swun.aci.app.data.DebugSignFailureInjection
import edu.swun.aci.signer.CredentialLoad
import edu.swun.aci.signer.SignFailureReason
import edu.swun.aci.signer.SignFailureSource
import edu.swun.aci.signer.SignFailureStatus
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * debug 注入对象的行为契约（#253）。
 *
 * 源码守门证明「debug 守卫还在」，这里证明「写出来的事实真的能被提醒链路看到」，
 * 以及重复注入 / 收口条数这类只有真实 DataStore 才暴露的行为。
 *
 * 跑法：gradle -p android :app:testDebugUnitTest --tests "edu.swun.aci.app.DebugSignFailureInjectionTest"
 */
class DebugSignFailureInjectionTest {

    @get:Rule
    val temp: TemporaryFolder = TemporaryFolder()

    private val cst: ZoneId = ZoneId.of("Asia/Shanghai")

    private class FakeCredentials : CredentialLoadSource {
        override fun load(): CredentialLoad = CredentialLoad.Absent
        override fun clear() = Unit
    }

    private fun open(dir: File): DataStoreStateStore =
        DataStoreStateStore(dir, FakeCredentials(), cst)

    private fun dateOf(epochMillis: Long): LocalDate =
        Instant.ofEpochMilli(epochMillis).atZone(cst).toLocalDate()

    /** 固定时刻，避免测试在本地午夜前后跨天。 */
    private fun fixedNow(): Long =
        LocalDate.of(2026, 12, 3).atTime(9, 0).atZone(cst).toInstant().toEpochMilli()

    @Test
    fun `注入事实写回为可见的OPEN且字段符合契约`() = runBlocking {
        val dir = temp.newFolder("inject-fields")
        val now = fixedNow()
        val store = open(dir)
        try {
            val activityId = DebugSignFailureInjection.inject(
                store,
                SignFailureReason.OUT_OF_SCOPE,
                now,
            )
            assertNotNull("注入没有写出可见的失败事实", activityId)
            assertTrue(
                "activityId 没有使用 debug-inject- 前缀：" + activityId,
                activityId!!.startsWith(DataStoreStateStore.DEBUG_INJECT_ACTIVITY_PREFIX),
            )
            assertEquals(DebugSignFailureInjection.activityIdFor(SignFailureReason.OUT_OF_SCOPE), activityId)

            val failure = store.signFailureById(activityId)
            assertNotNull(failure)
            assertEquals(SignFailureSource.AUTO, failure!!.source)
            assertEquals(SignFailureStatus.OPEN, failure.status)
            assertFalse(failure.prompted)
            assertEquals(
                "注入事实的保留时长不等于 EXPIRES_IN_MILLIS",
                DebugSignFailureInjection.EXPIRES_IN_MILLIS,
                failure.expiresAtEpochMillis - now,
            )
            // 用户可见查询也要真的看得到，而不只是文件里有。
            val visible = store.loadSignFailures(dateOf(now), now)
            assertTrue(visible.any { it.activityId == activityId })
        } finally {
            store.close()
        }
    }

    @Test
    fun `收口后再注入恢复为OPEN且未弹过`() = runBlocking {
        val dir = temp.newFolder("reinject-after-closure")
        val now = fixedNow()
        val activityId = DebugSignFailureInjection.activityIdFor(SignFailureReason.OUT_OF_SCOPE)
        val store = open(dir)
        try {
            // 第一次注入 → 模拟浮窗展示过（prompted=true）→ 模拟补签成功收口。
            assertNotNull(DebugSignFailureInjection.inject(store, SignFailureReason.OUT_OF_SCOPE, now))
            store.markSignFailurePrompted(activityId)
            assertEquals(1, DebugSignFailureInjection.resolveInjected(store))
            assertEquals(SignFailureStatus.RESOLVED, store.signFailureById(activityId)!!.status)

            // 第二次注入必须重新回到可见的 OPEN，且 prompted 重新为 false。
            assertNotNull(
                "收口后再注入没有恢复成可见事实",
                DebugSignFailureInjection.inject(store, SignFailureReason.OUT_OF_SCOPE, now + 1_000),
            )
            val again = store.signFailureById(activityId)!!
            assertEquals(SignFailureStatus.OPEN, again.status)
            assertFalse(again.prompted)

            // 活动过期收口 → 再注入，同样必须恢复。
            assertEquals(1, DebugSignFailureInjection.expireInjected(store))
            assertEquals(SignFailureStatus.EXPIRED, store.signFailureById(activityId)!!.status)
            assertNotNull(
                "过期收口后再注入没有恢复成可见事实",
                DebugSignFailureInjection.inject(store, SignFailureReason.OUT_OF_SCOPE, now + 2_000),
            )
            val recovered = store.signFailureById(activityId)!!
            assertEquals(SignFailureStatus.OPEN, recovered.status)
            assertFalse(recovered.prompted)
        } finally {
            store.close()
        }
    }

    @Test
    fun `收口动作返回实际变更条数`() = runBlocking {
        val dir = temp.newFolder("closure-counts")
        val now = fixedNow()
        val store = open(dir)
        try {
            // 什么都没注入：两条收口动作都不该报「处理了 2 条」。
            assertEquals(0, DebugSignFailureInjection.resolveInjected(store))
            assertEquals(0, DebugSignFailureInjection.expireInjected(store))

            assertNotNull(
                DebugSignFailureInjection.inject(store, SignFailureReason.OUT_OF_SCOPE, now),
            )
            assertEquals(1, DebugSignFailureInjection.resolveInjected(store))
            assertEquals(0, DebugSignFailureInjection.resolveInjected(store))

            // 已 RESOLVED 的那条不再是 OPEN；新注入一条后，过期收口只能算 1 条。
            assertNotNull(
                DebugSignFailureInjection.inject(store, SignFailureReason.UNKNOWN_SERVER_REASON, now),
            )
            assertEquals(1, DebugSignFailureInjection.expireInjected(store))
            assertEquals(0, DebugSignFailureInjection.expireInjected(store))
        } finally {
            store.close()
        }
    }
}
