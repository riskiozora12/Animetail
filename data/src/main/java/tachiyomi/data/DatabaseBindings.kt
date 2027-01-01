package tachiyomi.data

import android.app.ActivityManager
import android.content.Context
import android.database.SQLException
import androidx.core.content.getSystemService
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import app.cash.sqldelight.SuspendingTransacterImpl
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteAfterVersion
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConcurrencyModel.MultipleReadersSingleWriter
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConfiguration
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteConnectionFactory
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDatabaseType
import com.eygraber.sqldelight.androidx.driver.AndroidxSqliteDriver
import com.eygraber.sqldelight.androidx.driver.FileProvider
import data.Chapter
import data.History
import data.Manga
import dataanime.Animehistory
import dataanime.Animes
import dataanime.Episodes
import dev.zacsweers.metro.AppScope
import dev.zacsweers.metro.BindingContainer
import dev.zacsweers.metro.ContributesTo
import dev.zacsweers.metro.Provides
import dev.zacsweers.metro.SingleIn
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import mihon.data.database.DatabaseRepositoryImpl
import tachiyomi.data.handlers.anime.AndroidAnimeDatabaseHandler
import tachiyomi.data.handlers.anime.AnimeDatabaseHandler
import tachiyomi.mi.data.AnimeDatabase

@ContributesTo(AppScope::class)
@BindingContainer
object DatabaseBindings {

    /**
     * WAL on every device, so a write never blocks reads. Low-RAM devices get one reader instead of four, since each
     * connection keeps its own page cache.
     */
    @Provides
    @SingleIn(AppScope::class)
    fun providesSqlDriver(context: Context, databaseRepository: DatabaseRepositoryImpl): SqlDriver {
        val isLowRam = context.getSystemService<ActivityManager>()?.isLowRamDevice == true
        return AndroidxSqliteDriver(
            connectionFactory = object : AndroidxSqliteConnectionFactory {
                override val driver: SQLiteDriver = BundledSQLiteDriver()

                override fun createConnection(name: String): SQLiteConnection {
                    return driver.open(name).apply {
                        execSQL("PRAGMA busy_timeout = 3000")
                    }
                }
            },
            databaseType = AndroidxSqliteDatabaseType.FileProvider(context, "tachiyomi.db"),
            schema = Database.Schema,
            configuration = AndroidxSqliteConfiguration(
                isForeignKeyConstraintsEnabled = true,
                concurrencyModel = MultipleReadersSingleWriter(isWal = true, walCount = if (isLowRam) 1 else 4),
            ),
            // Runs before the driver compares the schema version, and onOpen once the schema is ready
            onConfigure = {
                val version = executePragmaQuery("user_version", { QueryResult.Value(it.apply { next() }.getLong(0)) })
                databaseRepository.isMigrating.value = version in 1..<Database.Schema.version
            },
            onOpen = {
                repairLegacyOverwriteColumns()
                databaseRepository.isMigrating.value = false
            },
        )
    }

    @Provides
    @SingleIn(AppScope::class)
    fun providesDatabase(driver: SqlDriver): Database {
        return Database(
            driver = driver,
            historyAdapter = History.Adapter(
                read_atAdapter = DateColumnAdapter,
            ),
            mangaAdapter = Manga.Adapter(
                remote_genreAdapter = StringListColumnAdapter,
                remote_update_strategyAdapter = MangaUpdateStrategyColumnAdapter,
                remote_memoAdapter = MemoColumnAdapter,
            ),
            chapterAdapter = Chapter.Adapter(
                remote_memoAdapter = MemoColumnAdapter,
            ),
        )
    }

    @Provides
    @SingleIn(AppScope::class)
    fun providesAnimeDatabaseHandler(context: Context): AnimeDatabaseHandler {
        val isLowRam = context.getSystemService<ActivityManager>()?.isLowRamDevice == true
        val driver = AndroidxSqliteDriver(
            connectionFactory = object : AndroidxSqliteConnectionFactory {
                override val driver: SQLiteDriver = BundledSQLiteDriver()

                override fun createConnection(name: String): SQLiteConnection {
                    return driver.open(name).apply {
                        execSQL("PRAGMA busy_timeout = 3000")
                    }
                }
            },
            databaseType = AndroidxSqliteDatabaseType.FileProvider(context, "tachiyomi.animedb"),
            schema = AnimeDatabase.Schema,
            configuration = AndroidxSqliteConfiguration(
                isForeignKeyConstraintsEnabled = true,
                concurrencyModel = MultipleReadersSingleWriter(isWal = true, walCount = if (isLowRam) 1 else 4),
            ),
            onOpen = {
                ensureAnimeMemoColumnsAndViews()
            },
            migrationCallbacks = arrayOf(
                AndroidxSqliteAfterVersion(143) {
                    it.ensureAnimeMemoColumnsAndViews()
                },
            ),
        )
        val database = AnimeDatabase(
            driver = driver,
            animehistoryAdapter = Animehistory.Adapter(
                last_seenAdapter = DateColumnAdapter,
            ),
            animesAdapter = Animes.Adapter(
                genreAdapter = StringListColumnAdapter,
                update_strategyAdapter = AnimeUpdateStrategyColumnAdapter,
                fetch_typeAdapter = FetchTypeColumnAdapter,
                castAdapter = CastColumnAdapter,
                memoAdapter = MemoColumnAdapter,
            ),
            episodesAdapter = Episodes.Adapter(
                memoAdapter = MemoColumnAdapter,
            ),
        )
        return AndroidAnimeDatabaseHandler(
            db = database,
            driver = driver,
        )
    }

    @Provides
    @SingleIn(AppScope::class)
    fun providesAnimeDatabase(handler: AnimeDatabaseHandler): AnimeDatabase {
        return (handler as AndroidAnimeDatabaseHandler).db
    }
}

/**
 * A database overwritten from TachiRust 2.1.7 needs two repairs that the
 * SQLDelight migration grammar cannot express, so they run here on open:
 * chapter scanlators are a JSON list in remote_scanlators and the chapter
 * number is text in remote_number, while this codebase reads the single
 * remote_scanlator and REAL remote_chapter_number columns added by
 * migration 65; and extra manga/chapter columns are NOT NULL without a
 * default and never written here, so the first insert of a new manga or
 * chapter would crash with a NOT NULL constraint failure. Convert the
 * chapter fields, then drop the legacy columns. On a fresh database (or
 * after the first repair) the legacy columns are gone, the read fails
 * harmlessly, and each drop is ignored.
 */
internal suspend fun SqlDriver.repairLegacyOverwriteColumns() {
    backfillLegacyChapterFields()
    val legacyColumns = listOf(
        "manga" to "remote_alt_titles",
        "manga" to "remote_external_links",
        "manga" to "remote_extra_info",
        "manga" to "remote_trackers",
        "manga" to "remote_stats",
        "chapter" to "remote_scanlators",
        "chapter" to "remote_content_access",
        "chapter" to "remote_stats",
        "chapter" to "remote_has_music",
    )
    for ((table, column) in legacyColumns) {
        try {
            execute(null, "ALTER TABLE $table DROP COLUMN $column", 0).await()
        } catch (_: SQLException) {
        }
    }
}

private suspend fun SqlDriver.backfillLegacyChapterFields() {
    val rows = try {
        executeQuery(
            null,
            "SELECT id, remote_scanlators, remote_number FROM chapter",
            { cursor ->
                QueryResult.AsyncValue {
                    buildList {
                        while (cursor.next().await()) {
                            add(
                                Triple(
                                    cursor.getLong(0) ?: 0L,
                                    cursor.getString(1),
                                    cursor.getString(2),
                                ),
                            )
                        }
                    }
                }
            },
            0,
        ).await()
    } catch (_: SQLException) {
        return
    }
    if (rows.isEmpty()) return
    object : SuspendingTransacterImpl(this) {}.transaction {
        for ((id, scanlators, number) in rows) {
            val scanlator = scanlators?.let { raw ->
                try {
                    Json.parseToJsonElement(raw).jsonArray
                        .mapNotNull { it.jsonPrimitive.contentOrNull }
                        .joinToString()
                        .ifEmpty { null }
                } catch (_: Exception) {
                    null
                }
            }
            val chapterNumber = number?.trim()?.toDoubleOrNull()
                ?.takeUnless { it.isNaN() } ?: -1.0
            val scanlatorSql = scanlator?.let { "'${it.replace("'", "''")}'" } ?: "NULL"
            execute(
                null,
                "UPDATE chapter SET remote_scanlator = $scanlatorSql, " +
                    "remote_chapter_number = $chapterNumber WHERE id = $id",
                0,
            ).await()
        }
    }
}

internal suspend fun SqlDriver.ensureAnimeMemoColumnsAndViews() {
    try {
        execute(null, "ALTER TABLE animes ADD COLUMN memo BLOB NOT NULL DEFAULT x'7b7d'", 0).await()
    } catch (_: SQLException) {
    }
    try {
        execute(null, "ALTER TABLE episodes ADD COLUMN memo BLOB NOT NULL DEFAULT x'7b7d'", 0).await()
    } catch (_: SQLException) {
    }
    // Every process of the app (main, :error_handler) runs this when it opens the database. Two
    // processes starting together could both drop the views and then both create them, and the
    // second CREATE failed with "view animelibView already exists". Recreating them in one
    // BEGIN IMMEDIATE transaction makes the other process wait until the views are back.
    object : SuspendingTransacterImpl(this) {}.transaction {
        recreateAnimeLibraryViews()
    }
}

private suspend fun SqlDriver.recreateAnimeLibraryViews() {
    execute(null, "DROP VIEW IF EXISTS animelibView", 0).await()
    execute(
        null,
        """
        CREATE VIEW animelibView AS
        SELECT
            M.*,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(ES.total, 0)
                WHEN 0 THEN coalesce(ASS.child_count, 0)
            END AS totalCount,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(ES.seenCount, 0)
                WHEN 0 THEN coalesce(ASS.fully_seen_seasons, 0)
            END AS seenCount,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(ES.latestUpload, 0)
                WHEN 0 THEN coalesce(ASS.max_latest_upload, 0)
            END AS latestUpload,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(ES.fetchedAt, 0)
                WHEN 0 THEN coalesce(ASS.max_fetched_at, 0)
            END AS episodeFetchedAt,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(AHS.lastSeen, 0)
                WHEN 0 THEN coalesce(ASS.max_last_seen, 0)
            END AS lastSeen,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(ES.bookmarkCount, 0)
                WHEN 0 THEN coalesce(ASS.total_bookmarks, 0)
            END AS bookmarkCount,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(ES.fillermarkCount, 0)
                WHEN 0 THEN coalesce(ASS.total_fillermarks, 0)
            END AS fillermarkCount,
            coalesce(MC.category_id, 0) AS category
        FROM animes M
        LEFT JOIN episodestatsView AS ES ON M._id = ES.anime_id
        LEFT JOIN animehistorystatsView AS AHS ON M._id = AHS.anime_id
        LEFT JOIN animes_categories AS MC ON MC.anime_id = M._id
        LEFT JOIN animeseasonstatsView AS ASS ON M._id = ASS.parent_id
        WHERE M.favorite = 1
        """.trimIndent(),
        0,
    ).await()
    execute(null, "DROP VIEW IF EXISTS animeseasonsView", 0).await()
    execute(
        null,
        """
        CREATE VIEW animeseasonsView AS
        SELECT
            M.*,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(ES.total, 0)
                WHEN 0 THEN coalesce(ASS.child_count, 0)
            END AS totalCount,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(ES.seenCount, 0)
                WHEN 0 THEN coalesce(ASS.fully_seen_seasons, 0)
            END AS seenCount,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(ES.latestUpload, 0)
                WHEN 0 THEN coalesce(ASS.max_latest_upload, 0)
            END AS latestUpload,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(ES.fetchedAt, 0)
                WHEN 0 THEN coalesce(ASS.max_fetched_at, 0)
            END AS episodeFetchedAt,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(AHS.lastSeen, 0)
                WHEN 0 THEN coalesce(ASS.max_last_seen, 0)
            END AS lastSeen,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(ES.bookmarkCount, 0)
                WHEN 0 THEN coalesce(ASS.total_bookmarks, 0)
            END AS bookmarkCount,
            CASE M.fetch_type
                WHEN 1 THEN coalesce(ES.fillermarkCount, 0)
                WHEN 0 THEN coalesce(ASS.total_fillermarks, 0)
            END AS fillermarkCount
        FROM animes AS M
        LEFT JOIN episodestatsView AS ES ON M._id = ES.anime_id
        LEFT JOIN animehistorystatsView AS AHS ON M._id = AHS.anime_id
        LEFT JOIN animeseasonstatsView AS ASS ON M._id = ASS.parent_id
        WHERE M.parent_id IS NOT NULL
        """.trimIndent(),
        0,
    ).await()
}
