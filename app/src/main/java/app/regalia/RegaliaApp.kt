package app.regalia

import android.app.Application
import android.content.Context
import androidx.room.Room
import app.regalia.data.KeyStore
import app.regalia.data.ExcerptDecoder
import app.regalia.data.AndroidExcerptDecoder
import app.regalia.data.MusicDb
import app.regalia.data.STREAM_IDENTITY_MIGRATION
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
class RegaliaApp : Application()

@Module
@InstallIn(SingletonComponent::class)
object AppModule {
    @Provides @Singleton fun database(@ApplicationContext context: Context): MusicDb =
        Room.databaseBuilder(context,MusicDb::class.java,"regalia.db")
            .addMigrations(STREAM_IDENTITY_MIGRATION).build()

    @Provides @Singleton fun excerptDecoder(): ExcerptDecoder = AndroidExcerptDecoder

    @Provides @Singleton fun client(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(9,TimeUnit.SECONDS).readTimeout(20,TimeUnit.SECONDS)
        .callTimeout(35,TimeUnit.SECONDS).build()

    @Provides @Singleton fun keys(@ApplicationContext context: Context): KeyStore = object : KeyStore {
        private val prefs = context.getSharedPreferences("source",Context.MODE_PRIVATE)
        override var client: String
            get() = prefs.getString("client","").orEmpty()
            set(value) { prefs.edit().putString("client",value).apply() }
        override var fetched: Long
            get() = prefs.getLong("time",0)
            set(value) { prefs.edit().putLong("time",value).apply() }
    }
}
