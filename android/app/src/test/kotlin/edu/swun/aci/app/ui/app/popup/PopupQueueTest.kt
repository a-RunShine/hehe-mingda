package edu.swun.aci.app.ui.app.popup

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 排队状态机：一次只开一张、同对象更新、不同对象排队、阻塞优先、关闭推进、重复关闭不越界。
 *
 * 只断言外部行为（当前是谁、队列里是谁、顺序如何），不碰内部实现；
 * 用轻量 [Item] 代替真实请求，保证这里是纯 JVM 测试。
 */
class PopupQueueTest {

    private data class Item(
        override val objectId: String,
        override val variant: PopupVariant = PopupVariant.DIALOG,
        override val priority: PopupPriority = PopupPriority.NORMAL,
        val label: String = objectId,
    ) : PopupItem

    private fun state(vararg items: Item) = PopupQueueState<Item>(waiting = items.toList())

    @Test
    fun 空状态展示第一个请求() {
        val next = PopupQueue.show(PopupQueueState<Item>(), Item("a"))
        assertEquals("a", next.current?.objectId)
        assertTrue(next.waiting.isEmpty())
    }

    @Test
    fun 不同对象排队且一次只开一张() {
        val first = PopupQueue.show(PopupQueueState<Item>(), Item("a"))
        val second = PopupQueue.show(first, Item("b"))
        assertEquals("a", second.current?.objectId)
        assertEquals(listOf("b"), second.waiting.map { it.objectId })
        assertEquals(1, second.waiting.size)
    }

    @Test
    fun 同一对象就地更新当前这张() {
        val first = PopupQueue.show(PopupQueueState<Item>(), Item("a"))
        val updated = PopupQueue.show(first, Item("a", label = "新内容"))
        assertEquals("a", updated.current?.objectId)
        assertEquals("新内容", updated.current?.label)
        assertTrue(updated.waiting.isEmpty())
    }

    @Test
    fun 同对象更新不改变队列里的位置() {
        val first = PopupQueue.show(PopupQueueState<Item>(), Item("a"))
        val second = PopupQueue.show(first, Item("b"))
        val third = PopupQueue.show(second, Item("c"))
        val updated = PopupQueue.show(third, Item("b", label = "b2"))
        assertEquals("a", updated.current?.objectId)
        assertEquals(listOf("b", "c"), updated.waiting.map { it.objectId })
        assertEquals("b2", updated.waiting.first().label)
    }

    @Test
    fun 关闭当前后推进下一条() {
        val first = PopupQueue.show(PopupQueueState<Item>(), Item("a"))
        val second = PopupQueue.show(first, Item("b"))
        val third = PopupQueue.show(second, Item("c"))
        val after = PopupQueue.dismiss(third)
        assertEquals("b", after.current?.objectId)
        assertEquals(listOf("c"), after.waiting.map { it.objectId })
    }

    @Test
    fun 指定对象关闭只移除该对象不误伤当前() {
        val first = PopupQueue.show(PopupQueueState<Item>(), Item("a"))
        val second = PopupQueue.show(first, Item("b"))
        val third = PopupQueue.show(second, Item("c"))
        val after = PopupQueue.dismiss(third, "c")
        assertEquals("a", after.current?.objectId)
        assertEquals(listOf("b"), after.waiting.map { it.objectId })
    }

    @Test
    fun 重复关闭不越界也不抛异常() {
        val open = PopupQueue.show(PopupQueueState<Item>(), Item("a"))
        val once = PopupQueue.dismiss(open)
        val twice = PopupQueue.dismiss(once)
        val thrice = PopupQueue.dismiss(twice)
        assertNull(twice.current)
        assertTrue(twice.waiting.isEmpty())
        assertTrue(thrice.isEmpty)
    }

    @Test
    fun 关闭一个不存在的对象不改变状态() {
        val open = PopupQueue.show(PopupQueueState<Item>(), Item("a"))
        val after = PopupQueue.dismiss(open, "nope")
        assertEquals("a", after.current?.objectId)
        assertTrue(after.waiting.isEmpty())
    }

    @Test
    fun 阻塞请求立即替换当前普通弹窗() {
        val normal = PopupQueue.show(PopupQueueState<Item>(), Item("a"))
        val blocking = Item("auth", priority = PopupPriority.BLOCKING)
        val after = PopupQueue.show(normal, blocking)
        assertEquals("auth", after.current?.objectId)
        // 被替换的普通弹窗不会自动回来：阻塞期间只允许一张。
        assertTrue(after.waiting.isEmpty())
    }

    @Test
    fun 普通请求不会抢在阻塞弹窗前面() {
        val blocking = Item("auth", priority = PopupPriority.BLOCKING)
        val current = PopupQueue.show(PopupQueueState<Item>(), blocking)
        val after = PopupQueue.show(current, Item("failure"))
        assertEquals("auth", after.current?.objectId)
        assertEquals(listOf("failure"), after.waiting.map { it.objectId })
    }

    @Test
    fun 阻塞请求排队时排到普通请求前面() {
        // 当前已经是阻塞弹窗，后来的阻塞请求不能抢占（不允许两层模态），只能排队；
        // 排队时它必须排到普通请求前面。
        val current = PopupQueue.show(
            PopupQueueState<Item>(),
            Item("auth", priority = PopupPriority.BLOCKING),
        )
        val withNormal = PopupQueue.show(current, Item("b"))
        val withBlocking = PopupQueue.show(withNormal, Item("c", priority = PopupPriority.BLOCKING))
        assertEquals("auth", withBlocking.current?.objectId)
        assertEquals(listOf("c", "b"), withBlocking.waiting.map { it.objectId })
    }

    @Test
    fun 多个阻塞请求之间保持先来先到() {
        val current = PopupQueue.show(PopupQueueState<Item>(), Item("a", priority = PopupPriority.BLOCKING))
        val one = PopupQueue.show(current, Item("b", priority = PopupPriority.BLOCKING))
        val two = PopupQueue.show(one, Item("c", priority = PopupPriority.BLOCKING))
        val normal = PopupQueue.show(two, Item("d"))
        assertEquals(listOf("b", "c", "d"), normal.waiting.map { it.objectId })
    }

    @Test
    fun 关闭阻塞弹窗后下一个阻塞接管() {
        val current = PopupQueue.show(PopupQueueState<Item>(), Item("a", priority = PopupPriority.BLOCKING))
        val queued = PopupQueue.show(current, Item("b", priority = PopupPriority.BLOCKING))
        val after = PopupQueue.dismiss(queued)
        assertEquals("b", after.current?.objectId)
    }

    @Test
    fun 只更新已存在的同一对象() {
        val open = PopupQueue.show(PopupQueueState<Item>(), Item("a"))
        val updated = PopupQueue.update(open, Item("a", label = "新"))
        assertEquals("新", updated?.current?.label)

        val missing = PopupQueue.update(open, Item("missing"))
        assertNull(missing)
    }

    @Test
    fun 更新排队中的对象不改变顺序() {
        val first = PopupQueue.show(PopupQueueState<Item>(), Item("a"))
        val second = PopupQueue.show(first, Item("b"))
        val third = PopupQueue.show(second, Item("c"))
        val updated = PopupQueue.update(third, Item("b", label = "b2"))
        assertEquals(listOf("b", "c"), updated?.waiting?.map { it.objectId })
        assertEquals("b2", updated?.waiting?.first()?.label)
    }

    @Test
    fun 同一对象即使提升为阻塞也只会更新当前这张() {
        val open = PopupQueue.show(PopupQueueState<Item>(), Item("a"))
        val updated = PopupQueue.show(open, Item("a", priority = PopupPriority.BLOCKING))
        assertEquals("a", updated.current?.objectId)
        assertEquals(PopupPriority.BLOCKING, updated.current?.priority)
        assertTrue(updated.waiting.isEmpty())
    }
}
