package si.skladisce.app.data

import si.skladisce.app.data.db.WarehouseDao
import si.skladisce.app.data.db.WarehouseEntity

object DemoCatalogSeeder {
    fun defaultWarehouses(): List<WarehouseEntity> = listOf(
        WarehouseEntity("trgovina", "Prodajalna (Police)", isStore = true, isDefault = true, colorHex = "#38bdf8"),
        WarehouseEntity("zgornje", "Zgornje skladišče (Soft)", isStore = false, isDefault = true, colorHex = "#10b981"),
        WarehouseEntity("spodnje", "Spodnje skladišče (Pohištvo)", isStore = false, isDefault = true, colorHex = "#f59e0b")
    )

    suspend fun ensureDefaultWarehouses(dao: WarehouseDao) {
        if (dao.getAllWarehouses().isEmpty()) {
            dao.upsertWarehouses(defaultWarehouses())
        }
    }
}
