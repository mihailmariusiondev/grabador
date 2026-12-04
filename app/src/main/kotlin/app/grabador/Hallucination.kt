package app.grabador

import java.text.Normalizer

/**
 * Phrases Whisper (Workers AI, earlier Groq) invents on quiet or empty audio, taken from its training subtitles: measured 02/12/2026 on a quiet speakerphone call, both engines
 * wrote «Nu uitați să vă abonați la canal», «mulțumesc pentru vizionare», «Subtitrare…», «Субтитры…», «Gracias por ver». Lowercase, no accents; matched on text
 * normalised the same way. One place: add a phrase here when a new one shows up.
 */
val HALLUCINATIONS = listOf(
    "nu uitati sa va abonati", "multumesc pentru vizionare", "multumim pentru vizionare", "subtitrare", "subtitrari", "traducerea si adaptarea",
    "субтитры", "спасибо за просмотр", "продолжение следует",
    "gracias por ver", "gracias por vernos", "suscribete", "no olvides suscribirte", "subtitulos realizados por", "subtitulado por", "amara.org",
    "thanks for watching", "thank you for watching", "subscribe to the channel", "please subscribe", "subtitles by",
)

private fun norm(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}"), "").map { if (it.isLetterOrDigit() || it == '.') it else ' ' }.joinToString("").replace(Regex("\\s+"), " ").trim()

/** Why [text] looks invented (a listed phrase), null when nothing stands out. Advisory: a real call can say these words. A repeated short sentence is not a cue: «Sí.» four times is a person. */
fun hallucination(text: String): String? {
    val t = norm(withoutStamps(text))
    return HALLUCINATIONS.firstOrNull { it in t }
}
