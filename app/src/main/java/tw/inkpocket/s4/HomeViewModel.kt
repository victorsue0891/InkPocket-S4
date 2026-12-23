package tw.inkpocket.s4

import android.app.Application
import androidx.datastore.preferences.core.*
import androidx.lifecycle.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*

data class ShelfQuery(val q: String = "", val mode: Int = 0, val start: Int = 0, val rows: Int = 5,
                      val filter: String = "", val author: String? = null, val directoryStart: Int = 0) {
    val directory get() = mode == 0 && author == null && q.isEmpty()
    fun select(name: String, count: Int) = copy(author = name, directoryStart = start, start = 0, rows = count)
    fun backToDirectory() = copy(author = null, start = directoryStart, directoryStart = 0)
}
private data class ShelfPage(val query: ShelfQuery, val books: List<Book> = emptyList(),
                             val authors: List<AuthorGroup> = emptyList())
data class EpisodePage(val show: String?, val local: Boolean, val page: Int, val rows: Int)
data class HomeData(val settings: Preferences = emptyPreferences(), val latest: Book? = null,
                    val feeds: List<Feed> = emptyList(), val news: List<Entry> = emptyList(),
                    val saved: List<Entry> = emptyList(), val merged: Int = 0,
                    val resume: Episode? = null, val shows: Map<String, ShowStats> = emptyMap(),
                    val forecast: Forecast? = null, val sky: Weather? = null,
                    val shelfQuery: ShelfQuery = ShelfQuery(), val books: List<Book> = emptyList(),
                    val authors: List<AuthorGroup> = emptyList(), val scanning: Boolean = false, val timer: Long = 0) {
    val city get() = (settings[locationKey] ?: TAIPEI).substringBefore('|')
    val pocket get() = settings.offlineMode
}

@OptIn(ExperimentalCoroutinesApi::class)
class HomeViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as Pocket
    private val db get() = app.shelf
    val query = MutableStateFlow(ShelfQuery())
    val audioQuery = MutableStateFlow<EpisodePage?>(null)
    val audioPage = audioQuery.flatMapLatest { q ->
        if (q == null) flowOf(null) else db.episodePage(q.show, q.local, q.rows + 1, q.page * q.rows)
            .map { q to it }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)

    val selectedId = MutableStateFlow<String?>(null)
    val playingId = MutableStateFlow<String?>(null)
    private fun watch(id: StateFlow<String?>) = id.flatMapLatest { key ->
        if (key == null) flowOf(null) else db.watchEpisode(key.substringBefore('/'), key.substringAfter('/'))
    }
    val selection = watch(selectedId).stateIn(viewModelScope, SharingStarted.WhileSubscribed(), null)
    val showList = MutableStateFlow(false)
    private val stats = showList.flatMapLatest { visible ->
        // Counts and publication dates change during a feed import, never on a playback checkpoint.
        if (!visible) emptyFlow() else db.feeds().map { feeds -> feeds.filter { it.kind == AUDIO } }
            .distinctUntilChanged().map { db.showStats().first() }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(), emptyList())
    private fun listening() = combine(db.latestEpisode(), watch(playingId), stats) {
        latest, current, stats -> (current ?: latest) to stats.associateBy { it.feedId }
    }.distinctUntilChanged()

    private val prefs = app.preferences.data
    private val weather = prefs.map { it[locationKey] ?: TAIPEI }.distinctUntilChanged()
        .flatMapLatest { db.weather(it) }.map { it to it?.let { f -> weather(f.json) } }.flowOn(Dispatchers.Default)
    private val books = query.flatMapLatest { request ->
        val limit = request.rows + 1
        when {
            request.directory -> db.authors(request.filter, request.start, limit)
                .map { ShelfPage(request, authors = it) }
            request.author != null -> db.works(request.author, request.start, limit)
                .map { ShelfPage(request, books = it) }
            else -> db.page(request.q, request.mode, if (request.mode == 2) 0 else request.start, limit)
                .map { ShelfPage(request, books = it) }
        }
    }.distinctUntilChanged()
    private val headlines = prefs.map { p ->
        Triple(p[includeKey], p[excludeKey], p[showRepeatsKey])
    }.distinctUntilChanged().flatMapLatest { (include, exclude, repeats) ->
        val query = articleQuery(preferencesOf(includeKey to include.orEmpty(), excludeKey to exclude.orEmpty()))
        val merge = NewsMerger()
        db.filtered(query).distinctUntilChanged().map { entries ->
            val news = if (repeats == true) entries else merge.visible(entries)
            news to (entries.size - news.size)
        }.combine(db.saved().distinctUntilChanged()) { (news, merged), saved ->
            NewsList(news, saved, merged)
        }
    }.flowOn(Dispatchers.Default)

    private fun home() = combine(prefs, db.latest(), db.feeds(), headlines, listening()) { p, b, f, n, a ->
        HomeData(settings = p, latest = b, feeds = f, news = n.visible, saved = n.saved, merged = n.merged, resume = a.first, shows = a.second)
    }.combine(weather) { state, (f, w) ->
        if (f?.locationId == (state.settings[locationKey] ?: TAIPEI)) state.copy(forecast = f, sky = w) else state
    }.combine(books) { state, page -> state.copy(books = page.books, authors = page.authors, shelfQuery = page.query) }
        .combine(app.books.scanning) { state, scanning -> state.copy(scanning = scanning) }
        .combine(app.timer) { state, timer -> state.copy(timer = timer) }

    val data = flow { emitAll(home()) }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), HomeData())

    fun change(block: (MutablePreferences) -> Unit) = viewModelScope.launch { app.preferences.edit { block(it) } }
}
