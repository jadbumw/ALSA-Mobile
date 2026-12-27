package com.aliothmoon.maafw.settings

import com.aliothmoon.preferences.PrefKey
import com.aliothmoon.preferences.PrefSchema

/** Shizuku 官方包名，manifest 的 `<queries>` 里声明的就是它 */
private const val SHIZUKU_PACKAGE = "moe.shizuku.privileged.api"

/**
 * app 级设置，与 `UserConfiguration` 分开存
 *
 * `UserConfiguration` 走 schemaVersion 信封 + 版本不符即重置；
 * 提权后端这类设置不该跟着它一起被重置，所以另起一个 Preferences DataStore
 *
 * 字段一律声明成 String：`@PrefSchema` 生成的 key 按字段类型选 preferencesKey，
 * 枚举与布尔都以文本落盘，改默认值不会让老数据变成非法值（见 [AppSettingsManager] 的解析）
 */
@PrefSchema
data class AppSettings(
    /** [com.aliothmoon.maafw.domain.RemoteBackend] 的 name */
    @PrefKey(default = "SHIZUKU")
    val startupBackend: String = "SHIZUKU",

    /** 用户在引导弹窗上点过「不再提醒」 */
    @PrefKey(default = "false")
    val skipShizukuCheck: String = "false",

    /** Shizuku 管理器的包名；有 ROM 内置了自己的分发，允许指到别处 */
    @PrefKey(default = SHIZUKU_PACKAGE)
    val shizukuLaunchPackage: String = SHIZUKU_PACKAGE,

    /** 旧版日志自动清理开关；现日志固定保留近 3 天并自动清理，仅保留字段兼容旧配置 */
    @PrefKey(default = "true")
    val autoCleanLogs: String = "true",

    /** [com.aliothmoon.maafw.theme.ThemeStyle] 的 name；DEFAULT 暖石蓝，SEMI_DESIGN 取 Semi Design 配色 */
    @PrefKey(default = "DEFAULT")
    val themeStyle: String = "DEFAULT",

    /** [com.aliothmoon.maafw.domain.AlasMirror] 的 name；ALAS 热更新 git/CDN/pip 一起切 */
    @PrefKey(default = "CN")
    val alasMirror: String = "CN",

    /** 上次热更新成功时生效的镜像档；与 alasMirror 不一致 = 下次启动强制全量重同步 */
    @PrefKey(default = "CN")
    val alasMirrorSynced: String = "CN",

)
