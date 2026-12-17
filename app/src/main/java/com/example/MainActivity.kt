package com.example

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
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
import androidx.compose.material.icons.filled.Cloud
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Print
import androidx.compose.material.icons.filled.Router
import androidx.compose.material.icons.filled.Scanner
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Print
import androidx.compose.material.icons.outlined.Router
import androidx.compose.material.icons.outlined.Scanner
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.omniprint.discovery.UsbPrinterDiscoverer
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.nfc.NfcPrinterPairingManager
import com.example.omniprint.ui.CloudPrintScreen
import com.example.omniprint.ui.JobsScreen
import com.example.omniprint.ui.OmniPrintViewModel
import com.example.omniprint.ui.PrintStudioScreen
import com.example.omniprint.ui.PrintersScreen
import com.example.omniprint.ui.ScannerScreen
import com.example.ui.theme.OmniPrintTheme

private enum class OmniPrintDestination(
    val route: String,
    val labelRes: Int,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector
) {
    PRINTERS("printers", R.string.nav_printers, Icons.Filled.Router, Icons.Outlined.Router),
    STUDIO("studio", R.string.nav_studio, Icons.Filled.Print, Icons.Outlined.Print),
    SCAN("scan", R.string.nav_scan, Icons.Filled.Scanner, Icons.Outlined.Scanner),
    CLOUD("cloud", R.string.nav_cloud, Icons.Filled.Cloud, Icons.Outlined.Cloud),
    JOBS("jobs", R.string.nav_jobs, Icons.Filled.History, Icons.Outlined.History)
}

class MainActivity : ComponentActivity() {
    private val viewModel: OmniPrintViewModel by viewModels()

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                UsbPrinterDiscoverer.ACTION_USB_PERMISSION,
                UsbManager.ACTION_USB_DEVICE_ATTACHED,
                UsbManager.ACTION_USB_DEVICE_DETACHED -> viewModel.scanUsbOnly()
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

    override fun onResume() {
        super.onResume()
        NfcPrinterPairingManager.enableForegroundDispatch(this)
    }

    override fun onPause() {
        super.onPause()
        NfcPrinterPairingManager.disableForegroundDispatch(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    override fun onDestroy() {
        super.onDestroy()
        runCatching { unregisterReceiver(usbReceiver) }
    }

    private fun handleIncomingIntent(intent: Intent?): Boolean {
        if (viewModel.handleNfcIntent(intent)) {
            return false
        }
        if (intent?.action == Intent.ACTION_SEND) {
            val streamUri: Uri? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(Intent.EXTRA_STREAM)
            }
            if (streamUri != null) {
                val type = intent.type.orEmpty().lowercase()
                when {
                    type.startsWith("image/") -> viewModel.selectImageUri(streamUri)
                    type == "application/pdf" -> viewModel.selectPdfUri(streamUri)
                    type.contains("word") || type.contains("sheet") || type.contains("presentation") ||
                        type.startsWith("text/") -> viewModel.selectOfficeUri(streamUri)
                    else -> viewModel.selectPdfUri(streamUri)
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
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: OmniPrintDestination.PRINTERS.route

    val printers by viewModel.printers.collectAsStateWithLifecycle()
    val isScanning by viewModel.isScanning.collectAsStateWithLifecycle()
    val jobs by viewModel.jobs.collectAsStateWithLifecycle()
    val studioState by viewModel.studioState.collectAsStateWithLifecycle()
    val manualDialog by viewModel.manualDialog.collectAsStateWithLifecycle()
    val inspectedId by viewModel.inspectedPrinterId.collectAsStateWithLifecycle()
    val diagnosticsState by viewModel.diagnosticsState.collectAsStateWithLifecycle()
    val sharingState by viewModel.sharingState.collectAsStateWithLifecycle()
    val wifiDirectPeers by viewModel.wifiDirectPeers.collectAsStateWithLifecycle()
    val wifiDirectDiscovering by viewModel.wifiDirectDiscovering.collectAsStateWithLifecycle()
    val wifiDirectStatus by viewModel.wifiDirectStatus.collectAsStateWithLifecycle()
    val bluetoothCandidates by viewModel.bluetoothCandidates.collectAsStateWithLifecycle()
    val bluetoothScanning by viewModel.bluetoothScanning.collectAsStateWithLifecycle()
    val bluetoothStatus by viewModel.bluetoothStatus.collectAsStateWithLifecycle()
    val nfcStatusMessage by viewModel.nfcStatusMessage.collectAsStateWithLifecycle()
    val scannerState by viewModel.scannerState.collectAsStateWithLifecycle()
    val cloudEndpoints by viewModel.cloudEndpoints.collectAsStateWithLifecycle()
    val cloudState by viewModel.cloudState.collectAsStateWithLifecycle()

    val inspectedPrinter = printers.firstOrNull { it.id == inspectedId }
    val selectedPrinter = printers.firstOrNull { it.id == studioState.selectedPrinterId }
    val activeJobsCount = jobs.count { !it.status.isTerminal }

    // Zero-permission SAF & Photo Pickers (Google Play Policy Compliant)
    val pdfPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.selectPdfUri(uri)
    }
    val officePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) viewModel.selectOfficeUri(uri)
    }
    val imagePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.selectImageUri(uri)
    }
    val idFrontPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.selectIdCardFrontUri(uri)
    }
    val idBackPickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.selectIdCardBackUri(uri)
    }
    val watermarkImagePickerLauncher = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) viewModel.selectWatermarkImageUri(uri)
    }

    val savePdfScanLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { uri ->
        if (uri != null) viewModel.saveScanToUri(uri)
    }
    val saveJpegScanLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("image/jpeg")) { uri ->
        if (uri != null) viewModel.saveScanToUri(uri)
    }

    // Runtime Permission Launchers (Least-Privilege)
    val wifiDirectPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) viewModel.startWifiDirectScan()
    }
    val bluetoothPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
        if (results.values.any { it }) {
            viewModel.startBluetoothScan()
        }
    }
    var pendingSharePrinter by remember { mutableStateOf<DiscoveredPrinter?>(null) }
    val notificationPermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
        pendingSharePrinter?.let { viewModel.togglePrinterSharing(it, true) }
        pendingSharePrinter = null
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
                                label = {
                                    Text(
                                        text = stringResource(dest.labelRes),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                }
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
                                diagnosticsState = diagnosticsState,
                                sharingState = sharingState,
                                wifiDirectSupported = viewModel.isWifiDirectSupported(),
                                wifiDirectPeers = wifiDirectPeers,
                                wifiDirectDiscovering = wifiDirectDiscovering,
                                wifiDirectStatus = wifiDirectStatus,
                                bluetoothAvailable = viewModel.isBluetoothAvailable(),
                                bluetoothEnabled = viewModel.isBluetoothEnabled(),
                                bluetoothCandidates = bluetoothCandidates,
                                bluetoothScanning = bluetoothScanning,
                                bluetoothStatus = bluetoothStatus,
                                nfcStatus = viewModel.nfcHardwareStatus(),
                                nfcStatusMessage = nfcStatusMessage,
                                hasUsbPermission = viewModel::hasUsbPermission,
                                onRefreshScan = viewModel::refreshScan,
                                onRefreshAllStatuses = viewModel::refreshAllStatuses,
                                onOpenManualDialog = viewModel::openManualDialog,
                                onDismissManualDialog = viewModel::dismissManualDialog,
                                onUpdateManualHost = viewModel::updateManualHost,
                                onUpdateManualPort = viewModel::updateManualPort,
                                onUpdateManualResourcePath = viewModel::updateManualResourcePath,
                                onUpdateManualLpdQueue = viewModel::updateManualLpdQueue,
                                onUpdateManualProtocol = viewModel::updateManualPreferredProtocol,
                                onProbeManualPrinter = viewModel::probeAndAddManualPrinter,
                                onInspectPrinter = viewModel::inspectPrinter,
                                onVerifyPrinter = viewModel::verifyPrinter,
                                onRenamePrinter = viewModel::renamePrinter,
                                onSetPreferred = viewModel::setPreferredPrinter,
                                onRemovePrinter = viewModel::removePrinter,
                                onRequestUsbPermission = viewModel::requestUsbPermission,
                                onOpenPrintTestSheet = { printer ->
                                    viewModel.selectPrinterForStudio(printer)
                                    viewModel.generateCalibrationSheet(printer)
                                    navigateTo(OmniPrintDestination.STUDIO.route)
                                },
                                onRunDiagnostics = viewModel::runDiagnostics,
                                onDismissDiagnostics = viewModel::dismissDiagnostics,
                                onTrustCertificate = viewModel::trustPrinterCertificate,
                                onToggleSharing = { printer, enable ->
                                    if (enable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                                    ) {
                                        pendingSharePrinter = printer
                                        notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                                    } else {
                                        viewModel.togglePrinterSharing(printer, enable)
                                    }
                                },
                                onRegenerateSharingPin = viewModel::regenerateSharingPin,
                                onSetSharingRequirePin = viewModel::setSharingRequirePin,
                                onScanWifiDirect = {
                                    if (viewModel.hasWifiDirectPermission()) {
                                        viewModel.startWifiDirectScan()
                                    } else {
                                        wifiDirectPermissionLauncher.launch(viewModel.wifiDirectPermissionName())
                                    }
                                },
                                onConnectWifiDirectPeer = viewModel::connectWifiDirectPeer,
                                onScanBluetooth = {
                                    if (viewModel.hasBluetoothScanPermission()) {
                                        viewModel.startBluetoothScan()
                                    } else {
                                        bluetoothPermissionLauncher.launch(viewModel.bluetoothRequiredPermissions())
                                    }
                                },
                                onAddBluetoothPrinter = viewModel::addBluetoothPrinter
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
                                onPickOffice = {
                                    officePickerLauncher.launch(
                                        arrayOf(
                                            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
                                            "text/plain",
                                            "text/csv",
                                            "application/msword",
                                            "application/vnd.ms-excel",
                                            "application/vnd.ms-powerpoint"
                                        )
                                    )
                                },
                                onPickImage = {
                                    imagePickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onPickIdFront = {
                                    idFrontPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onPickIdBack = {
                                    idBackPickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onPickWatermarkImage = {
                                    watermarkImagePickerLauncher.launch(
                                        PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                                    )
                                },
                                onGenerateTestSheet = { viewModel.generateCalibrationSheet(selectedPrinter) },
                                onNavigateToPrinters = { navigateTo(OmniPrintDestination.PRINTERS.route) },
                                onPrevPage = { viewModel.setPreviewPage(studioState.previewPageIndex - 1) },
                                onNextPage = { viewModel.setPreviewPage(studioState.previewPageIndex + 1) },
                                onToggleThumbnailPage = viewModel::toggleThumbnailPageSelection,
                                onLayoutModeChange = viewModel::updateLayoutMode,
                                onPaperSizeChange = viewModel::updatePaperSize,
                                onCustomPaperSizeChange = viewModel::updateCustomPaperSize,
                                onPaperTrayChange = viewModel::updatePaperTray,
                                onPaperTypeChange = viewModel::updatePaperType,
                                onOrientationChange = viewModel::updateOrientation,
                                onColorModeChange = viewModel::updateColorMode,
                                onDuplexChange = viewModel::updateDuplexMode,
                                onResolutionChange = viewModel::updateResolution,
                                onQualityChange = viewModel::updateQuality,
                                onScalingModeChange = viewModel::updateScalingMode,
                                onCustomScalePercentChange = viewModel::updateCustomScalePercent,
                                onBorderlessChange = viewModel::updateBorderless,
                                onPhotoConfigChange = viewModel::updatePhotoConfig,
                                onIdCardConfigChange = viewModel::updateIdCardConfig,
                                onBookletConfigChange = viewModel::updateBookletConfig,
                                onWatermarkConfigChange = viewModel::updateWatermarkConfig,
                                onCopiesChange = viewModel::updateCopies,
                                onPageRangeChange = viewModel::updatePageRange,
                                onSubmitPrint = viewModel::submitPrintJob,
                                onDismissBanner = viewModel::dismissBanner
                            )
                        }

                        composable(OmniPrintDestination.SCAN.route) {
                            ScannerScreen(
                                printers = printers,
                                scannerState = scannerState,
                                onSelectPrinter = viewModel::selectScannerPrinter,
                                onDetectScanner = { viewModel.detectScanner() },
                                onSelectDpi = viewModel::updateScanDpi,
                                onSelectColor = viewModel::updateScanColor,
                                onSelectSource = viewModel::updateScanSource,
                                onSelectFormat = viewModel::updateScanFormat,
                                onStartScan = viewModel::runScan,
                                onSaveScan = { suggestedName, mimeType ->
                                    if (mimeType.contains("pdf", ignoreCase = true)) {
                                        savePdfScanLauncher.launch(suggestedName)
                                    } else {
                                        saveJpegScanLauncher.launch(suggestedName)
                                    }
                                },
                                onSendToPrintStudio = {
                                    viewModel.sendScannedDocumentToStudio()
                                    navigateTo(OmniPrintDestination.STUDIO.route)
                                }
                            )
                        }

                        composable(OmniPrintDestination.CLOUD.route) {
                            CloudPrintScreen(
                                endpoints = cloudEndpoints,
                                cloudPrinters = printers.filter { it.isCloudPrinter },
                                cloudState = cloudState,
                                onAddEndpoint = viewModel::addCloudEndpoint,
                                onSyncEndpoint = viewModel::syncCloudEndpoint,
                                onDeleteEndpoint = viewModel::deleteCloudEndpoint,
                                onRegisterManualPrinter = viewModel::registerManualCloudPrinter,
                                onSelectCloudPrinterInStudio = { printer ->
                                    viewModel.selectPrinterForStudio(printer)
                                    navigateTo(OmniPrintDestination.STUDIO.route)
                                }
                            )
                        }

                        composable(OmniPrintDestination.JOBS.route) {
                            JobsScreen(
                                jobs = jobs,
                                onCancelJob = viewModel::cancelJob,
                                onPauseJob = viewModel::pauseJob,
                                onResumeJob = viewModel::resumeJob,
                                onRetryJob = viewModel::retryJob,
                                onBumpPriority = { jobId -> viewModel.bumpJobPriority(jobId, 1) },
                                onRefreshRemoteState = viewModel::refreshRemoteJobState,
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
