package mihon.core.migration.migrations

import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.ContributesIntoSet
import dev.zacsweers.metro.Inject
import logcat.LogPriority
import mihon.core.migration.Migration
import mihon.core.migration.MigrationContext
import mihon.domain.extension.manga.repository.MangaExtensionStoreRepository
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat

/**
 * TachiRust overwrite on the anime base: seed our own extension store
 * active by default, checked every launch so an offline first run retries. Existing installs already carry the store row in
 * extension_store; never overwrite its real signing key.
 */
@Inject
@ContributesIntoSet(AppScope::class)
class SeedOwnStoreMigration(
    private val mangaRepository: MangaExtensionStoreRepository,
) : Migration {
    override val version: Float = Migration.ALWAYS

    override suspend fun invoke(migrationContext: MigrationContext): Boolean = withIOContext {
        try {
            val existing = mangaRepository.getAll().any { it.indexUrl == OWN_STORE_INDEX_URL }
            if (!existing) {
                mangaRepository.insert(OWN_STORE_INDEX_URL).getOrThrow()
            }
            true
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Error seeding TachiRust extension store" }
            false
        }
    }

    companion object {
        const val OWN_STORE_INDEX_URL =
            "https://raw.githubusercontent.com/riskiozora12/tachirust-extensions/repo/index.json"
    }
}
