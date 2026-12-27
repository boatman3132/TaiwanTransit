package com.louishsueh.taiwantransit.widget

import com.louishsueh.taiwantransit.persistence.AppGroup
import com.louishsueh.taiwantransit.util.attempt
import java.util.UUID

/** 每個小工具各自的設定：顯示哪一個收藏群組（iOS 的「編輯小工具」） */
object WidgetSettings {
    private fun key(id: Int) = "widget.group.$id"

    fun groupID(id: Int): UUID? = AppGroup.defaults.string(key(id))?.let { attempt { UUID.fromString(it) } }

    fun setGroup(id: Int, group: UUID) = AppGroup.defaults.set(key(id), group.toString())

    fun remove(id: Int) = AppGroup.defaults.remove(key(id))
}
