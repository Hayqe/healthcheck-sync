package com.mikweb.healthchecksync.data

import com.mikweb.healthchecksync.core.Metric
import com.mikweb.healthchecksync.core.SyncData
import com.mikweb.healthchecksync.core.Window

/** Why a source cannot currently be read. [READY] means a read should succeed. */
enum class SourceAvailability { READY, PROVIDER_MISSING, NO_EXPORT, NO_ACCESS }

/**
 * The single seam between the (source-agnostic) sync pipeline and a concrete health-data source.
 * Everything downstream ([PayloadBuilder], [ApiClient], [SyncPlanner], [Chunker]) only talks to
 * [SyncData], so swapping the source means implementing this interface.
 */
interface HealthDataSource {
    /** Blocking check: is the source ready to read right now? */
    suspend fun availability(): SourceAvailability

    /** The subset of [metrics] this source can actually provide. */
    suspend fun readable(metrics: Collection<Metric>): Set<Metric>

    /** Reads one time window into [SyncData]. Throws [SyncException] (not raw platform exceptions). */
    suspend fun read(window: Window, metrics: Set<Metric>): SyncData
}
