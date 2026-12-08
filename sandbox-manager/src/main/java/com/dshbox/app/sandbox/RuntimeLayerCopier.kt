package com.dshbox.app.sandbox

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes

/**
 * 运行环境层的整树复制（[Files.move] 不可用时兜底）。
 *
 * 为什么不用 `File.copyRecursively`：Kotlin 的实现在 walk 到每个条目后先做一次
 * `exists()` 判断（会跟随链接），遇到**悬空软链**直接抛
 * `NoSuchFileException("The source file doesn't exist.")`。随包 base 层共 766 条
 * 软链，其中 43 条在宿主上悬空（23 条 `etc/alternatives` 指向已被裁剪的手册页、
 * 4 条 systemd `.wants`、4 条 `/dev` 下的设备链接等），任意一条
 * 就会让复制中断。
 *
 * 本实现按条目类型逐个处理：
 *  - 软链：用 `readSymbolicLink` 取**原始目标**原样重建，绝对目标不改写成
 *    宿主路径；目标不存在也不影响复制（不跟随、不判存在）；
 *  - 普通文件：复制内容 + 属性（保留可执行位等权限）；
 *  - 目录：先建目录，子项写完后回填权限（避免 0555 目录挡住写入）；
 *  - 设备 / FIFO / socket：不读取（读 /dev/zero 会无休止），计数后跳过——
 *    层包解包阶段本来就跳过这些条目（见 [BundleManager]），这里只是防御。
 *
 * 纯 java.io / java.nio.file 实现，不触 Android API，可在 JVM 单测里覆盖。
 */
internal object RuntimeLayerCopier {

    data class Stats(val files: Int, val links: Int, val skippedSpecial: Int)

    fun copyPreservingLinks(src: File, dest: File): Stats {
        val srcRoot = src.toPath()
        val destRoot = dest.toPath()
        var files = 0
        var links = 0
        var special = 0
        Files.walkFileTree(
            srcRoot,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
                    Files.createDirectories(destRoot.resolve(srcRoot.relativize(dir).toString()))
                    return FileVisitResult.CONTINUE
                }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    val target = destRoot.resolve(srcRoot.relativize(file).toString())
                    when {
                        attrs.isSymbolicLink -> {
                            Files.deleteIfExists(target)
                            Files.createSymbolicLink(target, Files.readSymbolicLink(file))
                            links++
                        }
                        attrs.isRegularFile -> {
                            Files.copy(
                                file,
                                target,
                                StandardCopyOption.REPLACE_EXISTING,
                                StandardCopyOption.COPY_ATTRIBUTES,
                            )
                            files++
                        }
                        else -> special++
                    }
                    return FileVisitResult.CONTINUE
                }

                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = throw exc

                override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult {
                    if (exc != null) throw exc
                    val target = destRoot.resolve(srcRoot.relativize(dir).toString())
                    // 权限回填失败不影响内容完整性（部分文件系统不支持 POSIX 权限）。
                    runCatching {
                        Files.setPosixFilePermissions(target, Files.getPosixFilePermissions(dir))
                    }
                    return FileVisitResult.CONTINUE
                }
            },
        )
        return Stats(files = files, links = links, skippedSpecial = special)
    }
}
