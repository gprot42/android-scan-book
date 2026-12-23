package dev.scanbook

enum class VoiceCommand { START, PAUSE, RESCAN, FINISH, DELETE_PDF, CONFIRM, CANCEL }

object VoiceGrammar {
    private const val UNKNOWN = "[unk]"

    private val phrases: Map<String, VoiceCommand> = buildMap {
        for (verb in listOf("start", "resume", "continue")) {
            put(verb, VoiceCommand.START)
            put("$verb scan", VoiceCommand.START)
            put("$verb scanning", VoiceCommand.START)
        }
        for (tail in listOf("", " scan", " scanning")) put("pause$tail", VoiceCommand.PAUSE)
        put("scan again", VoiceCommand.RESCAN)
        for (which in listOf("", "scanned ", "last ")) put("delete ${which}pdf", VoiceCommand.DELETE_PDF)
        put("confirm", VoiceCommand.CONFIRM)
        put("yes", VoiceCommand.CONFIRM)
        put("cancel", VoiceCommand.CANCEL)
        put("no", VoiceCommand.CANCEL)
        // "end scan" is left out: the speech model rarely gets it right.
        put("end", VoiceCommand.FINISH)
        for (verb in listOf("finish", "stop")) {
            for (tail in listOf("", " scan", " scanning", " book")) put("$verb$tail", VoiceCommand.FINISH)
        }
    }

    // The app's own spoken countdown reaches the microphone. Knowing these words lets it be ignored.
    private val countdown = setOf("one", "two", "three")

    /** JSON list of everything the recogniser may output; all other speech becomes "[unk]". */
    val json: String = (phrases.keys + countdown + UNKNOWN).joinToString(",", "[", "]") { "\"$it\"" }

    /**
     * A command must be the whole utterance, so commands inside a sentence are ignored. The
     * exception is noise just before it: the shutter click often runs into the next word. That is
     * allowed only for phrases that ordinary speech rarely ends with.
     * [confidence] is for the command's own words, not the noise.
     */
    fun match(text: String, confidence: Double): VoiceCommand? {
        val spoken = withoutCountdown(text)
        val phrase = spoken.removePrefix(UNKNOWN).trim()
        val command = phrases[phrase] ?: return null
        val afterNoise = phrase != spoken
        val singleWordFinish = command == VoiceCommand.FINISH && ' ' !in phrase
        if (afterNoise && (command == VoiceCommand.START || command == VoiceCommand.CONFIRM || singleWordFinish)) return null
        // A false pause is harmless and a missed one is not, so it gets a lower bar.
        val needed = when {
            command == VoiceCommand.PAUSE -> 0.5
            singleWordFinish -> 0.55 // clear single words can score this low; stray ones scored 0.52
            phrase.startsWith("stop scan") -> 0.9 // "start scanning" can be misheard as this
            else -> 0.7
        }
        return command.takeIf { confidence >= needed }
    }

    /** Pausing acts on partial results, about half a second sooner than waiting for silence. */
    fun matchPartial(text: String): VoiceCommand? =
        VoiceCommand.PAUSE.takeIf { withoutCountdown(text) == "pause" }

    fun isNoise(word: String) = word == UNKNOWN || word in countdown

    private fun withoutCountdown(text: String) =
        text.split(' ').filter { it.isNotEmpty() && it !in countdown }.joinToString(" ")
}
