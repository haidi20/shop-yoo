package id.warung.monitor.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import id.warung.monitor.BuildConfig
import id.warung.monitor.core.database.MonitorDatabase
import id.warung.monitor.core.database.SyncDao
import id.warung.monitor.data.DeviceIdSource
import id.warung.monitor.drive.AndroidGoogleDriveWorkScheduler
import id.warung.monitor.drive.DataStoreDriveSettingsStore
import id.warung.monitor.drive.DriveAccessTokenProvider
import id.warung.monitor.drive.DriveRestClient
import id.warung.monitor.drive.DriveSettingsStore
import id.warung.monitor.drive.DriveTokenStore
import id.warung.monitor.drive.GoogleDriveAuth
import id.warung.monitor.drive.GoogleDriveAuthManager
import id.warung.monitor.drive.GoogleDriveBackupControllerImpl
import id.warung.monitor.drive.GoogleDriveWorkScheduler
import id.warung.monitor.drive.KeystoreDriveTokenStore
import id.warung.monitor.drive.RustSyncTransferGateway
import id.warung.monitor.drive.driveDataStore
import id.warung.monitor.feature.order.data.TransferWriter
import id.warung.monitor.feature.order.domain.TransferEngine
import id.warung.monitor.feature.order.sync.DriveClient
import id.warung.monitor.feature.order.sync.GoogleDriveSyncEngine
import id.warung.monitor.feature.order.sync.GoogleDriveSyncOperations
import id.warung.monitor.feature.order.sync.SyncTransferGateway
import id.warung.monitor.feature.settings.domain.GoogleDriveBackupController
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import java.time.Clock
import javax.inject.Named
import javax.inject.Singleton

/** Google Drive auth, REST client, sync engine, and background work wiring. */
@Module
@InstallIn(SingletonComponent::class)
object GoogleDriveModule {

    @Provides
    @Singleton
    @Named("drive")
    fun provideDriveHttpClient(): HttpClient = HttpClient(OkHttp) {
        expectSuccess = false
        install(HttpTimeout) {
            // Snapshots include the logo and full history; allow a slow Wi-Fi
            // upload without blocking the shorter VPS sync timeout.
            requestTimeoutMillis = 60_000
            connectTimeoutMillis = 15_000
            socketTimeoutMillis = 60_000
        }
    }

    @Provides
    @Singleton
    fun provideDriveTokenStore(store: KeystoreDriveTokenStore): DriveTokenStore = store

    @Provides
    @Singleton
    fun provideDriveSettingsStore(
        @ApplicationContext context: Context,
    ): DriveSettingsStore = DataStoreDriveSettingsStore(context.driveDataStore)

    @Provides
    @Singleton
    fun provideGoogleDriveAuthManager(
        @ApplicationContext context: Context,
        @Named("drive") client: HttpClient,
        tokens: DriveTokenStore,
        settings: DriveSettingsStore,
    ): GoogleDriveAuthManager = GoogleDriveAuthManager(
        context = context,
        client = client,
        tokens = tokens,
        settings = settings,
        clientId = BuildConfig.GOOGLE_OAUTH_CLIENT_ID,
        redirectScheme = BuildConfig.GOOGLE_OAUTH_REDIRECT_SCHEME,
    )

    @Provides
    @Singleton
    fun provideDriveAccessTokenProvider(
        manager: GoogleDriveAuthManager,
    ): DriveAccessTokenProvider = manager

    @Provides
    @Singleton
    fun provideDriveClient(
        @Named("drive") client: HttpClient,
        tokens: DriveAccessTokenProvider,
    ): DriveClient = DriveRestClient(client = client, tokens = tokens)

    @Provides
    @Singleton
    fun provideDriveClock(): Clock = Clock.systemDefaultZone()

    @Provides
    @Singleton
    fun provideGoogleDriveAuth(manager: GoogleDriveAuthManager): GoogleDriveAuth = manager

    @Provides
    @Singleton
    fun provideGoogleDriveWorkScheduler(
        impl: AndroidGoogleDriveWorkScheduler,
    ): GoogleDriveWorkScheduler = impl

    @Provides
    @Singleton
    fun provideSyncTransferGateway(
        engine: TransferEngine,
        writer: TransferWriter,
        @ApplicationContext context: Context,
    ): SyncTransferGateway = RustSyncTransferGateway(
        engine = engine,
        writer = writer,
        context = context,
        dbPath = context.getDatabasePath(MonitorDatabase.NAME).absolutePath,
    )

    @Provides
    @Singleton
    fun provideGoogleDriveSyncOperations(
        drive: DriveClient,
        transfer: SyncTransferGateway,
        sync: SyncDao,
        @ApplicationContext context: Context,
        deviceIds: DeviceIdSource,
        clock: Clock,
    ): GoogleDriveSyncOperations = GoogleDriveSyncEngine(
        drive = drive,
        transfer = transfer,
        sync = sync,
        dbPath = context.getDatabasePath(MonitorDatabase.NAME).absolutePath,
        deviceId = deviceIds::deviceId,
        appVersion = BuildConfig.VERSION_NAME,
        now = { clock.millis() },
    )

    @Provides
    @Singleton
    fun provideGoogleDriveBackupController(
        impl: GoogleDriveBackupControllerImpl,
    ): GoogleDriveBackupController = impl
}
