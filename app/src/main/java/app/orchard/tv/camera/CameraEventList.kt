package app.orchard.tv.camera

/** The last few events, for the phone page and diagnostics; bounded and never persistent. */
object CameraEventList {
    private const val LIMIT = 50
    private val events = ArrayDeque<CameraEvent>()

    @Synchronized
    fun add(event: CameraEvent) {
        if (events.size >= LIMIT) events.removeFirst()
        events.addLast(event)
    }

    @Synchronized
    fun snapshot(): List<CameraEvent> = events.toList()

    @Synchronized
    fun clear() = events.clear()
}
