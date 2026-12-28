package com.techhelperz.stitchiptv

import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import java.util.UUID

/**
 * Stitch IPTV home: Live TV / Movies / Series / Favorites / Recent,
 * categories, search, playlist management and settings.
 * Player-only app — see About for the disclaimer.
 */
class MainActivity : AppCompatActivity() {

    private enum class Tab { LIVE, GUIDE, MOVIES, SERIES, FAVORITES, RECENT }
    private enum class SourceType { XTREAM, MAC, M3U, FILE }

    private lateinit var listView: RecyclerView
    private lateinit var categoryView: RecyclerView
    private lateinit var statusView: TextView
    private lateinit var emptyView: TextView
    private lateinit var loadingView: ProgressBar
    private lateinit var playlistNameView: TextView
    private lateinit var titleView: TextView
    private lateinit var sectionTitleView: TextView
    private lateinit var sectionCountView: TextView
    private var sourceType: SourceType = SourceType.XTREAM
    private var editingPlaylist: Playlist? = null
    private var heroEntry: Entry? = null
    private lateinit var categoryAdapter: CategoryAdapter
    private lateinit var entryAdapter: EntryAdapter

    private var entries: List<Entry> = emptyList()
    private var displayed: List<Entry> = emptyList()
    private var tab: Tab = Tab.LIVE
    private var selectedCategory: String = ALL
    private var query: String = ""
    private var loadGeneration = 0

    private val exportLauncher = registerForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        runCatching {
            contentResolver.openOutputStream(uri)?.use {
                it.write(Store.exportBackup().toByteArray(Charsets.UTF_8))
            } ?: throw IllegalStateException("Could not open file")
        }.onSuccess {
            toast("Backup saved")
        }.onFailure {
            toast("Backup failed: ${it.message}")
        }
    }

    private val importLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        Thread {
            val result = runCatching {
                val text = contentResolver.openInputStream(uri)?.use {
                    it.readBytes().toString(Charsets.UTF_8)
                } ?: throw IllegalStateException("Could not read file")
                Store.importBackup(text)
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                result.onSuccess { count ->
                    if (count > 0) {
                        toast("Imported $count playlist(s)")
                        loadActivePlaylist(forceRefresh = true)
                    } else {
                        toast("No playlists found in that backup")
                    }
                }.onFailure {
                    toast("Import failed: ${it.message}")
                }
            }
        }.start()
    }

    private val m3uFileLauncher = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        Thread {
            val result = runCatching {
                val text = contentResolver.openInputStream(uri)?.use {
                    it.readBytes().toString(Charsets.UTF_8)
                } ?: throw IllegalStateException("Could not read file")
                val dir = java.io.File(filesDir, "playlists").apply { mkdirs() }
                val file = java.io.File(dir, "m3u-" + System.currentTimeMillis() + ".m3u")
                file.writeText(text)
                file
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                result.onSuccess { file ->
                    val name = uri.lastPathSegment?.substringAfterLast('/')
                        ?.substringBeforeLast('.')?.ifBlank { null } ?: "My Playlist"
                    saveAndLoadPlaylist(
                        Playlist(
                            id = UUID.randomUUID().toString(),
                            name = name,
                            type = "m3u",
                            url = "file://" + file.absolutePath
                        ),
                        isNew = true
                    )
                }.onFailure { toast("Could not read M3U file: ${it.message}") }
            }
        }.start()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Store.init(this)
        setContentView(R.layout.activity_main)

        listView = findViewById(R.id.list)
        categoryView = findViewById(R.id.categories)
        statusView = findViewById(R.id.status)
        emptyView = findViewById(R.id.empty)
        loadingView = findViewById(R.id.loading)
        playlistNameView = findViewById(R.id.playlistName)
        titleView = findViewById(R.id.screenTitle)
        sectionTitleView = findViewById(R.id.sectionTitle)
        sectionCountView = findViewById(R.id.sectionCount)

        tab = when (Store.defaultSection) {
            Section.LIVE -> Tab.LIVE
            Section.MOVIES -> Tab.MOVIES
            Section.SERIES -> Tab.SERIES
        }

        categoryView.layoutManager =
            LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        categoryAdapter = CategoryAdapter { category ->
            selectedCategory = category
            applyFilter()
        }
        categoryView.adapter = categoryAdapter

        setupEntryList()

        findViewById<View>(R.id.tabLive).setOnClickListener { selectTab(Tab.LIVE) }
        findViewById<View>(R.id.tabGuide).setOnClickListener { selectTab(Tab.GUIDE) }
        findViewById<View>(R.id.tabMovies).setOnClickListener { selectTab(Tab.MOVIES) }
        findViewById<View>(R.id.tabSeries).setOnClickListener { selectTab(Tab.SERIES) }
        findViewById<ImageButton>(R.id.searchButton).setOnClickListener {
            val search = findViewById<EditText>(R.id.search)
            search.visibility = if (search.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            if (search.visibility == View.VISIBLE) search.requestFocus()
        }
        findViewById<ImageButton>(R.id.filterButton).setOnClickListener { showFilterMenu() }
        findViewById<ImageButton>(R.id.settingsButton)
            .setOnClickListener { showSettingsPanel() }
        findViewById<View>(R.id.heroCard).setOnClickListener {
            heroEntry?.let { onEntryClicked(it, 0) }
        }
        setupAddPanel()
        setupSettingsPanel()

        findViewById<EditText>(R.id.search).addTextChangedListener(object : TextWatcher {
            override fun afterTextChanged(s: Editable?) {
                query = s?.toString()?.trim()?.lowercase() ?: ""
                applyFilter()
            }
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        })

        updateTabSelection()
        loadActivePlaylist(forceRefresh = false)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Recompute grid columns for the new orientation/screen size.
        setupEntryList()
        applyFilter()
    }

    override fun onResume() {
        super.onResume()
        // Favorites/recents may have changed in the player.
        if (tab == Tab.FAVORITES || tab == Tab.RECENT) applyFilter()
    }

    private fun toast(message: String) =
        Toast.makeText(this, message, Toast.LENGTH_LONG).show()

    private fun setupEntryList() {
        val grid = Store.gridView && tab != Tab.GUIDE
        listView.layoutManager = if (grid) {
            val widthDp = resources.configuration.screenWidthDp
            GridLayoutManager(this, (widthDp / 180).coerceIn(2, 6))
        } else {
            LinearLayoutManager(this)
        }
        entryAdapter = EntryAdapter(
            grid = grid,
            isFavorite = { Store.isFavorite(it) },
            onClick = { entry, position -> onEntryClicked(entry, position) },
            onLongClick = { entry ->
                val nowFavorite = Store.toggleFavorite(entry)
                toast(
                    if (nowFavorite) "★ Added to Favorites"
                    else "Removed from Favorites"
                )
                applyFilter()
            }
        )
        listView.adapter = entryAdapter
    }

    private fun selectTab(newTab: Tab) {
        tab = newTab
        selectedCategory = ALL
        updateTabSelection()
        applyFilter()
    }

    private fun updateTabSelection() {
        fun mark(id: Int, on: Boolean) {
            val nav = findViewById<LinearLayout>(id)
            nav.isSelected = on
            for (i in 0 until nav.childCount) nav.getChildAt(i).isSelected = on
        }
        mark(R.id.tabLive, tab == Tab.LIVE || tab == Tab.FAVORITES || tab == Tab.RECENT)
        mark(R.id.tabGuide, tab == Tab.GUIDE)
        mark(R.id.tabMovies, tab == Tab.MOVIES)
        mark(R.id.tabSeries, tab == Tab.SERIES)
        titleView.text = when (tab) {
            Tab.LIVE -> "Live TV"
            Tab.GUIDE -> "TV Guide"
            Tab.MOVIES -> "VOD Movies"
            Tab.SERIES -> "Series"
            Tab.FAVORITES -> "Favorites"
            Tab.RECENT -> "Recently Watched"
        }
        sectionTitleView.text = when (tab) {
            Tab.MOVIES -> "Recently Added"
            Tab.SERIES -> "All Series"
            Tab.GUIDE -> "Programme Guide"
            Tab.FAVORITES -> "Your Favorites"
            Tab.RECENT -> "Recently Watched"
            Tab.LIVE -> "Live Channels"
        }
    }

    private fun showFilterMenu() {
        val options = arrayOf(
            "★  Favorites", "◷  Recently Watched", "＋  Add IPTV Source",
            "▦  Playlists", "⟳  Refresh Playlist",
            "View: ${if (Store.gridView) "Grid" else "List"} (tap to switch)"
        )
        AlertDialog.Builder(this).setTitle("Filter & More")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> selectTab(Tab.FAVORITES)
                    1 -> selectTab(Tab.RECENT)
                    2 -> showAddPanel(null)
                    3 -> showPlaylistsDialog()
                    4 -> loadActivePlaylist(forceRefresh = true)
                    5 -> {
                        Store.gridView = !Store.gridView
                        setupEntryList(); applyFilter()
                    }
                }
            }.setNegativeButton("Close", null).show()
    }

    private fun tabEntries(): List<Entry> = when (tab) {
        Tab.MOVIES, Tab.SERIES -> if (!Store.importVod) emptyList() else
            entries.filter { it.section == if (tab == Tab.MOVIES) Section.MOVIES else Section.SERIES }
        Tab.LIVE, Tab.GUIDE -> entries.filter { it.section == Section.LIVE }
        Tab.FAVORITES -> Store.favorites()
        Tab.RECENT -> Store.recents()
    }

    private fun applyFilter() {
        setupEntryList()
        val source = tabEntries()
        val categories = listOf(ALL) + source.map { it.category }.distinct().sorted()
        if (selectedCategory !in categories) selectedCategory = ALL
        categoryAdapter.submit(categories, selectedCategory)
        categoryView.visibility =
            if (tab == Tab.FAVORITES || tab == Tab.RECENT) View.GONE else View.VISIBLE

        displayed = source.filter { entry ->
            (selectedCategory == ALL || entry.category == selectedCategory) &&
                (query.isEmpty() || entry.name.lowercase().contains(query) ||
                    entry.category.lowercase().contains(query))
        }
        entryAdapter.submit(displayed)

        emptyView.visibility = if (displayed.isEmpty()) View.VISIBLE else View.GONE
        emptyView.text = when {
            query.isNotEmpty() -> "No results for \"$query\"."
            tab == Tab.FAVORITES ->
                "No favorites yet.\nLong-press a channel to add it here."
            tab == Tab.RECENT -> "Nothing watched yet."
            tab == Tab.MOVIES ->
                "No movies in this playlist.\nAdd your own M3U / Xtream playlist from Playlists."
            tab == Tab.SERIES ->
                "No series in this playlist.\nAdd your own M3U / Xtream playlist from Playlists."
            Store.playlists().isEmpty() ->
                "Welcome to Stitch IPTV 👋\n\nNo playlist added yet.\nTap the filter icon → Add IPTV Source:\nM3U Link, M3U File, Xtream Codes or MAC Portal."
            else -> "No channels loaded.\nCheck your internet and tap Refresh."
        }
        val playlist = Store.activePlaylist()
        val tabCount = tabEntries().size
        playlistNameView.text = if (playlist == null) getString(R.string.tagline)
            else "${playlist.name}  •  ${"%,d".format(tabCount)} titles"
        sectionCountView.text = "${"%,d".format(displayed.size)} titles"
        updateHero()
        if (loadingView.visibility != View.VISIBLE) {
            statusView.text = "${displayed.size} item(s) • long-press = favorite"
        }
    }


    private fun updateHero() {
        val section = findViewById<View>(R.id.continueSection)
        val recent = Store.recents().firstOrNull {
            it.section != Section.LIVE && it.url.isNotBlank()
        }
        if (recent == null || tab == Tab.LIVE || tab == Tab.GUIDE) {
            section.visibility = View.GONE
            heroEntry = null
            return
        }
        heroEntry = recent
        section.visibility = View.VISIBLE
        findViewById<TextView>(R.id.heroTitle).text = recent.name
        val resumeMs = Store.resumePosition(recent)
        val watchedMin = resumeMs / 60000
        findViewById<TextView>(R.id.continueLeft).text =
            if (watchedMin > 0) "${watchedMin}m watched" else ""
        findViewById<TextView>(R.id.heroMeta).text =
            listOfNotNull(yearOf(recent.name), recent.category,
                if (watchedMin > 0) "${watchedMin}m watched" else null)
                .joinToString("  •  ")
        val q = qualityOf(recent.name)
        val badge = findViewById<TextView>(R.id.heroQuality)
        badge.text = q ?: ""
        badge.visibility = if (q == null) View.GONE else View.VISIBLE
        ImageLoader.load(recent.logo, findViewById<ImageView>(R.id.heroImage))
        val progress = findViewById<View>(R.id.heroProgress)
        progress.post {
            val parent = progress.parent as View
            val fraction = if (resumeMs > 0) 0.55f else 0.08f
            progress.layoutParams = progress.layoutParams.apply {
                width = (parent.width * fraction).toInt().coerceAtLeast(24)
            }
        }
    }

    // ---- Panels ------------------------------------------------------------

    private fun showPanel(id: Int) {
        listOf(R.id.mainPanel, R.id.addPanel, R.id.settingsPanel).forEach {
            findViewById<View>(it).visibility = if (it == id) View.VISIBLE else View.GONE
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (findViewById<View>(R.id.mainPanel).visibility != View.VISIBLE) {
            showPanel(R.id.mainPanel)
        } else {
            @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun setupAddPanel() {
        findViewById<ImageButton>(R.id.addBack).setOnClickListener { showPanel(R.id.mainPanel) }
        findViewById<View>(R.id.typeXtream).setOnClickListener { selectSourceType(SourceType.XTREAM) }
        findViewById<View>(R.id.typeMac).setOnClickListener { selectSourceType(SourceType.MAC) }
        findViewById<View>(R.id.typeM3u).setOnClickListener { selectSourceType(SourceType.M3U) }
        findViewById<View>(R.id.typeFile).setOnClickListener { selectSourceType(SourceType.FILE) }
        val toggle = findViewById<Switch>(R.id.importToggle)
        toggle.isChecked = Store.importVod
        toggle.setOnCheckedChangeListener { _, on -> Store.importVod = on }
        findViewById<Button>(R.id.connectButton).setOnClickListener { connectSource() }
        selectSourceType(SourceType.XTREAM)
    }

    private fun selectSourceType(type: SourceType) {
        sourceType = type
        fun mark(id: Int, subId: Int, on: Boolean) {
            findViewById<View>(id).isSelected = on
            findViewById<TextView>(subId).setTextColor(
                if (on) 0xFF4CD6FB.toInt() else 0xFF9AA5B1.toInt()
            )
        }
        mark(R.id.typeXtream, R.id.typeXtreamSub, type == SourceType.XTREAM)
        mark(R.id.typeMac, R.id.typeMacSub, type == SourceType.MAC)
        mark(R.id.typeM3u, R.id.typeM3uSub, type == SourceType.M3U)
        mark(R.id.typeFile, R.id.typeFileSub, type == SourceType.FILE)
        fun field(id: Int, label: String?, hint: String = "") {
            findViewById<View>(id).visibility = if (label == null) View.GONE else View.VISIBLE
            val labelView = findViewById<TextView>(
                resources.getIdentifier(
                    resources.getResourceEntryName(id) + "Label", "id", packageName
                )
            )
            labelView.visibility = if (label == null) View.GONE else View.VISIBLE
            if (label != null) labelView.text = label
            if (hint.isNotEmpty()) findViewById<EditText>(id).hint = hint
        }
        when (type) {
            SourceType.XTREAM -> {
                field(R.id.fieldName, "Provider Name")
                field(R.id.fieldUrl, "Server URL", "http://portal.example.com:8080")
                field(R.id.fieldUser, "Username")
                field(R.id.fieldPass, "Password")
            }
            SourceType.MAC -> {
                field(R.id.fieldName, "Provider Name")
                field(R.id.fieldUrl, "Portal URL", "http://portal.example.com:8080/c/")
                field(R.id.fieldUser, "MAC Address", "00:1A:79:XX:XX:XX")
                field(R.id.fieldPass, null)
            }
            SourceType.M3U -> {
                field(R.id.fieldName, "Provider Name")
                field(R.id.fieldUrl, "M3U Link", "https://example.com/playlist.m3u")
                field(R.id.fieldUser, "EPG URL (optional)", "https://example.com/epg.xml")
                field(R.id.fieldPass, null)
            }
            SourceType.FILE -> {
                field(R.id.fieldName, "Provider Name")
                field(R.id.fieldUrl, null)
                field(R.id.fieldUser, null)
                field(R.id.fieldPass, null)
            }
        }
        findViewById<Button>(R.id.connectButton).text =
            if (type == SourceType.FILE) "⟳   Choose M3U File" else "⟳   Connect & Sync Playlist"
    }

    private fun showAddPanel(existing: Playlist?) {
        editingPlaylist = existing
        findViewById<EditText>(R.id.fieldName).setText(existing?.name ?: "")
        findViewById<EditText>(R.id.fieldUrl).setText(existing?.url ?: "")
        findViewById<EditText>(R.id.fieldUser).setText(
            when {
                existing == null -> ""
                existing.isStalker -> existing.mac
                existing.isXtream -> existing.username
                else -> existing.epgUrl
            }
        )
        findViewById<EditText>(R.id.fieldPass).setText(existing?.password ?: "")
        selectSourceType(
            when {
                existing == null -> SourceType.XTREAM
                existing.isXtream -> SourceType.XTREAM
                existing.isStalker -> SourceType.MAC
                existing.url.startsWith("file://") -> SourceType.FILE
                else -> SourceType.M3U
            }
        )
        showPanel(R.id.addPanel)
    }

    private fun connectSource() {
        val name = findViewById<EditText>(R.id.fieldName).text.toString().trim()
        val url = findViewById<EditText>(R.id.fieldUrl).text.toString().trim()
        val user = findViewById<EditText>(R.id.fieldUser).text.toString().trim()
        val pass = findViewById<EditText>(R.id.fieldPass).text.toString()
        val existing = editingPlaylist
        when (sourceType) {
            SourceType.FILE -> {
                showPanel(R.id.mainPanel)
                m3uFileLauncher.launch(arrayOf("*/*"))
            }
            SourceType.XTREAM -> {
                if (url.isBlank() || user.isBlank() || pass.isBlank()) {
                    toast("Enter server, username and password"); return
                }
                showPanel(R.id.mainPanel)
                saveAndLoadPlaylist(
                    Playlist(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        name = name.ifBlank { "Xtream" }, type = "xtream",
                        url = Parsers.xtreamBase(url), username = user, password = pass,
                        epgUrl = existing?.epgUrl ?: ""
                    ), isNew = existing == null
                )
            }
            SourceType.MAC -> {
                if (url.isBlank() || user.isBlank()) {
                    toast("Enter portal URL and MAC address"); return
                }
                showPanel(R.id.mainPanel)
                saveAndLoadPlaylist(
                    Playlist(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        name = name.ifBlank { "MAC Portal" }, type = "stalker",
                        url = url, mac = user.uppercase(),
                        epgUrl = existing?.epgUrl ?: ""
                    ), isNew = existing == null
                )
            }
            SourceType.M3U -> {
                if (url.isBlank()) { toast("Enter the M3U URL"); return }
                showPanel(R.id.mainPanel)
                saveAndLoadPlaylist(
                    Playlist(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        name = name.ifBlank { "My Playlist" }, type = "m3u",
                        url = url, epgUrl = user
                    ), isNew = existing == null
                )
            }
        }
    }

    private fun setupSettingsPanel() {
        findViewById<ImageButton>(R.id.settingsBack)
            .setOnClickListener { showPanel(R.id.mainPanel) }
        findViewById<ImageButton>(R.id.profileEdit).setOnClickListener { showAboutDialog() }
        findViewById<Button>(R.id.manageButton).setOnClickListener { showPlaylistsDialog() }
        findViewById<View>(R.id.backupRow).setOnClickListener {
            AlertDialog.Builder(this).setTitle("Configuration Backup")
                .setItems(arrayOf("Export backup", "Import backup")) { _, which ->
                    if (which == 0) exportLauncher.launch("stitch-iptv-backup.json")
                    else importLauncher.launch(arrayOf("application/json", "*/*"))
                }.setNegativeButton("Close", null).show()
        }
        fun bind(id: Int, get: () -> Boolean, set: (Boolean) -> Unit) {
            val sw = findViewById<Switch>(id)
            sw.isChecked = get()
            sw.setOnCheckedChangeListener { _, on -> set(on) }
        }
        bind(R.id.autoUpdateToggle, { Store.autoUpdate }) { Store.autoUpdate = it }
        bind(R.id.hwToggle, { Store.hardwareDecoder }) { Store.hardwareDecoder = it }
        bind(R.id.pipToggle, { Store.backgroundPlay }) { Store.backgroundPlay = it }
        bind(R.id.frameToggle, { Store.matchFrameRate }) { Store.matchFrameRate = it }
        bind(R.id.pinToggle, { Store.parentalPin }) { Store.parentalPin = it }
        findViewById<View>(R.id.clearCacheRow).setOnClickListener {
            Store.clearCache()
            findViewById<TextView>(R.id.cacheSize).text = "${Store.cacheSizeKb()} KB"
            toast("Cache cleared")
        }
        findViewById<Button>(R.id.signOutButton).setOnClickListener {
            AlertDialog.Builder(this).setTitle("Remove all playlists?")
                .setMessage("All playlists will be removed from this device.")
                .setPositiveButton("Remove All") { _, _ ->
                    Store.savePlaylists(emptyList())
                    entries = emptyList()
                    showPanel(R.id.mainPanel)
                    loadActivePlaylist(forceRefresh = false)
                    toast("Playlists removed")
                }.setNegativeButton("Cancel", null).show()
        }
        buildSocialRows()
    }

    private fun showSettingsPanel() {
        val playlist = Store.activePlaylist()
        findViewById<TextView>(R.id.providerName).text =
            playlist?.let { "${it.name} Server" } ?: "No provider added"
        val live = entries.count { it.section == Section.LIVE }
        val vod = entries.count { it.section != Section.LIVE }
        findViewById<TextView>(R.id.providerMeta).text = if (playlist == null)
            "Add your own source to get started"
            else "$live Live  •  ${"%,d".format(vod)} VOD  •  Synced"
        findViewById<TextView>(R.id.cacheSize).text = "${Store.cacheSizeKb()} KB"
        showPanel(R.id.settingsPanel)
    }

    private fun buildSocialRows() {
        val socials = listOf(
            "▶  YouTube" to ("@TECHHELPERZ" to "https://youtube.com/@TECHHELPERZ"),
            "📸  Instagram" to ("@tech_helperz" to "https://instagram.com/tech_helperz"),
            "👍  Facebook" to ("Techhelperz" to "https://facebook.com/techhelperz.2026"),
            "🎵  TikTok" to ("@techelp" to "https://tiktok.com/@techelp"),
            "✈️  Telegram" to ("ടെക് മലയാളം" to "https://t.me/techmalayalamz"),
            "🌐  Website" to ("techhelperz" to "https://website.techhelperz.workers.dev")
        )
        val container = findViewById<LinearLayout>(R.id.socialList)
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        socials.forEach { (label, pair) ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                isFocusable = true
                setPadding(0, dp(14), 0, dp(14))
                setOnClickListener {
                    runCatching {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(pair.second)))
                    }.onFailure { toast("Could not open link") }
                }
            }
            row.addView(TextView(this).apply {
                text = label
                setTextColor(0xFFFFFFFF.toInt())
                textSize = 16f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
            })
            row.addView(TextView(this).apply {
                text = pair.first
                setTextColor(0xFF9AA5B1.toInt())
                textSize = 14f
            })
            container.addView(row)
        }
        val disclaimer = TextView(this).apply {
            text = "Disclaimer"
            setTextColor(0xFF4CD6FB.toInt())
            textSize = 15f
            isFocusable = true
            setPadding(0, dp(14), 0, dp(14))
            setOnClickListener {
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("Stitch IPTV")
                    .setMessage(getString(R.string.about_text))
                    .setPositiveButton("Close", null).show()
            }
        }
        container.addView(disclaimer)
    }

    // ---- Loading -----------------------------------------------------------

    private fun loadActivePlaylist(forceRefresh: Boolean) {
        val playlist = Store.activePlaylist()
        if (playlist == null) {
            entries = emptyList()
            applyFilter()
            return
        }
        playlistNameView.text = playlist.name
        val generation = ++loadGeneration

        // Show cached channels immediately (fast / offline tolerant).
        val cached = Store.loadCache(playlist.id)
        if (cached != null && cached.first.isNotEmpty()) {
            entries = cached.first
            applyFilter()
            if (!forceRefresh) {
                statusView.text = "Loaded from cache • refreshing…"
            }
            fetchEpg(cached.second.ifBlank { playlist.epgUrl }, generation)
        } else {
            entries = emptyList()
            applyFilter()
        }

        loadingView.visibility = View.VISIBLE
        statusView.text = "Loading ${playlist.name}…"
        Thread {
            val result = runCatching { Parsers.loadPlaylist(playlist) }
            runOnUiThread {
                if (isDestroyed || generation != loadGeneration) return@runOnUiThread
                loadingView.visibility = View.GONE
                result.onSuccess { loaded ->
                    entries = loaded.entries
                    // Persist EPG URL discovered from the playlist header.
                    if (loaded.epgUrl.isNotBlank() && loaded.epgUrl != playlist.epgUrl) {
                        val all = Store.playlists().map {
                            if (it.id == playlist.id) it.copy(epgUrl = loaded.epgUrl) else it
                        }
                        Store.savePlaylists(all)
                    }
                    Store.saveCache(playlist.id, loaded.entries, loaded.epgUrl)
                    applyFilter()
                    statusView.text = "${loaded.entries.size} item(s) loaded"
                    fetchEpg(loaded.epgUrl, generation)
                }.onFailure { error ->
                    if (entries.isEmpty()) {
                        applyFilter()
                        statusView.text =
                            "Could not load playlist. Check internet / playlist details."
                        toast("Load failed: ${error.message ?: "unknown error"}")
                    } else {
                        statusView.text = "Offline — showing cached channels"
                    }
                }
            }
        }.start()
    }

    private fun fetchEpg(epgUrl: String, generation: Int) {
        if (epgUrl.isBlank()) return
        Thread {
            val epg = Parsers.fetchEpg(epgUrl)
            runOnUiThread {
                if (isDestroyed || generation != loadGeneration) return@runOnUiThread
                if (epg.isNotEmpty()) {
                    EpgStore.byChannel = epg
                    applyFilter()
                }
            }
        }.start()
    }

    // ---- Playback ------------------------------------------------------------

    private fun onEntryClicked(entry: Entry, position: Int) {
        if (entry.url.isBlank() && entry.seriesId != null) {
            openSeries(entry)
            return
        }
        if (entry.url.isBlank()) {
            toast("This item has no playable link")
            return
        }
        if (entry.url.startsWith("stalker://")) {
            resolveAndPlay(entry)
            return
        }
        // Queue = currently displayed playable items (live zapping / next-prev).
        val queue = displayed.filter { it.url.isNotBlank() }
        val index = queue.indexOfFirst { it.key() == entry.key() }
            .takeIf { it >= 0 } ?: position.coerceIn(0, (queue.size - 1).coerceAtLeast(0))
        play(queue.ifEmpty { listOf(entry) }, index)
    }

    private fun resolveAndPlay(entry: Entry) {
        val playlist = Store.playlists().firstOrNull { it.id == entry.playlistId }
            ?: Store.activePlaylist()
        loadingView.visibility = View.VISIBLE
        statusView.text = "Connecting to portal…"
        Thread {
            val result = runCatching { Parsers.resolvePlayable(playlist, entry) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                loadingView.visibility = View.GONE
                applyFilter()
                result.onSuccess { resolved ->
                    if (resolved.url.isBlank() || resolved.url.startsWith("stalker://")) {
                        toast("Portal did not return a stream link")
                    } else {
                        play(listOf(resolved), 0)
                    }
                }.onFailure { toast("Could not open stream: ${it.message}") }
            }
        }.start()
    }

    private fun play(queue: List<Entry>, index: Int) {
        if (queue.isEmpty()) return
        PlayerQueue.entries = queue
        PlayerQueue.index = index.coerceIn(0, queue.lastIndex)
        startActivity(Intent(this, PlayerActivity::class.java))
    }

    private fun openSeries(show: Entry) {
        val playlist = Store.playlists().firstOrNull { it.id == show.playlistId }
            ?: Store.activePlaylist()
        if (playlist == null || !playlist.isXtream) {
            toast("Episodes need the Xtream playlist this series came from")
            return
        }
        loadingView.visibility = View.VISIBLE
        statusView.text = "Loading episodes…"
        Thread {
            val result = runCatching { Parsers.fetchEpisodes(playlist, show) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                loadingView.visibility = View.GONE
                applyFilter()
                result.onSuccess { episodes ->
                    if (episodes.isEmpty()) {
                        toast("No episodes found for ${show.name}")
                    } else {
                        val labels = episodes.map { it.name }.toTypedArray()
                        AlertDialog.Builder(this)
                            .setTitle(show.name)
                            .setItems(labels) { _, which -> play(episodes, which) }
                            .setNegativeButton("Close", null)
                            .show()
                    }
                }.onFailure {
                    toast("Could not load episodes: ${it.message}")
                }
            }
        }.start()
    }

    // ---- Playlists -----------------------------------------------------------

    private fun showPlaylistsDialog() {
        val playlists = Store.playlists()
        val activeId = Store.activePlaylist()?.id
        val labels = playlists.map {
            (if (it.id == activeId) "● " else "○ ") + it.name +
                when {
                    it.isXtream -> " (Xtream)"
                    it.isStalker -> " (MAC Portal)"
                    it.url.startsWith("file://") -> " (M3U File)"
                    else -> " (M3U)"
                }
        }.toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("Playlists")
            .setItems(labels) { _, which -> showPlaylistActions(playlists[which]) }
            .setPositiveButton("Add Source") { _, _ -> showAddPanel(null) }
            .setNegativeButton("Close", null)
            .show()
    }

    /** Source type selection, matching the Stitch design cards. */
    private fun showAddSourceDialog() {
        val types = arrayOf(
            "Xtream Codes — API Login",
            "MAC Portal — Stalker / MAG",
            "M3U Link — Remote URL",
            "M3U File — Local .m3u / .m3u8"
        )
        AlertDialog.Builder(this)
            .setTitle("Add IPTV Source")
            .setItems(types) { _, which ->
                when (which) {
                    0 -> showAddXtreamDialog(null)
                    1 -> showAddStalkerDialog(null)
                    2 -> showAddM3uDialog(null)
                    3 -> m3uFileLauncher.launch(arrayOf("*/*"))
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAddStalkerDialog(existing: Playlist?) {
        val nameField = inputField("Provider Name", existing?.name ?: "")
        val portalField = inputField("Portal URL (http://host:port/c/)", existing?.url ?: "")
        val macField = inputField("MAC Address (00:1A:79:XX:XX:XX)", existing?.mac ?: "")
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add MAC Portal" else "Edit MAC Portal")
            .setView(formLayout(nameField, portalField, macField))
            .setPositiveButton("Connect & Sync") { _, _ ->
                val portal = portalField.text.toString().trim()
                val mac = macField.text.toString().trim().uppercase()
                if (portal.isBlank() || mac.isBlank()) {
                    toast("Enter portal URL and MAC address")
                    return@setPositiveButton
                }
                saveAndLoadPlaylist(
                    Playlist(
                        id = existing?.id ?: UUID.randomUUID().toString(),
                        name = nameField.text.toString().trim().ifBlank { "MAC Portal" },
                        type = "stalker",
                        url = portal,
                        mac = mac,
                        epgUrl = existing?.epgUrl ?: ""
                    ),
                    isNew = existing == null
                )
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showPlaylistActions(playlist: Playlist) {
        val options = arrayOf("Use this playlist", "Refresh", "Edit", "Remove")
        AlertDialog.Builder(this)
            .setTitle(playlist.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> {
                        Store.setActivePlaylistId(playlist.id)
                        entries = emptyList()
                        loadActivePlaylist(forceRefresh = false)
                    }
                    1 -> {
                        Store.setActivePlaylistId(playlist.id)
                        loadActivePlaylist(forceRefresh = true)
                    }
                    2 -> showAddPanel(playlist)
                    3 -> confirmRemovePlaylist(playlist)
                }
            }
            .show()
    }

    private fun confirmRemovePlaylist(playlist: Playlist) {
        AlertDialog.Builder(this)
            .setTitle("Remove playlist?")
            .setMessage("\"${playlist.name}\" will be removed from this device.")
            .setPositiveButton("Remove") { _, _ ->
                val remaining = Store.playlists().filter { it.id != playlist.id }
                Store.savePlaylists(remaining)
                if (Store.activePlaylist()?.id == playlist.id || remaining.isNotEmpty()) {
                    remaining.firstOrNull()?.let { Store.setActivePlaylistId(it.id) }
                }
                entries = emptyList()
                loadActivePlaylist(forceRefresh = false)
                toast("Playlist removed")
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun inputField(hint: String, value: String = "", password: Boolean = false): EditText =
        EditText(this).apply {
            this.hint = hint
            setText(value)
            setSingleLine(true)
            inputType = when {
                password -> InputType.TYPE_CLASS_TEXT or
                    InputType.TYPE_TEXT_VARIATION_PASSWORD
                else -> InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
        }

    private fun formLayout(vararg fields: EditText): ScrollView {
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(56, 24, 56, 8)
            fields.forEach { addView(it) }
        }
        return ScrollView(this).apply { addView(layout) }
    }

    private fun showAddM3uDialog(existing: Playlist?) {
        val nameField = inputField("Playlist name", existing?.name ?: "")
        val urlField = inputField("M3U URL (https://…/playlist.m3u)", existing?.url ?: "")
        val epgField = inputField("EPG XMLTV URL (optional)", existing?.epgUrl ?: "")
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add M3U playlist" else "Edit M3U playlist")
            .setView(formLayout(nameField, urlField, epgField))
            .setPositiveButton("Save") { _, _ ->
                val url = urlField.text.toString().trim()
                if (url.isBlank()) {
                    toast("Enter the M3U URL")
                    return@setPositiveButton
                }
                val playlist = Playlist(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = nameField.text.toString().trim().ifBlank { "My Playlist" },
                    type = "m3u",
                    url = url,
                    epgUrl = epgField.text.toString().trim()
                )
                saveAndLoadPlaylist(playlist, isNew = existing == null)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showAddXtreamDialog(existing: Playlist?) {
        val nameField = inputField("Playlist name", existing?.name ?: "")
        val serverField = inputField("Server URL (http://host:port)", existing?.url ?: "")
        val userField = inputField("Username", existing?.username ?: "")
        val passField = inputField("Password", existing?.password ?: "", password = true)
        AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Add Xtream Codes" else "Edit Xtream Codes")
            .setView(formLayout(nameField, serverField, userField, passField))
            .setPositiveButton("Save") { _, _ ->
                val server = serverField.text.toString().trim()
                val user = userField.text.toString().trim()
                val pass = passField.text.toString()
                if (server.isBlank() || user.isBlank() || pass.isBlank()) {
                    toast("Enter server, username and password")
                    return@setPositiveButton
                }
                val playlist = Playlist(
                    id = existing?.id ?: UUID.randomUUID().toString(),
                    name = nameField.text.toString().trim().ifBlank { "Xtream" },
                    type = "xtream",
                    url = Parsers.xtreamBase(server),
                    username = user,
                    password = pass,
                    epgUrl = existing?.epgUrl ?: ""
                )
                saveAndLoadPlaylist(playlist, isNew = existing == null)
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Verifies a new/edited playlist loads before saving it. */
    private fun saveAndLoadPlaylist(playlist: Playlist, isNew: Boolean) {
        loadingView.visibility = View.VISIBLE
        statusView.text = "Checking ${playlist.name}…"
        Thread {
            val result = runCatching { Parsers.loadPlaylist(playlist) }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                loadingView.visibility = View.GONE
                result.onSuccess { loaded ->
                    if (loaded.entries.isEmpty()) {
                        toast("No channels found in that playlist")
                        applyFilter()
                        return@onSuccess
                    }
                    val toSave = playlist.copy(
                        epgUrl = loaded.epgUrl.ifBlank { playlist.epgUrl }
                    )
                    val all = Store.playlists().toMutableList()
                    val index = all.indexOfFirst { it.id == toSave.id }
                    if (index >= 0) all[index] = toSave else all.add(toSave)
                    Store.savePlaylists(all)
                    Store.setActivePlaylistId(toSave.id)
                    Store.saveCache(toSave.id, loaded.entries, loaded.epgUrl)
                    entries = loaded.entries
                    loadGeneration++
                    applyFilter()
                    statusView.text = "${loaded.entries.size} item(s) loaded"
                    fetchEpg(loaded.epgUrl, loadGeneration)
                    toast(if (isNew) "Playlist added" else "Playlist updated")
                }.onFailure {
                    applyFilter()
                    toast("Could not load playlist: ${it.message ?: "check details"}")
                }
            }
        }.start()
    }

    // ---- Settings / About ------------------------------------------------------

    private fun showSettingsDialog() {
        val options = arrayOf(
            "Default section: ${Store.defaultSection.label}",
            "View: ${if (Store.gridView) "Grid" else "List"}",
            "Background play: ${if (Store.backgroundPlay) "On" else "Off"}",
            "Export backup (playlists + favorites)",
            "Import backup",
            "Clear cache (${Store.cacheSizeKb()} KB)",
            "About Stitch IPTV"
        )
        AlertDialog.Builder(this)
            .setTitle("Settings")
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showDefaultSectionDialog()
                    1 -> {
                        Store.gridView = !Store.gridView
                        setupEntryList()
                        applyFilter()
                    }
                    2 -> Store.backgroundPlay = !Store.backgroundPlay
                    3 -> exportLauncher.launch("stitch-iptv-backup.json")
                    4 -> importLauncher.launch(arrayOf("application/json", "*/*"))
                    5 -> {
                        Store.clearCache()
                        toast("Cache cleared")
                    }
                    6 -> showAboutDialog()
                }
            }
            .setNegativeButton("Close", null)
            .show()
    }

    private fun showDefaultSectionDialog() {
        val sections = Section.values()
        AlertDialog.Builder(this)
            .setTitle("Default section")
            .setSingleChoiceItems(
                sections.map { it.label }.toTypedArray(),
                sections.indexOf(Store.defaultSection)
            ) { dialog, which ->
                Store.defaultSection = sections[which]
                dialog.dismiss()
            }
            .show()
    }

    private fun showAboutDialog() {
        val socials = listOf(
            "▶  YouTube — @TECHHELPERZ" to "https://youtube.com/@TECHHELPERZ",
            "📸  Instagram — @tech_helperz" to "https://instagram.com/tech_helperz",
            "👍  Facebook — Techhelperz" to "https://facebook.com/techhelperz.2026",
            "🎵  TikTok — @techelp" to "https://tiktok.com/@techelp",
            "✈️  Telegram — ടെക് മലയാളം" to "https://t.me/techmalayalamz",
            "🌐  Website — techhelperz" to "https://website.techhelperz.workers.dev"
        )
        val labels = (listOf(
            getString(R.string.version) + " • " + getString(R.string.tagline),
            "Follow Techhelperz:"
        ) + socials.map { it.first }).toTypedArray()
        AlertDialog.Builder(this)
            .setTitle("About Stitch IPTV")
            .setItems(labels) { _, which ->
                val index = which - 2
                if (index in socials.indices) {
                    runCatching {
                        startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(socials[index].second))
                        )
                    }.onFailure { toast("Could not open link") }
                }
            }
            .setPositiveButton("Disclaimer") { _, _ ->
                AlertDialog.Builder(this)
                    .setTitle("Stitch IPTV")
                    .setMessage(getString(R.string.about_text))
                    .setPositiveButton("Close", null)
                    .show()
            }
            .setNegativeButton("Close", null)
            .show()
    }

    companion object {
        private const val ALL = "All"
    }
}
