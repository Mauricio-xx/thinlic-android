package cl.mont.thinlic.transport.quality

/**
 * How many colours the server sends. Fewer bits mean fewer bytes for every
 * encoding, including Hextile and Raw, which is why this is the biggest single
 * lever on a bad link.
 */
enum class ColorDepth(val bitsPerPixel: Int, val label: String) {
    /** 8 bits per channel. */
    Full(32, "Millions (24-bit)"),

    /** RGB565: half the bytes, slight banding on gradients. */
    High(16, "Thousands (16-bit)"),

    /** BGR233: a quarter of the bytes, visibly posterised but readable. */
    Low(8, "256 colours (8-bit)"),
}

/**
 * Everything the client can ask of the server about image quality.
 *
 * Maps onto RFB as: [colorDepth] -> `SetPixelFormat`; [jpegQuality] and
 * [compressionLevel] -> Tight pseudo-encodings in `SetEncodings`; [maxFps] is
 * client-side pacing of `FramebufferUpdateRequest`. All of them can change
 * mid-session without reconnecting.
 */
data class QualitySettings(
    val colorDepth: ColorDepth = ColorDepth.Full,
    /**
     * Tight JPEG quality 0..9, or null for lossless. Leaving the JPEG
     * pseudo-encoding out of `SetEncodings` is how RFB says "no JPEG".
     * JPEG only applies at full colour depth; the server ignores it otherwise.
     */
    val jpegQuality: Int? = 8,
    /** Tight zlib level 0..9: more server CPU for fewer bytes. */
    val compressionLevel: Int = 2,
    /** Upper bound on screen updates per second, or null for as fast as they come. */
    val maxFps: Int? = null,
) {
    init {
        require(jpegQuality == null || jpegQuality in 0..9) { "JPEG quality outside 0..9: $jpegQuality" }
        require(compressionLevel in 0..9) { "compression level outside 0..9: $compressionLevel" }
        require(maxFps == null || maxFps in 1..120) { "fps outside 1..120: $maxFps" }
    }

    /** Minimum gap between update requests, in milliseconds. */
    val minFrameIntervalMs: Long get() = maxFps?.let { 1000L / it } ?: 0L
}

/** Named settings, plus [Auto], which picks among them from measured bandwidth. */
enum class QualityPreset(val label: String, val settings: QualitySettings) {
    Auto("Auto", QualitySettings()),

    /** Same building or a fast VPN: lossless, as fast as it comes. */
    Lan("LAN", QualitySettings(ColorDepth.Full, jpegQuality = null, compressionLevel = 1, maxFps = null)),

    /** Home broadband: the official client's defaults (JPEG 8, compression 2). */
    Good("Good", QualitySettings(ColorDepth.Full, jpegQuality = 8, compressionLevel = 2, maxFps = null)),

    /** 4G/5G: fewer colours, more JPEG, capped frame rate. */
    Mobile("Mobile", QualitySettings(ColorDepth.High, jpegQuality = 6, compressionLevel = 6, maxFps = 30)),

    /** Weak signal, tethering, a train: legible above all. */
    Poor("Poor", QualitySettings(ColorDepth.Low, jpegQuality = 3, compressionLevel = 9, maxFps = 10)),
    ;

    companion object {
        /** The fixed presets Auto moves between, best first. */
        val ladder = listOf(Lan, Good, Mobile, Poor)
    }
}

/**
 * Picks a preset from measured throughput, the way TigerVNC's `AutoSelect`
 * (which the official client turns on) does, with hysteresis so it does not
 * flap on a link that wobbles around a threshold.
 *
 * Feed it every framebuffer update: its size on the wire and how long it took
 * to arrive. Small updates are ignored, because their time is all latency and
 * says nothing about bandwidth.
 */
class AutoQuality(
    private val clock: () -> Long = System::currentTimeMillis,
    initial: QualityPreset = QualityPreset.Good,
) {
    var current: QualityPreset = initial
        private set

    /** Smoothed throughput in kilobits per second, or null before any sample. */
    var throughputKbps: Double? = null
        private set

    private var lastChangeAt = clock()
    private var pendingTarget: QualityPreset? = null
    private var pendingCount = 0

    /**
     * Records one update. Returns the new preset when it changes, else null.
     *
     * @param bytes bytes read from the wire for the update.
     * @param millis time from the update's first byte to its last.
     */
    fun record(bytes: Int, millis: Long): QualityPreset? {
        if (bytes < MIN_SAMPLE_BYTES || millis <= 0) return null
        val kbps = bytes * 8.0 / millis // bits per ms == kbit/s
        throughputKbps = throughputKbps?.let { it + SMOOTHING * (kbps - it) } ?: kbps

        val target = presetFor(throughputKbps!!)
        if (target == current) {
            pendingTarget = null
            pendingCount = 0
            return null
        }
        if (target != pendingTarget) {
            pendingTarget = target
            pendingCount = 0
        }
        pendingCount++

        // Dropping quality is urgent (the user is waiting); raising it can wait
        // until the link has proven itself.
        val worse = QualityPreset.ladder.indexOf(target) > QualityPreset.ladder.indexOf(current)
        val samplesNeeded = if (worse) DOWNGRADE_SAMPLES else UPGRADE_SAMPLES
        val holdMs = if (worse) DOWNGRADE_HOLD_MS else UPGRADE_HOLD_MS
        if (pendingCount < samplesNeeded || clock() - lastChangeAt < holdMs) return null

        // One step at a time: the settings change what is measured.
        val step = if (worse) 1 else -1
        current = QualityPreset.ladder[QualityPreset.ladder.indexOf(current) + step]
        lastChangeAt = clock()
        pendingTarget = null
        pendingCount = 0
        return current
    }

    companion object {
        /** Below this an update's time is mostly round-trip latency. */
        const val MIN_SAMPLE_BYTES = 16 * 1024
        private const val SMOOTHING = 0.3
        private const val DOWNGRADE_SAMPLES = 2
        private const val UPGRADE_SAMPLES = 5
        private const val DOWNGRADE_HOLD_MS = 2_000L
        private const val UPGRADE_HOLD_MS = 10_000L

        /** Thresholds in kbit/s. */
        fun presetFor(kbps: Double): QualityPreset = when {
            kbps >= 20_000 -> QualityPreset.Lan
            kbps >= 5_000 -> QualityPreset.Good
            kbps >= 1_000 -> QualityPreset.Mobile
            else -> QualityPreset.Poor
        }
    }
}
