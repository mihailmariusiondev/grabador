package app.grabador

import java.util.Locale

// The languages of the person's calls: a setting of the phone, sent to the server with each audio and told to Gemini.

/** Most languages one person can pick: what the server accepts in `X-Languages`. */
const val MAX_LANGUAGES = 5

private val CODE = Regex("[a-z]{2,3}")

/** Codes offered in the picker (ISO 639); the names come from the phone, so nothing here is a translation table. A language already chosen is always offered too. */
val LANGUAGE_CHOICES = listOf(
    "es", "en", "ro", "ca", "gl", "eu", "pt", "fr", "it", "de", "nl", "pl", "ru", "uk", "bg", "sq", "ar", "tr", "zh", "hi", "ur", "bn", "ja", "ko", "hu", "cs", "el", "sv", "da", "no", "fi", "lt", "lv", "hr", "sr",
)

/** What the person gets until they choose: the language of the phone. */
fun phoneLanguage(locale: Locale = Locale.getDefault()): String = locale.language.takeIf(CODE::matches) ?: "es"

/** Valid codes only, no repeats, at most [MAX_LANGUAGES]; never empty (the phone's language when nothing is left). */
fun cleanLanguages(codes: List<String>, fallback: String = phoneLanguage()): List<String> =
    codes.map { it.trim().lowercase() }.filter(CODE::matches).distinct().take(MAX_LANGUAGES).ifEmpty { listOf(fallback) }

/** "Español", "Rumano": the name in Spanish, from the phone's own locale data. */
fun languageName(code: String, inLocale: Locale = Locale.forLanguageTag("es")): String =
    Locale.forLanguageTag(code).getDisplayLanguage(inLocale).takeIf { it.isNotEmpty() && it != code }?.replaceFirstChar { it.titlecase(inLocale) } ?: code

/** "Español, Rumano". */
fun languagesText(codes: List<String>) = codes.joinToString(", ") { languageName(it) }

/** The `X-Languages` header value: "es,ro". */
fun languagesHeader(codes: List<String>) = codes.joinToString(",")

/** "Spanish and Romanian", "Spanish, Romanian and English": the names in English for the model. */
private fun englishNames(codes: List<String>): String {
    val names = codes.map { languageName(it, Locale.ENGLISH) }
    return if (names.size == 1) names[0] else names.dropLast(1).joinToString(", ") + " and " + names.last()
}

/** What Gemini is asked: no language is built in, the ones the person speaks are told (measured: this hint stops invented text and garbled mixed phrases). */
fun geminiPrompt(languages: List<String>): String =
    "Transcribe this entire phone call verbatim, from the first second to the last, in the original language(s) as spoken. " +
        "Start a new line at least every 30 seconds with a timestamp [mm:ss]. Do not skip, summarize or translate anything; continue until the audio ends. " +
        "If there is no intelligible speech, output nothing at all; never invent text for silence, music or noise. " +
        "The speakers use ${englishNames(languages)}" + (if (languages.size > 1) ", possibly mixed in the same sentence." else ".")
