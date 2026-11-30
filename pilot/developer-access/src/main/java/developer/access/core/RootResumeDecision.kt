package developer.access.core

/**
 * Root 通道重启后自动恢复的**判定**（纯函数，便于单测固定规则）。
 *
 * 恢复流程本身需要执行 su 预检并启动执行器，无法在纯 JUnit 中验证；但“是否应尝试
 * 恢复”只取决于两个事实——用户上次是否将开关设为开启（标记在位），以及本机当前
 * 是否仍具备提权条件（su 可用）。将判定抽为纯函数，避免恢复流程随时间偏移为
 * “有标记就盲试”（无 su 时弹出无效授权窗）或“有 su 就启动”（用户已关闭开关）。
 */
object RootResumeDecision {

    /**
     * 进程启动/沙箱就绪时是否应尝试恢复 Root 执行器。
     *
     * @param markerPresent 开启标记文件是否存在（用户上次开启成功后由宿主写入）。
     * @param suAvailable 本机当前是否解析得到可执行的 su（静态探测，不触发授权弹窗）。
     * @return true 才进入"su -c id 预检 → 起执行器"的完整恢复流程；
     *   预检被拒或启动失败时标记**保留**，下次进程启动再试。
     */
    fun shouldResumeMarker(markerPresent: Boolean, suAvailable: Boolean): Boolean =
        markerPresent && suAvailable
}
