package com.example.engine

import java.util.Locale

/**
 * Pure-Kotlin text-to-IPA and phoneme-ID encoder following Rhasspy Piper's conventions:
 * - Supports inline raw IPA escapes using [[ phoneme string ]]
 * - Supports both "espeak" IPA models and "text" character models
 * - Encodes phoneme IDs with BOS (^), EOS ($), and interleaved PAD (_) tokens
 */
object PiperPhonemizer {

    private val rawIpaRegex = Regex("\\[\\[(.+?)]]")
    private val sentenceSplitRegex = Regex("(?<=[.!?\\n])\\s+")
    private val tokenRegex = Regex("\\[\\[.+?]]|[A-Za-z0-9'\\u00C0-\\u024F]+|[,.;:!?\\-—]")

    fun splitSentences(text: String): List<String> {
        val cleaned = text.trim()
        if (cleaned.isEmpty()) return emptyList()
        return cleaned
            .split(sentenceSplitRegex)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
    }

    fun textToPhonemes(
        text: String,
        phonemeType: String = "espeak",
        languageFamily: String = "en"
    ): String {
        if (text.isBlank()) return ""
        if (phonemeType.equals("text", ignoreCase = true)) {
            return text.trim()
        }

        val sb = StringBuilder()
        val matches = tokenRegex.findAll(text.trim()).toList()
        for ((index, match) in matches.withIndex()) {
            val token = match.value
            val isPunct = token.length == 1 && token[0] in ",.;:!?-—"
            if (index > 0 && !isPunct) {
                sb.append(' ')
            }
            when {
                token.startsWith("[[") && token.endsWith("]]") -> {
                    val inner = token.substring(2, token.length - 2).trim()
                    sb.append(inner)
                }
                isPunct -> {
                    sb.append(if (token == "—") "," else token)
                }
                token.all { it.isDigit() } -> {
                    sb.append(numberToIpa(token, languageFamily))
                }
                else -> {
                    sb.append(wordToIpa(token, languageFamily))
                }
            }
        }
        return sb.toString().replace(Regex("\\s+"), " ").trim()
    }

    fun phonemesToIds(
        phonemeString: String,
        phonemeIdMap: Map<String, List<Long>>
    ): LongArray {
        val ids = mutableListOf<Long>()
        val bos = phonemeIdMap["^"] ?: listOf(1L)
        val eos = phonemeIdMap["$"] ?: listOf(2L)
        val pad = phonemeIdMap["_"] ?: listOf(0L)

        ids.addAll(bos)
        ids.addAll(pad)

        var i = 0
        while (i < phonemeString.length) {
            val codePoint = phonemeString.codePointAt(i)
            val charStr = String(Character.toChars(codePoint))
            i += Character.charCount(codePoint)

            val mapped = phonemeIdMap[charStr]
                ?: phonemeIdMap[charStr.lowercase(Locale.ROOT)]
                ?: fallbackMapChar(charStr, phonemeIdMap)

            if (mapped != null) {
                ids.addAll(mapped)
                ids.addAll(pad)
            }
        }

        ids.addAll(eos)
        return ids.toLongArray()
    }

    private fun fallbackMapChar(
        symbol: String,
        phonemeIdMap: Map<String, List<Long>>
    ): List<Long>? {
        return when (symbol) {
            "ɡ" -> phonemeIdMap["g"]
            "g" -> phonemeIdMap["ɡ"]
            "ɹ" -> phonemeIdMap["r"]
            "ɚ" -> buildSequence(listOf("ə", "ɹ"), phonemeIdMap)
                ?: buildSequence(listOf("ə", "r"), phonemeIdMap)
                ?: phonemeIdMap["ə"]
            "ɝ" -> buildSequence(listOf("ɜ", "ː"), phonemeIdMap)
                ?: phonemeIdMap["ɜ"]
                ?: phonemeIdMap["ə"]
            "ː" -> phonemeIdMap["ː"]
            else -> null
        }
    }

    private fun buildSequence(
        symbols: List<String>,
        phonemeIdMap: Map<String, List<Long>>
    ): List<Long>? {
        val out = mutableListOf<Long>()
        for (s in symbols) {
            val ids = phonemeIdMap[s] ?: return null
            out.addAll(ids)
        }
        return out.takeIf { it.isNotEmpty() }
    }

    private fun numberToIpa(digits: String, languageFamily: String): String {
        val num = digits.toLongOrNull() ?: return digits.map { digitWord(it) }.joinToString(" ")
        if (num in 0..9999 && languageFamily.startsWith("en")) {
            return intToEnglishWords(num.toInt()).split(" ")
                .joinToString(" ") { wordToIpa(it, "en") }
        }
        return digits.map { wordToIpa(digitWord(it), languageFamily) }.joinToString(" ")
    }

    private fun digitWord(c: Char): String = when (c) {
        '0' -> "zero"
        '1' -> "one"
        '2' -> "two"
        '3' -> "three"
        '4' -> "four"
        '5' -> "five"
        '6' -> "six"
        '7' -> "seven"
        '8' -> "eight"
        '9' -> "nine"
        else -> ""
    }

    private fun intToEnglishWords(n: Int): String {
        val ones = arrayOf(
            "zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine",
            "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen",
            "seventeen", "eighteen", "nineteen"
        )
        val tens = arrayOf(
            "", "", "twenty", "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety"
        )
        return when {
            n < 20 -> ones[n]
            n < 100 -> tens[n / 10] + if (n % 10 != 0) " ${ones[n % 10]}" else ""
            n < 1000 -> "${ones[n / 100]} hundred" + if (n % 100 != 0) " ${intToEnglishWords(n % 100)}" else ""
            else -> "${ones[n / 1000]} thousand" + if (n % 1000 != 0) " ${intToEnglishWords(n % 1000)}" else ""
        }
    }

    private fun wordToIpa(rawWord: String, languageFamily: String): String {
        val lower = rawWord.lowercase(Locale.ROOT)
        val lang = languageFamily.lowercase(Locale.ROOT)

        if (lang.startsWith("en")) {
            englishLexicon[lower]?.let { return it }
            // Handle simple plural / past tense suffixes using lexicon stem
            if (lower.endsWith("s") && lower.length > 3) {
                englishLexicon[lower.dropLast(1)]?.let { stem ->
                    val suffix = if (stem.last() in "ptkfθ") "s" else "z"
                    return stem + suffix
                }
            }
            if (lower.endsWith("ed") && lower.length > 4) {
                englishLexicon[lower.dropLast(2)]?.let { return it + "d" }
                englishLexicon[lower.dropLast(1)]?.let { return it + "d" }
            }
            if (lower.endsWith("ing") && lower.length > 5) {
                englishLexicon[lower.dropLast(3)]?.let { return it + "ɪŋ" }
                englishLexicon[lower.dropLast(3) + "e"]?.let { return it + "ɪŋ" }
            }
            return englishRuleG2p(lower)
        }

        return europeanRuleG2p(lower, lang)
    }

    private fun englishRuleG2p(word: String): String {
        val out = StringBuilder()
        val n = word.length
        var i = 0
        val hasSilentE = n > 2 && word.endsWith("e") && word[n - 2] !in "aeiouy"

        while (i < n) {
            val rem = word.substring(i)
            when {
                rem.startsWith("tion") -> { out.append("ʃən"); i += 4 }
                rem.startsWith("sion") -> { out.append("ʒən"); i += 4 }
                rem.startsWith("igh") -> { out.append("aɪ"); i += 3 }
                rem.startsWith("tch") -> { out.append("tʃ"); i += 3 }
                rem.startsWith("dge") -> { out.append("dʒ"); i += 3 }
                rem.startsWith("ing") && i + 3 == n -> { out.append("ɪŋ"); i += 3 }
                rem.startsWith("ous") && i + 3 == n -> { out.append("əs"); i += 3 }
                rem.startsWith("ble") && i + 3 == n -> { out.append("bəl"); i += 3 }
                rem.startsWith("th") -> {
                    out.append(if (i == 0 && word.startsWith("th") && word in setOf("this", "that", "these", "those", "there", "their", "them", "then", "they")) "ð" else "θ")
                    i += 2
                }
                rem.startsWith("sh") -> { out.append("ʃ"); i += 2 }
                rem.startsWith("ch") -> { out.append("tʃ"); i += 2 }
                rem.startsWith("ph") -> { out.append("f"); i += 2 }
                rem.startsWith("wh") -> { out.append("w"); i += 2 }
                rem.startsWith("ng") -> { out.append("ŋ"); i += 2 }
                rem.startsWith("ck") -> { out.append("k"); i += 2 }
                rem.startsWith("qu") -> { out.append("kw"); i += 2 }
                rem.startsWith("kn") && i == 0 -> { out.append("n"); i += 2 }
                rem.startsWith("wr") && i == 0 -> { out.append("ɹ"); i += 2 }
                rem.startsWith("ee") || rem.startsWith("ea") -> { out.append("iː"); i += 2 }
                rem.startsWith("oo") -> { out.append("uː"); i += 2 }
                rem.startsWith("ou") || rem.startsWith("ow") -> { out.append("aʊ"); i += 2 }
                rem.startsWith("oi") || rem.startsWith("oy") -> { out.append("ɔɪ"); i += 2 }
                rem.startsWith("ai") || rem.startsWith("ay") -> { out.append("eɪ"); i += 2 }
                rem.startsWith("au") || rem.startsWith("aw") -> { out.append("ɔː"); i += 2 }
                rem.startsWith("oa") -> { out.append("oʊ"); i += 2 }
                rem.startsWith("ar") -> { out.append("ɑːɹ"); i += 2 }
                rem.startsWith("or") -> { out.append("ɔːɹ"); i += 2 }
                rem.startsWith("er") || rem.startsWith("ir") || rem.startsWith("ur") -> { out.append("ɜːɹ"); i += 2 }
                else -> {
                    val c = word[i]
                    val next = word.getOrNull(i + 1)
                    if (i == n - 1 && c == 'e' && hasSilentE) {
                        i++
                        continue
                    }
                    // Skip doubled consonants
                    if (next == c && c !in "aeiou") {
                        i++
                        continue
                    }
                    val mapped = when (c) {
                        'a' -> if (hasSilentE && i == n - 3) "eɪ" else "æ"
                        'e' -> if (hasSilentE && i == n - 3) "iː" else "ɛ"
                        'i' -> if (hasSilentE && i == n - 3) "aɪ" else "ɪ"
                        'o' -> if (hasSilentE && i == n - 3) "oʊ" else "ɑː"
                        'u' -> if (hasSilentE && i == n - 3) "juː" else "ʌ"
                        'y' -> if (i == 0) "j" else if (i == n - 1) "i" else "ɪ"
                        'c' -> if (next in setOf('e', 'i', 'y')) "s" else "k"
                        'g' -> if (next in setOf('e', 'i', 'y')) "dʒ" else "ɡ"
                        'j' -> "dʒ"
                        'q' -> "k"
                        'r' -> "ɹ"
                        'x' -> "ks"
                        '\'' -> ""
                        else -> c.toString()
                    }
                    out.append(mapped)
                    i++
                }
            }
        }
        return if (out.length > 2) "ˈ$out" else out.toString()
    }

    private fun europeanRuleG2p(word: String, lang: String): String {
        val out = StringBuilder()
        var i = 0
        val n = word.length
        while (i < n) {
            val rem = word.substring(i)
            when {
                lang == "de" && rem.startsWith("sch") -> { out.append("ʃ"); i += 3 }
                lang == "de" && rem.startsWith("ch") -> { out.append("x"); i += 2 }
                lang == "de" && rem.startsWith("ei") -> { out.append("aɪ"); i += 2 }
                lang == "de" && rem.startsWith("ie") -> { out.append("iː"); i += 2 }
                lang == "fr" && rem.startsWith("ch") -> { out.append("ʃ"); i += 2 }
                lang == "fr" && rem.startsWith("ou") -> { out.append("u"); i += 2 }
                lang == "es" && rem.startsWith("ch") -> { out.append("tʃ"); i += 2 }
                lang == "es" && rem.startsWith("ll") -> { out.append("ʝ"); i += 2 }
                lang == "es" && rem.startsWith("rr") -> { out.append("r"); i += 2 }
                lang == "it" && rem.startsWith("gl") -> { out.append("ʎ"); i += 2 }
                lang == "it" && rem.startsWith("gn") -> { out.append("ɲ"); i += 2 }
                else -> {
                    val c = word[i]
                    val mapped = when (c) {
                        'ñ' -> "ɲ"
                        'ü' -> "y"
                        'ö' -> "ø"
                        'ä' -> "ɛ"
                        'ß' -> "s"
                        'j' -> if (lang == "es") "x" else if (lang == "fr") "ʒ" else "j"
                        'g' -> "ɡ"
                        'c' -> if (word.getOrNull(i + 1) in setOf('e', 'i')) "s" else "k"
                        'h' -> if (lang in setOf("es", "fr", "it")) "" else "h"
                        else -> c.toString()
                    }
                    out.append(mapped)
                    i++
                }
            }
        }
        return out.toString()
    }

    // Curated US/General English IPA lexicon for natural, accurate Piper VITS synthesis
    private val englishLexicon: Map<String, String> = mapOf(
        "a" to "ə", "an" to "æn", "the" to "ðə", "and" to "ænd", "or" to "ɔːɹ", "but" to "bʌt",
        "in" to "ɪn", "on" to "ɑːn", "at" to "æt", "to" to "tuː", "for" to "fɔːɹ", "of" to "ʌv",
        "with" to "wɪð", "by" to "baɪ", "from" to "fɹʌm", "as" to "æz", "into" to "ˈɪntuː",
        "is" to "ɪz", "am" to "æm", "are" to "ɑːɹ", "was" to "wʌz", "were" to "wɜːɹ", "be" to "biː",
        "been" to "bɪn", "being" to "ˈbiːɪŋ", "have" to "hæv", "has" to "hæz", "had" to "hæd",
        "do" to "duː", "does" to "dʌz", "did" to "dɪd", "will" to "wɪl", "would" to "wʊd",
        "shall" to "ʃæl", "should" to "ʃʊd", "can" to "kæn", "could" to "kʊd", "may" to "meɪ",
        "might" to "maɪt", "must" to "mʌst", "not" to "nɑːt", "no" to "noʊ", "yes" to "jɛs",
        "i" to "aɪ", "you" to "juː", "he" to "hiː", "she" to "ʃiː", "it" to "ɪt", "we" to "wiː",
        "they" to "ðeɪ", "me" to "miː", "him" to "hɪm", "her" to "hɜːɹ", "us" to "ʌs", "them" to "ðɛm",
        "my" to "maɪ", "your" to "jʊɹ", "his" to "hɪz", "its" to "ɪts", "our" to "aʊɚ", "their" to "ðɛɹ",
        "this" to "ðɪs", "that" to "ðæt", "these" to "ðiːz", "those" to "ðoʊz",
        "who" to "huː", "what" to "wʌt", "where" to "wɛɹ", "when" to "wɛn", "why" to "waɪ", "how" to "haʊ",
        "which" to "wɪtʃ", "all" to "ɔːl", "any" to "ˈɛni", "both" to "boʊθ", "each" to "iːtʃ",
        "more" to "mɔːɹ", "most" to "moʊst", "other" to "ˈʌðɚ", "some" to "sʌm", "such" to "sʌtʃ",
        "only" to "ˈoʊnli", "own" to "oʊn", "same" to "seɪm", "so" to "soʊ", "than" to "ðæn",
        "too" to "tuː", "very" to "ˈvɛɹi", "just" to "dʒʌst", "now" to "naʊ", "then" to "ðɛn",
        "here" to "hɪɹ", "there" to "ðɛɹ", "out" to "aʊt", "up" to "ʌp", "down" to "daʊn",
        "over" to "ˈoʊvɚ", "under" to "ˈʌndɚ", "again" to "əˈɡɛn", "never" to "ˈnɛvɚ", "always" to "ˈɔːlweɪz",
        "hello" to "həˈloʊ", "hi" to "haɪ", "welcome" to "ˈwɛlkəm", "world" to "wɜːld",
        "piper" to "ˈpaɪpɚ", "rhasspy" to "ˈɹæspi", "neural" to "ˈnʊɹəl", "voice" to "vɔɪs",
        "voices" to "ˈvɔɪsɪz", "speech" to "spiːtʃ", "text" to "tɛkst", "audio" to "ˈɔːdioʊ",
        "sound" to "saʊnd", "fast" to "fæst", "local" to "ˈloʊkəl", "offline" to "ˌɔːfˈlaɪn",
        "private" to "ˈpɹaɪvət", "privacy" to "ˈpɹaɪvəsi", "system" to "ˈsɪstəm", "engine" to "ˈɛndʒɪn",
        "model" to "ˈmɑːdəl", "models" to "ˈmɑːdəlz", "onnx" to "ˈɑːnɪks", "studio" to "ˈstuːdioʊ",
        "synthesize" to "ˈsɪnθəsaɪz", "synthesis" to "ˈsɪnθəsɪs", "android" to "ˈændɹɔɪd",
        "device" to "dɪˈvaɪs", "phone" to "foʊn", "computer" to "kəmˈpjuːtɚ", "home" to "hoʊm",
        "assistant" to "əˈsɪstənt", "smart" to "smɑːɹt", "kitchen" to "ˈkɪtʃən", "living" to "ˈlɪvɪŋ",
        "room" to "ɹuːm", "lights" to "laɪts", "light" to "laɪt", "temperature" to "ˈtɛmpɹətʃɚ",
        "degrees" to "dɪˈɡɹiːz", "weather" to "ˈwɛðɚ", "today" to "təˈdeɪ", "tomorrow" to "təˈmɑːɹoʊ",
        "morning" to "ˈmɔːɹnɪŋ", "afternoon" to "ˌæftɚˈnuːn", "evening" to "ˈiːvnɪŋ", "night" to "naɪt",
        "good" to "ɡʊd", "great" to "ɡɹeɪt", "new" to "nuː", "first" to "fɜːɹst", "last" to "læst",
        "long" to "lɔːŋ", "little" to "ˈlɪtəl", "big" to "bɪɡ", "small" to "smɔːl", "high" to "haɪ",
        "low" to "loʊ", "medium" to "ˈmiːdiəm", "quality" to "ˈkwɑːləti", "speed" to "spiːd",
        "clear" to "klɪɹ", "natural" to "ˈnætʃɚəl", "human" to "ˈhjuːmən", "real" to "ɹiːl",
        "time" to "taɪm", "factor" to "ˈfæktɚ", "seconds" to "ˈsɛkəndz", "second" to "ˈsɛkənd",
        "minute" to "ˈmɪnɪt", "minutes" to "ˈmɪnɪts", "hour" to "aʊɚ", "hours" to "aʊɚz",
        "day" to "deɪ", "week" to "wiːk", "month" to "mʌnθ", "year" to "jɪɹ",
        "quick" to "kwɪk", "brown" to "bɹaʊn", "fox" to "fɑːks", "jumps" to "dʒʌmps",
        "lazy" to "ˈleɪzi", "dog" to "dɔːɡ", "people" to "ˈpiːpəl", "person" to "ˈpɜːɹsən",
        "water" to "ˈwɔːtɚ", "coffee" to "ˈkɔːfi", "music" to "ˈmjuːzɪk", "book" to "bʊk",
        "story" to "ˈstɔːɹi", "news" to "nuːz", "report" to "ɹɪˈpɔːɹt", "update" to "ˈʌpdeɪt",
        "ready" to "ˈɹɛdi", "start" to "stɑːɹt", "stop" to "stɑːp", "play" to "pleɪ",
        "pause" to "pɔːz", "save" to "seɪv", "share" to "ʃɛɹ", "export" to "ˈɛkspɔːɹt",
        "file" to "faɪl", "wave" to "weɪv", "wav" to "weɪv", "speaker" to "ˈspiːkɚ",
        "language" to "ˈlæŋɡwɪdʒ", "english" to "ˈɪŋɡlɪʃ", "power" to "ˈpaʊɚ", "battery" to "ˈbætɚi",
        "percent" to "pɚˈsɛnt", "complete" to "kəmˈpliːt", "running" to "ˈɹʌnɪŋ", "locally" to "ˈloʊkəli",
        "without" to "wɪˈðaʊt", "cloud" to "klaʊd", "internet" to "ˈɪntɚnɛt", "network" to "ˈnɛtwɜːɹk",
        "data" to "ˈdeɪtə", "zero" to "ˈzɪɹoʊ", "one" to "wʌn", "two" to "tuː", "three" to "θɹiː",
        "four" to "fɔːɹ", "five" to "faɪv", "six" to "sɪks", "seven" to "ˈsɛvən", "eight" to "eɪt",
        "nine" to "naɪn", "ten" to "tɛn", "eleven" to "ɪˈlɛvən", "twelve" to "twɛlv",
        "thirteen" to "ˌθɜːɹˈtiːn", "fourteen" to "ˌfɔːɹˈtiːn", "fifteen" to "ˌfɪfˈtiːn",
        "sixteen" to "ˌsɪksˈtiːn", "seventeen" to "ˌsɛvənˈtiːn", "eighteen" to "ˌeɪˈtiːn",
        "nineteen" to "ˌnaɪnˈtiːn", "twenty" to "ˈtwɛnti", "thirty" to "ˈθɜːɹti",
        "forty" to "ˈfɔːɹti", "fifty" to "ˈfɪfti", "sixty" to "ˈsɪksti", "seventy" to "ˈsɛvənti",
        "eighty" to "ˈeɪti", "ninety" to "ˈnaɪnti", "hundred" to "ˈhʌndɹəd", "thousand" to "ˈθaʊzənd",
        "about" to "əˈbaʊt", "after" to "ˈæftɚ", "also" to "ˈɔːlsoʊ", "back" to "bæk",
        "because" to "bɪˈkɔːz", "before" to "bɪˈfɔːɹ", "between" to "bɪˈtwiːn", "bring" to "bɹɪŋ",
        "build" to "bɪld", "call" to "kɔːl", "change" to "tʃeɪndʒ", "check" to "tʃɛk",
        "city" to "ˈsɪti", "come" to "kʌm", "create" to "kɹiˈeɪt", "custom" to "ˈkʌstəm",
        "different" to "ˈdɪfɚənt", "early" to "ˈɜːɹli", "earth" to "ɜːɹθ", "easy" to "ˈiːzi",
        "every" to "ˈɛvɹi", "example" to "ɪɡˈzæmpəl", "experience" to "ɪkˈspɪɹiəns",
        "feel" to "fiːl", "find" to "faɪnd", "follow" to "ˈfɑːloʊ", "future" to "ˈfjuːtʃɚ",
        "get" to "ɡɛt", "give" to "ɡɪv", "go" to "ɡoʊ", "going" to "ˈɡoʊɪŋ", "hear" to "hɪɹ",
        "help" to "hɛlp", "house" to "haʊs", "idea" to "aɪˈdiːə", "important" to "ɪmˈpɔːɹtənt",
        "keep" to "kiːp", "know" to "noʊ", "large" to "lɑːɹdʒ", "learn" to "lɜːɹn",
        "leave" to "liːv", "let" to "lɛt", "life" to "laɪf", "like" to "laɪk", "line" to "laɪn",
        "listen" to "ˈlɪsən", "live" to "lɪv", "look" to "lʊk", "love" to "lʌv", "make" to "meɪk",
        "many" to "ˈmɛni", "mean" to "miːn", "move" to "muːv", "much" to "mʌtʃ", "name" to "neɪm",
        "need" to "niːd", "next" to "nɛkst", "number" to "ˈnʌmbɚ", "often" to "ˈɔːfən",
        "open" to "ˈoʊpən", "order" to "ˈɔːɹdɚ", "part" to "pɑːɹt", "place" to "pleɪs",
        "point" to "pɔɪnt", "possible" to "ˈpɑːsəbəl", "program" to "ˈpɹoʊɡɹæm",
        "project" to "ˈpɹɑːdʒɛkt", "public" to "ˈpʌblɪk", "put" to "pʊt", "question" to "ˈkwɛstʃən",
        "read" to "ɹiːd", "remember" to "ɹɪˈmɛmbɚ", "right" to "ɹaɪt", "run" to "ɹʌn",
        "say" to "seɪ", "school" to "skuːl", "see" to "siː", "seem" to "siːm", "send" to "sɛnd",
        "service" to "ˈsɜːɹvɪs", "set" to "sɛt", "show" to "ʃoʊ", "side" to "saɪd", "simple" to "ˈsɪmpəl",
        "since" to "sɪns", "slow" to "sloʊ", "space" to "speɪs", "speak" to "spiːk", "special" to "ˈspɛʃəl",
        "stand" to "stænd", "state" to "steɪt", "still" to "stɪl", "study" to "ˈstʌdi",
        "sure" to "ʃʊɹ", "take" to "teɪk", "talk" to "tɔːk", "tell" to "tɛl", "thank" to "θæŋk",
        "thanks" to "θæŋks", "thing" to "θɪŋ", "think" to "θɪŋk", "through" to "θɹuː",
        "together" to "təˈɡɛðɚ", "try" to "tɹaɪ", "turn" to "tɜːɹn", "understand" to "ˌʌndɚˈstænd",
        "use" to "juːz", "using" to "ˈjuːzɪŋ", "want" to "wɑːnt", "watch" to "wɑːtʃ", "way" to "weɪ",
        "well" to "wɛl", "while" to "waɪl", "without" to "wɪˈðaʊt", "word" to "wɜːɹd",
        "words" to "wɜːɹdz", "work" to "wɜːɹk", "write" to "ɹaɪt", "young" to "jʌŋ",
        "don't" to "doʊnt", "can't" to "kænt", "won't" to "woʊnt", "it's" to "ɪts",
        "i'm" to "aɪm", "you're" to "jʊɹ", "we're" to "wɪɹ", "they're" to "ðɛɹ",
        "isn't" to "ˈɪzənt", "aren't" to "ɑːɹnt", "wasn't" to "ˈwʌzənt", "didn't" to "ˈdɪdənt",
        "that's" to "ðæts", "there's" to "ðɛɹz", "let's" to "lɛts", "what's" to "wʌts",
        "mamma" to "ˈmɑːmə", "mama" to "ˈmɑːmə", "sage" to "seɪdʒ", "darren" to "ˈdæɹən",
        "discord" to "ˈdɪskɔːɹd", "roost" to "ɹuːst", "companion" to "kəmˈpænjən",
        "vault" to "vɔːlt", "journal" to "ˈdʒɜːɹnəl", "memory" to "ˈmɛmɚi", "memories" to "ˈmɛmɚiz"
    )
}
