package com.louishsueh.taiwantransit

import com.louishsueh.taiwantransit.persistence.FavoriteGroup
import com.louishsueh.taiwantransit.persistence.FavoritesData
import com.louishsueh.taiwantransit.persistence.FavoritesPersistence
import com.louishsueh.taiwantransit.persistence.MemoryStore
import com.louishsueh.taiwantransit.widget.FavoritesProvider
import com.louishsueh.taiwantransit.widget.WidgetFamily
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.util.UUID

/** 小工具的資料與尺寸（畫面見 androidTest 的 `WidgetSnapshotTests`） */
class WidgetTests {
    @Test fun testEntryUsesFavoritesFromSharedStore() {
        // 小工具讀取的收藏資料格式與 App 相同
        val defaults = MemoryStore()
        val item = FavoritesProvider.sampleRows[0].item
        val initial = FavoritesData.initial
        FavoritesPersistence.save(initial.copy(items = initial.items + item), defaults)
        val loaded = FavoritesPersistence.load(defaults)
        assertEquals(item.stopName, loaded.items(FavoritesData.favoritesGroupID).firstOrNull()?.stopName)
    }

    /** 沒指定群組時：第一個有收藏的群組；全部是空的就用第一個 */
    @Test fun testDefaultGroupSkipsEmptyGroups() {
        val initial = FavoritesData.initial
        assertEquals(initial.groups.first().id, FavoritesProvider.defaultGroup(initial)?.id)
        val work = FavoriteGroup(UUID.randomUUID(), "上班")
        val item = FavoritesProvider.sampleRows[0].item.copy(groupID = work.id)
        val data = initial.copy(groups = initial.groups + work, items = listOf(item))
        assertEquals(work.id, FavoritesProvider.defaultGroup(data)?.id)
        assertNull(FavoritesProvider.defaultGroup(data.copy(groups = emptyList())))
    }

    /** 桌面上實際的大小 → 版面（dp；一般手機的 4×1、2×2、4×2、4×4） */
    @Test fun testFamilyFollowsSizeOnHomeScreen() {
        assertEquals(WidgetFamily.row, WidgetFamily.of(359, 104))
        assertEquals(WidgetFamily.row, WidgetFamily.of(170, 70))
        assertEquals(WidgetFamily.small, WidgetFamily.of(172, 224))
        assertEquals(WidgetFamily.medium, WidgetFamily.of(359, 224))
        assertEquals(WidgetFamily.large, WidgetFamily.of(359, 464))
    }
}
