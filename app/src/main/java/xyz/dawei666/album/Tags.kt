package xyz.dawei666.album

// 打包时兜底默认值（移植 afilmory-web/src/tags.ts）。
// 权威来源是 R2 life/folders.json：启动拉到后覆盖默认值，拉不到就用这两张表。
// 此后改图标/排序日期只改 R2 那一个文件，不用重新打包——与 web 同模式。
object Tags {
    private val ICONS = mapOf(
        "哈尔滨" to "❄️", "绍兴" to "🛶", "植物园" to "🌳", "合肥" to "🏙️",
        "厦门" to "🌊", "平潭" to "🏝️", "周庄" to "🌉", "牛草山" to "⛰️",
        "桢桢" to "👧", "吉卜力" to "🎨", "旅游" to "🌍", "婚礼" to "💒",
        "杭州" to "🏞️", "老家" to "🏡", "生活" to "🌈", "风景" to "🏞️",
        "美食" to "🍜", "人物" to "👤", "动物" to "🐾", "建筑" to "🏛️",
        "夜景" to "🌃", "日落" to "🌅", "花卉" to "🌸", "街拍" to "📷",
        "自拍" to "🤳", "聚会" to "🎉", "运动" to "⚽", "海滩" to "🏖️",
        "山川" to "⛰️", "城市" to "🌆", "乡村" to "🌾", "雪景" to "❄️",
        "星空" to "🌌", "其他" to "📁"
    )

    // 文件夹虚拟日期：只决定 tag 栏排序（'2099-…' 置顶），不是真实拍摄日期
    private val DATES = mapOf(
        "生活" to "2099-12-01", "旅游" to "2099-11-01", "桢桢" to "2099-10-01",
        "合肥" to "2099-09-01", "老家" to "2099-08-01", "吉卜力" to "2026-07-01",
        "杭州" to "2026-03-01", "厦门" to "2025-10-06", "平潭" to "2025-10-02",
        "牛草山" to "2025-09-02", "周庄" to "2025-04-01", "哈尔滨" to "2025-01-08",
        "绍兴" to "2024-05-01", "植物园" to "2023-12-04", "婚礼" to "2025-01-02"
    )

    // folders.json 覆盖层（拉到即替换；空 map = 全走内置默认）
    @Volatile
    var override: Map<String, FolderMeta> = emptyMap()

    fun iconFor(folder: String): String =
        override[folder]?.icon ?: ICONS[folder] ?: "🏷️"

    fun folderDate(folder: String): String? =
        override[folder]?.date ?: DATES[folder]
}