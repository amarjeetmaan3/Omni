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
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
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
import com.example.omniprint.model.PrinterCategory
import com.example.omniprint.model.PrinterLanguage
import com.example.omniprint.model.PrinterProtocol
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

@Entity(tableName = "saved_printers")
data class SavedPrinterEntity(
    @PrimaryKey val id: String,
    val displayName: String,
    val customAlias: String? = null,
    val manufacturer: String,
    val model: String,
    val host: String,
    val protocolPortsSerialized: String,
    val resourcePath: String,
    val lpdQueue: String,
    val usbDeviceName: String?,
    val bluetoothAddress: String? = null,
    val wifiDirectDeviceAddress: String? = null,
    val cloudEndpointUrl: String? = null,
    val cloudRemotePrinterId: String? = null,
    val cloudEndpointId: String? = null,
    val tlsTrustedSha256: String? = null,
    val supportsScanning: Boolean = false,
    val scannerEndpointUrl: String? = null,
    val discoverySourcesSerialized: String,
    val verificationState: String,
    val verificationMethod: String?,
    val category: String = PrinterCategory.UNKNOWN.name,
    val supportedLanguagesSerialized: String,
    val supportedMimeTypesSerialized: String,
    val paperSizesSerialized: String,
    val mediaSourcesSerialized: String = "",
    val mediaTypesSerialized: String = "",
    val borderlessSupported: Boolean = false,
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
    val remoteJobState: String? = null,
    val totalPages: Int,
    val copies: Int,
    val bytesTransferred: Long,
    val totalBytes: Long,
    val progress: Float,
    val statusMessage: String,
    val errorMessage: String?,
    val retryCount: Int = 0,
    val priority: Int = 0,
    val isPaused: Boolean = false,
    val savedDocPath: String? = null,
    val savedDocType: String? = null,
    val savedConfigSerialized: String? = null,
    val createdAtMs: Long,
    val updatedAtMs: Long
)

@Entity(tableName = "cloud_endpoints")
data class CloudEndpointEntity(
    @PrimaryKey val id: String,
    val name: String,
    val baseUrl: String,
    val authScheme: String,
    val username: String,
    val encryptPayloads: Boolean,
    val isConnected: Boolean,
    val lastSyncMs: Long,
    val lastError: String?
)

@Dao
interface PrinterDao {
    @Query("SELECT * FROM saved_printers ORDER BY isPreferred DESC, lastSeenMs DESC")
    fun observeAllPrinters(): Flow<List<SavedPrinterEntity>>

    @Query("SELECT * FROM saved_printers")
    suspend fun getAllPrintersOnce(): List<SavedPrinterEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPrinter(entity: SavedPrinterEntity)

    @Query("UPDATE saved_printers SET customAlias = :alias WHERE id = :printerId")
    suspend fun updateAlias(printerId: String, alias: String?)

    @Query("UPDATE saved_printers SET tlsTrustedSha256 = :sha256 WHERE id = :printerId")
    suspend fun updateTlsPin(printerId: String, sha256: String?)

    @Query("UPDATE saved_printers SET isPreferred = CASE WHEN id = :printerId THEN 1 ELSE 0 END")
    suspend fun setPreferredPrinter(printerId: String)

    @Query("DELETE FROM saved_printers WHERE id = :printerId")
    suspend fun deletePrinter(printerId: String)
}

@Dao
interface PrintJobDao {
    @Query("SELECT * FROM print_jobs ORDER BY priority DESC, createdAtMs DESC LIMIT 120")
    fun observeAllJobs(): Flow<List<PrintJobEntity>>

    @Query("SELECT * FROM print_jobs WHERE id = :jobId LIMIT 1")
    suspend fun getJobOnce(jobId: String): PrintJobEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertJob(entity: PrintJobEntity)

    @Query("UPDATE print_jobs SET priority = :priority, updatedAtMs = :updatedAtMs WHERE id = :jobId")
    suspend fun updatePriority(jobId: String, priority: Int, updatedAtMs: Long)

    @Query("UPDATE print_jobs SET remoteJobState = :remoteState, updatedAtMs = :updatedAtMs WHERE id = :jobId")
    suspend fun updateRemoteState(jobId: String, remoteState: String?, updatedAtMs: Long)

    @Query("DELETE FROM print_jobs WHERE status IN ('COMPLETED', 'CANCELLED', 'FAILED')")
    suspend fun clearTerminalJobs()
}

@Dao
interface CloudEndpointDao {
    @Query("SELECT * FROM cloud_endpoints ORDER BY lastSyncMs DESC")
    fun observeAll(): Flow<List<CloudEndpointEntity>>

    @Query("SELECT * FROM cloud_endpoints WHERE id = :id LIMIT 1")
    suspend fun getOnce(id: String): CloudEndpointEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: CloudEndpointEntity)

    @Query("DELETE FROM cloud_endpoints WHERE id = :id")
    suspend fun delete(id: String)
}

@Database(
    entities = [SavedPrinterEntity::class, PrintJobEntity::class, CloudEndpointEntity::class],
    version = 2,
    exportSchema = false
)
abstract class OmniPrintDatabase : RoomDatabase() {
    abstract fun printerDao(): PrinterDao
    abstract fun printJobDao(): PrintJobDao
    abstract fun cloudEndpointDao(): CloudEndpointDao

    companion object {
        @Volatile
        private var INSTANCE: OmniPrintDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN customAlias TEXT")
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN bluetoothAddress TEXT")
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN wifiDirectDeviceAddress TEXT")
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN cloudEndpointUrl TEXT")
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN cloudRemotePrinterId TEXT")
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN cloudEndpointId TEXT")
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN tlsTrustedSha256 TEXT")
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN supportsScanning INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN scannerEndpointUrl TEXT")
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN category TEXT NOT NULL DEFAULT 'UNKNOWN'")
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN mediaSourcesSerialized TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN mediaTypesSerialized TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE saved_printers ADD COLUMN borderlessSupported INTEGER NOT NULL DEFAULT 0")

                db.execSQL("ALTER TABLE print_jobs ADD COLUMN remoteJobState TEXT")
                db.execSQL("ALTER TABLE print_jobs ADD COLUMN retryCount INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE print_jobs ADD COLUMN priority INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE print_jobs ADD COLUMN isPaused INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE print_jobs ADD COLUMN savedDocPath TEXT")
                db.execSQL("ALTER TABLE print_jobs ADD COLUMN savedDocType TEXT")
                db.execSQL("ALTER TABLE print_jobs ADD COLUMN savedConfigSerialized TEXT")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS cloud_endpoints (
                        id TEXT NOT NULL PRIMARY KEY,
                        name TEXT NOT NULL,
                        baseUrl TEXT NOT NULL,
                        authScheme TEXT NOT NULL,
                        username TEXT NOT NULL,
                        encryptPayloads INTEGER NOT NULL,
                        isConnected INTEGER NOT NULL,
                        lastSyncMs INTEGER NOT NULL,
                        lastError TEXT
                    )
                    """.trimIndent()
                )
            }
        }

        fun getInstance(context: Context): OmniPrintDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    OmniPrintDatabase::class.java,
                    "omniprint_local.db"
                )
                    .addMigrations(MIGRATION_1_2)
                    .build()
                    .also { INSTANCE = it }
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

    suspend fun updateAlias(printerId: String, alias: String?) {
        dao.updateAlias(printerId, alias)
    }

    suspend fun updateTlsPin(printerId: String, sha256: String?) {
        dao.updateTlsPin(printerId, sha256)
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

    suspend fun getOnce(jobId: String): PrintJobRecord? =
        dao.getJobOnce(jobId)?.toDomain()

    suspend fun upsertJob(record: PrintJobRecord) {
        dao.upsertJob(record.toEntity())
    }

    suspend fun updatePriority(jobId: String, priority: Int) {
        dao.updatePriority(jobId, priority, System.currentTimeMillis())
    }

    suspend fun updateRemoteState(jobId: String, remoteState: String?) {
        dao.updateRemoteState(jobId, remoteState, System.currentTimeMillis())
    }

    suspend fun clearFinished() {
        dao.clearTerminalJobs()
    }
}

class CloudEndpointRepository(private val dao: CloudEndpointDao) {
    fun observeAll(): Flow<List<CloudEndpointEntity>> = dao.observeAll()
    suspend fun getOnce(id: String): CloudEndpointEntity? = dao.getOnce(id)
    suspend fun upsert(entity: CloudEndpointEntity) = dao.upsert(entity)
    suspend fun delete(id: String) = dao.delete(id)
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
        customAlias = customAlias,
        manufacturer = manufacturer,
        model = model,
        host = host,
        protocolPortsSerialized = portsStr,
        resourcePath = resourcePath,
        lpdQueue = lpdQueue,
        usbDeviceName = usbDeviceName,
        bluetoothAddress = bluetoothAddress,
        wifiDirectDeviceAddress = wifiDirectDeviceAddress,
        cloudEndpointUrl = cloudEndpointUrl,
        cloudRemotePrinterId = cloudRemotePrinterId,
        cloudEndpointId = cloudEndpointId,
        tlsTrustedSha256 = tlsTrustedSha256,
        supportsScanning = supportsScanning,
        scannerEndpointUrl = scannerEndpointUrl,
        discoverySourcesSerialized = sourcesStr,
        verificationState = capabilities.verificationState.name,
        verificationMethod = capabilities.verificationMethod?.name,
        category = capabilities.category.name,
        supportedLanguagesSerialized = langsStr,
        supportedMimeTypesSerialized = mimesStr,
        paperSizesSerialized = sizesStr,
        mediaSourcesSerialized = capabilities.mediaSourcesSupported.joinToString("|"),
        mediaTypesSerialized = capabilities.mediaTypesSupported.joinToString("|"),
        borderlessSupported = capabilities.borderlessSupported,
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

    val mediaSources = mediaSourcesSerialized.split("|").filter { it.isNotBlank() }
    val mediaTypes = mediaTypesSerialized.split("|").filter { it.isNotBlank() }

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
    val cat = runCatching { PrinterCategory.valueOf(category) }.getOrDefault(PrinterCategory.UNKNOWN)

    return DiscoveredPrinter(
        id = id,
        displayName = displayName,
        customAlias = customAlias,
        manufacturer = manufacturer,
        model = model,
        host = host,
        protocolPorts = protocolPorts,
        resourcePath = resourcePath,
        lpdQueue = lpdQueue,
        usbDeviceName = usbDeviceName,
        bluetoothAddress = bluetoothAddress,
        wifiDirectDeviceAddress = wifiDirectDeviceAddress,
        cloudEndpointUrl = cloudEndpointUrl,
        cloudRemotePrinterId = cloudRemotePrinterId,
        cloudEndpointId = cloudEndpointId,
        tlsTrustedSha256 = tlsTrustedSha256,
        supportsScanning = supportsScanning,
        scannerEndpointUrl = scannerEndpointUrl,
        discoverySources = sources,
        capabilities = PrinterCapabilities(
            verificationState = state,
            verificationMethod = method,
            category = cat,
            supportedLanguages = langs,
            supportedMimeTypes = mimes,
            paperSizes = sizes,
            defaultPaperSize = sizes.firstOrNull(),
            mediaSourcesSupported = mediaSources,
            mediaTypesSupported = mediaTypes,
            borderlessSupported = borderlessSupported,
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
        isOnline = PrinterProtocol.CLOUD_HTTPS in protocolPorts || PrinterProtocol.BLUETOOTH in protocolPorts,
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
    remoteJobState = remoteJobState,
    totalPages = totalPages,
    copies = copies,
    bytesTransferred = bytesTransferred,
    totalBytes = totalBytes,
    progress = progress,
    statusMessage = statusMessage,
    errorMessage = errorMessage,
    retryCount = retryCount,
    priority = priority,
    isPaused = isPaused,
    savedDocPath = savedDocPath,
    savedDocType = savedDocType,
    savedConfigSerialized = savedConfigSerialized,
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
    remoteJobState = remoteJobState,
    totalPages = totalPages,
    copies = copies,
    bytesTransferred = bytesTransferred,
    totalBytes = totalBytes,
    progress = progress,
    statusMessage = statusMessage,
    errorMessage = errorMessage,
    retryCount = retryCount,
    priority = priority,
    isPaused = isPaused,
    savedDocPath = savedDocPath,
    savedDocType = savedDocType,
    savedConfigSerialized = savedConfigSerialized,
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs
)
