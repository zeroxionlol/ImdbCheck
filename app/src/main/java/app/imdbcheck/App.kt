package app.imdbcheck

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory

class App : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        Repo.init(this)
    }

    /** Poster und Logos ändern sich unter derselben Adresse nie: einmal geladen, nicht erneut beim Server nachfragen. */
    override fun newImageLoader(): ImageLoader =
        ImageLoader.Builder(this).respectCacheHeaders(false).build()
}
