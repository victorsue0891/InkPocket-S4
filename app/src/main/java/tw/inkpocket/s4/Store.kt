package tw.inkpocket.s4

import android.app.Application
import android.content.Context
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.*
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteQuery
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

@Entity(primaryKeys = ["sourceId", "documentId"], indices = [Index("lastOpenedAt"), Index("title"), Index(value = ["shelfAuthor", "shelfTitle"])])
data class Book(
    val sourceId: String, val documentId: String, val uri: String,
    val title: String, val author: String, val mime: String, val size: Long, val modified: Long,
    val coverKey: String? = null, val lastOpenedAt: Long = 0, val pinned: Boolean = false,
    @ColumnInfo(defaultValue = "''") val shelfAuthor: String = "",
    @ColumnInfo(defaultValue = "''") val shelfTitle: String = "",
    @ColumnInfo(defaultValue = "''") val category: String = ""
) {
    val type get() = if (mime == EPUB) "EPUB" else "TXT"
}

@Entity(indices = [Index("url", unique = true)])
data class Feed(
    @PrimaryKey val id: String, val kind: String, val title: String, val url: String,
    val etag: String? = null, val lastSuccess: Long = 0, val enabled: Boolean = true,
    @ColumnInfo(defaultValue = "2") val quota: Int = 2
)

@Entity(primaryKeys = ["feedId", "stableId"], indices = [Index("publishedAt")])
data class Entry(
    val feedId: String, val stableId: String, val title: String, val url: String?,
    val text: String, val publishedAt: Long?, val readAt: Long = 0, val starred: Boolean = false,
    @ColumnInfo(defaultValue = "'來源文字'") val contentType: String = "來源文字"
)

@Entity(primaryKeys = ["feedId", "stableId"])
data class MorningRead(val feedId: String, val stableId: String, val day: String)

@Entity(primaryKeys = ["feedId", "stableId"], indices = [Index("playedAt"), Index("feedId", "publishedAt")])
data class Episode(
    val feedId: String, val stableId: String, val title: String, val enclosure: String,
    val durationMs: Long = 0, val positionMs: Long = 0, val localFile: String? = null,
    val state: String = "", val playedAt: Long = 0, val publishedAt: Long? = null
) {
    val key get() = feedId + "/" + stableId
}

@Entity(primaryKeys = ["locationId", "intervalStart"])
data class Forecast(
    val locationId: String, val intervalStart: Long, val zone: String, val temp: Double?,
    val rainPct: Int?, val fetchedAt: Long, val validUntil: Long, val json: String
)

data class ShowStats(val feedId: String, val total: Int, val latest: Long?)

@Dao
abstract class Shelf {
    @Query("SELECT * FROM Book WHERE lastOpenedAt=(SELECT MAX(lastOpenedAt) FROM Book) ORDER BY pinned DESC, title, sourceId, documentId LIMIT 1")
    abstract fun latest(): Flow<Book?>
    @Query("""SELECT shelfAuthor AS name, COUNT(*) AS total FROM Book
        WHERE (:filter = '' OR instr(lower(shelfAuthor), lower(:filter)))
        GROUP BY shelfAuthor ORDER BY (shelfAuthor = '作者不詳'), total DESC, shelfAuthor
        LIMIT :limit OFFSET :start""")
    abstract fun authors(filter: String, start: Int, limit: Int): Flow<List<AuthorGroup>>
    @Query("""SELECT * FROM Book WHERE shelfAuthor = :name
        ORDER BY shelfTitle, documentId, sourceId LIMIT :limit OFFSET :start""")
    abstract fun works(name: String, start: Int, limit: Int): Flow<List<Book>>
    @Query("SELECT * FROM Book WHERE (:mode != 1 OR pinned) AND (:mode != 2 OR lastOpenedAt > 0) AND (:q='' OR instr(lower(shelfTitle),lower(:q)) OR instr(lower(shelfAuthor),lower(:q)) OR instr(lower(title),lower(:q)) OR instr(lower(author),lower(:q))) ORDER BY CASE WHEN :mode=2 THEN lastOpenedAt ELSE pinned END DESC, shelfTitle, documentId, sourceId LIMIT CASE WHEN :mode=2 THEN 10 ELSE :limit END OFFSET :start")
    abstract fun page(q: String, mode: Int, start: Int, limit: Int): Flow<List<Book>>
    @Query("SELECT * FROM Book WHERE sourceId=:src AND documentId IN (:ids)")
    abstract suspend fun known(src: String, ids: List<String>): List<Book>
    @Upsert protected abstract suspend fun putBooks(items: List<Book>)
    @Transaction
    open suspend fun merge(items: List<Book>) {
        if (items.isEmpty()) return
        val old = known(items.first().sourceId, items.map { it.documentId }).associateBy { it.documentId }
        putBooks(items.map { item ->
            val b = item.indexed()
            old[b.documentId]?.let { b.copy(lastOpenedAt = it.lastOpenedAt, pinned = it.pinned) } ?: b
        })
    }
    @Query("UPDATE Book SET pinned=NOT pinned WHERE sourceId=:src AND documentId=:id")
    abstract suspend fun pin(src: String, id: String)
    @Query("UPDATE Book SET lastOpenedAt=:now WHERE sourceId=:src AND documentId=:id")
    abstract suspend fun opened(src: String, id: String, now: Long)
    @Delete abstract suspend fun forget(book: Book)

    @Query("SELECT * FROM Feed ORDER BY title")
    abstract fun feeds(): Flow<List<Feed>>
    @Insert(onConflict = OnConflictStrategy.IGNORE) abstract suspend fun add(feed: Feed): Long
    @Query("UPDATE Feed SET enabled=NOT enabled WHERE id=:id")
    abstract suspend fun toggle(id: String)
    @Query("UPDATE Feed SET quota=MAX(0,MIN(quota+:delta,10)) WHERE id=:id AND kind='新聞'")
    abstract suspend fun adjustQuota(id: String, delta: Int)
    @Query("UPDATE OR IGNORE Feed SET url=:url,etag=NULL,lastSuccess=0 WHERE id=:id")
    abstract suspend fun editSource(id: String, url: String): Int
    @Query("DELETE FROM Feed WHERE id=:id") abstract suspend fun deleteFeed(id: String)
    @Query("DELETE FROM Entry WHERE feedId=:id") abstract suspend fun deleteEntries(id: String)
    @Query("DELETE FROM Episode WHERE feedId=:id") abstract suspend fun deleteEpisodes(id: String)
    @Transaction open suspend fun remove(id: String) {
        deleteEntries(id)
        deleteEpisodes(id)
        deleteFeed(id)
    }
    // Do not hydrate full article bodies on each HOME or read-state change.
    @Query("SELECT feedId,stableId,title,url,'' AS text,publishedAt,readAt,starred,contentType FROM Entry ORDER BY publishedAt DESC,rowid DESC")
    abstract fun articles(): Flow<List<Entry>>
    @RawQuery(observedEntities = [Entry::class, Feed::class])
    abstract fun filtered(query: SupportSQLiteQuery): Flow<List<Entry>>
    @Query("SELECT feedId,stableId,title,url,'' AS text,publishedAt,readAt,starred,contentType FROM Entry WHERE starred ORDER BY publishedAt DESC,rowid DESC")
    abstract fun saved(): Flow<List<Entry>>

    @Query("SELECT * FROM MorningRead WHERE day=:day")
    abstract suspend fun used(day: String): List<MorningRead>
    @Query("DELETE FROM MorningRead WHERE day!=:day")
    abstract suspend fun trimMorning(day: String)
    @Upsert abstract suspend fun record(item: MorningRead)
    @Transaction open suspend fun readMorning(e: Entry, day: String, now: Long) {
        trimMorning(day)
        record(MorningRead(e.feedId, e.stableId, day))
        read(e.feedId, e.stableId, now)
    }
    @Query("UPDATE Entry SET readAt=:now WHERE feedId=:id AND stableId=:key")
    abstract suspend fun read(id: String, key: String, now: Long)
    @Query("UPDATE Entry SET starred=NOT starred WHERE feedId=:id AND stableId=:key")
    abstract suspend fun star(id: String, key: String)
    @Query("SELECT * FROM Episode ORDER BY playedAt DESC, publishedAt DESC, rowid DESC")
    abstract fun episodes(): Flow<List<Episode>>
    @Query("SELECT feedId, COUNT(*) AS total, MAX(publishedAt) AS latest FROM Episode GROUP BY feedId")
    abstract fun showStats(): Flow<List<ShowStats>>
    @Query("""SELECT e.* FROM Episode e JOIN Feed f ON f.id=e.feedId
        WHERE f.enabled=1 AND f.kind=:kind
        ORDER BY e.playedAt DESC,e.publishedAt DESC,e.rowid DESC LIMIT 1""")
    abstract fun latestEpisode(kind: String = AUDIO): Flow<Episode?>
    @Query("SELECT * FROM Episode WHERE feedId=:id AND stableId=:key")
    abstract fun watchEpisode(id: String, key: String): Flow<Episode?>
    @Query("""SELECT e.* FROM Episode e LEFT JOIN Feed f ON f.id=e.feedId
        WHERE CASE WHEN :local THEN e.localFile IS NOT NULL
                   WHEN :show IS NOT NULL THEN e.feedId=:show ELSE f.enabled=1 END
        ORDER BY e.playedAt DESC,e.publishedAt DESC,e.rowid DESC LIMIT :limit OFFSET :offset""")
    abstract fun episodePage(show: String?, local: Boolean, limit: Int, offset: Int): Flow<List<Episode>>
    @Query("SELECT localFile FROM Episode WHERE feedId=:id AND localFile IS NOT NULL")
    abstract suspend fun audioPaths(id: String): List<String>
    @Query("UPDATE Episode SET positionMs=:pos, state=CASE WHEN :pos>0 AND state='已播完' THEN '' ELSE state END, durationMs=CASE WHEN :duration>0 THEN :duration ELSE durationMs END, playedAt=:at WHERE feedId=:id AND stableId=:key")
    abstract suspend fun save(id: String, key: String, pos: Long, duration: Long, at: Long)
    @Query("""UPDATE Episode SET localFile=NULL,
        state=CASE WHEN :ended THEN '已播完' ELSE '' END,
        positionMs=CASE WHEN :ended THEN 0 ELSE positionMs END
        WHERE feedId=:id AND stableId=:key AND localFile IS :path AND state NOT IN ('下載中','等候中')""")
    abstract suspend fun clearFile(id: String, key: String, path: String?, ended: Boolean): Int

    @Query("UPDATE Episode SET state=:state,localFile=:path WHERE feedId=:id AND stableId=:key")
    abstract suspend fun download(id: String, key: String, state: String, path: String?): Int
    @Query("UPDATE Episode SET state='中斷，請重試' WHERE state IN ('等候中','下載中')")
    abstract suspend fun interrupted()
    @Query("SELECT * FROM Entry WHERE feedId=:id AND stableId=:key")
    abstract suspend fun article(id: String, key: String): Entry?
    @Query("SELECT * FROM Episode WHERE feedId=:id AND stableId=:key")
    abstract suspend fun episode(id: String, key: String): Episode?
    @Upsert abstract suspend fun put(entry: Entry)
    @Upsert abstract suspend fun put(episode: Episode)
    @Upsert abstract suspend fun putEpisodes(items: List<Episode>)
    @Query("SELECT * FROM Episode WHERE feedId=:id AND stableId IN (:keys)")
    abstract suspend fun knownEpisodes(id: String, keys: List<String>): List<Episode>
    @Query("UPDATE Feed SET title=:title, etag=:tag, lastSuccess=:now WHERE id=:id AND url=:url")
    abstract suspend fun success(id: String, url: String, title: String, tag: String?, now: Long): Int
    @Transaction open suspend fun import(feed: Feed, data: ParsedFeed, tag: String?, now: Long) {
        if (success(feed.id, feed.url, data.title.ifBlank { feed.title }, tag, now) == 0) return
        if (feed.kind == NEWS) data.entries.asReversed().forEach { e ->
            val prev = article(e.feedId, e.stableId)
            val keepBody = prev != null && prev.text.isNotBlank() &&
                (e.text.isBlank() || (prev.contentType == "來源內文" && e.contentType == "來源摘要"))
            val updated = if (keepBody) e.copy(text = prev!!.text, contentType = prev.contentType) else e
            put(updated.copy(readAt = prev?.readAt ?: 0, starred = prev?.starred ?: false))
        } else if (data.episodes.isNotEmpty()) {
            val saved = knownEpisodes(feed.id, data.episodes.map { it.stableId }).associateBy { it.stableId }
            val changes = data.episodes.asReversed().mapNotNull { e ->
                val prev = saved[e.stableId]
                val updated = prev?.copy(title = e.title, enclosure = e.enclosure,
                    durationMs = prev.durationMs.takeIf { it > 0 } ?: e.durationMs,
                    publishedAt = e.publishedAt ?: prev.publishedAt) ?: e
                updated.takeIf { it != prev }
            }
            if (changes.isNotEmpty()) putEpisodes(changes)
        }
    }
    @Query("SELECT * FROM Forecast WHERE locationId=:id ORDER BY intervalStart DESC LIMIT 1")
    abstract fun weather(id: String): Flow<Forecast?>
    @Query("DELETE FROM Forecast WHERE locationId=:id") abstract suspend fun expire(id: String)
    @Insert abstract suspend fun insert(f: Forecast)
    @Transaction open suspend fun replace(f: Forecast) {
        expire(f.locationId)
        insert(f)
    }
}

@Database(entities = [Book::class, Feed::class, Entry::class, Episode::class, Forecast::class, MorningRead::class], version = 5)
abstract class Library : RoomDatabase() {
    abstract fun shelf(): Shelf
    companion object {
        val create = object : Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                seedNews(db)
                seedPodcasts(db)
            }
        }
        val podcastUpgrade = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_Episode_feedId_publishedAt ON Episode(feedId, publishedAt)")
                seedPodcasts(db)
            }
        }
        val newsUpgrade = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE Feed ADD COLUMN quota INTEGER NOT NULL DEFAULT 2")
                db.execSQL("ALTER TABLE Entry ADD COLUMN contentType TEXT NOT NULL DEFAULT '來源文字'")
                db.execSQL("CREATE TABLE IF NOT EXISTS MorningRead (feedId TEXT NOT NULL, stableId TEXT NOT NULL, day TEXT NOT NULL, PRIMARY KEY(feedId,stableId))")
                seedNews(db)
            }
        }
        val upgrade = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS index_Episode_playedAt ON Episode(playedAt)")
            }
        }
    }
}

val Context.preferences by preferencesDataStore("settings")
val focusKey = booleanPreferencesKey("focus")
val pocketKey = booleanPreferencesKey("pocket")
val hideCat = booleanPreferencesKey("hideCat")
val locationKey = stringPreferencesKey("location")
val Book.displayTitle get() = shelfTitle.ifBlank { title }
val Book.displayAuthor get() = shelfAuthor.ifBlank { author.ifBlank { UNKNOWN_AUTHOR } }
fun readerKey(mime: String) = stringPreferencesKey("reader:$mime")

class Pocket : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val db by lazy { Room.databaseBuilder(this, Library::class.java, "pocket.db").addMigrations(Library.upgrade, Library.newsUpgrade, Library.podcastUpgrade, authorUpgrade).addCallback(Library.create).build() }
    val shelf get() = db.shelf()
    internal val reading by lazy { ReadingLog(this) }
    val sync by lazy { SyncCoordinator(this) }
    val downloads by lazy { Downloads(this) }
    val books by lazy { BookIndex(this) }
    val message = MutableSharedFlow<String>(extraBufferCapacity = 8)
    var playerRunning = false
    val radioRetry = MutableStateFlow(false)
    val timer = MutableStateFlow(0L)
    override fun onCreate() {
        super.onCreate()
        scope.launch { downloads.start() }
        scope.launch { recordBoot() }
    }
}
