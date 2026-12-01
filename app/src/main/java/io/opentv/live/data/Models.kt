package io.opentv.live.data

/** 一个直播频道 */
data class Channel(
    val id: String,
    val name: String,
    val tvgId: String,
    val logo: String,
    val group: String,
    val url: String,
    val sourceId: String,
    val number: Int = 0,
    /** 同名频道的其它来源/地址（聚合后才有，第一项是本卡片的代表地址）；未聚合时为空 */
    val variants: List<Channel> = emptyList()
) {
    val groupName: String
        get() = group.ifBlank { DEFAULT_GROUP }

    /** 收藏与聚合使用的规范化键：去掉分辨率后缀和空白，忽略大小写 */
    val favKey: String
        get() = normalizeKey(name)

    /** 所有可播放的条目：聚合时为各来源，否则只有自己 */
    val allVariants: List<Channel>
        get() = if (variants.isEmpty()) listOf(this) else variants

    companion object {
        const val DEFAULT_GROUP = "未分组"

        private val resSuffix = Regex("""\s*[（(]?\s*(1080[PIpi]|720[PIpi]|2160[PIpi]|4K|8K|UHD|高清|超高清|标清|HD)\s*[)）]?\s*$""")

        fun normalizeKey(name: String): String =
            name.replace(resSuffix, "").replace(Regex("\\s+"), "").lowercase()
    }
}

/** 播放源。kind = url 表示远程订阅地址，file 表示本地导入的文件 */
data class Source(
    val id: String,
    val name: String,
    val url: String,
    val kind: String = KIND_URL,
    val epgUrl: String = "",
    val userAgent: String = "",
    val referer: String = "",
    /** 自定义请求头，每行 "Key: Value" */
    val headers: String = "",
    val enabled: Boolean = true,
    val autoUpdate: Boolean = true,
    val channelCount: Int = 0,
    val lastUpdate: Long = 0L,
    val lastError: String = ""
) {
    val isFile: Boolean get() = kind == KIND_FILE

    companion object {
        const val KIND_URL = "url"
        const val KIND_FILE = "file"
    }
}

/** 节目单中的一条节目 */
data class Program(
    val channelKey: String,
    val title: String,
    val desc: String,
    val start: Long,
    val stop: Long
)
