package com.aliothmoon.maafw.provision

/**
 * rootfs 资产的 ABI 解析
 *
 * 背景：jniLibs/<abi>/ 由 AGP 按 ABI 自动过滤，但 assets/rootfs/ 不会——
 * 同一个 APK 里放两份 rootfs（x86_64 与 arm64 各 ~325MB）会让包体翻倍。
 * 故按 ABI 分目录摆放，运行时按设备支持的 ABI 依次探测：
 *
 *   assets/rootfs/x86_64/rootfs.tar.xz + BUILD_MANIFEST
 *   assets/rootfs/arm64-v8a/rootfs.tar.xz + BUILD_MANIFEST
 *
 * 单目录布局（assets/rootfs/rootfs.tar.xz）继续支持，作为只有一种架构时的简写，
 * 且优先于分目录探测——老包升级后仍是同一个文件，不该无谓重解压。
 */
object RootfsAbi {

    /** 资产根目录（assets 内） */
    const val ASSET_ROOT = "rootfs"

    /** 分目录布局下某 ABI 的资产前缀，形如 rootfs/x86_64 */
    fun assetDir(abi: String): String = "$ASSET_ROOT/$abi"

    /**
     * 设备 ABI 探测顺序
     *
     * 用 Build.SUPPORTED_ABIS 而非 SUPPORTED_64_BIT_ABIS：ALAS 的 rootfs 只提供
     * 64 位用户态，32 位设备（armeabi-v7a/x86）装了也跑不起来，但探测顺序里
     * 放前面无妨——没有对应资产时会被跳过。
     *
     * 顺序即优先级：SUPPORTED_ABIS 的第一项是设备首选 ABI。
     */
    fun candidateAbis(supportedAbis: List<String>): List<String> =
        supportedAbis.filter { it.isNotBlank() }.distinct()

    /**
     * 选出第一个真正带着 rootfs 资产的 ABI
     *
     * @param hasAsset 判定某个资产路径是否存在
     * @return 命中的 ABI；一个都没有则返回 null（调用方据此报告「未内置 rootfs」）
     */
    fun selectAbi(
        supportedAbis: List<String>,
        hasAsset: (String) -> Boolean,
    ): String? {
        for (abi in candidateAbis(supportedAbis)) {
            val dir = assetDir(abi)
            if (hasAsset("$dir/$ARCHIVE_NAME") && hasAsset("$dir/$MANIFEST_NAME")) {
                return abi
            }
        }
        return null
    }

    /** 归档文件名 */
    const val ARCHIVE_NAME = "rootfs.tar.xz"

    /** 版本清单文件名 */
    const val MANIFEST_NAME = "BUILD_MANIFEST"
}
