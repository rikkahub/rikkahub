package me.rerere.workspace

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/**
 * 递归删除, 遇到软链只删链接本身, 不进入它指向的目录。
 *
 * 凡是工作区 shell 能写到的目录 (Rootfs、/workspace 以及 /skills 等挂载源) 都必须用它, 不能用
 * [File.deleteRecursively]: 后者会跟随软链, 而 Rootfs 里指向 /sdcard 的链接在宿主机上会解析到真实的共享存储,
 * 导致用户文件被一并删除 (#2513)。
 *
 * 语义与 [File.deleteRecursively] 一致: 单项失败时继续删其余的, 全部删除或本来就不存在时返回 true。
 */
fun File.deleteRecursivelyNoFollow(): Boolean {
    val root = toPath()
    // walkFileTree 默认不跟随软链, 软链 (包括 root 本身是软链) 会走 visitFile
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult = delete(file)

        override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = delete(file)

        override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult = delete(dir)

        private fun delete(path: Path): FileVisitResult {
            try {
                Files.deleteIfExists(path)
            } catch (_: IOException) {
                // 任何一项删不掉, 它的上级目录也会留下, 由最后的存在性检查体现
            }
            return FileVisitResult.CONTINUE
        }
    })
    return !Files.exists(root, LinkOption.NOFOLLOW_LINKS)
}
