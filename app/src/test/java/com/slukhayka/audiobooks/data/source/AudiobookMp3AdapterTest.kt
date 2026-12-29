package com.slukhayka.audiobooks.data.source

import com.slukhayka.audiobooks.testing.FakeFetcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Fixture tests for the spec-10 T3 AudiobookMp3Adapter. Markup mirrors real
 * audiobook-mp3.com/uk pages captured during the T1 spike (book #6163,
 * «Клуб боягузів» — playlist `26720.pl.txt` on the redirectto.cc CDN) and
 * the spec-35 #237 field inventory (book #6192, «Соломон Кейн»).
 */
class AudiobookMp3AdapterTest {

    @Test
    fun `pretty printed playlist keeps titles paired with their own files`() = runBlocking {
        val page = "https://audiobook-mp3.com/uk-audio-6163"
        val playlist = "https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/26720.pl.txt"
        val json = """[
            {"file":"https://cdn/1.mp3"},
            {"title":"Ignored"},
            {"file":"https://cdn/2.mp3","title":"Другий.mp3"}
        ]"""
        val adapter = AudiobookMp3Adapter(FakeFetcher(mapOf(page to bookPage, playlist to json)))
        val chapters = adapter.fetchBookPage(page).chapters
        assertEquals(listOf("Глава 1", "Другий"), chapters.map { it.title })
        assertEquals(listOf("https://cdn/1.mp3", "https://cdn/2.mp3"), chapters.map { it.streamUrl })
    }

    @Test
    fun `recent comments are not coverless feed cards and cannot win deduplication`() = runBlocking {
        val comments = """<aside><div id="last_comment">
            <a href="/uk-audio-6217-brajan-lamli-mij-divnij-pjatnicja">"Мій дивний П'ятниця"</a>
            <a href="/uk-audio-5523-kressida-kouell-jak-priborkati-drakona">"Як приборкати дракона"</a>
            <a href="/uk-audio-3642-roling-dzhoan-garri-potter-i-taiemna-kimnata">"Гаррі Поттер і таємна кімната"</a>
            <a href="/uk-audio-6192-robert-govard-solomon-kejn">"Соломон Кейн"</a>
        </div></aside>"""
        val fetcher = FakeFetcher(mapOf("https://audiobook-mp3.com/uk" to comments + richHomepage))
        val books = AudiobookMp3Adapter(fetcher).fetchNew(40)
        assertEquals(listOf("Соломон Кейн"), books.map { it.title })
        assertEquals("Роберт Говард", books.single().author)
        assertTrue(books.single().coverImageUrl!!.endsWith("robert-govard-solomon-kejn.webp"))
        assertEquals(1, fetcher.requestedUrls.size)
    }

    @Test
    fun `a title without an author separator never becomes its own author`() = runBlocking {
        val html = """<article class="abook-item"><h2 class="abook-title">
            <a href="/uk-audio-6217-brajan-lamli-mij-divnij-pjatnicja">Мій дивний П'ятниця</a>
        </h2></article>"""
        val book = AudiobookMp3Adapter(FakeFetcher(mapOf("https://audiobook-mp3.com/uk" to html))).fetchNew(1).single()
        assertEquals("", book.author)
        assertEquals("Мій дивний П'ятниця", book.title)
    }

    // Live page shape (spec-35 #237): og:description is a TEMPLATE («Слухати
    // аудіокниги онлайн — <Назва>, безкоштовно…»), og:image is broken (double
    // prefix — the cover is only the visible abook_image), the real blurb
    // rides in the first <p> of .abook-desc, and the profile fields live in
    // the panel-info rows (Автор:/Виконавець:/Жанр:/fa-clock-o).
    private val bookPage = """
        <html><head>
        <meta property="og:title" content="Клуб боягузів">
        <meta property="og:description" content="Слухати аудіокниги онлайн — Клуб боягузів,  безкоштовно та без реєстрації.">
        <meta property="og:image" content="https://audiobook-mp3.comhttps://cdn.audiobook-mp3.com/audiobooks/uk/6/1/6/3/andrij-kokotjuha-klub-bojaguziv.webp">
        </head><body>
        <article class="abook-page">
        <img class="abook_image" title="Слухати аудіокнигу Клуб боягузів онлайн" src="https://cdn.audiobook-mp3.com/audiobooks/uk/6/1/6/3/andrij-kokotjuha-klub-bojaguziv.webp" alt="Аудіокнига Клуб боягузів">
        <div class="panel-info">
            <div class="panel-item">
                <i class="fa fa-user"></i> <span>Автор:</span>
                <a rel="author" href="/uk-avtor-6163-andrij-kokotjuha">Андрій Кокотюха</a>
            </div>
            <div class="panel-item">
                <i class="fa fa-microphone"></i> <span>Виконавець:</span>
                <a rel="performer" href="/vikonavec-2211-oleksandr-tkachenko">Олександр Ткаченко</a>
            </div>
            <div class="panel-item">
                <i class="fa fa-cog" aria-hidden="true"></i> <span>Жанр:</span>
                <a href="/uk-genre-5-dytectyvy">Детектив</a>, <a href="/uk-genre-9-mistika">Містика</a>
            </div>
            <div class="panel-item">
                <i class="fa fa-clock-o"></i> 06:12:33
            </div>
        </div>
        <div class="abook-desc">
            <h2>Клуб боягузів — резюме книги</h2>
            <div class="fullentry_info book">Клуб боягузів - опис та короткий зміст аудіокниги.</div>
            <p>Студентські страшилки обертаються справжньою грою на виживання.</p>
        </div>
        <script src="/js/playerjs-ua.js?v=1.1"></script>
        <script>var player = new Playerjs({file:"https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/26720.pl.txt"});</script>
        </article>
        </body></html>
    """.trimIndent()

    // Real playerjs titles from the live capture (book #6192, «Соломон
    // Кейн» — playlist `26772.pl.txt`): «Автор N - Назва глави.mp3».
    private val playlistJson = """[{"title":"Роберт І. Говард 1 - Черепи серед Зірок.mp3","file":"https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/track-0.mp3"},{"title":"Роберт І. Говард 2 - Правиця Долі.mp3","file":"https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/track-1.mp3"}]"""

    private val homepage = """
        <html><body>
        <article class="abook-item">
        <a class="image-abook" href="/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv" title="Слухати аудіокнигу Клуб боягузів онлайн">
            <img class="b-showshort__cover_image" title="слухати аудіокнигу Клуб боягузів" src="https://cdn.audiobook-mp3.com/audiobooks/uk/6/1/6/3/andrij-kokotjuha-klub-bojaguziv.webp" alt="Аудіокнига Клуб боягузів">
        </a>
        <a href="/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv">Андрій Кокотюха - Клуб боягузів</a>
        </article>
        <article class="abook-item">
        <a href="/uk-audio-1246-dzhek-london-zhaga-do-zhittja">Джек Лондон - Жага до життя</a>
        </article>
        <article class="abook-item">
        <a href="/uk-audio-6175-filis-doroti-dzheims-dim-tvoiei-mrii">Філіс Дороті Джеймс - Дім твоєї мрії</a>
        </article>
        </body></html>
    """.trimIndent()

    // Live card shape (spec-35 #237): the narrator (a-info-item fa-microphone),
    // the duration (a-info-item fa-clock-o) and the genre links (abook-genre)
    // ride in the same <article class="abook-item"> block as the cover and the
    // «Автор - Назва» title anchor.
    private val richHomepage = """
        <html><body>
        <article class="abook-item">
        <a class="image-abook" href="/uk-audio-6192-robert-govard-solomon-kejn" title="Слухати аудіокнигу Соломон Кейн онлайн">
            <img class="b-showshort__cover_image" title="слухати аудіокнигу Соломон Кейн" src="https://cdn.audiobook-mp3.com/audiobooks/uk/6/1/9/2/robert-govard-solomon-kejn.webp" alt="Аудіокнига Соломон Кейн">
        </a>
        <header class="abook-item-header">
            <h2 class="abook-title">
                <a href="/uk-audio-6192-robert-govard-solomon-kejn" title="Слухати аудіокнигу Соломон Кейн онлайн">Роберт Говард - Соломон Кейн</a>
            </h2>
            <div class="abook-info">
                <div class="abook-genre">
                    <a href="/uk-genre-47-svitova-literatura">Світова література</a>, <a href="/uk-genre-15-prigodi">Пригоди</a>,
                </div>
            </div>
        </header>
        <div class="abook-content">Соломон Кейн — суворий пуританин, високий чоловік у чорному плащі та крислатому капелюсі.</div>
        <div class="content-abook-info">
            <div class="a-info-item">
                <i class="fa fa-microphone"></i>
                <a rel="performer" href="/vikonavec-1058-kostjantin-sharkov">Костянтин Шарков</a>
            </div>
            <div class="a-info-item"><i class="fa fa-clock-o"></i> 09:53:26</div>
        </div>
        </article>
        </body></html>
    """.trimIndent()

    @Test
    fun `book page parses the playerjs JSON playlist into chapters`() = runBlocking {
        val adapter = AudiobookMp3Adapter(
            FakeFetcher(
                mapOf(
                    "https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv" to bookPage,
                    "https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/26720.pl.txt" to playlistJson
                )
            )
        )

        val detail = adapter.fetchBookPage("https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv")

        assertEquals("Клуб боягузів", detail.title)
        assertEquals("Андрій Кокотюха", detail.author)
        // The real blurb from .abook-desc — never the og:description template.
        assertEquals("Студентські страшилки обертаються справжньою грою на виживання.", detail.description)
        assertEquals(2, detail.chapters.size)
        assertEquals("https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/track-0.mp3", detail.chapters[0].streamUrl)
        // Real chapter names from the playlist JSON, with the .mp3 stripped
        // (spec-35 #237 — same rule as the sluhay parser).
        assertEquals("Роберт І. Говард 1 - Черепи серед Зірок", detail.chapters[0].title)
        assertEquals("Роберт І. Говард 2 - Правиця Долі", detail.chapters[1].title)
    }

    // Spec-35 T4 — the page's profile fields are preserved, per field.
    @Test
    fun `book page preserves cover narrator duration and genres`() = runBlocking {
        val adapter = AudiobookMp3Adapter(
            FakeFetcher(
                mapOf(
                    "https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv" to bookPage,
                    "https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/26720.pl.txt" to playlistJson
                )
            )
        )

        val detail = adapter.fetchBookPage("https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv")

        // Cover is the visible abook_image, NOT the broken og:image (double
        // prefix — the fixture carries one and it must be ignored).
        assertEquals(
            "https://cdn.audiobook-mp3.com/audiobooks/uk/6/1/6/3/andrij-kokotjuha-klub-bojaguziv.webp",
            detail.coverImageUrl
        )
        assertEquals("Олександр Ткаченко", detail.narrator)
        assertEquals(6 * 3600L + 12 * 60L + 33L, detail.totalDurationSeconds)
        assertEquals(listOf("Детектив", "Містика"), detail.genres)
        // Negative findings (#237): no series/cycle and no rating on the page —
        // never fabricated (ADR-0014).
        assertNull(detail.series)
        assertNull(detail.rating)
    }

    @Test
    fun `book page description is the visible blurb - never the og template`() = runBlocking {
        // The fixture's og:description IS the site-wide template; the adapter
        // must take the real blurb from .abook-desc instead (spec-35 #237).
        assertTrue(bookPage.contains("Слухати аудіокниги онлайн — Клуб боягузів"))
        val adapter = AudiobookMp3Adapter(
            FakeFetcher(
                mapOf(
                    "https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv" to bookPage,
                    "https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/26720.pl.txt" to playlistJson
                )
            )
        )

        val detail = adapter.fetchBookPage("https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv")

        assertEquals("Студентські страшилки обертаються справжньою грою на виживання.", detail.description)
    }

    @Test
    fun `playlist chapter titles strip the extension and fall back to Глава N`() = runBlocking {
        // A title without a dot passes through unchanged; blank/whitespace
        // titles fall back to «Глава N» (absent stays absent, ADR-0014).
        val json = """[{"title":"Роберт І. Говард 1 - Черепи серед Зірок.mp3","file":"https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/track-0.mp3"},{"title":"Без розширення","file":"https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/track-1.mp3"},{"title":"","file":"https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/track-2.mp3"},{"title":"   ","file":"https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/track-3.mp3"}]"""
        val adapter = AudiobookMp3Adapter(
            FakeFetcher(
                mapOf(
                    "https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv" to bookPage,
                    "https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/26720.pl.txt" to json
                )
            )
        )

        val detail = adapter.fetchBookPage("https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv")

        assertEquals(4, detail.chapters.size)
        assertEquals("Роберт І. Говард 1 - Черепи серед Зірок", detail.chapters[0].title)
        assertEquals("Без розширення", detail.chapters[1].title)
        assertEquals("Глава 3", detail.chapters[2].title)
        assertEquals("Глава 4", detail.chapters[3].title)
    }

    @Test
    fun `book page without a playlist yields no chapters`() = runBlocking {
        val adapter = AudiobookMp3Adapter(
            FakeFetcher(mapOf("https://audiobook-mp3.com/uk-audio-1-x" to "<html><body>nope</body></html>"))
        )

        assertTrue(adapter.fetchBookPage("https://audiobook-mp3.com/uk-audio-1-x").chapters.isEmpty())
    }

    // Spec-35 T4 negative test: a page without the narrator/duration/genre
    // panel rows keeps those fields absent (ADR-0014).
    @Test
    fun `book page without narrator duration or genres keeps them empty`() = runBlocking {
        val minimalPage = """
            <html><head>
            <meta property="og:title" content="Клуб боягузів">
            </head><body>
            <p>Автор: <a href="/uk-avtor-6163-andrij-kokotjuha">Андрій Кокотюха</a>.</p>
            <script>var player = new Playerjs({file:"https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/26720.pl.txt"});</script>
            </body></html>
        """.trimIndent()
        val adapter = AudiobookMp3Adapter(
            FakeFetcher(
                mapOf(
                    "https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv" to minimalPage,
                    "https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/26720.pl.txt" to "[]"
                )
            )
        )

        val detail = adapter.fetchBookPage("https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv")

        assertEquals("Андрій Кокотюха", detail.author)
        assertEquals("", detail.narrator)
        assertNull(detail.totalDurationSeconds)
        assertTrue(detail.genres.isEmpty())
        assertEquals("", detail.description)
        assertNull(detail.coverImageUrl)
        assertNull(detail.series)
        assertNull(detail.rating)
    }

    private val mistoPage = """
        <html><head>
        <meta property="og:title" content="Валер’ян Підмогильний — Місто слухати онлайн аудіокнигу безкоштовно audiobook-mp3.com/uk">
        <meta property="og:description" content="Слухати аудіокниги онлайн — Валер’ян Підмогильний — Місто.">
        <meta property="og:image" content="https://audiobook-mp3.comhttps://cdn.audiobook-mp3.com/audiobooks/uk/7/9/4/valerjan-pidmogilnij-misto.jpg">
        </head><body>
        <p>Автор: <a href="/uk-avtor-794-valerjan-pidmogilnij">Валер’ян Підмогильний</a>.</p>
        <img class="abook_image" title="Слухати онлайн аудіокнигу Валер’ян Підмогильний — Місто" src="https://cdn.audiobook-mp3.com/audiobooks/uk/7/9/4/valerjan-pidmogilnij-misto.jpg" alt="Аудіокнига Валер’ян Підмогильний — Місто">
        <script>var player = new Playerjs({file:"https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/26720.pl.txt"});</script>
        </body></html>
    """.trimIndent()

    @Test
    fun `book page splits author and title from og-title and parses the real cover`() = runBlocking {
        val adapter = AudiobookMp3Adapter(
            FakeFetcher(
                mapOf(
                    "https://audiobook-mp3.com/uk-audio-794-valerjan-pidmogilnij-misto" to mistoPage,
                    "https://9giiu0g54k8c.redirectto.cc/s05/2/6/7/2/0/26720.pl.txt" to playlistJson
                )
            )
        )

        val detail = adapter.fetchBookPage("https://audiobook-mp3.com/uk-audio-794-valerjan-pidmogilnij-misto")

        // The adapter strips the author + the site-URL tail; the generic
        // «слухати онлайн аудіокнигу безкоштовно» suffix is scrubbed later
        // by MetadataAssertions.normalizeTitle (tested separately).
        assertEquals("Місто слухати онлайн аудіокнигу безкоштовно", detail.title)
        assertEquals("Валер’ян Підмогильний", detail.author)
        // og:image is malformed (two URLs); the real cover is the abook_image.
        assertEquals(
            "https://cdn.audiobook-mp3.com/audiobooks/uk/7/9/4/valerjan-pidmogilnij-misto.jpg",
            detail.coverImageUrl
        )
    }

    private val emDashFeed = """
        <html><body>
        <article class="abook-item">
        <a class="image-abook" href="/uk-audio-794-valerjan-pidmogilnij-misto"><img class="b-showshort__cover_image" src="https://cdn.audiobook-mp3.com/audiobooks/uk/7/9/4/valerjan-pidmogilnij-misto.jpg"></a>
        <a href="/uk-audio-794-valerjan-pidmogilnij-misto">"Валер’ян Підмогильний — Місто"</a>
        </article>
        </body></html>
    """.trimIndent()

    @Test
    fun `feed splits an em-dash quoted anchor into author and title`() = runBlocking {
        val adapter = AudiobookMp3Adapter(FakeFetcher(mapOf("https://audiobook-mp3.com/uk" to emDashFeed)))

        val books = adapter.fetchNew(limit = 10)

        assertEquals(1, books.size)
        assertEquals("Місто", books[0].title)
        assertEquals("Валер’ян Підмогильний", books[0].author)
        assertEquals(
            "https://cdn.audiobook-mp3.com/audiobooks/uk/7/9/4/valerjan-pidmogilnij-misto.jpg",
            books[0].coverImageUrl
        )
    }

    @Test
    fun `new feed parses real cyrillic title and author from the anchors`() = runBlocking {
        val adapter = AudiobookMp3Adapter(FakeFetcher(mapOf("https://audiobook-mp3.com/uk" to homepage)))

        val books = adapter.fetchNew(limit = 10)

        assertEquals(3, books.size)
        assertEquals("https://audiobook-mp3.com/uk-audio-6163-andrij-kokotjuha-klub-bojaguziv", books[0].url)
        assertEquals("audiobookmp3", books[0].sourceId)
        // «Автор - Назва» in real Cyrillic, no page fetch needed.
        assertEquals("Клуб боягузів", books[0].title)
        assertEquals("Андрій Кокотюха", books[0].author)
        assertEquals(
            "https://cdn.audiobook-mp3.com/audiobooks/uk/6/1/6/3/andrij-kokotjuha-klub-bojaguziv.webp",
            books[0].coverImageUrl
        )
        // Entries without a cover tile keep a null cover.
        assertEquals("Жага до життя", books[1].title)
        assertEquals("Джек Лондон", books[1].author)
        assertEquals(null, books[1].coverImageUrl)
        assertEquals("Дім твоєї мрії", books[2].title)
        // Negative findings on the listing: no narrator/duration/genre markup
        // in these cards → the fields stay empty, never fabricated.
        assertEquals("", books[0].narrator)
        assertEquals(0L, books[0].totalDurationSeconds)
        assertEquals("", books[0].genre)
        assertNull(books[0].seriesTitle)
    }

    // Spec-35 T4 — the listing card fields, per field.
    @Test
    fun `feed cards carry narrator duration and genre from the listing`() = runBlocking {
        val adapter = AudiobookMp3Adapter(FakeFetcher(mapOf("https://audiobook-mp3.com/uk" to richHomepage)))

        val books = adapter.fetchNew(limit = 10)

        assertEquals(1, books.size)
        assertEquals("Соломон Кейн", books[0].title)
        assertEquals("Роберт Говард", books[0].author)
        assertEquals("Костянтин Шарков", books[0].narrator)
        assertEquals(9 * 3600L + 53 * 60L + 26L, books[0].totalDurationSeconds)
        assertEquals("Світова література, Пригоди", books[0].genre)
        assertEquals(
            "https://cdn.audiobook-mp3.com/audiobooks/uk/6/1/9/2/robert-govard-solomon-kejn.webp",
            books[0].coverImageUrl
        )
    }

    // Spec-15 T1: catalogue enumeration walks the /uk homepage's genre links
    // and parses each genre page (same tile markup as the feed).
    private val homeWithGenres = """
        <html><body>
        <a href="/uk-genre-1-ukrayinska-literatura">Українська література</a>
        <a href="/uk-genre-3-roman">Роман</a>
        <a href="/uk-genre-13-fantastika">Фантастика</a>
        </body></html>
    """.trimIndent()

    private val ukrLitPage = """
        <html><body>
        <article class="abook-item">
        <a class="image-abook" href="/uk-audio-7001-taras-shevchenko-kobzar" title="Слухати аудіокнигу Кобзар онлайн">
            <img class="b-showshort__cover_image" src="https://cdn.audiobook-mp3.com/audiobooks/uk/7/0/0/1/kobzar.webp" alt="Аудіокнига Кобзар">
        </a>
        <a href="/uk-audio-7001-taras-shevchenko-kobzar">Тарас Шевченко - Кобзар</a>
        </article>
        <article class="abook-item">
        <a href="/uk-audio-7002-lesja-ukrajinka-lisova-pisnja">Леся Українка - Лісова пісня</a>
        </article>
        </body></html>
    """.trimIndent()

    @Test
    fun `catalogue enumerates genre pages into books with covers`() = runBlocking {
        val adapter = AudiobookMp3Adapter(
            FakeFetcher(
                mapOf(
                    "https://audiobook-mp3.com/uk" to homeWithGenres,
                    "https://audiobook-mp3.com/uk-genre-1-ukrayinska-literatura" to ukrLitPage,
                    "https://audiobook-mp3.com/uk-genre-3-roman" to ""
                ),
                fallback = "<html><body></body></html>"
            )
        )

        val books = adapter.fetchCatalog(limit = 40)

        assertEquals(2, books.size)
        assertEquals("Кобзар", books[0].title)
        assertEquals("Тарас Шевченко", books[0].author)
        assertEquals("https://audiobook-mp3.com/uk-audio-7001-taras-shevchenko-kobzar", books[0].url)
        assertEquals(
            "https://cdn.audiobook-mp3.com/audiobooks/uk/7/0/0/1/kobzar.webp",
            books[0].coverImageUrl
        )
        assertEquals("Лісова пісня", books[1].title)
        assertEquals("Леся Українка", books[1].author)
    }

    // Spec #462 ID5 (#468): the catalogue walk is no longer capped at the old
    // magic take(6) — it opens up to GENRE_PAGE_LIMIT pages, and the pause
    // between consecutive genre requests keeps the human rhythm (spec-38).
    private fun genrePage(id: Int) = """
        <html><body>
        <article class="abook-item">
        <a class="image-abook" href="/uk-audio-${id}00-knyha-$id" title="Слухати аудіокнигу Книга $id онлайн">
            <img class="b-showshort__cover_image" src="https://cdn.audiobook-mp3.com/audiobooks/uk/$id.webp" alt="Аудіокнига Книга $id">
        </a>
        <a href="/uk-audio-${id}00-knyha-$id">Автор $id - Книга $id</a>
        </article>
        </body></html>
    """.trimIndent()

    @Test
    fun `catalogue walks past the old six genre pages through one gate`() = runBlocking {
        val n = 8 // more than the old hard-coded take(6)
        val genres = (1..n).joinToString("") { i ->
            """<a href="/uk-genre-$i-zhanr-$i">Жанр $i</a>"""
        }
        val home = "<html><body>$genres</body></html>"
        val fetcher = FakeFetcher(
            buildMap {
                put("https://audiobook-mp3.com/uk", home)
                for (i in 1..n) put("https://audiobook-mp3.com/uk-genre-$i-zhanr-$i", genrePage(i))
            }
        )
        val adapter = AudiobookMp3Adapter(fetcher)

        val books = adapter.fetchCatalog(limit = 100)

        // All 8 genre pages contribute their book — the old take(6) stopped at 6.
        assertEquals(n, books.size)
        assertEquals("Книга 7", books[6].title)
        assertEquals("Книга 8", books[7].title)
    }

    @Test
    fun `catalogue honours the configurable genre page limit`() = runBlocking {
        val genres = (1..4).joinToString("") { i ->
            """<a href="/uk-genre-$i-zhanr-$i">Жанр $i</a>"""
        }
        val fetcher = FakeFetcher(
            buildMap {
                put("https://audiobook-mp3.com/uk", "<html><body>$genres</body></html>")
                for (i in 1..4) put("https://audiobook-mp3.com/uk-genre-$i-zhanr-$i", genrePage(i))
            },
            fallback = "<html><body></body></html>"
        )
        val adapter = AudiobookMp3Adapter(fetcher, genrePageLimit = 2)

        val books = adapter.fetchCatalog(limit = 100)

        // Only the first 2 genre pages are opened — the limit is the named,
        // per-instance configurable GENRE_PAGE_LIMIT default.
        assertEquals(2, books.size)
        assertEquals("Книга 1", books[0].title)
        assertEquals("Книга 2", books[1].title)
    }

    // --- #527 — one genre action = one page --------------------------------

    @Test
    fun `one genre action is exactly one request`() = runBlocking {
        val genrePath = "/uk-genre-12-fantastyka"
        val fetcher = FakeFetcher(mapOf("https://audiobook-mp3.com$genrePath" to richHomepage))
        val adapter = AudiobookMp3Adapter(fetcher)

        val page = adapter.fetchGenrePage(genrePath)

        assertEquals("exactly one page for one action", 1, fetcher.requestedUrls.size)
        assertEquals("https://audiobook-mp3.com$genrePath", fetcher.requestedUrls.single())
        assertEquals(1, page.books.size)
        assertEquals("Соломон Кейн", page.books[0].title)
        assertNull("this source has no pagination cursor", page.nextCursor)

        // Pagination is the NEXT action, not an implicit walk.
        adapter.fetchGenrePage(genrePath)
        assertEquals(2, fetcher.requestedUrls.size)
    }

    @Test
    fun `a blank or foreign genre path costs no request`() = runBlocking {
        val fetcher = FakeFetcher()
        val adapter = AudiobookMp3Adapter(fetcher)

        assertTrue(adapter.fetchGenrePage("").books.isEmpty())
        assertTrue(adapter.fetchGenrePage("https://evil.example/uk-genre-1-x").books.isEmpty())
        assertTrue(adapter.fetchGenrePage("/uk-audio-6163-x").books.isEmpty())
        assertTrue(adapter.fetchGenrePage("/uk-genre-x/../secret").books.isEmpty())
        assertTrue(adapter.fetchGenrePage("/uk-genre-1-x", cursor = "/uk-genre-2-y").books.isEmpty())
        assertEquals(0, fetcher.requestedUrls.size)
    }
}
