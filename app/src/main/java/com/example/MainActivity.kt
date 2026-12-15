package com.example

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.UsbManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.omniprint.discovery.UsbPrinterDiscoverer
import com.example.omniprint.ui.JobsScreen
import com.example.omniprint.ui.OmniPrintViewModel
import com.example.omniprint.ui.PrintStudioScreen
import com.example.omniprint.ui.PrintersScreen
import com.example.ui.theme.OmniPrintTheme

private enum class OmniPrintDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    PRINTERS("printers", R.string.nav_printers, Icons.Filled.Router, Icons.Outlined.Router),
    STUDIO("studio", R.string.nav_studio, Icons.Filled.Print, Icons.Outlined.Print),
    JOBS("jobs", R.string.nav_jobs, Icons.Filled.History, Icons.Outlined.History)
}

class MainActivity : ComponentActivity() {
    private val viewModel: OmniPrintViewModel by viewModels()

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbPrinterDiscoverer.ACTION_USB_PERMISSION,
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> {
                    viewModel.scanUsbOnly()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        val filter = IntentFilter().apply {
            addAction(UsbPrinterDiscoverer.ACTION_USB_PERMISSION)
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        ContextCompat.registerReceiver(
            this,
            usbReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        val sharedIntentHandled = handleIncomingIntent(intent)

        setContent {
            OmniPrintTheme {
                OmniPrintAppShell(
                    viewModel = viewModel,
                    startOnStudio = sharedIntentHandled
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        try {
            unregisterReceiver(usbReceiver)
        } catch (_: Exception) {
        }
    }

    private fun handleIncomingIntent(intent: Intent?): Boolean {
        if (intent?.action == Intent.ACTION_SEND) {
            val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (streamUri != null) {
                val type = intent.type.orEmpty()
                if (type.startsWith("image/")) {
                    viewModel.selectImageUri(streamUri)
                } else {
                    viewModel.selectPdfUri(streamUri)
                }
                return true
            }
        }
        return false
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OmniPrintAppShell(
    viewModel: OmniPrintViewModel,
    startOnStudio: Boolean
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: OmniPrintDestination.PRINTERS.route

    val printers by viewModel.printers.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val studioState by viewModel.studioState.collectAsStateWithLifecycle()
    val manualDialog by viewModel.manualDialog.collectAsStateWithLifecycle()
    val inspectedId by viewModel.inspectedPrinterId.collectAsStateWithLifecycle()

    val inspectedPrinter = printers.firstOrNull { it.id == inspectedId }
    val selectedPrinter = printers.firstOrNull { it.id == studioState.selectedPrinterId }
    val activeJobsCount = jobs.count { !it.status.isTerminal }

    // Zero-permission SAF PDF Picker & Android Photo Picker (Google Play Policy Compliant)
    val pdfPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.selectPdfUri(uri)
    }

    val imagePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) viewModel.selectImageUri(uri)
    }

    fun navigateTo(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    LaunchedEffect(startOnStudio) {
        if (startOnStudio) {
            navigateTo(OmniPrintDestination.STUDIO.route)
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Text(
                            text = stringResource(R.string.app_name),
                            style = MaterialTheme.typography.titleLarge
                        )
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            bottomBar = {
                if (!useNavigationRail) {
                    NavigationBar {
                        OmniPrintDestination.entries.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(dest.route) },
                                modifier = Modifier.testTag("nav_${dest.route}"),
                                icon = {
                                    DestinationIcon(
                                        dest = dest,
                                        selected = selected,
                                        activeJobsCount = activeJobsCount
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) }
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
                if (useNavigationRail) {
                    NavigationRail {
                        OmniPrintDestination.entries.forEach { dest ->
                            val selected = currentRoute == dest.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(dest.route) },
                                modifier = Modifier.testTag("rail_${dest.route}"),
                                icon = {
                                    DestinationIcon(
                                        dest = dest,
                                        selected = selected,
                                        activeJobsCount = activeJobsCount
                                    )
                                },
                                label = { Text(stringResource(dest.labelRes)) }
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f)) {
                    NavHost(
                        navController = navController,
                        startDestination = OmniPrintDestination.PRINTERS.route
                    ) {
                        composable(OmniPrintDestination.PRINTERS.route) {
                            PrintersScreen(
                                printers = printers,
                                isScanning = isScanning,
                                manualDialog = manualDialog,
                                inspectedPrinter = inspectedPrinter,
                                hasUsbPermission = viewModel::hasUsbPermission,
                                onRefreshScan = viewModel::refreshScan,
                                onOpenManualDialog = viewModel::openManualDialog,
                                onDismissManualDialog = viewModel::dismissManualDialog,
                                onUpdateManualHost = viewModel::updateManualHost,
                                onUpdateManualPort = viewModel::updateManualPort,
                                onUpdateManualResourcePath = viewModel::updateManualResourcePath,
                                onUpdateManualLpdQueue = viewModel::updateManualLpdQueue,
                                onProbeManualPrinter = viewModel::probeAndAddManualPrinter,
                                onInspectPrinter = viewModel::inspectPrinter,
                                onVerifyPrinter = viewModel::verifyPrinter,
                                onSetPreferred = viewModel::setPreferredPrinter,
                                onRemovePrinter = viewModel::removePrinter,
                                onRequestUsbPermission = viewModel::requestUsbPermission,
                                onOpenPrintTestSheet = { printer ->
                                    viewModel.selectPrinterForStudio(printer)
                                    viewModel.generateCalibrationSheet(printer)
                                    navigateTo(OmniPrintDestination.STUDIO.route)
                                }
                            )
                        }

                        composable(OmniPrintDestination.STUDIO.route) {
                            PrintStudioScreen(
                                printers = printers,
                                selectedPrinter = selectedPrinter,
                                studioState = studioState,
                                executionPlan = viewModel.computeExecutionPlan(),
                                onSelectPrinter = viewModel::selectPrinterForStudio,
                                onPickPdf = { pdfPickerLauncher.launch(arrayOf("application/pdf")) },
                                onPickImage = {
                                    imagePickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onGenerateTestSheet = { viewModel.generateCalibrationSheet(selectedPrinter) },
                                onNavigateToPrinters = { navigateTo(OmniPrintDestination.PRINTERS.route) },
                                onPrevPage = { viewModel.setPreviewPage(studioState.previewPageIndex - 1) },
                                onNextPage = { viewModel.setPreviewPage(studioState.previewPageIndex + 1) },
                                onPaperSizeChange = viewModel::updatePaperSize,
                                onOrientationChange = viewModel::updateOrientation,
                                onColorModeChange = viewModel::updateColorMode,
                                onDuplexChange = viewModel::updateDuplexMode,
                                onResolutionChange = viewModel::updateResolution,
                                onQualityChange = viewModel::updateQuality,
                                onCopiesChange = viewModel::updateCopies,
                                onPageRangeChange = viewModel::updatePageRange,
                                onSubmitPrint = viewModel::submitPrintJob,
                                onDismissBanner = viewModel::dismissBanner
                            )
                        }

                        composable(OmniPrintDestination.JOBS.route) {
                            JobsScreen(
                                jobs = jobs,
                                onCancelJob = viewModel::cancelJob,
                                onClearCompleted = viewModel::clearFinishedJobs
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DestinationIcon(
    dest: OmniPrintDestination,
    selected: Boolean,
    activeJobsCount: Int
) {
    val icon = if (selected) dest.selectedIcon else dest.unselectedIcon
    if (dest == OmniPrintDestination.JOBS && activeJobsCount > 0) {
        BadgedBox(badge = { Badge { Text("$activeJobsCount") } }) {
            Icon(icon, contentDescription = stringResource(dest.labelRes))
        }
    } else {
        Icon(icon, contentDescription = stringResource(dest.labelRes))
    }
}
