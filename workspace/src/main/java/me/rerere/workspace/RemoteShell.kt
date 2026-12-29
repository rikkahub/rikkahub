package me.rerere.workspace

import java.io.Closeable
import java.io.InputStream
import java.io.OutputStream

/** 远程环境里带 PTY 的交互式 shell。除了读写流, 其余方法都可能走网络, 不能在主线程调用 */
interface RemoteShell : Closeable {
    /** shell 的输出 */
    val inputStream: InputStream

    /** shell 的输入 */
    val outputStream: OutputStream

    /** shell 不是自己退出时的原因, 显示在终端里; 正常退出或被 [close] 时为 null */
    val lostReason: String?

    fun resize(columns: Int, rows: Int)

    /** 阻塞到 shell 结束, 返回退出码; 没收到退出码 (掉线、被信号结束或被 [close]) 时返回 null */
    fun waitFor(): Int?
}
