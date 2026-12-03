package com.micronizationlab.glafira

/**
 * Optional speech layer. It never owns task routing, tools or permissions; GLAFIRA Core does.
 * No plugin is activated by default and microphone capture is only started by an explicit UI action.
 */
enum class VoiceCapability {
    SPEECH_INPUT,
    SPEECH_OUTPUT
}

enum class VoicePluginAvailability {
    AVAILABLE,
    NEEDS_CONFIGURATION,
    UNAVAILABLE
}

data class VoicePluginDescriptor(
    val id: String,
    val displayName: String,
    val capabilities: Set<VoiceCapability>
) {
    init {
        require(id.isNotBlank()) { "Идентификатор голосового модуля не может быть пустым." }
        require(displayName.isNotBlank()) { "Название голосового модуля не может быть пустым." }
        require(capabilities.isNotEmpty()) { "Голосовой модуль должен объявить хотя бы одну возможность." }
    }
}

enum class VoiceStyleProfile {
    /** Original informal Russian delivery; not an imitation of an identifiable performer. */
    PERSONAL_INFORMAL_ORIGINAL,
    /** Formal, precise Russian delivery for work conversations. */
    WORK_FORMAL_ORIGINAL
}

class VoiceAudio(
    bytes: ByteArray,
    val mimeType: String,
    val providerProvenance: String
) {
    // Audio is treated as untrusted provider output: callers never receive the backing array.
    private val content = bytes.copyOf()

    val bytes: ByteArray
        get() = content.copyOf()

    init {
        require(content.isNotEmpty() && content.size <= MAX_AUDIO_BYTES) {
            "Размер аудио должен быть от 1 байта до 25 МБ."
        }
        require(mimeType in SUPPORTED_AUDIO_MIME_TYPES) { "Неподдерживаемый MIME-тип аудио." }
        require(providerProvenance.isNotBlank()) { "Не указано происхождение сгенерированного аудио." }
    }

    companion object {
        const val MAX_AUDIO_BYTES = 25 * 1024 * 1024
        val SUPPORTED_AUDIO_MIME_TYPES = setOf(
            "audio/aac", "audio/mp4", "audio/mpeg", "audio/ogg",
            "audio/wav", "audio/webm", "audio/3gpp"
        )
    }
}

/**
 * Provider adapter contract. Implementations must not log/store raw audio or credentials.
 * Provider secrets are resolved outside this interface by the secure credential broker.
 */
interface VoicePlugin {
    val descriptor: VoicePluginDescriptor
    fun availability(): VoicePluginAvailability
    fun transcribe(audio: ByteArray, mimeType: String): String
    fun synthesize(text: String, profile: VoiceStyleProfile): VoiceAudio
}

data class VoiceAssistantSettings(
    val enabled: Boolean = false,
    val selectedPluginId: String? = null
)

class VoicePluginRegistry(plugins: List<VoicePlugin>) {
    private val byId: Map<String, VoicePlugin>

    init {
        val entries = plugins.map { it.descriptor.id to it }
        require(entries.map { it.first }.distinct().size == entries.size) {
            "Идентификаторы голосовых модулей должны быть уникальными."
        }
        byId = entries.toMap()
    }

    fun find(pluginId: String?): VoicePlugin? = pluginId?.let(byId::get)
    fun all(): List<VoicePlugin> = byId.values.sortedBy { it.descriptor.displayName }
}

/**
 * Runtime gate. The caller persists [settings] in owner-controlled app preferences.
 * A disabled plugin is never returned to the UI for capture or synthesis.
 */
class VoiceAssistantRuntime(
    private val registry: VoicePluginRegistry,
    initialSettings: VoiceAssistantSettings = VoiceAssistantSettings()
) {
    var settings: VoiceAssistantSettings = initialSettings
        private set

    fun enable(pluginId: String) {
        val plugin = requireNotNull(registry.find(pluginId)) { "Выбранный голосовой модуль не установлен." }
        require(plugin.availability() == VoicePluginAvailability.AVAILABLE) {
            "Голосовой модуль пока недоступен или требует настройки."
        }
        settings = VoiceAssistantSettings(enabled = true, selectedPluginId = pluginId)
    }

    fun disable() {
        settings = settings.copy(enabled = false)
    }

    fun select(pluginId: String) {
        requireNotNull(registry.find(pluginId)) { "Выбранный голосовой модуль не установлен." }
        settings = settings.copy(selectedPluginId = pluginId)
    }

    fun activePlugin(): VoicePlugin? {
        if (!settings.enabled) return null
        return registry.find(settings.selectedPluginId)
            ?.takeIf { it.availability() == VoicePluginAvailability.AVAILABLE }
    }

    fun transcribe(audio: ByteArray, mimeType: String): String {
        val plugin = requireNotNull(activePlugin()) { "Голосовой модуль выключен или недоступен." }
        require(VoiceCapability.SPEECH_INPUT in plugin.descriptor.capabilities) {
            "Голосовой модуль не поддерживает распознавание речи."
        }
        require(audio.isNotEmpty() && audio.size <= VoiceAudio.MAX_AUDIO_BYTES) {
            "Размер аудио должен быть от 1 байта до 25 МБ."
        }
        require(mimeType in VoiceAudio.SUPPORTED_AUDIO_MIME_TYPES) {
            "Неподдерживаемый MIME-тип аудио."
        }
        return plugin.transcribe(audio.copyOf(), mimeType).also {
            require(it.length <= MAX_TRANSCRIPT_CHARS) { "Распознанный текст превышает допустимый размер." }
        }
    }

    fun synthesize(text: String, isWorkConversation: Boolean? = null): VoiceAudio {
        val plugin = requireNotNull(activePlugin()) { "Голосовой модуль выключен или недоступен." }
        require(VoiceCapability.SPEECH_OUTPUT in plugin.descriptor.capabilities) {
            "Голосовой модуль не поддерживает синтез речи."
        }
        require(text.isNotBlank() && text.length <= MAX_SYNTHESIS_CHARS) {
            "Текст для синтеза должен содержать от 1 до 20 000 символов."
        }
        return plugin.synthesize(text, styleFor(isWorkConversation))
    }

    fun styleFor(isWorkConversation: Boolean?): VoiceStyleProfile =
        if (isWorkConversation == false) VoiceStyleProfile.PERSONAL_INFORMAL_ORIGINAL
        else VoiceStyleProfile.WORK_FORMAL_ORIGINAL

    companion object {
        const val MAX_TRANSCRIPT_CHARS = 20_000
        const val MAX_SYNTHESIS_CHARS = 20_000
    }
}
