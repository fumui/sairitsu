package my.fumui.sairitsu.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import my.fumui.sairitsu.audio.PreviewPlayer
import my.fumui.sairitsu.data.ItemApi
import my.fumui.sairitsu.data.LevelKey
import my.fumui.sairitsu.data.ServerAddress
import my.fumui.sairitsu.data.model.LevelItem
import my.fumui.sairitsu.gameplay.GameplayActivity
import my.fumui.sairitsu.gameplay.GameplayIntent
import my.fumui.sairitsu.gameplay.GameplayMode
import my.fumui.sairitsu.gameplay.ItemKind
import my.fumui.sairitsu.library.DownloadState
import my.fumui.sairitsu.library.LevelStats
import my.fumui.sairitsu.library.Membership
import my.fumui.sairitsu.library.collectionNameError
import my.fumui.sairitsu.library.membership
import my.fumui.sairitsu.library.randomCoverKey
import my.fumui.sairitsu.library.sortedByName
import my.fumui.sairitsu.play.InAppPlayLauncher
import my.fumui.sairitsu.play.Launchers
import my.fumui.sairitsu.text.Localizer
import my.fumui.sairitsu.ui.BrowseDownloads
import my.fumui.sairitsu.ui.CollectionRow
import my.fumui.sairitsu.ui.CollectionScreen
import my.fumui.sairitsu.ui.CollectionsScreen
import my.fumui.sairitsu.ui.CollectionsViewModel
import my.fumui.sairitsu.ui.HubSection
import my.fumui.sairitsu.ui.LibraryScreen
import my.fumui.sairitsu.ui.LibraryViewModel
import my.fumui.sairitsu.ui.Loadable
import my.fumui.sairitsu.ui.MenuScreen
import my.fumui.sairitsu.ui.PickerScope
import my.fumui.sairitsu.ui.PickerScreen
import my.fumui.sairitsu.ui.PickerViewModel
import my.fumui.sairitsu.ui.PlaylistDownloads
import my.fumui.sairitsu.ui.PlaylistScreen
import my.fumui.sairitsu.ui.PlaylistViewModel
import my.fumui.sairitsu.ui.PlaylistsScreen
import my.fumui.sairitsu.ui.PlaylistsViewModel
import my.fumui.sairitsu.ui.PostsScreen
import my.fumui.sairitsu.ui.PostsViewModel
import my.fumui.sairitsu.ui.previewLevels
import my.fumui.sairitsu.ui.ServerConfigScreen
import my.fumui.sairitsu.ui.ServerConfigViewModel
import my.fumui.sairitsu.ui.ServerHubScreen
import my.fumui.sairitsu.ui.ServerHubViewModel
import my.fumui.sairitsu.ui.ServerItemsScreen
import my.fumui.sairitsu.ui.ServerItemsViewModel
import my.fumui.sairitsu.ui.itemKind
import my.fumui.sairitsu.ui.ServersScreen
import my.fumui.sairitsu.ui.ServersViewModel
import my.fumui.sairitsu.ui.SettingsScreen
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import java.io.IOException
import my.fumui.sairitsu.gameplay.SettingsStore
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
object MenuRoute

@Serializable
object ServersRoute

@Serializable
data class BrowseRoute(val address: String)

@Serializable
data class ServerHubRoute(val address: String)

@Serializable
data class ServerConfigRoute(val address: String)

@Serializable
data class ServerItemsRoute(val address: String, val kind: String)

@Serializable
data class ServerPostsRoute(val address: String)

@Serializable
data class ServerPlaylistsRoute(val address: String)

@Serializable
data class ServerPlaylistRoute(val address: String, val name: String)

/** savedStateHandle key (on the hub's entry) for a message the hub shows in a snackbar. */
const val HUB_MESSAGE = "hubMessage"

@Serializable
object LibraryRoute

@Serializable
object SettingsRoute

@Serializable
object CollectionsRoute

@Serializable
data class CollectionRoute(val id: String)

/** The launchers the details panes use: in-app Watch, Play and Level options. */
fun appLaunchers() = Launchers(
    watch = InAppPlayLauncher(GameplayMode.Watch),
    play = InAppPlayLauncher(GameplayMode.Play),
    levelOptions = InAppPlayLauncher(GameplayMode.Watch, optionsScreen = true),
)

/** The fade between screens. The NavHost default, 700 ms, makes every tap feel slow. */
private const val FADE_IN_MS = 150
private const val FADE_OUT_MS = 100

/** The app's screens, starting at the Main Menu. [onExit] leaves the app (Exit, or back on the menu). */
@Composable
fun AppNav(services: AppServices, onExit: () -> Unit) {
    val nav = rememberNavController()
    val context = LocalContext.current
    val player = remember { PreviewPlayer(context) }
    DisposableEffect(player) { onDispose { player.release() } }
    val localizer = remember { Localizer(Localizer.serverLanguage(Locale.getDefault())) }
    val launchers = remember { appLaunchers() }

    NavHost(
        nav,
        startDestination = MenuRoute,
        // Back uses the same two.
        enterTransition = { fadeIn(tween(FADE_IN_MS)) },
        exitTransition = { fadeOut(tween(FADE_OUT_MS)) },
    ) {
        composable<MenuRoute> {
            BackHandler(onBack = onExit)
            val entries by services.library.index.entries.collectAsState()
            // A new pick each time the menu opens, kept while it stays open (downloads don't swap it).
            val cover = remember(entries.any { it.coverKey != null }) { randomCoverKey(entries)?.let(services.cache::uriOf) }
            MenuScreen(
                onPlay = { nav.navigate(LibraryRoute) },
                onCollections = { nav.navigate(CollectionsRoute) },
                onServers = { nav.navigate(ServersRoute) },
                onSettings = { nav.navigate(SettingsRoute) },
                onExit = onExit,
                cover = cover,
                levelCount = entries.size,
            )
        }
        composable<ServersRoute> { entry ->
            val vm: ServersViewModel = viewModel(
                factory = viewModelFactory { initializer { ServersViewModel(services.servers, services::levelSource, services.catalog, services.serverConfigs) } },
            )
            ServersScreen(vm, onOpen = { nav.navigate(ServerHubRoute(it.url)) }, onBack = { nav.popFrom(entry) })
        }
        composable<ServerHubRoute> { entry ->
            val address = entry.toRoute<ServerHubRoute>().address
            val server = remember(address) { ServerAddress.parse(address) }
            if (server == null) {
                Placeholder(PickerViewModel.INVALID_ADDRESS)
                return@composable
            }
            val vm: ServerHubViewModel = viewModel(
                factory = viewModelFactory { initializer { ServerHubViewModel(services.levelSource(server)) } },
            )
            LaunchedEffect(server) { services.catalog.loadSummaries(listOf(server.linkAddress)) }
            val info by vm.info.collectAsState()
            val servers by services.servers.servers.collectAsState(emptyList())
            val summaries by services.catalog.summaries.collectAsState()
            val message by entry.savedStateHandle.getStateFlow<String?>(HUB_MESSAGE, null).collectAsState()
            // A saved configuration invalidated the cached server info, so fetch it again.
            LaunchedEffect(message) { if (message != null) vm.retry() }
            ServerHubScreen(
                server = server,
                savedTitle = servers.firstOrNull { it.address == server.linkAddress }?.title,
                info = info,
                catalog = summaries[server.linkAddress],
                localizer = localizer,
                message = message,
                onMessageShown = { entry.savedStateHandle[HUB_MESSAGE] = null },
                onSection = { section ->
                    val kind = section.itemKind
                    nav.navigate(
                        when {
                            section == HubSection.Levels -> BrowseRoute(server.baseUrl.toString())
                            section == HubSection.Posts -> ServerPostsRoute(address)
                            section == HubSection.Playlists -> ServerPlaylistsRoute(address)
                            kind != null -> ServerItemsRoute(address, kind.wireType)
                            else -> ServerConfigRoute(address)
                        },
                    )
                },
                onRetry = vm::retry,
                onBack = { nav.popFrom(entry) },
            )
        }
        composable<ServerPostsRoute> { entry ->
            val address = entry.toRoute<ServerPostsRoute>().address
            val server = remember(address) { ServerAddress.parse(address) }
            if (server == null) {
                Placeholder(PickerViewModel.INVALID_ADDRESS)
                return@composable
            }
            val vm: PostsViewModel = viewModel(
                factory = viewModelFactory { initializer { PostsViewModel(ItemApi(server, services.client)) } },
            )
            PostsScreen(vm, server, localizer, onBack = { nav.popFrom(entry) })
        }
        composable<ServerPlaylistsRoute> { entry ->
            val address = entry.toRoute<ServerPlaylistsRoute>().address
            val server = remember(address) { ServerAddress.parse(address) }
            if (server == null) {
                Placeholder(PickerViewModel.INVALID_ADDRESS)
                return@composable
            }
            val vm: PlaylistsViewModel = viewModel(
                factory = viewModelFactory { initializer { PlaylistsViewModel(ItemApi(server, services.client)) } },
            )
            PlaylistsScreen(
                vm, server, localizer, playlistDownloads(services, server),
                onOpen = { name -> nav.navigate(ServerPlaylistRoute(address, name)) },
                onBack = { nav.popFrom(entry) },
            )
        }
        composable<ServerPlaylistRoute> { entry ->
            val route = entry.toRoute<ServerPlaylistRoute>()
            val server = remember(route.address) { ServerAddress.parse(route.address) }
            if (server == null) {
                Placeholder(PickerViewModel.INVALID_ADDRESS)
                return@composable
            }
            val vm: PlaylistViewModel = viewModel(
                factory = viewModelFactory { initializer { PlaylistViewModel(ItemApi(server, services.client), route.name) } },
            )
            PlaylistScreen(vm, server, localizer, playlistDownloads(services, server), onBack = { nav.popFrom(entry) })
        }
        composable<ServerItemsRoute> { entry ->
            val route = entry.toRoute<ServerItemsRoute>()
            val address = route.address
            val server = remember(address) { ServerAddress.parse(address) }
            val kind = remember(route.kind) { ItemKind.ofWire(route.kind) }
            if (server == null || kind == null) {
                Placeholder(PickerViewModel.INVALID_ADDRESS)
                return@composable
            }
            val vm: ServerItemsViewModel = viewModel(
                factory = viewModelFactory {
                    initializer { ServerItemsViewModel(server, kind, ItemApi(server, services.client), services.itemLibrary) }
                },
            )
            val entries by services.library.index.entries.collectAsState()
            var stats by remember { mutableStateOf<Map<LevelKey, LevelStats>>(emptyMap()) }
            LaunchedEffect(Unit) { stats = services.results.stats() }
            val levels = remember(entries, stats) { previewLevels(server.linkAddress, entries, stats) }
            ServerItemsScreen(
                vm, server, localizer,
                levels = levels,
                onWatch = { level, preview ->
                    val intent = Intent(context, GameplayActivity::class.java)
                    GameplayIntent.extras(
                        server, level.entry.name, GameplayMode.Watch, level.entry.engineName,
                        optionsScreen = false, preview = preview,
                    ).forEach { (key, value) -> intent.putExtra(key, value) }
                    context.startActivity(intent)
                },
                onBrowse = { nav.navigate(BrowseRoute(server.baseUrl.toString())) },
                onBack = { nav.popFrom(entry) },
            )
        }
        composable<ServerConfigRoute> { entry ->
            val address = entry.toRoute<ServerConfigRoute>().address
            val server = remember(address) { ServerAddress.parse(address) }
            if (server == null) {
                Placeholder(PickerViewModel.INVALID_ADDRESS)
                return@composable
            }
            val link = server.linkAddress
            val vm: ServerConfigViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        ServerConfigViewModel(services.levelSource(server)) { services.serverConfigs.values.value[link].orEmpty() }
                    }
                },
            )
            val form by vm.form.collectAsState()
            val snackbar = remember { SnackbarHostState() }
            val uiScope = rememberCoroutineScope()
            var saving by remember { mutableStateOf(false) }
            ServerConfigScreen(
                form = form,
                localizer = localizer,
                onChange = vm::set,
                onReset = vm::reset,
                onSave = save@{
                    val ready = (form as? Loadable.Ready)?.value ?: return@save
                    if (saving) return@save
                    saving = true
                    services.scope.launch {
                        try {
                            services.serverConfigs.save(link, ready.params())
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            saving = false
                            uiScope.launch { snackbar.showSnackbar("Couldn't save the configuration") }
                            return@launch
                        }
                        services.responses.invalidate(link)
                        val hasList = services.catalog.summaries.value[link] != null
                        if (hasList) services.catalog.refresh(server)
                        withContext(Dispatchers.Main) {
                            // Back during the save already left this screen; don't pop whatever is on top now.
                            if (nav.currentBackStackEntry?.id != entry.id) return@withContext
                            nav.previousBackStackEntry?.savedStateHandle?.set(
                                HUB_MESSAGE,
                                if (hasList) "Configuration saved. Refreshing the level list…" else "Configuration saved.",
                            )
                            nav.popBackStack()
                        }
                    }
                },
                onRetry = vm::retry,
                onBack = { nav.popFrom(entry) },
                snackbar = snackbar,
            )
        }
        composable<BrowseRoute> { entry ->
            val address = entry.toRoute<BrowseRoute>().address
            val server = remember(address) { ServerAddress.parse(address) }
            if (server == null) {
                Placeholder(PickerViewModel.INVALID_ADDRESS)
                return@composable
            }
            val vm: PickerViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        PickerViewModel(services::levelSource, server, catalog = services.catalogHandle(server), onServerInfo = { info ->
                            services.scope.launch { services.servers.setTitle(server.linkAddress, localizer.text(info.title)) }
                        })
                    }
                },
            )
            val entries by services.library.index.entries.collectAsState()
            val states by services.downloader.states.collectAsState()
            val downloaded = remember(entries) {
                entries.filter { it.server == server.linkAddress }.mapTo(HashSet()) { it.name }
            }
            val mine = remember(states) {
                states.filterKeys { it.server == server.linkAddress }.mapKeys { it.key.level }
            }
            val collections by services.collections.collections.collectAsState()
            val pending by services.collections.pending.collectAsState()
            val sorted = remember(collections) { collections.sortedByName() }
            val askNotifications = rememberAskNotifications(services.settings)
            val download = { level: LevelItem ->
                val title = (vm.state.value.serverInfo as? Loadable.Ready)?.value?.title?.let(localizer::text)
                    ?: server.linkAddress
                askNotifications()
                services.downloader.download(server, title, level)
                Unit
            }
            fun keyOf(level: LevelItem) = LevelKey(server.linkAddress, level.name)
            PickerScreen(
                vm, localizer, player, launchers,
                onBack = { nav.popFrom(entry) },
                downloads = BrowseDownloads(
                    downloaded = downloaded,
                    states = mine,
                    onDownload = download,
                    onDownloadAll = { levels ->
                        val title = (vm.state.value.serverInfo as? Loadable.Ready)?.value?.title?.let(localizer::text)
                            ?: server.linkAddress
                        askNotifications()
                        services.downloader.downloadAll(server, title, levels)
                    },
                    onCancel = { name -> services.downloader.cancel(LevelKey(server.linkAddress, name)) },
                    collectionRows = { level ->
                        val key = keyOf(level)
                        val waiting = pending[key].orEmpty()
                        sorted.map { c ->
                            if (level.name in downloaded) {
                                CollectionRow(c.id, c.name, membership(c, setOf(key)))
                            } else {
                                CollectionRow(c.id, c.name, if (c.id in waiting) Membership.All else Membership.None, pending = c.id in waiting)
                            }
                        }
                    },
                    nameError = { collectionNameError(it, collections) },
                    onMembership = { level, id, add ->
                        val key = keyOf(level)
                        val store = services.collections
                        when {
                            level.name in downloaded -> if (add) store.add(setOf(id), setOf(key)) else store.remove(setOf(id), setOf(key))
                            add -> {
                                // download() first: it marks the level queued, so the watcher keeps the pending entry.
                                download(level)
                                store.addPending(key, id)
                            }
                            else -> store.removePending(key, id)
                        }
                    },
                    onCreateCollection = { level, name ->
                        val key = keyOf(level)
                        if (level.name in downloaded) {
                            services.collections.create(name, setOf(key))
                        } else {
                            val created = services.collections.create(name)
                            download(level)
                            services.collections.addPending(key, created.id)
                        }
                    },
                ),
            )
        }
        composable<LibraryRoute> { entry ->
            val vm: LibraryViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        LibraryViewModel(
                            services.library, services.results, services.libraryQuery, services.levelItems, services.runs,
                            collections = services.collections,
                            readDetails = services.library::readDetails,
                        )
                    }
                },
            )
            LibraryScreen(
                vm, localizer, player, launchers,
                onServers = { nav.navigate(ServersRoute) },
                onBack = { nav.popFrom(entry) },
            )
        }
        composable<CollectionsRoute> { entry ->
            val vm: CollectionsViewModel = viewModel(
                factory = viewModelFactory {
                    initializer { CollectionsViewModel(services.collections, services.library.index.entries, services.libraryQuery) }
                },
            )
            CollectionsScreen(
                vm,
                coverUri = services.cache::uriOf,
                onOpen = { nav.navigate(CollectionRoute(it)) },
                onBack = { nav.popFrom(entry) },
            )
        }
        composable<CollectionRoute> { entry ->
            val id = entry.toRoute<CollectionRoute>().id
            val vm: LibraryViewModel = viewModel(
                factory = viewModelFactory {
                    initializer {
                        LibraryViewModel(
                            services.library, services.results, queryStore = null, items = services.levelItems,
                            history = services.runs,
                            collections = services.collections, scope = PickerScope.InCollection(id),
                            readDetails = services.library::readDetails,
                        )
                    }
                },
            )
            CollectionScreen(vm, localizer, player, launchers, onBack = { nav.popFrom(entry) })
        }
        composable<SettingsRoute> { entry ->
            SettingsScreen(services.settings, services.library, services.items, services.itemPictures, services.debugLogs, onBack = { nav.popFrom(entry) })
        }
    }
}

/**
 * Pops [entry] only while it is the top of the stack. A leaving screen stays tappable during its exit animation, so a
 * quick second tap on its back arrow would otherwise pop the screen below too: from a first-level screen that pops the
 * Main Menu and leaves the NavHost blank.
 */
private fun NavController.popFrom(entry: NavBackStackEntry) {
    if (currentBackStackEntry?.id == entry.id) popBackStack()
}

/** [server]'s downloaded and downloading levels, its download failures, and the playlist save action. */
@Composable
private fun playlistDownloads(services: AppServices, server: ServerAddress): PlaylistDownloads {
    val link = server.linkAddress
    val entries by services.library.index.entries.collectAsState()
    val states by services.downloader.states.collectAsState()
    val servers by services.servers.servers.collectAsState(emptyList())
    val downloaded = remember(entries) { entries.mapTo(HashSet()) { it.key } }
    val mine = remember(states) { states.filterKeys { it.server == link } }
    val active = remember(mine) { mine.filterValues { it !is DownloadState.Failed }.keys }
    val failures = remember(mine) {
        mine.values.filterIsInstance<DownloadState.Failed>().map { f -> f.resource?.let { "$it: ${f.message}" } ?: f.message }
    }
    val serverTitle = servers.firstOrNull { it.address == link }?.title ?: link
    val askNotifications = rememberAskNotifications(services.settings)
    return PlaylistDownloads(downloaded, active, failures) { name, levels ->
        askNotifications()
        // On the app's scope, so leaving the screen doesn't stop it; the screen only waits for the outcome.
        services.scope.async { services.playlistSaver.save(server, serverTitle, name, levels) }.await()
    }
}

/**
 * Asks for the notification permission (Android 13+) the first time a download is queued, so the download notification
 * shows; never again after that, whatever the answer. Downloads run either way.
 */
@Composable
private fun rememberAskNotifications(settings: SettingsStore): () -> Unit {
    val context = LocalContext.current
    // Until the store answers, assume asked: nothing is asked twice.
    val asked by settings.notificationsAsked.collectAsState(initial = true)
    val scope = rememberCoroutineScope()
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    return {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !asked &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            scope.launch {
                try {
                    settings.setNotificationsAsked()
                } catch (e: IOException) {
                    // Not saved: the next download asks again.
                }
            }
            launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
}

@Composable
private fun Placeholder(label: String) {
    Surface(Modifier.fillMaxSize()) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { Text(label) }
    }
}
