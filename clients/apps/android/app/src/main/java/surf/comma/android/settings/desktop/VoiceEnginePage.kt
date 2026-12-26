package surf.comma.android.settings.desktop

import android.text.InputType
import android.view.View
import android.widget.ImageView
import androidx.core.view.isVisible
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import surf.comma.android.R
import surf.comma.android.settings.ConfirmDialog
import surf.comma.android.settings.SettingsContext
import surf.comma.android.settings.SettingsRow
import surf.comma.android.settings.SettingsSection
import surf.comma.android.settings.color
import surf.comma.android.settings.dp
import surf.comma.android.voice.GeminiKeyProblem
import surf.comma.android.voice.GeminiKeyRefused
import surf.comma.android.voice.GeminiLiveProtocol
import surf.comma.android.voice.GeminiModel
import surf.comma.android.voice.VoiceEngine
import surf.comma.android.voice.VoiceEngineSettings
import surf.comma.android.voice.VoiceEngines

internal fun VoiceEngine.title() = when (this) {
    VoiceEngine.COMMA -> R.string.voice_engine_comma
    VoiceEngine.GEMINI -> R.string.voice_engine_gemini
    VoiceEngine.TRANSCRIBE -> R.string.voice_engine_transcribe
}

/** Settings > Voice > Call engine: what answers a call on this device, and Gemini's key, model, voice and limits. */
internal class VoiceEnginePage(ctx: SettingsContext, shared: WorkspaceScope?, private val engines: VoiceEngines = VoiceEngines.get(ctx.activity),
                               private val changed: () -> Unit = {}) :
    WorkspacePage(ctx, R.string.voice_engine_title, "voice.engine", shared) {
    private var typed = ""
    private var checking = false
    private var models: List<GeminiModel> = emptyList()
    private val choice = SettingsSection(activity, null)
    private val keySection = SettingsSection(activity, activity.getString(R.string.voice_engine_key))
    private val callSection = SettingsSection(activity, activity.getString(R.string.voice_engine_gemini))
    private val keyField = activity.fieldRow(activity.getString(R.string.voice_engine_key),
        InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD) { typed = it; render() }
    private val save = activity.actionRow(activity.getString(R.string.voice_engine_key_save)) { check() }
    private val modelRow = SettingsRow(activity, null, activity.getString(R.string.ds_models_model))
    private val voiceRow = SettingsRow(activity, null, activity.getString(R.string.voice_engine_voice))
    private val languageRow = SettingsRow(activity, null, activity.getString(R.string.voice_engine_language))
    private val share = SwitchRow(activity, activity.getString(R.string.voice_engine_share), activity.getString(R.string.voice_engine_share_detail)) { on ->
        change { it.copy(shareChat = on) }
    }
    private val fallback = SwitchRow(activity, activity.getString(R.string.voice_engine_fallback), activity.getString(R.string.voice_engine_fallback_detail)) { on ->
        change { it.copy(fallback = on) }
    }
    private val transcript = SwitchRow(activity, activity.getString(R.string.voice_engine_save), activity.getString(R.string.voice_engine_save_detail)) { on ->
        change { it.copy(saveTranscript = on) }
    }

    init {
        layout.section(choice, top = 0)
        layout.section(keySection)
        layout.section(callSection)
        loading.isVisible = false
        start()
        // The models the saved key has now; without the network the chosen one stays.
        if (engines.geminiKey.exists) launch {
            val key = withContext(Dispatchers.IO) { engines.geminiKey.read() } ?: return@launch
            try { models = engines.geminiModels(key) } catch (e: GeminiKeyRefused) { say(e.problem) }
            render()
        }
    }

    private fun change(next: (VoiceEngineSettings) -> VoiceEngineSettings) {
        engines.settings = next(engines.settings)
        changed()
        render()
    }

    private fun say(problem: GeminiKeyProblem) {
        scope?.error = PageError.Text(when (problem) {
            GeminiKeyProblem.REJECTED -> R.string.voice_engine_key_bad
            GeminiKeyProblem.QUOTA -> R.string.voice_engine_key_quota
            GeminiKeyProblem.NO_LIVE_MODEL -> R.string.voice_engine_key_no_model
            GeminiKeyProblem.UNREACHABLE -> R.string.voice_engine_key_unreachable
        })
    }

    private fun check() {
        val key = typed.trim()
        if (key.isEmpty() || checking) return
        checking = true
        scope?.error = null
        render()
        launch {
            try {
                models = engines.saveGeminiKey(key)
                keyField.setText("")
            } catch (e: GeminiKeyRefused) { say(e.problem) }
            finally { checking = false }
            changed()
            render()
        }
    }

    override fun render() {
        super.render()
        val chosen = engines.settings
        choice.fill(VoiceEngine.entries.map { engine -> engineRow(engine, engine == chosen.engine) })
        val gemini = chosen.engine == VoiceEngine.GEMINI
        val saved = engines.geminiKey.exists
        keySection.isVisible = gemini
        callSection.isVisible = gemini && saved
        if (!gemini) return
        save.isEnabled = typed.isNotBlank() && !checking
        keySection.fill(if (saved) listOf(activity.infoRow(activity.getString(R.string.ds_models_current_key)).detail(activity.getString(R.string.voice_engine_key_saved)),
            keyField, save, activity.actionRow(activity.getString(R.string.voice_engine_key_remove), destructive = true) {
                ConfirmDialog(activity, activity.getString(R.string.voice_engine_key_remove), "", activity.getString(R.string.voice_engine_key_remove), destructive = true) {
                    engines.removeGeminiKey()
                    models = emptyList()
                    changed()
                    render()
                }.show()
            })
        else listOf(activity.linkRow(activity.getString(R.string.voice_engine_key_get)) { activity.openLink("https://aistudio.google.com/apikey") }, keyField, save))
        keySection.footer(activity.getString(R.string.voice_engine_key_footer))
        if (!saved) return
        val offered = (models + listOfNotNull(chosen.model)).distinctBy { it.id }
        modelRow.choices(offered.map { it.id to it.name }, chosen.model?.id.orEmpty()) { id -> change { it.copy(model = offered.first { model -> model.id == id }) } }
        voiceRow.choices(listOf<Pair<String, CharSequence>>("" to activity.getString(R.string.ds_default)) + GeminiLiveProtocol.VOICES.map { it to it },
            chosen.voice.orEmpty()) { voice -> change { it.copy(voice = voice.ifEmpty { null }) } }
        languageRow.choices(listOf<Pair<String, CharSequence>>("" to activity.getString(R.string.voice_engine_language_auto)) +
            LANGUAGES.map { it to Locale.forLanguageTag(it).let { locale -> locale.getDisplayName(locale) } }, chosen.language.orEmpty()) { language ->
            change { it.copy(language = language.ifEmpty { null }) }
        }
        share.set(chosen.shareChat)
        fallback.set(chosen.fallback)
        transcript.set(chosen.saveTranscript)
        callSection.fill(listOf(modelRow, voiceRow, languageRow, share.row, fallback.row, transcript.row))
    }

    private fun engineRow(engine: VoiceEngine, chosen: Boolean): View {
        val check = ImageView(activity).apply {
            setImageResource(R.drawable.ic_action_check)
            imageTintList = android.content.res.ColorStateList.valueOf(activity.color(R.color.token_bg_brand_solid))
            alpha = if (chosen) 1f else 0f
            layoutParams = android.widget.LinearLayout.LayoutParams(activity.dp(24), activity.dp(24))
        }
        val detail = when (engine) {
            VoiceEngine.COMMA -> R.string.voice_engine_comma_detail
            VoiceEngine.GEMINI -> R.string.voice_engine_gemini_detail
            VoiceEngine.TRANSCRIBE -> R.string.voice_engine_transcribe_detail
        }
        return SettingsRow(activity, null, activity.getString(engine.title())).detail(activity.getString(detail)).trailing(check)
            .onClick { change { it.copy(engine = engine) } }.apply { isSelected = chosen }
    }

    override fun onClose() = keyField.setText("")

    private companion object {
        /** The API takes a BCP-47 tag; these are the ones offered, each in its own words. */
        val LANGUAGES = listOf("en-US", "en-IN", "en-GB", "cmn-CN", "hi-IN", "ur-PK", "es-ES", "fr-FR", "de-DE", "pt-BR", "it-IT", "ja-JP", "ko-KR",
            "ar-EG", "id-ID", "tr-TR", "vi-VN", "th-TH", "ru-RU", "bn-BD")
    }
}
