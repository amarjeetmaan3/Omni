package com.example.omniprint.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import com.example.omniprint.model.CapabilityVerificationMethod
import com.example.omniprint.model.CapabilityVerificationState
import com.example.omniprint.model.DiscoveredPrinter
import com.example.omniprint.model.DiscoverySource
import com.example.omniprint.model.PaperSizeSpec
import com.example.omniprint.model.PrintJobOrigin
import com.example.omniprint.model.PrintJobRecord
import com.example.omniprint.model.PrintJobStatus
import com.example.omniprint.model.PrintQuality
import com.example.omniprint.model.PrintResolutionSpec
import com.example.omniprint.model.PrinterCapabilities
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(tableName = "saved_printers")
data class SavedPrinterEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val manufacturer: String,
    val model: String,
    val host: String,
    val protocolPortsSerialized: String, // e.g. "IPPS:443,IPP:631"
    val resourcePath: String,
    val lpdQueue: String,
    val usbDeviceName: String?,
    val discoverySourcesSerialized: String,
    val verificationState: String,
    val verificationMethod: String?,
    val supportedLanguagesSerialized: String,
    val supportedMimeTypesSerialized: String,
    val paperSizesSerialized: String,
    val resolutionsSerialized: String,
    val supportsColor: Boolean,
    val supportsMonochrome: Boolean,
    val supportsDuplexLongEdge: Boolean,
    val supportsDuplexShortEdge: Boolean,
    val maxCopies: Int,
    val makeAndModel: String?,
    val mopriaCertified: Boolean,
    val isPreferred: Boolean,
    val isManual: Boolean,
    val lastSeenMs: Long
)

@Entity(tableName = "print_jobs")
data class PrintJobEntity(
    @PrimaryKey val id: String,
    val documentName: String,
    val printerId: String,
    val printerName: String,
    val origin: String,
    val status: String,
    val selectedProtocol: String?,
    val selectedLanguage: String?,
    val remoteJobId: Int?,
    val totalPages: Int,
    val copies: Int,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val progress: Float,
    val statusMessage: String,
    val errorMessage: String?,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Dao
interface PrinterDao {
    @Query("SELECT * FROM saved_printers ORDER BY isPreferred DESC, lastSeenMs DESC")
    fun observeAllPrinters(): Flow<List<SavedPrinterEntity>>

    @Query("SELECT * FROM saved_printers")
    suspend fun getAllPrintersOnce(): List<SavedPrinterEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPrinter(entity: SavedPrinterEntity)

    @Query("UPDATE saved_printers SET isPreferred = CASE WHEN id = :printerId THEN 1 ELSE 0 END")
    suspend fun setPreferredPrinter(printerId: String)

    @Query("DELETE FROM saved_printers WHERE id = :printerId")
    suspend fun deletePrinter(printerId: String)
}

@Dao
interface PrintJobDao {
    @Query("SELECT * FROM print_jobs ORDER BY createdAtMs DESC LIMIT 100")
    fun observeAllJobs(): Flow<List<PrintJobEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJob(entity: PrintJobEntity)

    @Query("DELETE FROM print_jobs WHERE status IN ('COMPLETED', 'CANCELLED', 'FAILED')")
    suspend fun clearTerminalJobs()
}

@Database(
    entities = [SavedPrinterEntity::class, PrintJobEntity::class],
    version = 1,
    exportSchema = false
)
abstract class OmniPrintDatabase : RoomDatabase() {
    abstract fun printerDao(): PrinterDao
    abstract fun printJobDao(): PrintJobDao

    companion object {
        @Volatile
        private var INSTANCE: OmniPrintDatabase? = null

        fun getInstance(context: Context): OmniPrintDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    OmniPrintDatabase::class.java,
                    "omniprint_local.db"
                ).fallbackToDestructiveMigration(true).build().also { INSTANCE = it }
            }
        }
    }
}

class PrinterRepository(private val dao: PrinterDao) {
    val savedPrinters: Flow<List<DiscoveredPrinter>> =
        dao.observeAllPrinters().map { list -> list.map { it.toDomain() } }

    suspend fun getAllOnce(): List<DiscoveredPrinter> =
        dao.getAllPrintersOnce().map { it.toDomain() }

    suspend fun savePrinter(printer: DiscoveredPrinter) {
        dao.upsertPrinter(printer.toEntity())
    }

    suspend fun setPreferred(printerId: String) {
        dao.setPreferredPrinter(printerId)
    }

    suspend fun deletePrinter(printerId: String) {
        dao.deletePrinter(printerId)
    }
}

class PrintJobRepository(private val dao: PrintJobDao) {
    val allJobs: Flow<List<PrintJobRecord>> =
        dao.observeAllJobs().map { list -> list.map { it.toDomain() } }

    suspend fun upsertJob(record: PrintJobRecord) {
        dao.upsertJob(record.toEntity())
    }

    suspend fun clearFinished() {
        dao.clearTerminalJobs()
    }
}

private fun DiscoveredPrinter.toEntity(): SavedPrinterEntity {
    val portsStr = protocolPorts.entries.joinToString(",") { "${it.key.name}:${it.value}" }
    val sourcesStr = discoverySources.joinToString(",") { it.name }
    val langsStr = capabilities.supportedLanguages.joinToString(",") { it.name }
    val mimesStr = capabilities.supportedMimeTypes.joinToString(",")
    val sizesStr = capabilities.paperSizes.joinToString("|") { it.pwgName }
    val resStr = capabilities.resolutions.joinToString(",") { "${it.horizontalDpi}x${it.verticalDpi}" }
    return SavedPrinterEntity(
        id = id,
        displayName = displayName,
        manufacturer = manufacturer,
        model = model,
        host = host,
        protocolPortsSerialized = portsStr,
        resourcePath = resourcePath,
        lpdQueue = lpdQueue,
        usbDeviceName = usbDeviceName,
        discoverySourcesSerialized = sourcesStr,
        verificationState = capabilities.verificationState.name,
        verificationMethod = capabilities.verificationMethod?.name,
        supportedLanguagesSerialized = langsStr,
        supportedMimeTypesSerialized = mimesStr,
        paperSizesSerialized = sizesStr,
        resolutionsSerialized = resStr,
        supportsColor = capabilities.supportsColor,
        supportsMonochrome = capabilities.supportsMonochrome,
        supportsDuplexLongEdge = capabilities.supportsDuplexLongEdge,
        supportsDuplexShortEdge = capabilities.supportsDuplexShortEdge,
        maxCopies = capabilities.maxCopies,
        makeAndModel = capabilities.makeAndModel,
        mopriaCertified = capabilities.mopriaCertified,
        isPreferred = isPreferred,
        isManual = isManual,
        lastSeenMs = lastSeenMs
    )
}

private fun SavedPrinterEntity.toDomain(): DiscoveredPrinter {
    val protocolPorts = protocolPortsSerialized.split(",")
        .mapNotNull { entry ->
            val parts = entry.split(":")
            if (parts.size != 2) return@mapNotNull null
            val proto = runCatching { PrinterProtocol.valueOf(parts[0]) }.getOrNull() ?: return@mapNotNull null
            val port = parts[1].toIntOrNull() ?: proto.defaultPort
            proto to port
        }.toMap()

    val sources = discoverySourcesSerialized.split(",")
        .mapNotNull { runCatching { DiscoverySource.valueOf(it) }.getOrNull() }
        .toSet()

    val langs = supportedLanguagesSerialized.split(",")
        .mapNotNull { runCatching { PrinterLanguage.valueOf(it) }.getOrNull() }
        .toSet()

    val mimes = supportedMimeTypesSerialized.split(",")
        .map { it.trim() }
        .filter { it.isNotEmpty() }
        .toSet()

    val sizes = paperSizesSerialized.split("|")
        .mapNotNull { if (it.isBlank()) null else PaperSizeSpec.fromPwgKeyword(it) }

    val resolutions = resolutionsSerialized.split(",")
        .mapNotNull { token ->
            val parts = token.split("x")
            if (parts.size != 2) return@mapNotNull null
            val x = parts[0].toIntOrNull() ?: return@mapNotNull null
            val y = parts[1].toIntOrNull() ?: return@mapNotNull null
            PrintResolutionSpec(x, y)
        }

    val state = runCatching { CapabilityVerificationState.valueOf(verificationState) }
        .getOrDefault(CapabilityVerificationState.UNVERIFIED)
    val method = verificationMethod?.let { runCatching { CapabilityVerificationMethod.valueOf(it) }.getOrNull() }

    return DiscoveredPrinter(
        id = id,
        displayName = displayName,
        manufacturer = manufacturer,
        model = model,
        host = host,
        protocolPorts = protocolPorts,
        resourcePath = resourcePath,
        lpdQueue = lpdQueue,
        usbDeviceName = usbDeviceName,
        discoverySources = sources,
        capabilities = PrinterCapabilities(
            verificationState = state,
            verificationMethod = method,
            supportedLanguages = langs,
            supportedMimeTypes = mimes,
            paperSizes = sizes,
            defaultPaperSize = sizes.firstOrNull(),
            resolutions = resolutions,
            defaultResolution = resolutions.firstOrNull(),
            supportsColor = supportsColor,
            supportsMonochrome = supportsMonochrome,
            supportsDuplexLongEdge = supportsDuplexLongEdge,
            supportsDuplexShortEdge = supportsDuplexShortEdge,
            maxCopies = maxCopies,
            supportedQualities = listOf(PrintQuality.DRAFT, PrintQuality.NORMAL, PrintQuality.HIGH),
            makeAndModel = makeAndModel,
            mopriaCertified = mopriaCertified,
            verifiedAtEpochMs = lastSeenMs
        ),
        isPreferred = isPreferred,
        isManual = isManual,
        isOnline = false,
        lastSeenMs = lastSeenMs
    )
}

private fun PrintJobRecord.toEntity(): PrintJobEntity = PrintJobEntity(
    id = id,
    documentName = documentName,
    printerId = printerId,
    printerName = printerName,
    origin = origin.name,
    status = status.name,
    selectedProtocol = selectedProtocol?.name,
    selectedLanguage = selectedLanguage?.name,
    remoteJobId = remoteJobId,
    totalPages = totalPages,
    copies = copies,
    bytesTransferred = bytesTransferred,
    totalBytes = totalBytes,
    progress = progress,
    statusMessage = statusMessage,
    errorMessage = errorMessage,
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs
)

private fun PrintJobEntity.toDomain(): PrintJobRecord = PrintJobRecord(
    id = id,
    documentName = documentName,
    printerId = printerId,
    printerName = printerName,
    origin = runCatching { PrintJobOrigin.valueOf(origin) }.getOrDefault(PrintJobOrigin.STANDALONE_APP),
    status = runCatching { PrintJobStatus.valueOf(status) }.getOrDefault(PrintJobStatus.FAILED),
    selectedProtocol = selectedProtocol?.let { runCatching { PrinterProtocol.valueOf(it) }.getOrNull() },
    selectedLanguage = selectedLanguage?.let { runCatching { PrinterLanguage.valueOf(it) }.getOrNull() },
    remoteJobId = remoteJobId,
    totalPages = totalPages,
    copies = copies,
    bytesTransferred = bytesTransferred,
    totalBytes = totalBytes,
    progress = progress,
    statusMessage = statusMessage,
    errorMessage = errorMessage,
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs
)
