package cz.courierledger.domain

import androidx.room.withTransaction
import cz.courierledger.db.*

class MergeEngine(private val db: AppDatabase) {
    // Only explicit corrections to historical groups are allowed.
    suspend fun split(groupId: Long) = db.withTransaction {
        val dao = db.courierDao()
        val group = dao.mergeGroup(groupId) ?: return@withTransaction
        dao.clearMergeGroup(groupId)
        dao.deactivateMergeGroup(groupId)
        dao.audit(
            AuditLogEntity(
                action = "SPLIT_MERGE",
                entityType = "MergeGroup",
                entityId = groupId.toString(),
                oldValue = "active",
                newValue = "split; auto-merge suppressed for ${group.normalizedAddress}",
                source = DataSource.USER_CORRECTION
            )
        )
    }

    suspend fun splitAll(routeId: Long) = db.withTransaction {
        val dao = db.courierDao()
        val groups = dao.activeMergeGroups(routeId)
        groups.forEach { group ->
            dao.clearMergeGroup(group.id)
            dao.deactivateMergeGroup(group.id)
            dao.audit(
                AuditLogEntity(
                    action = "SPLIT_MERGE",
                    entityType = "MergeGroup",
                    entityId = group.id.toString(),
                    oldValue = "active",
                    newValue = "split; auto-merge suppressed for ${group.normalizedAddress}",
                    source = DataSource.USER_CORRECTION
                )
            )
        }
    }
}
