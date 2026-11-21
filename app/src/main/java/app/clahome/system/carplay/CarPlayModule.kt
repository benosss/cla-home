package app.clahome.system.carplay

import app.clahome.core.AppServices
import app.clahome.core.CarPlay

/** CarPlay on demand (REQUIREMENTS B12): factory and start hook, wired by AppGraph. */
object CarPlayModule {

    /** Cheap: touches no other service and no binder until [start] or the first tap. */
    fun carPlay(graph: AppServices): CarPlay = CarPlayController(
        scope = graph.env.scope,
        io = graph.env.dispatchers.io,
        main = graph.env.dispatchers.main,
        stockEvents = { graph.stockEvents },
        zlink = AndroidZlinkPackage(graph.env.context),
        store = DeviceCarPlayStore(graph.env.context),
        // Through SystemControls, which records the tap: a tapped ZLink is not sent back behind Home.
        launch = { graph.systemControls.openCarPlay() },
    )

    /** Called once per process from AppGraph.start(), off the main thread, after the stock event source is up. */
    fun start(graph: AppServices) {
        (graph.carPlay as? CarPlayController)?.start()
    }
}
