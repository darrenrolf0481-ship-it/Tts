package com.example.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Api
import androidx.compose.material.icons.outlined.GraphicEq
import androidx.compose.material.icons.outlined.LibraryMusic
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.rounded.Api
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.LibraryMusic
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.R
import com.example.data.local.RenderedClipEntity
import com.example.ui.components.ImportModelDialog
import com.example.ui.screens.ApiServerScreen
import com.example.ui.screens.LibraryScreen
import com.example.ui.screens.SynthesizeScreen
import com.example.ui.screens.VoicesScreen
import java.io.File

const val ROUTE_SYNTHESIZE = "synthesize"
const val ROUTE_VOICES = "voices"
const val ROUTE_LIBRARY = "library"
const val ROUTE_API = "api"

private data class PiperDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

private val topDestinations = listOf(
    PiperDestination(
        route = ROUTE_SYNTHESIZE,
        labelRes = R.string.nav_synthesize,
        selectedIcon = Icons.Rounded.GraphicEq,
        unselectedIcon = Icons.Outlined.GraphicEq,
        testTag = "nav_tab_synthesize"
    ),
    PiperDestination(
        route = ROUTE_VOICES,
        labelRes = R.string.nav_voices,
        selectedIcon = Icons.Rounded.RecordVoiceOver,
        unselectedIcon = Icons.Outlined.RecordVoiceOver,
        testTag = "nav_tab_voices"
    ),
    PiperDestination(
        route = ROUTE_LIBRARY,
        labelRes = R.string.nav_library,
        selectedIcon = Icons.Rounded.LibraryMusic,
        unselectedIcon = Icons.Outlined.LibraryMusic,
        testTag = "nav_tab_library"
    ),
    PiperDestination(
        route = ROUTE_API,
        labelRes = R.string.nav_api,
        selectedIcon = Icons.Rounded.Api,
        unselectedIcon = Icons.Outlined.Api,
        testTag = "nav_tab_api"
    )
)

@Composable
fun PiperApp(
    viewModel: PiperViewModel = viewModel()
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: ROUTE_SYNTHESIZE
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current

    // Pending WAV export clip state for SAF CreateDocument
    var clipPendingExport by remember { mutableStateOf<RenderedClipEntity?>(null) }
    val exportWavLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument("audio/wav")
    ) { destUri: Uri? ->
        val clip = clipPendingExport
        clipPendingExport = null
        if (destUri != null && clip != null) {
            viewModel.exportClip(clip, destUri)
        }
    }

    // Custom Piper .onnx + .onnx.json SAF import state
    var showImportDialog by remember { mutableStateOf(false) }
    var importOnnxUri by remember { mutableStateOf<Uri?>(null) }
    var importConfigUri by remember { mutableStateOf<Uri?>(null) }

    val pickOnnxLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) importOnnxUri = uri }

    val pickConfigLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) importConfigUri = uri }

    LaunchedEffect(Unit) {
        viewModel.toastMessages.collect { message ->
            snackbarHostState.showSnackbar(message)
        }
    }

    fun navigateToTab(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    fun launchExport(clip: RenderedClipEntity) {
        clipPendingExport = clip
        val suggestedName = File(clip.filePath).name.ifBlank { "piper_output.wav" }
        exportWavLauncher.launch(suggestedName)
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            contentWindowInsets = WindowInsets.safeDrawing,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!useNavRail) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        tonalElevation = 0.dp
                    ) {
                        topDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            val badgeCount = when (dest.route) {
                                ROUTE_VOICES -> uiState.activeDownloads.size
                                ROUTE_LIBRARY -> uiState.clips.size
                                ROUTE_API -> if (uiState.apiConsole.server.isRunning) 1 else 0
                                else -> 0
                            }
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTab(dest.route) },
                                icon = {
                                    DestinationIcon(
                                        icon = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        label = stringResource(dest.labelRes),
                                        badgeCount = badgeCount
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer,
                                    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ),
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.statusBarsPadding()
                    ) {
                        topDestinations.forEach { dest ->
                            val selected = currentRoute == dest.route
                            val badgeCount = when (dest.route) {
                                ROUTE_VOICES -> uiState.activeDownloads.size
                                ROUTE_LIBRARY -> uiState.clips.size
                                ROUTE_API -> if (uiState.apiConsole.server.isRunning) 1 else 0
                                else -> 0
                            }
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTab(dest.route) },
                                icon = {
                                    DestinationIcon(
                                        icon = if (selected) dest.selectedIcon else dest.unselectedIcon,
                                        label = stringResource(dest.labelRes),
                                        badgeCount = badgeCount
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) },
                                colors = NavigationRailItemDefaults.colors(
                                    selectedIconColor = MaterialTheme.colorScheme.onPrimaryContainer,
                                    selectedTextColor = MaterialTheme.colorScheme.primary,
                                    indicatorColor = MaterialTheme.colorScheme.primaryContainer
                                ),
                                modifier = Modifier.testTag(dest.testTag)
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = ROUTE_SYNTHESIZE,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(ROUTE_SYNTHESIZE) {
                        SynthesizeScreen(
                            uiState = uiState,
                            onTextChanged = viewModel::updateInputText,
                            onSynthesize = viewModel::synthesizeCurrentText,
                            onSelectVoice = viewModel::selectActiveVoice,
                            onSelectDeviceTts = viewModel::selectDeviceTtsVoice,
                            onPreviewSelectedVoice = viewModel::previewSelectedVoice,
                            onSelectSpeaker = viewModel::selectSpeakerId,
                            onUpdateParameters = viewModel::updateSynthesisParameters,
                            onResetParameters = viewModel::resetParametersToDefault,
                            onOpenVoicesHub = { navigateToTab(ROUTE_VOICES) },
                            onPlayClip = viewModel::togglePlayClip,
                            onSeekPlayback = viewModel::seekPlayback,
                            onToggleLoop = viewModel::toggleLoop,
                            onShareClip = { clip -> shareWavClip(context, clip) },
                            onExportClip = ::launchExport,
                            onDismissError = viewModel::clearError
                        )
                    }

                    composable(ROUTE_VOICES) {
                        VoicesScreen(
                            uiState = uiState,
                            onSearchQueryChange = viewModel::updateSearchQuery,
                            onSelectLanguage = viewModel::selectLanguageFilter,
                            onSelectQuality = viewModel::selectQualityFilter,
                            onToggleInstalledOnly = viewModel::toggleInstalledOnly,
                            onSyncCatalog = { viewModel.syncCatalog(silent = false) },
                            onOpenImportDialog = {
                                importOnnxUri = null
                                importConfigUri = null
                                showImportDialog = true
                            },
                            onDownloadVoice = viewModel::downloadVoice,
                            onCancelDownload = viewModel::cancelDownload,
                            onSelectActiveVoice = { voice ->
                                viewModel.selectActiveVoice(voice)
                                navigateToTab(ROUTE_SYNTHESIZE)
                            },
                            onDeleteVoice = viewModel::deleteInstalledVoice
                        )
                    }

                    composable(ROUTE_LIBRARY) {
                        LibraryScreen(
                            uiState = uiState,
                            onPlayClip = viewModel::togglePlayClip,
                            onLoadIntoStudio = { clip ->
                                viewModel.loadClipIntoStudio(clip)
                                navigateToTab(ROUTE_SYNTHESIZE)
                            },
                            onShareClip = { clip -> shareWavClip(context, clip) },
                            onExportClip = ::launchExport,
                            onDeleteClip = viewModel::deleteClip,
                            onGoToStudio = { navigateToTab(ROUTE_SYNTHESIZE) }
                        )
                    }

                    composable(ROUTE_API) {
                        ApiServerScreen(
                            uiState = uiState,
                            onToggleServer = viewModel::toggleLocalServer,
                            onUpdateServerConfig = viewModel::updateServerConfig,
                            onClearLogs = viewModel::clearServerLogs,
                            onUpdateTargetUrl = viewModel::updateApiTargetUrl,
                            onUpdateTestText = viewModel::updateApiTestText,
                            onPingHealth = viewModel::pingApiHealth,
                            onSendPostSynthesize = viewModel::sendApiPostSynthesis,
                            onPlayClip = viewModel::togglePlayClip,
                            onSeekPlayback = viewModel::seekPlayback,
                            onToggleLoop = viewModel::toggleLoop,
                            onShareClip = { clip -> shareWavClip(context, clip) },
                            onExportClip = ::launchExport
                        )
                    }
                }
            }
        }
    }

    if (showImportDialog) {
        ImportModelDialog(
            selectedOnnxUri = importOnnxUri,
            selectedConfigUri = importConfigUri,
            onPickOnnx = { pickOnnxLauncher.launch(arrayOf("*/*")) },
            onPickConfig = { pickConfigLauncher.launch(arrayOf("application/json", "*/*")) },
            onDismiss = { showImportDialog = false },
            onConfirmImport = { name ->
                val onnx = importOnnxUri
                val cfg = importConfigUri
                if (onnx != null && cfg != null) {
                    viewModel.importCustomModel(onnx, cfg, name)
                    showImportDialog = false
                }
            }
        )
    }
}

@Composable
private fun DestinationIcon(
    icon: ImageVector,
    label: String,
    badgeCount: Int
) {
    if (badgeCount > 0) {
        BadgedBox(
            badge = {
                Badge(
                    containerColor = MaterialTheme.colorScheme.secondary,
                    contentColor = MaterialTheme.colorScheme.onSecondary
                ) {
                    Text(if (badgeCount > 99) "99+" else badgeCount.toString())
                }
            }
        ) {
            Icon(imageVector = icon, contentDescription = label)
        }
    } else {
        Icon(imageVector = icon, contentDescription = label)
    }
}

private fun shareWavClip(context: Context, clip: RenderedClipEntity) {
    val file = File(clip.filePath)
    if (!file.exists()) return
    val uri = FileProvider.getUriForFile(
        context,
        "${context.packageName}.fileprovider",
        file
    )
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "audio/wav"
        putExtra(Intent.EXTRA_STREAM, uri)
        putExtra(Intent.EXTRA_SUBJECT, "Piper TTS Audio - ${clip.voiceDisplayName}")
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(intent, "Share Piper WAV Audio"))
}
