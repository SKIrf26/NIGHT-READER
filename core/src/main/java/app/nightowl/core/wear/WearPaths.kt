package app.nightowl.core.wear

/** Paths shared by the phone and watch apps on the Wear OS Data Layer. */
object WearPaths {
    const val NOW = "/now"              // DataItem: phone playback state
    const val LIBRARY = "/library"      // DataItem: phone book list (for the watch remote)
    const val CMD = "/cmd"              // Message: watch -> phone commands
    const val FILE_PREFIX = "/file/"    // Channel: /file/<bookId>/<fileName>
    const val DONE_PREFIX = "/done/"    // Channel: /done/<bookId>  (book.json, sent last)
}
