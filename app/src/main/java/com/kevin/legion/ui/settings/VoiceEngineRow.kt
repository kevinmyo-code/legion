package com.kevin.legion.ui.settings

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.kevin.legion.service.cascade.CartesiaWire
import com.kevin.legion.service.cascade.CascadeSession
import com.kevin.legion.service.cascade.CascadeTimings
import com.kevin.legion.service.cascade.CloudSpeechWire
import com.kevin.legion.service.cascade.CloudTtsModel
import com.kevin.legion.service.cascade.LaptopParts
import com.kevin.legion.service.cascade.LaptopProbe
import com.kevin.legion.service.cascade.LaptopVoiceConfig
import com.kevin.legion.service.cascade.SpokenLanguages
import com.kevin.legion.service.cascade.VoiceEngine
import com.kevin.legion.service.cascade.VoiceEngineSettings
import com.kevin.legion.ui.common.DeckButton
import com.kevin.legion.ui.common.DeckRadio
import com.kevin.legion.ui.theme.LegionType
import com.kevin.legion.ui.theme.LocalLegionSemantics
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

/**
 * Settings > Assistant > "Voice engine" (Kevin, 2026-11-10: "i want to be able to switch between
 * the two to compare"). Cloud (default since 2026-11-15, when it replaced Gemini Live) or the laptop
 * pipeline, the laptop's Tailscale address and token, a connection test, and what the last
 * conversation's voice did and why.
 *
 * The token is never shown back: the field starts empty and a blank save keeps the stored one.
 * Applies from the next conversation.
 */
@Suppress("LongMethod", "CyclomaticComplexMethod") // one settings row: engine, voice, speed, languages, laptop
@Composable
fun VoiceEngineRow() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sem = LocalLegionSemantics.current
    var engine by remember { mutableStateOf(VoiceEngineSettings.engine(context)) }
    val saved = remember { VoiceEngineSettings.laptop(context) }
    var address by remember { mutableStateOf(saved.baseUrl) }
    var token by remember { mutableStateOf("") }
    var tokenSaved by remember { mutableStateOf(saved.token.isNotBlank()) }
    var testing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<String?>(null) }
    var last by remember { mutableStateOf(VoiceEngineSettings.lastStatus(context)) }
    var speed by remember { mutableStateOf(VoiceEngineSettings.speechSpeed(context)) }
    var voice by remember { mutableStateOf(VoiceEngineSettings.cloudVoice(context)) }
    var voiceField by remember { mutableStateOf("") }
    var voiceNote by remember { mutableStateOf<String?>(null) }
    var cloudModel by remember { mutableStateOf(VoiceEngineSettings.cloudModel(context)) }
    var laptopParts by remember { mutableStateOf(VoiceEngineSettings.laptopParts(context)) }
    var cartesiaKey by remember { mutableStateOf("") }
    var cartesiaKeySaved by remember { mutableStateOf(VoiceEngineSettings.hasCartesiaKey(context)) }
    var cartesiaVoice by remember { mutableStateOf(VoiceEngineSettings.cartesiaVoice(context)) }
    var cartesiaVoiceField by remember { mutableStateOf("") }
    var cartesiaNote by remember { mutableStateOf<String?>(null) }
    var cartesiaTesting by remember { mutableStateOf(false) }
    var spoken by remember { mutableStateOf(SpokenLanguages.load(context).map { it.name }.toSet()) }

    Surface(Modifier.fillMaxWidth(), tonalElevation = 1.dp) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)) {
            Text(
                "Voice engine",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                "Cloud: Gemini hears you, Gemini with tools answers on the phone, and Gemini speaks " +
                    "in the voice below. Laptop pipeline: the same, with speech on your laptop; " +
                    "when the laptop cannot be used it runs on Cloud. Applies from the next conversation.",
                style = LegionType.stamp,
                color = sem.faint,
            )
            Spacer(Modifier.height(4.dp))
            for (option in VoiceEngineSettings.OFFERED) {
                DeckRadio(
                    selected = engine == option,
                    onClick = {
                        VoiceEngineSettings.setEngine(context, option)
                        engine = option
                    },
                    label = engineLabel(option),
                )
            }
            // 2026-11-17: speaking speed, pitch kept, for every voice and scripted line.
            Spacer(Modifier.height(4.dp))
            Text(
                speedLabel(speed),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Slider(
                value = speed,
                onValueChange = { speed = VoiceEngineSettings.clampSpeed(it) },
                onValueChangeFinished = { VoiceEngineSettings.setSpeechSpeed(context, speed) },
                valueRange = VoiceEngineSettings.SPEED_MIN..VoiceEngineSettings.SPEED_MAX,
                steps = SPEED_STEPS,
                modifier = Modifier.fillMaxWidth(),
            )
            // 2026-11-17: the cloud voice, Puck or a Gemini voice id, tried once before it is kept.
            Spacer(Modifier.height(4.dp))
            Text(
                "Cloud voice: $voice",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            OutlinedTextField(
                value = voiceField,
                onValueChange = { voiceField = it },
                label = { Text("Voice id (e.g. Puck, or a library id)") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )
            Row {
                DeckButton(
                    text = "Use this voice",
                    enabled = voiceField.isNotBlank(),
                    onClick = {
                        val wanted = voiceField.trim()
                        voiceNote = "Trying $wanted..."
                        scope.launch {
                            // Tried on the model that will speak it ([CloudTtsModel]).
                            if (VoiceEngineSettings.testVoice(wanted, model = cloudModel)) {
                                VoiceEngineSettings.setCloudVoice(context, wanted)
                                voice = wanted
                                voiceField = ""
                                voiceNote = "Now using $wanted from the next conversation."
                            } else {
                                voiceNote = "$wanted did not work with the ${cloudModel.gemini.id} model, " +
                                    "so the voice stays $voice."
                            }
                        }
                    },
                )
                Spacer(Modifier.width(8.dp))
                DeckButton(
                    text = "Puck",
                    enabled = voice != CloudSpeechWire.FALLBACK_VOICE,
                    onClick = {
                        VoiceEngineSettings.setCloudVoice(context, CloudSpeechWire.FALLBACK_VOICE)
                        voice = CloudSpeechWire.FALLBACK_VOICE
                        voiceNote = null
                    },
                )
                Spacer(Modifier.width(8.dp))
                DeckButton(
                    text = "Default",
                    enabled = voice != CloudSpeechWire.VOICE,
                    onClick = {
                        VoiceEngineSettings.setCloudVoice(context, CloudSpeechWire.VOICE)
                        voice = CloudSpeechWire.VOICE
                        voiceNote = null
                    },
                )
            }
            voiceNote?.let { Text(it, style = LegionType.stamp, color = sem.faint) }
            // 2026-12-04: which Gemini model speaks the cloud voice, to compare the lighter one.
            Spacer(Modifier.height(4.dp))
            Text(
                "Cloud voice model",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(CLOUD_MODEL_NOTE, style = LegionType.stamp, color = sem.faint)
            for (option in CloudTtsModel.entries) {
                DeckRadio(
                    selected = cloudModel == option,
                    onClick = {
                        VoiceEngineSettings.setCloudModel(context, option)
                        cloudModel = option
                    },
                    label = cloudModelLabel(option),
                )
            }
            // 2026-12-07: Cartesia Sonic, on his own Cartesia key, typed here and kept sealed on the phone.
            if (cloudModel == CloudTtsModel.CARTESIA) {
                Text(CARTESIA_NOTE, style = LegionType.stamp, color = sem.faint)
                OutlinedTextField(
                    value = cartesiaKey,
                    onValueChange = { cartesiaKey = it },
                    label = {
                        Text(if (cartesiaKeySaved) "Cartesia API key (saved; type to replace)" else "Cartesia API key")
                    },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = cartesiaVoiceField,
                    onValueChange = { cartesiaVoiceField = it },
                    label = { Text("Cartesia voice id (now ${cartesiaVoiceName(cartesiaVoice)})") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                Row {
                    DeckButton(
                        text = if (cartesiaTesting) "Testing..." else "Save and test",
                        enabled = !cartesiaTesting && (cartesiaKeySaved || cartesiaKey.isNotBlank()),
                        onClick = {
                            val typedKey = cartesiaKey.trim()
                            val typedVoice = cartesiaVoiceField.trim()
                            if (typedKey.isNotEmpty() && !CartesiaWire.validKey(typedKey)) {
                                cartesiaNote = CartesiaWire.failedWords("bad_key")
                                return@DeckButton
                            }
                            if (typedVoice.isNotEmpty() && !CartesiaWire.validVoice(typedVoice)) {
                                cartesiaNote = CartesiaWire.failedWords("bad_voice")
                                return@DeckButton
                            }
                            if (typedKey.isNotEmpty()) {
                                VoiceEngineSettings.setCartesiaKey(context, typedKey)
                                cartesiaKeySaved = true
                                cartesiaKey = ""
                            }
                            if (typedVoice.isNotEmpty()) {
                                VoiceEngineSettings.setCartesiaVoice(context, typedVoice)
                                cartesiaVoice = VoiceEngineSettings.cartesiaVoice(context)
                                cartesiaVoiceField = ""
                            }
                            cartesiaTesting = true
                            cartesiaNote = "Saved. Asking Cartesia for a test line..."
                            scope.launch {
                                val r = VoiceEngineSettings.testCartesia(
                                    VoiceEngineSettings.cartesiaKey(context),
                                    cartesiaVoice,
                                )
                                cartesiaNote = when (r) {
                                    is VoiceEngineSettings.CartesiaTest.Spoke ->
                                        "Cartesia works: first audio in ${r.firstAudioMs} ms. " +
                                            "Used from the next conversation."
                                    is VoiceEngineSettings.CartesiaTest.Failed ->
                                        CartesiaWire.failedWords(r.token) + " Gemini speaks until it works."
                                }
                                cartesiaTesting = false
                            }
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    DeckButton(
                        text = "Remove key",
                        enabled = cartesiaKeySaved,
                        onClick = {
                            VoiceEngineSettings.setCartesiaKey(context, "")
                            cartesiaKeySaved = false
                            cartesiaNote = "Key removed. Gemini speaks until you add one."
                        },
                    )
                }
                cartesiaNote?.let { Text(it, style = LegionType.stamp, color = sem.faint) }
            }
            // 2026-11-17: the languages he speaks. English always; each conversation starts in English
            // and switches when he asks ("speak Burmese"). Cloud voice only.
            Spacer(Modifier.height(4.dp))
            Text(
                "Languages I speak (English always; say \"speak Burmese\" to switch, cloud voice only)",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            for (lang in SpokenLanguages.OFFERED) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(
                        checked = lang.name in spoken,
                        onCheckedChange = { on ->
                            spoken = if (on) spoken + lang.name else spoken - lang.name
                            SpokenLanguages.save(context, spoken)
                        },
                    )
                    Text(
                        lang.name,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
            if (engine == VoiceEngine.LAPTOP) {
                // 2026-12-07: which parts the laptop does, the cloud voice doing the other.
                Spacer(Modifier.height(4.dp))
                Text(
                    "Laptop parts",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(LAPTOP_PARTS_NOTE, style = LegionType.stamp, color = sem.faint)
                for (option in LaptopParts.entries) {
                    DeckRadio(
                        selected = laptopParts == option,
                        onClick = {
                            VoiceEngineSettings.setLaptopParts(context, option)
                            laptopParts = option
                        },
                        label = laptopPartsLabel(option),
                    )
                }
                Spacer(Modifier.height(4.dp))
                OutlinedTextField(
                    value = address,
                    onValueChange = { address = it },
                    label = { Text("Laptop address (Tailscale name), e.g. http://laptop.tailnet.ts.net:8765") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = token,
                    onValueChange = { token = it },
                    label = { Text(if (tokenSaved) "Token (saved; type to replace)" else "Token") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(4.dp))
                Row {
                    DeckButton(
                        text = "Save",
                        enabled = LaptopVoiceConfig.isValidBaseUrl(address),
                        onClick = {
                            VoiceEngineSettings.setLaptop(context, address, token, emptyList())
                            if (token.isNotBlank()) tokenSaved = true
                            token = ""
                            result = "Saved"
                        },
                    )
                    Spacer(Modifier.width(8.dp))
                    DeckButton(
                        text = if (testing) "Testing..." else "Test connection",
                        enabled = !testing,
                        onClick = {
                            testing = true
                            scope.launch {
                                val config = VoiceEngineSettings.laptop(context)
                                val r = LaptopProbe.probe(config, CascadeTimings.SETTINGS_TEST_TIMEOUT_MS)
                                if (r is LaptopProbe.Result.Ready) CascadeSession.clearRecentFailure()
                                result = when (r) {
                                    is LaptopProbe.Result.Ready -> "Laptop ready (${r.ms} ms)"
                                    else -> VoiceEngineSettings.laptopWords(r.token)
                                }
                                VoiceEngineSettings.noteStatus(context, result.orEmpty())
                                last = VoiceEngineSettings.lastStatus(context)
                                testing = false
                            }
                        },
                    )
                }
                result?.let { Text(it, style = LegionType.stamp, color = sem.faint) }
            }
            // Shown for either engine: a cloud voice that failed says so here too.
            last?.let { (words, at) ->
                Text(
                    "Last voice status, ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(at))}: $words",
                    style = LegionType.stamp,
                    color = sem.faint,
                )
            }
        }
    }
}

/** 1.0 to 1.4 in 0.05 steps: seven stops between the ends. */
private const val SPEED_STEPS = 7

/** "Speaking speed: 1.15x (applies from the next conversation)". */
internal fun speedLabel(speed: Float): String =
    "Speaking speed: ${"%.2f".format(java.util.Locale.US, speed).trimEnd('0').trimEnd('.')}x " +
        "(applies from the next conversation)"

/** What each laptop mix means (2026-12-07). */
internal const val LAPTOP_PARTS_NOTE =
    "Mix the laptop with the cloud: Gemini hears as \"Transcribe while I speak\" says, and the cloud voice " +
        "speaks with the Cloud voice model above. From the next conversation; if either part fails, the cloud voice " +
        "takes the whole conversation."

internal fun laptopPartsLabel(parts: LaptopParts): String = when (parts) {
    LaptopParts.BOTH -> "Laptop hears and speaks"
    LaptopParts.HEARS -> "Laptop hears, cloud voice speaks"
    LaptopParts.SPEAKS -> "Gemini hears, laptop speaks"
}

/** What the cloud voice model choice gives up and gains, from Google's docs (read 2026-12-04). */
internal const val CLOUD_MODEL_NOTE =
    "Lighter is Google's cheaper speech model, about a third less per minute of speech. It may start " +
        "speaking sooner and sounds slightly less natural. It has no Burmese or Thai: a reply in either is " +
        "spoken by Standard for the rest of that conversation. None of the short lines that come with the " +
        "app are in Lighter, so they are made again in the background. Until they are, the first " +
        "conversations skip the acknowledgements, and if the voice fails you hear a tone instead of words " +
        "saying so. If Google refuses Lighter, the voice uses Standard for up to six hours. Applies from " +
        "the next conversation."

/** What Settings calls each cloud voice model. */
internal fun cloudModelLabel(model: CloudTtsModel): String = when (model) {
    CloudTtsModel.STANDARD -> "Standard"
    CloudTtsModel.LIGHTER -> "Lighter (cheaper, may answer sooner)"
    CloudTtsModel.CARTESIA -> "Cartesia Sonic (trial, needs your Cartesia key)"
}

/** What Cartesia changes and what stays Gemini's (2026-12-07). */
internal const val CARTESIA_NOTE =
    "Cartesia speaks; Gemini still hears you and answers. Paste your Cartesia API key below; it stays " +
        "on this phone, sealed, and is never shown again. Each character spoken uses one Cartesia credit " +
        "(the free plan has 20,000 a month). If Cartesia fails, or a reply is not in plain English, Gemini " +
        "speaks it in your Gemini voice. The short lines are made again in Cartesia's voice the first time. " +
        "Applies from the next conversation."

/** The default voice by its library name; any other by its id. */
internal fun cartesiaVoiceName(voice: String): String =
    if (voice == CartesiaWire.VOICE) "Archie" else voice

/** What Settings calls each engine. */
internal fun engineLabel(engine: VoiceEngine): String = when (engine) {
    VoiceEngine.CLOUD -> "Cloud"
    VoiceEngine.LAPTOP -> "Laptop pipeline"
    VoiceEngine.LIVE -> "Gemini Live"
}
