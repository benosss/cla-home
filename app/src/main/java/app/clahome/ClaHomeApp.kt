package app.clahome

import android.app.Application
import android.content.Context
import app.clahome.core.AppServices

class ClaHomeApp : Application() {
    /** Built on first use, so processes started for a receiver or service pay only for what they touch. */
    val graph: AppGraph by lazy { AppGraph(this) }
}

/** The app graph, from any context in this process (services, receivers, activities). */
val Context.appGraph: AppGraph
    get() = (applicationContext as ClaHomeApp).graph

val Context.appServices: AppServices
    get() = appGraph
