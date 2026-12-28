package id.warung.monitor.di

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import id.warung.monitor.BuildConfig
import id.warung.monitor.drive.DataStoreDriveSettingsStore
import id.warung.monitor.drive.DriveAccessTokenProvider
import id.warung.monitor.drive.DriveRestClient
import id.warung.monitor.drive.DriveSettingsStore
import id.warung.monitor.drive.DriveTokenStore
import id.warung.monitor.drive.GoogleDriveAuthManager
import id.warung.monitor.drive.KeystoreDriveTokenStore
import id.warung.monitor.drive.driveDataStore
import id.warung.monitor.feature.order.sync.DriveClient
import io.ktor.client.HttpClient
import io.ktor.client.engine.okhttp.OkHttp
import io.ktor.client.plugins.HttpTimeout
import javax.inject.Named
import javax.inject.Singleton

/** Google Drive auth, REST client and (in later stages) sync/backup wiring. */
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
}
