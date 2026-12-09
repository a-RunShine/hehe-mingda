package edu.swun.aci.app.data

import android.content.Context
import edu.swun.aci.app.cred.CredentialVault

/**
 * 进程内**唯一**的 [DataStoreStateStore]。
 *
 * 为什么必须是单例：`androidx.datastore.core.DataStore` 对同一个文件在每个 OS 进程里
 * 只允许一个活动实例，第二个实例会直接抛 `IllegalStateException`。而
 * [edu.swun.aci.app.probe.BootReceiver]、[edu.swun.aci.app.probe.MorningSyncWorker]、
 * [edu.swun.aci.app.probe.ProbeForegroundService] 与 `MainActivity` **全部跑在同一个
 * 进程里** —— 各自 new 一个等于给真机埋一颗「偶发崩溃」。
 *
 * 因此：拿实例一律走这里，且**任何壳层都不得调用 `close()`**。关掉之后同一进程里
 * 再也建不出新实例（DataStore 的写 actor 已经停掉），而下一个闹钟还会来要。
 * 单测不走这里，它们直接在 `TemporaryFolder` 上构造 [DataStoreStateStore]。
 */
object AppStateStoreProvider {

    @Volatile
    private var instance: DataStoreStateStore? = null

    /** 双检锁：并发首次访问（闹钟广播 + Activity 同时）也只造一个实例。 */
    fun get(context: Context): DataStoreStateStore {
        instance?.let { return it }
        return synchronized(this) {
            instance ?: create(context).also { instance = it }
        }
    }

    private fun create(context: Context): DataStoreStateStore {
        // applicationContext：三个壳层的生命周期都不如进程长，传 Activity/Receiver 的
        // context 会让 DataStore 的协程作用域强引用住它。
        val appContext = context.applicationContext
        return DataStoreStateStore(appContext, CredentialVault(appContext))
    }
}
