package io.opentv.live.data

import android.content.Context

/**
 * 应用设置。全部用 SharedPreferences 持久化，不依赖任何账号或会员。
 */
class Prefs(context: Context) {

    private val sp = context.applicationContext.getSharedPreferences("freetv", Context.MODE_PRIVATE)

    /** 启动时自动更新播放源 */
    var autoUpdateOnStart: Boolean
        get() = sp.getBoolean("auto_update", true)
        set(value) = sp.edit().putBoolean("auto_update", value).apply()

    /** 启动时自动更新节目单 */
    var autoUpdateEpg: Boolean
        get() = sp.getBoolean("auto_update_epg", true)
        set(value) = sp.edit().putBoolean("auto_update_epg", value).apply()

    /** 过滤标清源；仅新安装默认关闭，已有用户的设置保持不变 */
    var filterSd: Boolean
        get() = sp.getBoolean("filter_sd", false)
        set(value) = sp.edit().putBoolean("filter_sd", value).apply()

    /** 过滤 AVS/AVS2 编码源；仅新安装默认关闭，已有用户的设置保持不变 */
    var filterAvs: Boolean
        get() = sp.getBoolean("filter_avs", false)
        set(value) = sp.edit().putBoolean("filter_avs", value).apply()

    /** 同名频道是否合并成一张卡片（聚合）；关闭后各来源的同名频道各自显示，默认开启 */
    var mergeSameName: Boolean
        get() = sp.getBoolean("merge_same_name", true)
        set(value) = sp.edit().putBoolean("merge_same_name", value).apply()

    /** 换台时保留上一画面 */
    var keepLastFrame: Boolean
        get() = sp.getBoolean("keep_last_frame", true)
        set(value) = sp.edit().putBoolean("keep_last_frame", value).apply()

    /** 硬解优先，失败回落软解 */
    var hardwareFirst: Boolean
        get() = sp.getBoolean("hw_first", true)
        set(value) = sp.edit().putBoolean("hw_first", value).apply()

    /** 播放稳定后预热下一个频道，关闭可减少后台流量和解码开销 */
    var preloadNext: Boolean
        get() = sp.getBoolean("preload_next", true)
        set(value) = sp.edit().putBoolean("preload_next", value).apply()

    /** 频道列表是否网格模式 */
    var gridMode: Boolean
        get() = sp.getBoolean("grid_mode", true)
        set(value) = sp.edit().putBoolean("grid_mode", value).apply()

    /** 是否显示网络检测信息：连接速度圆点、IPv4/IPv6 标签（聚合标记不受此开关影响） */
    var netInfoEnabled: Boolean
        get() = sp.getBoolean("net_info", true)
        set(value) = sp.edit().putBoolean("net_info", value).apply()

    /** 收藏是否已从「频道 id」迁移为「规范化名称」（只迁移一次） */
    var favKeysMigrated: Boolean
        get() = sp.getBoolean("fav_keys_v2", false)
        set(value) = sp.edit().putBoolean("fav_keys_v2", value).apply()

    /** 上次选中的分组（空串表示"全部"） */
    var selectedGroup: String
        get() = sp.getString("selected_group", "") ?: ""
        set(value) = sp.edit().putString("selected_group", value).apply()

    /** 上次播放的频道 */
    var lastChannelId: String
        get() = sp.getString("last_channel", "") ?: ""
        set(value) = sp.edit().putString("last_channel", value).apply()

    /** 当前生效的 EPG 地址（来自播放源或手动设置） */
    var epgUrl: String
        get() = sp.getString("epg_url", "") ?: ""
        set(value) = sp.edit().putString("epg_url", value).apply()

    /** 默认请求头，用于部分需要 UA/Referer 的源 */
    var defaultUserAgent: String
        get() = sp.getString("ua", DEFAULT_UA) ?: DEFAULT_UA
        set(value) = sp.edit().putString("ua", value).apply()

    var defaultReferer: String
        get() = sp.getString("referer", "") ?: ""
        set(value) = sp.edit().putString("referer", value).apply()

    /** 播放源配置（JSON） */
    var sourcesJson: String
        get() = sp.getString("sources", "") ?: ""
        set(value) = sp.edit().putString("sources", value).apply()

    val favorites: Set<String>
        get() = sp.getStringSet("favorites", emptySet())?.toHashSet() ?: HashSet()

    fun isFavorite(channelId: String): Boolean = favorites.contains(channelId)

    /** 返回收藏后的状态 */
    fun toggleFavorite(channelId: String): Boolean {
        val set = HashSet(favorites)
        val added = if (set.contains(channelId)) {
            set.remove(channelId)
            false
        } else {
            set.add(channelId)
            true
        }
        sp.edit().putStringSet("favorites", set).apply()
        return added
    }

    /** 整体替换收藏集合，用于收藏迁移 */
    fun replaceFavorites(keys: Set<String>) {
        sp.edit().putStringSet("favorites", HashSet(keys)).apply()
    }

    companion object {
        const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 9; TV) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0 Safari/537.36"
    }
}
