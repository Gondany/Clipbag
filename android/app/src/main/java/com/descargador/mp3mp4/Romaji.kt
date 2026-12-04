package com.descargador.mp3mp4

import com.atilika.kuromoji.ipadic.Tokenizer

/**
 * Convierte letras en japonés (kanji, hiragana, katakana) a romaji, es decir, con letras latinas
 * que se pueden leer y cantar. Los kanji se leen con el diccionario de Kuromoji (va dentro de la
 * app, funciona sin internet); después cada sonido se escribe en romaji (sistema Hepburn).
 */
object Romaji {
    private val JAPONES = Regex("[\\u3040-\\u30ff\\u3400-\\u4dbf\\u4e00-\\u9fff]")
    private var analizador: Tokenizer? = null

    fun tieneJapones(texto: String) = JAPONES.containsMatchIn(texto)

    /** Llamar fuera del hilo principal (la primera vez tarda un par de segundos en cargar el diccionario). */
    @Synchronized
    fun convertir(texto: String): String {
        if (!tieneJapones(texto)) return texto
        val t = analizador ?: Tokenizer().also { analizador = it }
        return texto.lines().joinToString("\n") { linea(t, it) }
    }

    fun convertir(letra: Letra): Letra = letra.copy(
        texto = convertir(letra.texto),
        lineas = letra.lineas.map { it.copy(texto = convertir(it.texto)) },
    )

    private fun linea(t: Tokenizer, linea: String): String {
        if (!tieneJapones(linea)) return linea
        val sb = StringBuilder()
        for (tok in t.tokenize(linea)) {
            val pos1 = tok.partOfSpeechLevel1 ?: ""
            val pos2 = tok.partOfSpeechLevel2 ?: ""
            val lectura = tok.reading
            // partículas que se escriben de una forma y se dicen de otra
            val pieza = when {
                pos1 == "助詞" && tok.surface == "は" -> "wa"
                pos1 == "助詞" && tok.surface == "へ" -> "e"
                pos1 == "助詞" && tok.surface == "を" -> "o"
                lectura.isNullOrBlank() || lectura == "*" -> kana(tok.surface)
                else -> kana(lectura)
            }
            if (pieza.isBlank()) {
                if (tok.surface.isBlank()) sb.append(' ')
                continue
            }
            // las terminaciones (te, ta, masu, nai…) van pegadas a su palabra: «terashite», «mienai»
            val pegada = pos1 == "助動詞" || pos2 == "接続助詞" || pos2 == "非自立" || pos2 == "接尾"
            val primera = pieza.first()
            if (sb.isNotEmpty() && sb.last() != ' ' && primera.isLetterOrDigit() && !pegada) sb.append(' ')
            sb.append(pieza)
        }
        return sb.toString().replace(Regex(" +"), " ").trim()
    }

    // ------------------------------------------------------------ kana → romaji (Hepburn)
    private val DOBLES = mapOf(
        "キャ" to "kya", "キュ" to "kyu", "キョ" to "kyo", "シャ" to "sha", "シュ" to "shu", "ショ" to "sho",
        "チャ" to "cha", "チュ" to "chu", "チョ" to "cho", "ニャ" to "nya", "ニュ" to "nyu", "ニョ" to "nyo",
        "ヒャ" to "hya", "ヒュ" to "hyu", "ヒョ" to "hyo", "ミャ" to "mya", "ミュ" to "myu", "ミョ" to "myo",
        "リャ" to "rya", "リュ" to "ryu", "リョ" to "ryo", "ギャ" to "gya", "ギュ" to "gyu", "ギョ" to "gyo",
        "ジャ" to "ja", "ジュ" to "ju", "ジョ" to "jo", "ヂャ" to "ja", "ヂュ" to "ju", "ヂョ" to "jo",
        "ビャ" to "bya", "ビュ" to "byu", "ビョ" to "byo", "ピャ" to "pya", "ピュ" to "pyu", "ピョ" to "pyo",
        "シェ" to "she", "チェ" to "che", "ジェ" to "je", "ティ" to "ti", "ディ" to "di", "トゥ" to "tu",
        "ドゥ" to "du", "ファ" to "fa", "フィ" to "fi", "フェ" to "fe", "フォ" to "fo", "ウィ" to "wi",
        "ウェ" to "we", "ウォ" to "wo", "ヴァ" to "va", "ヴィ" to "vi", "ヴェ" to "ve", "ヴォ" to "vo",
        "ツァ" to "tsa", "ツェ" to "tse", "ツォ" to "tso", "イェ" to "ye", "クァ" to "kwa", "グァ" to "gwa",
    )
    private val SIMPLES = mapOf(
        'ア' to "a", 'イ' to "i", 'ウ' to "u", 'エ' to "e", 'オ' to "o",
        'カ' to "ka", 'キ' to "ki", 'ク' to "ku", 'ケ' to "ke", 'コ' to "ko",
        'ガ' to "ga", 'ギ' to "gi", 'グ' to "gu", 'ゲ' to "ge", 'ゴ' to "go",
        'サ' to "sa", 'シ' to "shi", 'ス' to "su", 'セ' to "se", 'ソ' to "so",
        'ザ' to "za", 'ジ' to "ji", 'ズ' to "zu", 'ゼ' to "ze", 'ゾ' to "zo",
        'タ' to "ta", 'チ' to "chi", 'ツ' to "tsu", 'テ' to "te", 'ト' to "to",
        'ダ' to "da", 'ヂ' to "ji", 'ヅ' to "zu", 'デ' to "de", 'ド' to "do",
        'ナ' to "na", 'ニ' to "ni", 'ヌ' to "nu", 'ネ' to "ne", 'ノ' to "no",
        'ハ' to "ha", 'ヒ' to "hi", 'フ' to "fu", 'ヘ' to "he", 'ホ' to "ho",
        'バ' to "ba", 'ビ' to "bi", 'ブ' to "bu", 'ベ' to "be", 'ボ' to "bo",
        'パ' to "pa", 'ピ' to "pi", 'プ' to "pu", 'ペ' to "pe", 'ポ' to "po",
        'マ' to "ma", 'ミ' to "mi", 'ム' to "mu", 'メ' to "me", 'モ' to "mo",
        'ヤ' to "ya", 'ユ' to "yu", 'ヨ' to "yo",
        'ラ' to "ra", 'リ' to "ri", 'ル' to "ru", 'レ' to "re", 'ロ' to "ro",
        'ワ' to "wa", 'ヰ' to "i", 'ヱ' to "e", 'ヲ' to "o", 'ン' to "n", 'ヴ' to "vu",
        'ァ' to "a", 'ィ' to "i", 'ゥ' to "u", 'ェ' to "e", 'ォ' to "o", 'ャ' to "ya", 'ュ' to "yu", 'ョ' to "yo",
        'ヮ' to "wa", 'ヵ' to "ka", 'ヶ' to "ke",
        '、' to ",", '。' to ".", '！' to "!", '？' to "?", '「' to "\"", '」' to "\"", '・' to " ", '　' to " ",
    )

    /** Hiragana y katakana → romaji. Lo que no es kana (letras latinas, números) se deja igual. */
    fun kana(s: String): String {
        // hiragana → katakana (están a 0x60 de distancia)
        val k = buildString { s.forEach { c -> append(if (c in 'ぁ'..'ゖ') c + 0x60 else c) } }
        val sb = StringBuilder()
        var i = 0
        var doblar = false
        while (i < k.length) {
            val c = k[i]
            if (c == 'ッ') { doblar = true; i++; continue }
            if (c == 'ー') {
                sb.lastOrNull { it in "aeiou" }?.let { sb.append(it) }
                i++
                continue
            }
            var r: String? = null
            if (i + 1 < k.length) r = DOBLES[k.substring(i, i + 2)]?.also { i += 2 }
            if (r == null) {
                r = SIMPLES[c] ?: c.toString()
                i++
            }
            if (doblar && r.isNotEmpty() && r[0] !in "aeiou,.!? ") sb.append(if (r.startsWith("ch")) 't' else r[0])
            doblar = false
            sb.append(r)
        }
        return sb.toString().lowercase()
    }
}
