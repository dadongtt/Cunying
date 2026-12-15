package com.myAllVideoBrowser.util

import java.io.File

object CacheFileSafety {
    fun inside(root: File, file: File): Boolean = runCatching {
        val base = root.canonicalFile
        val target = file.canonicalFile
        target.path.startsWith(base.path + File.separator) && file.absoluteFile.path == target.path
    }.getOrDefault(false)
    fun bytes(root: File, target: File): Long {
        if (!inside(root, target)) return 0
        return if (target.isFile) target.length() else target.listFiles().orEmpty().sumOf { bytes(root, it) }
    }
    fun remove(root: File, target: File): Long {
        if (!inside(root, target)) return 0
        if (target.isFile) { val size = target.length(); return if (target.delete()) size else 0 }
        val removed = target.listFiles().orEmpty().sumOf { remove(root, it) }
        target.delete()
        return removed
    }
    fun removeChecked(root: File, target: File): Long {
        require(inside(root, target)) { "清理目标超出缓存目录" }
        val bytes = remove(root, target)
        check(!target.exists()) { "临时文件未删除：${target.name}" }
        return bytes
    }
    fun orphan(retained: Boolean, metadataExists: Boolean, modified: Long, now: Long): Boolean =
        !retained && !metadataExists && now - modified > 86400000L
}
