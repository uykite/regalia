package app.regalia

import android.app.Application
import android.content.Context
import androidx.room.Room
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.disk.DiskCache
import coil.memory.MemoryCache
import app.regalia.data.KeyStore
import app.regalia.data.ExcerptDecoder
import app.regalia.data.AndroidExcerptDecoder
import app.regalia.data.AndroidSpotifyTokenRefresher
import app.regalia.data.AndroidYoutubeJsSolver
import app.regalia.data.AndroidYoutubeWebResolver
import app.regalia.data.MusicDb
import app.regalia.data.PrefsSpotifyAuth
import app.regalia.data.PrefsYoutubeAuth
import app.regalia.data.MIX_PROFILES_V6_MIGRATION
import app.regalia.data.PLAY_EVENTS_V4_MIGRATION
import app.regalia.data.STREAM_IDENTITY_MIGRATION
import app.regalia.data.TASTE_ENGINE_V5_MIGRATION
import app.regalia.data.WAVE_V3_MIGRATION
import app.regalia.data.SpotifyAuth
import app.regalia.data.SpotifyMatchCache
import app.regalia.data.SpotifyTokenRefresher
import app.regalia.data.YoutubeAuth
import app.regalia.data.YoutubeJsSolver
import app.regalia.data.YoutubeWebResolver
import java.io.File
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.HiltAndroidApp
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Singleton

@HiltAndroidApp
class RegaliaApp : Application(), ImageLoaderFactory {
    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .memoryCache {
            MemoryCache.Builder(this)
                .maxSizePercent(0.25)
                .build()
        }
        .diskCache {
            DiskCache.Builder()
                .directory(File(cacheDir, "image_cache"))
                .maxSizeBytes(80L * 1024L * 1024L)
                .build()
        }
        .respectCacheHeaders(false)
        .crossfade(false)
        .build()
}

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton fun database(@ApplicationContext context: Context): MusicDb =
        Room.databaseBuilder(context,MusicDb::class.java,"regalia.db")
            .addMigrations(STREAM_IDENTITY_MIGRATION, WAVE_V3_MIGRATION, PLAY_EVENTS_V4_MIGRATION, TASTE_ENGINE_V5_MIGRATION, MIX_PROFILES_V6_MIGRATION).build()

    @Provides @Singleton fun excerptDecoder(): ExcerptDecoder = AndroidExcerptDecoder

    @Provides @Singleton fun youtubeAuth(@ApplicationContext context: Context): YoutubeAuth =
        PrefsYoutubeAuth(context)

    @Provides @Singleton fun spotifyAuth(@ApplicationContext context: Context): SpotifyAuth =
        PrefsSpotifyAuth(context)

    @Provides @Singleton fun spotifyTokenRefresher(@ApplicationContext context: Context): SpotifyTokenRefresher =
        AndroidSpotifyTokenRefresher(context)

    @Provides @Singleton fun spotifyMatchCache(@ApplicationContext context: Context): SpotifyMatchCache =
        SpotifyMatchCache(File(context.filesDir, "spotify-matches.json"))

    @Provides @Singleton fun youtubeWebResolver(@ApplicationContext context: Context): YoutubeWebResolver =
        AndroidYoutubeWebResolver(context)

    @Provides @Singleton fun youtubeJsSolver(@ApplicationContext context: Context): YoutubeJsSolver =
        AndroidYoutubeJsSolver(context)

    @Provides @Singleton fun client(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(9,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS)
        .callTimeout(35,TimeUnit.SECONDS).build()

    @Provides @Singleton fun keys(@ApplicationContext context: Context): KeyStore = object : KeyStore {
        private val prefs by lazy { context.getSharedPreferences("source",Context.MODE_PRIVATE) }
        override var client: String
            get() = prefs.getString("client","").orEmpty()
            set(value) { prefs.edit().putString("client",value).apply() }
        override var fetched: Long
            get() = prefs.getLong("time",0)
            set(value) { prefs.edit().putLong("time",value).apply() }
    }
}
