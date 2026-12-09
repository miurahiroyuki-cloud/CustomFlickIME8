package com.custom.flickime

import android.content.Context

object KanaKanjiConverter {

    private const val PREFS_NAME = "custom_flick_ime_prefs"
    private const val KEY_LEARNED = "learned_candidates_v3"
    private const val KEY_USER_DICT = "user_dictionary_v2"
    private const val KEY_PRESET_SEEDED = "preset_seeded_v17"

    private const val STATE_START = 0
    private const val STATE_CONTENT = 1
    private const val STATE_PARTICLE = 2
    private const val STATE_HONORIFIC = 3
    private const val STATE_DIGIT = 4
    private const val STATE_UNKNOWN = 5
    private const val NUM_STATES = 6

    private data class SegResult(val text: String, val firstClauseEnd: Int)

    private var loaded = false
    private val learnedMap = LinkedHashMap<String, MutableList<String>>()
    private val userDictMap = LinkedHashMap<String, MutableList<String>>()
    private val baseDict = HashMap<String, MutableList<String>>(8500)
    private val prefix1Buckets = HashMap<Char, List<String>>(128)
    private val prefix2Buckets = HashMap<String, List<String>>(2048)

    fun getDictionaryEntryCount(): Int {
        ensureBaseDictBuilt()
        return baseDict.size
    }

    fun getDefaultPresetWordsText(): String = DEFAULT_PRESET_WORDS

    private fun ensureLoaded(context: Context) {
        ensureBaseDictBuilt()
        if (loaded) return
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        learnedMap.clear()
        val rawLearned = prefs.getString(KEY_LEARNED, "") ?: ""
        for (line in rawLearned.split("\n")) {
            val parts = line.split("\t")
            if (parts.size >= 2 && parts[0].isNotEmpty()) {
                learnedMap[parts[0]] = parts.drop(1).filter { it.isNotEmpty() }.toMutableList()
            }
        }

        userDictMap.clear()
        val rawUserDict = prefs.getString(KEY_USER_DICT, "") ?: ""
        for (line in rawUserDict.split("\n")) {
            val parts = line.split("\t")
            if (parts.size >= 2 && parts[0].isNotEmpty() && parts[1].isNotEmpty()) {
                val list = userDictMap.getOrPut(parts[0]) { mutableListOf() }
                if (!list.contains(parts[1])) {
                    list.add(parts[1])
                }
            }
        }

        if (!prefs.getBoolean(KEY_PRESET_SEEDED, false)) {
            var seededAny = false
            for (rawLine in DEFAULT_PRESET_WORDS.split("\n")) {
                val line = rawLine.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split(Regex("[\\t,、　 ]+"), limit = 2)
                if (parts.size == 2) {
                    val r = parts[0].trim()
                    val w = parts[1].trim()
                    if (r.isNotEmpty() && w.isNotEmpty()) {
                        val list = userDictMap.getOrPut(r) { mutableListOf() }
                        if (!list.contains(w)) {
                            list.add(w)
                            seededAny = true
                        }
                    }
                }
            }
            if (seededAny) {
                saveUserDict(context)
            }
            prefs.edit().putBoolean(KEY_PRESET_SEEDED, true).apply()
        }

        loaded = true
    }

    private fun saveLearned(context: Context) {
        val serialized = learnedMap.entries.joinToString("\n") { (k, v) ->
            "$k\t${v.joinToString("\t")}"
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LEARNED, serialized)
            .apply()
    }

    private fun saveUserDict(context: Context) {
        val lines = mutableListOf<String>()
        for ((reading, words) in userDictMap) {
            for (w in words) {
                lines.add("$reading\t$w")
            }
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_USER_DICT, lines.joinToString("\n"))
            .apply()
    }

    fun addUserWord(context: Context, readingRaw: String, wordRaw: String): Boolean {
        ensureLoaded(context)
        val reading = readingRaw.trim()
        val word = wordRaw.trim()
        if (reading.isEmpty() || word.isEmpty()) return false
        val list = userDictMap.getOrPut(reading) { mutableListOf() }
        list.remove(word)
        list.add(0, word)
        saveUserDict(context)
        return true
    }

    fun addBulkUserWords(context: Context, bulkText: String): Int {
        ensureLoaded(context)
        var addedCount = 0
        for (rawLine in bulkText.split("\n")) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(Regex("[\\t,、　 ]+"), limit = 2)
            if (parts.size == 2) {
                val r = parts[0].trim()
                val w = parts[1].trim()
                if (r.isNotEmpty() && w.isNotEmpty()) {
                    val list = userDictMap.getOrPut(r) { mutableListOf() }
                    list.remove(w)
                    list.add(0, w)
                    addedCount++
                }
            }
        }
        if (addedCount > 0) {
            saveUserDict(context)
        }
        return addedCount
    }

    fun removeUserWord(context: Context, reading: String, word: String) {
        ensureLoaded(context)
        val list = userDictMap[reading] ?: return
        list.remove(word)
        if (list.isEmpty()) {
            userDictMap.remove(reading)
        }
        saveUserDict(context)
    }

    fun getUserWords(context: Context): List<Pair<String, String>> {
        ensureLoaded(context)
        val out = mutableListOf<Pair<String, String>>()
        for ((reading, words) in userDictMap) {
            for (w in words) {
                out.add(reading to w)
            }
        }
        return out
    }

    fun clearLearnedHistory(context: Context) {
        ensureLoaded(context)
        learnedMap.clear()
        saveLearned(context)
    }

    fun recordSelection(context: Context, reading: String, chosen: String) {
        ensureLoaded(context)
        if (reading.isEmpty() || chosen.isEmpty()) return
        val list = learnedMap.getOrPut(reading) { mutableListOf() }
        list.remove(chosen)
        list.add(0, chosen)
        if (list.size > 6) {
            list.removeAt(list.lastIndex)
        }
        while (learnedMap.size > 500) {
            val firstKey = learnedMap.keys.firstOrNull() ?: break
            learnedMap.remove(firstKey)
        }
        saveLearned(context)
    }

    fun getFirstClauseLength(context: Context, hiragana: String): Int {
        ensureLoaded(context)
        if (hiragana.length <= 1) return hiragana.length
        val seg = segmentBestPath(hiragana, altIndex = 0)
        return seg.firstClauseEnd.coerceIn(1, hiragana.length)
    }

    fun getCandidates(context: Context, hiragana: String): List<String> {
        ensureLoaded(context)
        if (hiragana.isEmpty()) return emptyList()
        val result = LinkedHashSet<String>()

        // 1. Exact matches (User -> Learned -> Built-in)
        userDictMap[hiragana]?.let { result.addAll(it) }
        learnedMap[hiragana]?.let { result.addAll(it) }
        baseDict[hiragana]?.let { result.addAll(it) }

        // 2. Grammar-aware clause segmentation for multi-char input
        if (hiragana.length >= 2) {
            val primaryClause = segmentBestPath(hiragana, altIndex = 0).text
            if (primaryClause != hiragana) {
                result.add(primaryClause)
            }
            val secondaryClause = segmentBestPath(hiragana, altIndex = 1).text
            if (secondaryClause != hiragana) {
                result.add(secondaryClause)
            }
            val tertiaryClause = segmentBestPath(hiragana, altIndex = 2).text
            if (tertiaryClause != hiragana) {
                result.add(tertiaryClause)
            }
        }

        // 3. Predictive prefix completions (入力途中の文字からリアルタイム予測変換)
        if (hiragana.length in 1..12) {
            collectPrefixPredictions(hiragana, result, maxAdd = 8)
        }

        // 4. Raw Hiragana & Katakana fallbacks
        result.add(hiragana)
        val katakana = toKatakana(hiragana)
        if (katakana != hiragana) {
            result.add(katakana)
        }

        return result.toList()
    }

    private fun collectPrefixPredictions(prefix: String, out: LinkedHashSet<String>, maxAdd: Int) {
        val startSize = out.size

        // Priority A: User dictionary prefix matches
        for ((reading, words) in userDictMap) {
            if (reading.length > prefix.length && reading.startsWith(prefix)) {
                for (w in words) {
                    out.add(w)
                    if (out.size - startSize >= maxAdd) return
                }
            }
        }

        // Priority B: Recently learned prefix matches
        val learnedKeys = learnedMap.keys.toList()
        for (idx in learnedKeys.indices.reversed()) {
            val reading = learnedKeys[idx]
            if (reading.length > prefix.length && reading.startsWith(prefix)) {
                val words = learnedMap[reading] ?: continue
                for (w in words) {
                    out.add(w)
                    if (out.size - startSize >= maxAdd) return
                }
            }
        }

        // Priority C: Built-in dictionary prefix bucket (sorted by reading length ascending)
        val bucket = if (prefix.length >= 2) {
            prefix2Buckets[prefix.substring(0, 2)]
        } else {
            prefix1Buckets[prefix[0]]
        } ?: return

        for (reading in bucket) {
            if (reading.length > prefix.length && reading.startsWith(prefix)) {
                val words = baseDict[reading] ?: continue
                val topWord = words.firstOrNull() ?: continue
                out.add(topWord)
                if (out.size - startSize >= maxAdd) return
            }
        }
    }

    private fun lookupCandidatesForSub(sub: String): Pair<List<String>, Boolean>? {
        val u = userDictMap[sub]
        val l = learnedMap[sub]
        val b = baseDict[sub]
        if (u == null && l == null && b == null) return null
        val isBoosted = (u != null || l != null)
        val merged = LinkedHashSet<String>()
        u?.let { merged.addAll(it) }
        l?.let { merged.addAll(it) }
        b?.let { merged.addAll(it) }
        return merged.toList() to isBoosted
    }

    private fun isAsciiDigits(s: String): Boolean {
        if (s.isEmpty()) return false
        for (c in s) {
            if (c !in '0'..'9') return false
        }
        return true
    }

    private fun isSmallKanaOrProlonged(c: Char): Boolean {
        return c in "ぁぃぅぇぉゃゅょっゎヵヶァィゥェォャュョッヮヵヶー"
    }

    private fun segmentBestPath(input: String, altIndex: Int): SegResult {
        val n = input.length
        val inf = Int.MAX_VALUE / 4
        val dpCost = Array(n + 1) { IntArray(NUM_STATES) { inf } }
        val prevIdx = Array(n + 1) { IntArray(NUM_STATES) { -1 } }
        val prevState = Array(n + 1) { IntArray(NUM_STATES) { -1 } }
        val chosenSeg = Array(n + 1) { arrayOfNulls<String>(NUM_STATES) }
        val prevSegLen = Array(n + 1) { IntArray(NUM_STATES) { 0 } }

        dpCost[0][STATE_START] = 0

        fun relax(fromIdx: Int, fromSt: Int, toIdx: Int, toSt: Int, stepCost: Int, text: String, segLen: Int) {
            val base = dpCost[fromIdx][fromSt]
            if (base >= inf) return
            val candCost = base + stepCost
            if (candCost < dpCost[toIdx][toSt]) {
                dpCost[toIdx][toSt] = candCost
                prevIdx[toIdx][toSt] = fromIdx
                prevState[toIdx][toSt] = fromSt
                chosenSeg[toIdx][toSt] = text
                prevSegLen[toIdx][toSt] = segLen
            }
        }

        for (i in 0 until n) {
            // Never split immediately before a small kana (ゃ, ゅ, ょ, っ, etc.) or prolonged mark (ー)
            if (i > 0 && isSmallKanaOrProlonged(input[i])) {
                continue
            }

            val maxLen = minOf(16, n - i)

            for (len in 1..maxLen) {
                val endIdx = i + len
                // Do not end a segment right before a small kana or prolonged mark
                if (endIdx < n && isSmallKanaOrProlonged(input[endIdx])) {
                    continue
                }
                val sub = input.substring(i, endIdx)

                // 1. ASCII digit sequence
                if (isAsciiDigits(sub)) {
                    for (st in 0 until NUM_STATES) {
                        if (dpCost[i][st] < inf && st != STATE_HONORIFIC) {
                            relax(i, st, endIdx, STATE_DIGIT, 12, sub, len)
                        }
                    }
                }

                // 2. Japanese numeral word (only useful when followed by a counter)
                val jpNum = JAPANESE_NUMERALS[sub]
                if (jpNum != null && endIdx < n) {
                    for (st in 0 until NUM_STATES) {
                        if (dpCost[i][st] < inf && st != STATE_HONORIFIC) {
                            relax(i, st, endIdx, STATE_DIGIT, 18, jpNum, len)
                        }
                    }
                }

                // 3. Honorific prefix ("お", "ご") -> must be followed by a multi-char CONTENT word
                if (len == 1 && (sub == "お" || sub == "ご") && i + 2 <= n) {
                    for (st in listOf(STATE_START, STATE_PARTICLE, STATE_CONTENT)) {
                        if (dpCost[i][st] < inf) {
                            relax(i, st, i + 1, STATE_HONORIFIC, 10, sub, 1)
                        }
                    }
                }

                // 4. Dictionary content word (require len >= 2 in multi-char segmentation to prevent 1-char Kanji fragments)
                if (len >= 2) {
                    val lookup = lookupCandidatesForSub(sub)
                    if (lookup != null) {
                        val (cands, isBoosted) = lookup
                        val word = cands[minOf(altIndex, cands.size - 1)]
                        val baseWordCost = if (len == 2) 16 else maxOf(4, 22 - len * 3)
                        val boostedCost = if (isBoosted) maxOf(2, baseWordCost - 6) else baseWordCost

                        for (st in 0 until NUM_STATES) {
                            if (dpCost[i][st] >= inf) continue
                            if (st == STATE_HONORIFIC) {
                                relax(i, st, endIdx, STATE_CONTENT, boostedCost - 2, word, len)
                            } else {
                                relax(i, st, endIdx, STATE_CONTENT, boostedCost, word, len)
                            }
                        }
                    }
                }

                // 5. Pure grammatical particles & auxiliaries (cannot start at index 0 or follow honorific)
                val partText = PURE_PARTICLES_AND_AUX[sub]
                if (partText != null && i > 0) {
                    val pCost = if (len >= 2) 10 else 12
                    for (st in listOf(STATE_CONTENT, STATE_DIGIT, STATE_PARTICLE, STATE_UNKNOWN)) {
                        if (dpCost[i][st] < inf) {
                            val transPenalty = if (st == STATE_PARTICLE) 3 else 0
                            relax(i, st, endIdx, STATE_PARTICLE, pCost + transPenalty, partText, len)
                        }
                    }
                }

                // 6. Numeric counters (円, 時, 分, 日, 個, 本, 人, 歳, etc.) -> ONLY after STATE_DIGIT
                val counterText = NUMERIC_COUNTERS[sub]
                if (counterText != null && i > 0 && dpCost[i][STATE_DIGIT] < inf) {
                    relax(i, STATE_DIGIT, endIdx, STATE_CONTENT, 9, counterText, len)
                }

                // 7. Honorific/Place suffixes (さん, 様, 駅, 県, 市, 区, 町, 村) -> ONLY after CONTENT of len >= 2
                val suffixText = NAME_AND_PLACE_SUFFIXES[sub]
                if (suffixText != null && i > 0 && dpCost[i][STATE_CONTENT] < inf && prevSegLen[i][STATE_CONTENT] >= 2) {
                    val sCost = if (len >= 2) 13 else 17
                    relax(i, STATE_CONTENT, endIdx, STATE_CONTENT, sCost, suffixText, len)
                }
            }

            // 8. Unknown mora cluster fallback (consumes base char + any following small kana / prolonged mark)
            var clusterEnd = i + 1
            while (clusterEnd < n && isSmallKanaOrProlonged(input[clusterEnd])) {
                clusterEnd++
            }
            val clusterText = input.substring(i, clusterEnd)
            val clusterLen = clusterEnd - i
            for (st in 0 until NUM_STATES) {
                if (dpCost[i][st] >= inf || st == STATE_HONORIFIC) continue
                val unkPenalty = (if (st == STATE_UNKNOWN) 44 else 38) + (clusterLen - 1) * 14
                relax(i, st, clusterEnd, STATE_UNKNOWN, unkPenalty, clusterText, clusterLen)
            }
        }

        // Find best final state (disallow ending on bare STATE_HONORIFIC)
        var bestSt = STATE_CONTENT
        var bestTotal = inf
        for (st in 0 until NUM_STATES) {
            if (st == STATE_HONORIFIC) continue
            if (dpCost[n][st] < bestTotal) {
                bestTotal = dpCost[n][st]
                bestSt = st
            }
        }

        if (bestTotal >= inf) {
            return SegResult(input, input.length)
        }

        val parts = mutableListOf<String>()
        val starts = mutableListOf<Int>()
        val ends = mutableListOf<Int>()
        val states = mutableListOf<Int>()
        var curIdx = n
        var curSt = bestSt
        while (curIdx > 0 && prevIdx[curIdx][curSt] >= 0) {
            val pIdx = prevIdx[curIdx][curSt]
            val pSt = prevState[curIdx][curSt]
            parts.add(chosenSeg[curIdx][curSt] ?: input.substring(pIdx, curIdx))
            starts.add(pIdx)
            ends.add(curIdx)
            states.add(curSt)
            curIdx = pIdx
            curSt = pSt
        }
        parts.reverse()
        starts.reverse()
        ends.reverse()
        states.reverse()

        // Guard against partial "Frankenstein" Kanji conversions on unknown words:
        // If there are unmatched (STATE_UNKNOWN) characters without grammatical particles
        // or if unknown characters dominate the input, keep the original hiragana intact.
        var unknownChars = 0
        var hasParticle = false
        var hasLongKnownWord = false
        for (k in states.indices) {
            val segLen = ends[k] - starts[k]
            when (states[k]) {
                STATE_UNKNOWN -> unknownChars += segLen
                STATE_PARTICLE -> hasParticle = true
                STATE_CONTENT -> if (segLen >= 3) hasLongKnownWord = true
            }
        }
        if (unknownChars > 0) {
            if ((!hasParticle && !hasLongKnownWord) || unknownChars * 2 > n) {
                return SegResult(input, input.length)
            }
        }

        // First clause = initial content/honorific segment + any immediately attached particles/suffixes
        var firstClauseEnd = ends.firstOrNull() ?: n
        for (k in 1 until ends.size) {
            if (states[k] == STATE_PARTICLE) {
                firstClauseEnd = ends[k]
            } else {
                break
            }
        }

        return SegResult(parts.joinToString(""), firstClauseEnd)
    }

    fun toKatakana(hiragana: String): String {
        val sb = StringBuilder(hiragana.length)
        for (ch in hiragana) {
            if (ch in '\u3041'..'\u3096') {
                sb.append((ch.code + 0x60).toChar())
            } else {
                sb.append(ch)
            }
        }
        return sb.toString()
    }

    private fun addEntry(reading: String, vararg words: String) {
        if (reading.isEmpty()) return
        val list = baseDict.getOrPut(reading) { mutableListOf() }
        for (w in words) {
            if (w.isNotEmpty() && !list.contains(w)) {
                list.add(w)
            }
        }
    }

    private fun loadBlock(tsv: String) {
        for (rawLine in tsv.split("\n")) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val tabIdx = line.indexOf('\t')
            if (tabIdx <= 0) continue
            val reading = line.substring(0, tabIdx).trim()
            val cands = line.substring(tabIdx + 1).split(",")
            val list = baseDict.getOrPut(reading) { mutableListOf() }
            for (c in cands) {
                val trimmed = c.trim()
                if (trimmed.isNotEmpty() && !list.contains(trimmed)) {
                    list.add(trimmed)
                }
            }
        }
    }

    private fun ensureBaseDictBuilt() {
        if (baseDict.isNotEmpty()) return
        loadGeneralNounsAndPhrases()
        loadPlacesAndBusiness()
        loadKatakanaWords()
        loadConjugatedVerbs()
        loadConjugatedAdjectives()
        loadCommonPhrasesAndIdioms()
        loadExtraEverydayWords()
        loadMisconversionProneWords()
        loadPresetGeneralAndHardWords()
        loadSingleKanjiPriorityWords()
        loadHomophoneKanjiWords()
        buildPrefixIndex()
    }

    private fun loadSingleKanjiPriorityWords() {
        for (rawLine in SINGLE_KANJI_PRIORITY_TSV.split("\n")) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val tabIdx = line.indexOf('\t')
            if (tabIdx <= 0) continue
            val reading = line.substring(0, tabIdx).trim()
            val cands = line.substring(tabIdx + 1).split(",")
            val list = baseDict.getOrPut(reading) { mutableListOf() }
            for (c in cands.asReversed()) {
                val trimmed = c.trim()
                if (trimmed.isNotEmpty()) {
                    list.remove(trimmed)
                    list.add(0, trimmed)
                }
            }
        }
    }

    private fun loadHomophoneKanjiWords() {
        for (rawLine in HOMOPHONE_KANJI_TSV.split("\n")) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val tabIdx = line.indexOf('\t')
            if (tabIdx <= 0) continue
            val reading = line.substring(0, tabIdx).trim()
            val cands = line.substring(tabIdx + 1).split(",")
            val list = baseDict.getOrPut(reading) { mutableListOf() }
            if (list.isEmpty()) {
                for (c in cands) {
                    val trimmed = c.trim()
                    if (trimmed.isNotEmpty() && !list.contains(trimmed)) {
                        list.add(trimmed)
                    }
                }
            } else {
                for (c in cands) {
                    val trimmed = c.trim()
                    if (trimmed.isNotEmpty() && !list.contains(trimmed)) {
                        list.add(trimmed)
                    }
                }
            }
        }
    }

    private fun loadMisconversionProneWords() {
        loadBlock("""
# 1. 超頻出の同音異義語（ビジネス・日常）
いがい	以外,意外
いがいと	意外と,いがいと
いがいな	意外な
いがいに	以外に,意外に
いじょう	以上,異常,移譲
いじょうに	以上に,異常に
いか	以下,医科,イカ
いこう	以降,意向,移行,遺構
いし	意思,意志,医師,石
いぎ	異議,意義
いどう	移動,異動
いらい	依頼,以来
いりょう	医療,衣料
いんしょう	印象,印章
うんこう	運行,運航
えいせい	衛生,衛星
えんちょう	延長,園長
おうよう	応用,鷹揚
かいしょう	解消,甲斐性
かいてい	改訂,改定,海底
かいとう	回答,解答,解凍
かいふく	回復,快復
かいほう	解放,開放,快方,介抱
かくだい	拡大
かくちょう	拡張
かてい	過程,家庭,仮定,課程
かのう	可能,化膿
かんしょう	鑑賞,干渉,感傷,緩衝
かんしん	関心,感心,歓心
かんせい	完成,歓声,感性,管制,閑静
かんそう	感想,乾燥,完走,換装
かんぺき	完璧
きかい	機械,機会,奇怪
きかん	期間,機関,帰還,基幹,気管
きこう	気候,機構,寄稿,帰港,起工
きじゅん	基準,規準
きせい	規制,帰省,既製,寄生
きたい	期待,機体,気体
きてい	規定,既定
きどう	起動,軌道
きゅうか	休暇,嗅覚
きゅうこう	休校,急行,休講,旧交
きゅうしゅう	吸収,九州
きょうか	強化,教科,許可
きょうかい	協会,教会,境界
きょうこう	強行,強硬,恐慌
きょうじゅ	教授,享受
きょうそう	競争,狂騒,協奏
きょうちょう	強調,協調
きょうどう	共同,協同
きょうゆう	共有,享有
きょうりょく	協力,強力
けいい	経緯,敬意
けいき	景気,契機,計器
けいこう	傾向,携行,蛍光
けっかん	欠陥,血管,月刊
けんとう	検討,見当
けんい	権威,敬意
こうい	好意,行為,厚意,高位,更衣
こうか	効果,高価,硬貨,降下,校歌
こうかい	公開,後悔,航海
こうかん	交換,好感,交歓
こうぎ	講義,抗議,広義
こうけん	貢献,後見
こうこう	高校,孝行,航行
こうこく	広告,抗告
こうさく	工作,交錯,耕作
こうじ	工事,公示,麹
こうじつ	口実,後日
こうしょう	交渉,高尚,公証,考証
こうじょう	向上,工場,口上,恒常
こうせい	構成,校正,更生,厚生,公正,後世
こうそく	高速,拘束,校則
こうたい	交代,交替,後退
こうちょう	好調,校長,紅潮
こうてい	工程,肯定,校庭,行程,皇帝
こうどう	行動,講堂,公道
こうはん	後半,広範,公判
こうひょう	公表,好評,講評
こうりつ	効率,公立
ごうい	合意,強引
こくさい	国際,国債
こじん	個人,故人
こたい	個体,固体,誇大
さいこう	最高,再考,採光
さいしん	最新,細心
さいせい	再生,祭政
さくせい	作成,作製
さんか	参加,酸化,傘下
さんせい	賛成,酸性
しかく	資格,視覚,死角,四角,刺客
しき	式,四季,指揮,士気,死期
しこう	思考,試行,嗜好,施行,志向
しじ	指示,支持,私事
しせい	姿勢,市政,私生活,施政
しせつ	施設,私設,使節
してい	指定,師弟,子弟,私邸
してん	視点,支店,支点
しどう	指導,始動,私道
しゅうかん	週間,習慣,週刊
しゅうしゅう	収集,収拾
しゅうしょく	就職,修飾
しゅうせい	修正,習性,集成
しゅうとく	習得,修得,拾得
しゅうまつ	週末,終末
しゅうりょう	終了,修了
しゅちょう	主張,首長
しょうかい	紹介,照会,商会
しょうがい	障害,生涯,渉外,傷害
しょうけん	証券,商圏
しょうじ	障子,商事,生じ
しょうしゃ	商社,勝者,照射
しょうじゅん	照準,標準
しょうじょう	症状,賞状
しょうじん	精進,小人
しょうしん	昇進,小心,傷心
しょうすう	少数,小数
しょうせつ	小説,小節
しょうたい	招待,正体
しょうちょう	象徴,省庁
しょうてん	焦点,商店,昇天
しょうにん	承認,証人,商人
しょうひん	商品,賞品
しょうぶ	勝負,菖蒲
しょうみ	正味,賞味
しょうめい	証明,照明
しょうらい	将来,招来
しょうれい	奨励,省令
しょくりょう	食料,食糧
しょさい	書斎,所在
しょめい	署名,書名
しんか	進化,深化,真価
しんこう	進行,信仰,振興,親交
しんこく	深刻,申告
しんし	紳士,真摯
しんしょう	心証,身上
しんせい	申請,神聖,新生
しんちょう	慎重,身長,新調
しんてん	進展,新店
しんどう	振動,神童
しんにゅう	侵入,新入,進入
しんねん	新年,信念
しんり	心理,真理,審理
じこ	事故,自己
じこう	事項,時効,時候
じっこう	実行,実効
じょうきょう	状況,上京
じょうじょう	上場,上々,情状
じょうたい	状態,常態
じょうほう	情報,譲歩
じょうむ	常務,乗務
すいせん	推薦,水仙,水洗
すいしょう	推奨,水晶
せいかく	正確,性格
せいこう	成功,精巧,性向
せいさく	制作,製作,政策
せいさん	生産,精算,清算
せいじょう	正常,清浄,性状
せいじん	成人,聖人
せいせい	生成,精製,正々
せいたい	生態,整体,声帯
せいちょう	成長,清聴,整腸
せいど	制度,精度
せいとう	正当,政党,正統
せいふく	制服,征服
せいめい	生命,声明,姓名
せいやく	制約,誓約,成約
せいり	整理,生理,税理
せんたく	選択,洗濯
そうい	相違,創意,総意
そうさ	操作,捜査,走査
そうぞう	想像,創造
たいかい	大会,退会
たいけい	体系,体型,大系
たいこう	対抗,退校,大綱
たいし	大使,大志
たいしょう	対象,対照,対称,大将
たいしょく	退職,退色
たいせい	体制,態勢,大勢,耐性
たいせき	体積,堆積
たいそう	体操,大層
たいちょう	体調,隊長
たいよう	太陽,態様
たんき	短期,短気,単機
たんご	単語,端午
ちゅうい	注意,中位
ちゅうし	中止,注視
ちゅうしゃ	駐車,注射
ちゅうしょう	抽象,中傷
ちゅうしん	中心,忠臣
ちょうせい	調整,調製,町政
ちょうせん	挑戦,朝鮮
つうか	通過,通貨
ていき	定期,提起
ていけい	提携,定型
てきおう	適応,適用
てきかく	的確,適格
てきよう	適用,摘要
てんかい	展開,転回
てんき	天気,転機
てんこう	天候,転校,転向
てんさい	天才,天災,転載
てんしょく	転職,天職
てんとう	点灯,転倒,店頭
てんぷ	添付,天賦
てんぽ	店舗,テンポ
とうか	投下,等価,透過,灯火
とうき	登記,陶器,冬季,投機
とうこう	投稿,登校
とうし	投資,透視,闘志,凍死
とうじ	当時,湯治,冬至
どうい	同意,同位
どうき	動機,同期,動悸
どうこう	同行,動向,瞳孔
どうし	同士,動詞,同志
とくちょう	特徴,特長
はいけい	背景,拝啓
はいしゃ	歯医者,敗者,配車
はいそう	配送,敗走
はいふ	配布,配付
はっこう	発行,発酵,発光
はっしん	発信,発進,発疹
はんえい	反映,繁栄
ひかく	比較,皮革
ひじょう	非常,非情
ひっし	必死,必至
ひょうし	表紙,拍子
ふか	負荷,付加,不可,孵化
ふきゅう	普及,不朽
ふくし	福祉,副詞
ふくしゅう	復習,複習,復讐
ふごう	符号,富豪,不合
ふさい	負債,夫妻,不在
ふしん	不審,不振,不信,普請
ふそく	不足,付則
ふつう	普通,不通
ふっこう	復興,復交
ふりょう	不良,不漁,不猟
ぶんか	文化,分化,文科
ぶんけん	文献,分権
ぶんし	分子,文士
ぶんしょ	文書
ぶんしょう	文章
へいこう	並行,平行,閉口,平衡
へんかん	変換,返還
へんしん	返信,変身
ほうい	方位,包囲
ほうか	放課,放火,法科
ほうこう	方向,芳香,奉公
ほうそう	放送,包装,疱瘡
ほうち	放置,法治,報知
ほうてい	法定,法廷
ほうふ	豊富,抱負
ほかん	保管,補完
ほけん	保険,保健
ほしょう	保証,補償,保障
ほんぶん	本文,本分
ぼうし	防止,帽子
むりょう	無料,無聊
めいしょう	名称,名勝,名将
ゆうい	優位,有意
ゆうこう	有効,友好
ゆうし	融資,有志,雄姿
ゆうせん	優先,有線
ゆうり	有利,有理
ゆうりょう	有料,優良
ようい	用意,容易
よういん	要因,要員
ようき	容器,陽気
ようけん	要件,用件
ようご	用語,擁護
ようし	用紙,要旨,容姿,養子
ようしき	様式,洋式
ようせい	要請,養成,妖精,陽性
ようち	幼稚,用地
ようぼう	要望,容貌
ようりょう	容量,要領
りよう	利用,理容
りょうかい	了解,領海
りょうしゅう	領収,領袖

# 2. 同訓異字の動詞・形容詞（使い分け・送り仮名）
おさめる	納める,収める,治める,修める
おさめます	納めます,収めます,治めます,修めます
おさめた	納めた,収めた,治めた,修めた
はかる	図る,計る,測る,量る,諮る,謀る
はかります	図ります,計ります,測ります,量ります
はかった	図った,計った,測った,量った
かえる	変える,替える,換える,代える,帰る,返る
かえます	変えます,替えます,換えます,代えます,帰ります,返ります
かえた	変えた,替えた,換えた,代えた,帰った,返った
かわる	変わる,替わる,換わる,代わる
かわります	変わります,替わります,換わります,代わります
かわった	変わった,替わった,換わった,代わった
とる	取る,撮る,採る,捕る,執る
とります	取ります,撮ります,採ります,捕ります
とった	取った,撮った,採った,捕った
つくる	作る,造る,創る
つくります	作ります,造ります,創ります
つくった	作った,造った,創った
みる	見る,観る,診る,視る,看る
みます	見ます,観ます,診ます,視ます,看ます
みた	見た,観た,診た,視た,看た
きく	聞く,聴く,効く,利く
ききます	聞きます,聴きます,効きます,利きます
きいた	聞いた,聴いた,効いた,利いた
あう	会う,合う,遭う
あいます	会います,合います,遭います
あった	会った,合った,遭った
あらわす	表す,現す,著す
あらわします	表します,現します,著します
あらわした	表した,現した,著した
あらわれる	表れる,現れる
あらわれます	表れます,現れます
あらわれた	表れた,現れた
おこなう	行う,行なう
おこないます	行います,行ないます
おこなった	行った,行なった
おこたる	怠る
おぎなう	補う
うけたまわる	承る
うけたまわります	承ります
うけたまわりました	承りました
こえる	超える,越える
こえます	超えます,越えます
こえた	超えた,越えた
さがす	探す,捜す
さがします	探します,捜します
さがした	探した,捜した
さす	指す,差す,刺す,射す,注す
さします	指します,差します,刺します,射します
さした	指した,差した,刺した,射した
しめる	占める,閉める,締める,絞める
しめます	占めます,閉めます,締めます,絞めます
しめた	占めた,閉めた,締めた,絞めた
すすめる	進める,勧める,薦める
すすめます	進めます,勧めます,薦めます
すすめた	進めた,勧めた,薦めた
すむ	済む,住む,澄む
すみます	済みます,住みます,澄みます
すんだ	済んだ,住んだ,澄んだ
せめる	攻める,責める
せめます	攻めます,責めます
せめた	攻めた,責めた
そなえる	備える,供える
そなえます	備えます,供えます
そなえた	備えた,供えた
たえる	耐える,絶える,堪える
たえます	耐えます,絶えます,堪えます
たえた	耐えた,絶えた,堪えた
たつ	立つ,建つ,経つ,断つ,絶つ
たちます	立ちます,建ちます,経ちます,断ちます
たった	立った,建った,経った,断った
たてる	立てる,建てる
たてます	立てます,建てます
たてた	立てた,建てた
つぐ	次ぐ,継ぐ,接ぐ,注ぐ
つぎます	次ぎます,継ぎます,接ぎます,注ぎます
ついだ	次いだ,継いだ,接いだ,注いだ
つとめる	勤める,努める,務める
つとめます	勤めます,努めます,務めます
つとめた	勤めた,努めた,務めた
とめる	止める,留める,泊める
とめます	止めます,留めます,泊めます
とめた	止めた,留めた,泊めた
なおす	直す,治す
なおします	直します,治します
なおした	直した,治した
なおる	直る,治る
なおります	直ります,治ります
なおった	直った,治った
なく	泣く,鳴く
なきます	泣きます,鳴きます
ないた	泣いた,鳴いた
のぞむ	望む,臨む
のぞみます	望みます,臨みます
のぞんだ	望んだ,臨んだ
のばす	伸ばす,延ばす
のばします	伸ばします,延ばします
のばした	伸ばした,延ばした
のびる	伸びる,延びる
のびます	伸びます,延びます
のびた	伸びた,延びた
のぼる	登る,上る,昇る
のぼります	登ります,上ります,昇ります
のぼった	登った,上った,昇った
はなす	話す,離す,放す
はなします	話します,離します,放します
はなした	話した,離した,放した
ひく	引く,弾く,惹く,轢く
ひきます	引きます,弾きます,惹きます
ひいた	引いた,弾いた,惹いた
まもる	守る,護る
まもります	守ります,護ります
まもった	守った,護った
まわる	回る,周る
まわります	回ります,周ります
まわった	回った,周った
やぶる	破る,敗る
やぶります	破ります,敗ります
やぶった	破った,敗った
わかれる	別れる,分かれる
わかれます	別れます,分かれます
わかれた	別れた,分かれた
わける	分ける,別ける
わけます	分けます,別けます
わけた	分けた,別けた
かかわる	関わる,係わる
かかわります	関わります,係わります
かかわった	関わった,係わった
あたたかい	暖かい,温かい
あたたかく	暖かく,温かく
あたたかかった	暖かかった,温かかった
あつい	暑い,熱い,厚い
あつく	暑く,熱く,厚く
あつかった	暑かった,熱かった,厚かった
あらい	荒い,粗い
あらく	荒く,粗く
うすい	薄い,淡い
うすく	薄く,淡く
かたい	硬い,固い,堅い
かたく	硬く,固く,堅く
かたかった	硬かった,固かった,堅かった
こわい	怖い,恐い,強い
こわく	怖く,恐く,強く
たかい	高い,尊い,貴い
たかく	高く,尊く,貴く
ながい	長い,永い
ながく	長く,永く
はやい	早い,速い
はやく	早く,速く
はやかった	早かった,速かった
やさしい	優しい,易しい
やさしく	優しく,易しく
やわらかい	柔らかい,軟らかい
やわらかく	柔らかく,軟らかく
よい	良い,善い,好い
よく	良く,善く,好く
よかった	良かった,善かった,好かった

# 3. 誤変換・漢字ミス・補助動詞のひらがな表記定番
いちおう	一応
いちよう	一様,いちよう
いっしょうけんめい	一生懸命,一所懸命
いっしょけんめい	一生懸命,一所懸命
ききいっぱつ	危機一髪
ぜったいぜつめい	絶体絶命
じゅんぷうまんぱん	順風満帆
つじつま	辻褄
ちょうじり	帳尻
あしもと	足元,足下
てもと	手元,手許
みもと	身元,身許
こころもとない	心許ない,心細い
なっとく	納得
ひっとう	筆頭
ふっとう	沸騰
せっとく	説得
抜粋	抜粋
ばっすい	抜粋
きっすい	生粋
いたします	いたします,致します
いただく	いただく,頂く
いただきます	いただきます,頂きます
くださる	くださる,下さる
ください	ください,下さい
おねがいいたします	お願いいたします
よろしくおねがいいたします	よろしくお願いいたします
ごかくにんください	ご確認ください
ごれんらくください	ご連絡ください
ごりょうしょうください	ご了承ください
ごようしゃください	ご容赦ください
ごあんしんください	ご安心ください
ごちゅういください	ご注意ください
ごさんこうまでに	ご参考までに
ごめいわくをおかけします	ご迷惑をおかけします
おてすうをおかけします	お手数をおかけします
おそれいりますが	恐れ入りますが
さしつかえなければ	差し支えなければ
とりいそぎ	取り急ぎ
あらためて	改めて
ひきつづき	引き続き
よろしく	よろしく,宜しく
ぜひ	ぜひ,是非
なお	なお,尚
また	また,又
および	および,及び
ならびに	ならびに,並びに
または	または,又は
もしくは	もしくは,若しくは
ただし	ただし,但し
ちなみに	ちなみに,因みに
すなわち	すなわち,即ち
たとえば	例えば
あらかじめ	予め
ただちに	直ちに
すみやかに	速やかに
ゆるやかに	緩やかに
おだやかに	穏やかに
あざやかに	鮮やかに
こまやかに	細やかに,濃やかに
ひそかに	密かに,窃かに
かすかに	微かに,幽かに
わずかに	僅かに
たしかに	確かに
あきらかに	明らかに
しずかに	静かに
ゆたかに	豊かに
にわかに	俄かに
にぎやかに	賑やかに
はなやかに	華やかに
さわやかに	爽やかに
すこやかに	健やかに
なごやかに	和やかに
かろやかに	軽やかに
はれやかに	晴れやかに
ほがらかに	朗らかに
たからかに	高らかに
きよらかに	清らかに
やすらかに	安らかに
やわらかに	柔らかに
なめらかに	滑らかに
なにげなく	何気なく
さりげなく	さりげなく,然り気なく
まんべんなく	満遍なく
よぎなく	余儀なく
やむをえず	やむを得ず,已むを得ず
おもわず	思わず
しらずしらず	知らず知らず
たえず	絶えず
あいかわらず	相変わらず
にもかかわらず	にもかかわらず,にも関わらず
かまわず	構わず
とわず	問わず
およばず	及ばず
たらず	足らず
しらず	知らず
みずしらず	見ず知らず
        """)
    }

    private fun loadPresetGeneralAndHardWords() {
        for (rawLine in DEFAULT_PRESET_WORDS.split("\n")) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(Regex("[\\t,、　 ]+"), limit = 2)
            if (parts.size == 2) {
                val r = parts[0].trim()
                val w = parts[1].trim()
                if (r.isNotEmpty() && w.isNotEmpty()) {
                    val list = baseDict.getOrPut(r) { mutableListOf() }
                    list.remove(w)
                    list.add(0, w)
                }
            }
        }
    }

    private fun buildPrefixIndex() {
        val b1 = HashMap<Char, MutableList<String>>(128)
        val b2 = HashMap<String, MutableList<String>>(2048)
        for (reading in baseDict.keys) {
            if (reading.length >= 2) {
                b1.getOrPut(reading[0]) { mutableListOf() }.add(reading)
            }
            if (reading.length >= 3) {
                b2.getOrPut(reading.substring(0, 2)) { mutableListOf() }.add(reading)
            }
        }
        prefix1Buckets.clear()
        for ((k, list) in b1) {
            list.sortWith(compareBy<String> { it.length }.thenBy { it })
            prefix1Buckets[k] = list
        }
        prefix2Buckets.clear()
        for ((k, list) in b2) {
            list.sortWith(compareBy<String> { it.length }.thenBy { it })
            prefix2Buckets[k] = list
        }
    }
    private fun loadExtraEverydayWords() {
        loadBlock("""
さいしょ	最初,さいしょ
さいしょに	最初に,さいしょに
さいしょの	最初の,さいしょの
さいしょから	最初から,さいしょから
さいご	最後,最期,さいご
さいごに	最後に,さいごに
さいごの	最後の,さいごの
さいごまで	最後まで,さいごまで
さいこう	最高,再考,さいこう
さいてい	最低,裁定,さいてい
さいしん	最新,細心,さいしん
さいだい	最大,さいだい
さいしょう	最小,最少,さいしょう
さいよう	採用,さいよう
さいかい	再開,再会,最下位,さいかい
さいかくにん	再確認,さいかくにん
いっしょ	一緒,いっしょ
いっしょに	一緒に,いっしょに
いっしょう	一生,いっしょう
いっしょうけんめい	一生懸命,いっしょうけんめい
いっしゅん	一瞬,いっしゅん
いっかい	一回,1回,一階,1階
いちど	一度,1度,いちど
いちばん	一番,1番,いちばん
いっぽう	一方,いっぽう
いっさい	一切,一歳,1歳,いっさい
ほんとう	本当,ほんとう
ほんとうに	本当に,ほんとうに
ほんと	本当,ほんと
ほんとに	本当に,ほんとに
じっさい	実際,じっさい
じっさいに	実際に,じっさいに
ぜんたい	全体,ぜんたい
ぶぶん	部分,ぶぶん
ちゅうしん	中心,ちゅうしん
まわり	周り,回り,まわり
あいだ	間,あいだ
むこう	向こう,無効,むこう
てまえ	手前,てまえ
おく	奥,億,置く,おく
そば	側,そば,蕎麦
よこ	横,よこ
たて	縦,たて
ななめ	斜め,ななめ
まっすぐ	真っ直ぐ,まっすぐ
ひだりがわ	左側,ひだりがわ
みぎがわ	右側,みぎがわ
りょうほう	両方,りょうほう
かたほう	片方,かたほう
ほか	他,外,ほか
ほかの	他の,ほかの
べつ	別,べつ
べつの	別の,べつの
おなじ	同じ,おなじ
ちがう	違う,ちがう
ちがい	違い,ちがい
まちがい	間違い,まちがい
せいかい	正解,せいかい
しつれい	失礼,しつれい
ぶれい	無礼,ぶれい
めいわく	迷惑,めいわく
おせわ	お世話,おせわ
おかげ	おかげ,お陰
おかげさまで	おかげさまで,お陰様で
せい	せい,所為,姓
ため	ため,為
おかげで	おかげで,お陰で
かわり	代わり,変わり,かわり
かわりに	代わりに,かわりに
つぎ	次,つぎ
つぎに	次に,つぎに
つぎの	次の,つぎの
ぜんかい	前回,全開,ぜんかい
こんかい	今回,こんかい
じかい	次回,じかい
とちゅう	途中,とちゅう
とちゅうで	途中で,とちゅうで
おわり	終わり,おわり
はじまり	始まり,はじまり
はじめ	初め,始め,はじめ
はじめに	初めに,始めに,はじめに
まず	まず,先ず
つづき	続き,つづき
けっこん	結婚,けっこん
たんじょうび	誕生日,たんじょうび
おいわい	お祝い,おいわい
おみまい	お見舞い,おみまい
おれい	お礼,おれい
おわび	お詫び,おわび
れんしゅう	練習,れんしゅう
しあい	試合,しあい
たいかい	大会,たいかい
ゆうしょう	優勝,ゆうしょう
きょうりょく	協力,きょうりょく
せきにん	責任,せきにん
ぎむ	義務,ぎむ
けんり	権利,けんり
るーる	ルール
やくわり	役割,やくわり
たんとう	担当,たんとう
たんとうしゃ	担当者,たんとうしゃ
あいて	相手,あいて
じょうし	上司,じょうし
ぶか	部下,ぶか
どうりょう	同僚,どうりょう
せんぱい	先輩,せんぱい
こうはい	後輩,こうはい
なかま	仲間,なかま
ちーむ	チーム
ぐるーぷ	グループ
めんばー	メンバー
りーだー	リーダー
すたっふ	スタッフ
おきゃくさん	お客さん,おきゃくさん
たなか	田中,たなか
すずき	鈴木,すずき
たかはし	高橋,たかはし
いとう	伊藤,いとう
わたなべ	渡辺,渡邊,わたなべ
やまもと	山本,やまもと
なかむら	中村,なかむら
こばやし	小林,こばやし
かとう	加藤,かとう
よしだ	吉田,よしだ
やまだ	山田,やまだ
ささき	佐々木,ささき
まつもと	松本,まつもと
いのうえ	井上,いのうえ
きむら	木村,きむら
しみず	清水,しみず
やまざき	山崎,やまざき
いけだ	池田,いけだ
あべ	阿部,安部,あべ
はしもと	橋本,はしもと
やました	山下,やました
なかじま	中島,なかじま
まえだ	前田,まえだ
ふじた	藤田,ふじた
おがわ	小川,おがわ
ごとう	後藤,ごとう
おかだ	岡田,おかだ
はせがわ	長谷川,はせがわ
むらかみ	村上,むらかみ
こんどう	近藤,こんどう
いしだ	石田,いしだ
さいとう	斎藤,斉藤,齋藤,さいとう
えんどう	遠藤,えんどう
あおき	青木,あおき
ふじい	藤井,ふじい
にしむら	西村,にしむら
ふくだ	福田,ふくだ
おおた	太田,大田,おおた
みうら	三浦,みうら
ふじわら	藤原,ふじわら
まつだ	松田,まつだ
なかがわ	中川,なかがわ
なかの	中野,なかの
はらだ	原田,はらだ
おの	小野,おの
たむら	田村,たむら
たけうち	竹内,たけうち
かねこ	金子,かねこ
わだ	和田,わだ
なかやま	中山,なかやま
うえだ	上田,うえだ
もりた	森田,もりた
こじま	小島,児島,こじま
しばた	柴田,しばた
さかい	酒井,堺,さかい
くどう	工藤,くどう
よこやま	横山,よこやま
みやもと	宮本,みやもと
うちだ	内田,うちだ
たかぎ	高木,たかぎ
あんどう	安藤,あんどう
たにぐち	谷口,たにぐち
おおの	大野,おおの
まるやま	丸山,まるやま
いまい	今井,いまい
こうの	河野,こうの
ふじもと	藤本,ふじもと
むらた	村田,むらた
たけだ	武田,竹田,たけだ
すぎやま	杉山,すぎやま
ますだ	増田,ますだ
すがわら	菅原,すがわら
ひらの	平野,ひらの
こやま	小山,こやま
おおつか	大塚,おおつか
くぼ	久保,くぼ
まつい	松井,まつい
いわさき	岩崎,いわさき
きくち	菊池,菊地,きくち
さの	佐野,さの
すぎもと	杉本,すぎもと
おおにし	大西,おおにし
ふるかわ	古川,ふるかわ
いちかわ	市川,いちかわ
しまだ	島田,しまだ
みずの	水野,みずの
さくら	桜,さくら
うめ	梅,うめ
まつ	松,待つ,まつ
たけ	竹,たけ
いぬ	犬,いぬ
ねこ	猫,ねこ
とり	鳥,とり
むし	虫,無視,むし
まち	街,町,まち
むら	村,むら
みち	道,みち
はし	橋,箸,端
かど	角,門,かど
いりぐち	入り口,入口,いりぐち
でぐち	出口,でぐち
かいだん	階段,かいだん
やね	屋根,やね
かべ	壁,かべ
ゆか	床,ゆか
てんじょう	天井,てんじょう
つくえ	机,つくえ
いす	椅子,いす
ほんだな	本棚,ほんだな
れいぞうこ	冷蔵庫,れいぞうこ
でんしれんじ	電子レンジ,でんしれんじ
せんたくき	洗濯機,せんたくき
そうじき	掃除機,そうじき
けいたい	携帯,けいたい
じゅうでんき	充電器,じゅうでんき
けーぶる	ケーブル
さいと	サイト
ぺーじ	ページ
りんく	リンク
あかうんと	アカウント
ぱすわーど	パスワード
ろぐいん	ログイン
ろぐあうと	ログアウト
めも	メモ
のーと	ノート
ぺん	ペン
えんぴつ	鉛筆,えんぴつ
けしごむ	消しゴム,けしごむ
はさみ	ハサミ,鋏,はさみ
のり	のり,糊,海苔
てーぷ	テープ
ふくろ	袋,ふくろ
はこ	箱,はこ
びん	瓶,便,びん
かん	缶,感,勘,かん
さら	皿,さら
ちゃわん	茶碗,ちゃわん
こっぷ	コップ
すぷーん	スプーン
ふぉーく	フォーク
ないふ	ナイフ
たおる	タオル
せっけん	石鹸,せっけん
しゃんぷー	シャンプー
はぶらし	歯ブラシ,はぶらし
はみがき	歯磨き,はみがき
ふとん	布団,ふとん
まくら	枕,まくら
もうふ	毛布,もうふ
しゃつ	シャツ
ずぼん	ズボン
すかーと	スカート
こーと	コート
じゃけっと	ジャケット
ぼうし	帽子,防止,ぼうし
くつした	靴下,くつした
したぎ	下着,したぎ
みずぎ	水着,みずぎ
きもの	着物,きもの
ゆかた	浴衣,ゆかた
ゆびわ	指輪,ゆびわ
ねっくれす	ネックレス
ぴあす	ピアス
あらし	嵐,あらし
ねつ	熱,ねつ
せき	咳,席,せき
ずつう	頭痛,ずつう
ふくつう	腹痛,ふくつう
いしゃ	医者,いしゃ
かんごし	看護師,かんごし
しんさつ	診察,しんさつ
けんさ	検査,けんさ
ちりょう	治療,ちりょう
しゅじゅつ	手術,しゅじゅつ
にゅういん	入院,にゅういん
たいいん	退院,たいいん
よぼう	予防,よぼう
わくちん	ワクチン
ますく	マスク
しょうどく	消毒,しょうどく
てあらい	手洗い,てあらい
うがい	うがい
だいえっと	ダイエット
すとれす	ストレス
つかれ	疲れ,つかれ
たのしみ	楽しみ,たのしみ
うれしさ	嬉しさ,うれしさ
かなしみ	悲しみ,かなしみ
いかり	怒り,いかり
おどろき	驚き,おどろき
かんどう	感動,かんどう
きたい	期待,きたい
こうかい	後悔,公開,航海,こうかい
はんせい	反省,はんせい
がまん	我慢,がまん
しんぼう	辛抱,しんぼう
ゆうき	勇気,ゆうき
ほこり	誇り,埃,ほこり
ゆめ	夢,ゆめ
みらい	未来,みらい
かこ	過去,かこ
げんざい	現在,げんざい
しゅんかん	瞬間,しゅんかん
えいえん	永遠,えいえん
じんせい	人生,じんせい
にちじょう	日常,にちじょう
しゅうかん	習慣,週間,週刊,しゅうかん
けいけん	経験,けいけん
ちしき	知識,ちしき
ぎじゅつ	技術,ぎじゅつ
のうりょく	能力,のうりょく
さいのう	才能,さいのう
せいちょう	成長,せいちょう
しんぽ	進歩,しんぽ
へんか	変化,へんか
かいぜん	改善,かいぜん
くふう	工夫,くふう
あいであ	アイデア
いけん	意見,いけん
かんがえ	考え,かんがえ
なっとく	納得,なっとく
さんせい	賛成,さんせい
はんたい	反対,はんたい
ぎろん	議論,ぎろん
はなしあい	話し合い,はなしあい
まにあう	間に合う,まにあう
おくれる	遅れる,おくれる
いそぐ	急ぐ,いそぐ
あわてる	慌てる,あわてる
おちつく	落ち着く,おちつく
やすむ	休む,やすむ
ねる	寝る,ねる
おきる	起きる,おきる
たべる	食べる,たべる
のむ	飲む,のむ
あるく	歩く,あるく
はしる	走る,はしる
とまる	止まる,泊まる,とまる
すすむ	進む,すすむ
もどる	戻る,もどる
かえる	帰る,変える,返る,買える,かえる
いく	行く,いく
くる	来る,くる
みる	見る,観る,診る,みる
きく	聞く,聴く,効く,きく
いう	言う,いう
はなす	話す,離す,放す,はなす
かく	書く,描く,かく
よむ	読む,よむ
つくる	作る,創る,造る,つくる
つかう	使う,つかう
かう	買う,飼う,かう
うる	売る,うる
あう	会う,合う,あう
もつ	持つ,もつ
とる	取る,撮る,採る,とる
おくる	送る,贈る,おくる
もらう	貰う,もらう
あげる	上げる,あげる
わたす	渡す,わたす
うけとる	受け取る,うけとる
かりる	借りる,かりる
かす	貸す,かす
かえす	返す,かえす
わすれる	忘れる,わすれる
おぼえる	覚える,おぼえる
おもいだす	思い出す,おもいだす
かんがえる	考える,かんがえる
しる	知る,しる
わかる	分かる,わかる
おしえる	教える,おしえる
ならう	習う,ならう
まなぶ	学ぶ,まなぶ
べんきょうする	勉強する,べんきょうする
はたらく	働く,はたらく
てつだう	手伝う,てつだう
たすける	助ける,たすける
まもる	守る,まもる
しんじる	信じる,しんじる
うたがう	疑う,うたがう
えらぶ	選ぶ,えらぶ
きめる	決める,きめる
はじめる	始める,はじめる
おわる	終わる,おわる
つづける	続ける,つづける
やめる	辞める,止める,やめる
あきらめる	諦める,あきらめる
がんばる	頑張る,がんばる
たのしむ	楽しむ,たのしむ
よろこぶ	喜ぶ,よろこぶ
わらう	笑う,わらう
なく	泣く,なく
おこる	怒る,起こる,おこる
あやまる	謝る,あやまる
ゆるす	許す,ゆるす
ほめる	褒める,ほめる
しかる	叱る,しかる
        """)
    }


    private fun loadGeneralNounsAndPhrases() {
        loadBlock("""
おはよう	おはよう,お早う
おはようございます	おはようございます,お早うございます
こんにちは	こんにちは,今日は
こんばんは	こんばんは,今晩は
おやすみ	おやすみ,お休み
おやすみなさい	おやすみなさい,お休みなさい
ありがとう	ありがとう,有難う
ありがとうございます	ありがとうございます,有難うございます
ありがとうございました	ありがとうございました,有難うございました
すみません	すみません,済みません
ごめんなさい	ごめんなさい,御免なさい
ごめん	ごめん,御免
よろしく	よろしく,宜しく
よろしくお願いします	よろしくお願いします,宜しくお願いします
よろしくお願いいたします	よろしくお願いいたします,宜しくお願いいたします
おねがい	お願い,おねがい
おねがいします	お願いします,おねがいします
おつかれ	お疲れ,おつかれ
おつかれさま	お疲れ様,お疲れさま
おつかれさまです	お疲れ様です,お疲れさまです
おつかれさまでした	お疲れ様でした,お疲れさまでした
おせわになっております	お世話になっております
しょうち	承知,しょうち
しょうちしました	承知しました,承知いたしました
りょうかい	了解,りょうかい
りょうかいです	了解です
だいじょうぶ	大丈夫,だいじょうぶ
だいじょうぶです	大丈夫です
がんばって	頑張って,がんばって
がんばります	頑張ります
おめでとう	おめでとう,御目出度う
おめでとうございます	おめでとうございます,御目出度うございます
ただいま	ただいま,只今
おかえり	おかえり,お帰り
おかえりなさい	おかえりなさい,お帰りなさい
いってきます	行ってきます,いってきます
いってらっしゃい	行ってらっしゃい,いってらっしゃい
いただきます	いただきます,頂きます
ごちそうさま	ごちそうさま,ご馳走様
ごちそうさまでした	ごちそうさまでした,ご馳走様でした
はじめまして	初めまして,はじめまして
ひさしぶり	久しぶり,久し振り
おひさしぶりです	お久しぶりです
きょう	今日,京,強
あした	明日,あした
あす	明日,あす
あさって	明後日,あさって
しあさって	明々後日,しあさって
きのう	昨日,機能
おととい	一昨日,おととい
いま	今,居間
さっき	さっき,先刻
あとで	後で,あとで
のちほど	後ほど,後程
すこし	少し,すこし
ちょっと	ちょっと,一寸
もうすぐ	もうすぐ,もう直ぐ
じかん	時間,次官
じこく	時刻,自国
あさ	朝,麻
ひる	昼,ヒル
ゆうがた	夕方,ゆうがた
よる	夜,寄る
しんや	深夜,しんや
まいあさ	毎朝,まいあさ
まいばん	毎晩,まいばん
まいにち	毎日,まいにち
まいしゅう	毎週,まいしゅう
まいつき	毎月,まいつき
まいとし	毎年,まいとし
まいねん	毎年,まいねん
こんしゅう	今週,今周
らいしゅう	来週,来周
せんしゅう	先週,先周
こんげつ	今月,こんげつ
らいげつ	来月,らいげつ
せんげつ	先月,せんげつ
ことし	今年,ことし
らいねん	来年,らいねん
きょねん	去年,きょねん
さくねん	昨年,さくねん
しゅうまつ	週末,終末
へいじつ	平日,へいじつ
きゅうじつ	休日,きゅうじつ
しゅくじつ	祝日,しゅくじつ
やすみ	休み,やすみ
なつやすみ	夏休み,なつやすみ
ふゆやすみ	冬休み,ふゆやすみ
はるやすみ	春休み,はるやすみ
はる	春,貼る,張る
なつ	夏,なつ
あき	秋,空き
ふゆ	冬,ふゆ
げつようび	月曜日,げつようび
かようび	火曜日,かようび
すいようび	水曜日,すいようび
もくようび	木曜日,もくようび
きんようび	金曜日,きんようび
どようび	土曜日,どようび
にちようび	日曜日,にちようび
わたし	私,わたし
わたくし	私,わたくし
ぼく	僕,ぼく
おれ	俺,おれ
じぶん	自分,じぶん
あなた	あなた,貴方
みんな	みんな,皆
みなさん	皆さん,みなさん
みなさま	皆様,みなさま
ともだち	友達,ともだち
ゆうじん	友人,ゆうじん
しんゆう	親友,しんゆう
かぞく	家族,かぞく
りょうしん	両親,りょうしん
ちち	父,乳
はは	母,はは
おとうさん	お父さん,おとうさん
おかあさん	お母さん,おかあさん
あに	兄,あに
あね	姉,あね
おとうと	弟,おとうと
いもうと	妹,いもうと
こども	子供,子ども
むすこ	息子,むすこ
むすめ	娘,むすめ
おっと	夫,おっと
つま	妻,つま
おくさん	奥さん,おくさん
しゅじん	主人,しゅじん
せんせい	先生,宣誓
せいと	生徒,せいと
がくせい	学生,がくせい
かいしゃいん	会社員,かいしゃいん
しゃいん	社員,しゃいん
ぶちょう	部長,ぶちょう
かちょう	課長,かちょう
しゃちょう	社長,しゃちょう
てんちょう	店長,てんちょう
おきゃくさま	お客様,お客さま
ひと	人,ひと
ひとびと	人々,ひとびと
かた	方,肩,型
なまえ	名前,なまえ
しめい	氏名,使命
みょうじ	苗字,名字
でんわばんごう	電話番号,でんわばんごう
じゅうしょ	住所,じゅうしょ
めーるあどれす	メールアドレス,めーるあどれす
いえ	家,いえ
うち	うち,家,内
かてい	家庭,過程
へや	部屋,へや
げんかん	玄関,げんかん
りびんぐ	リビング,りびんぐ
だいどころ	台所,だいどころ
おふろ	お風呂,おふろ
まど	窓,まど
かぎ	鍵,かぎ
でんき	電気,伝記
すいどう	水道,すいどう
がす	ガス,がす
てんき	天気,転機
てんきよほう	天気予報,てんきよほう
あめ	雨,飴
おおあめ	大雨,おおあめ
はれ	晴れ,はれ
くもり	曇り,くもり
ゆき	雪,行き
かぜ	風,風邪
たいふう	台風,たいふう
かみなり	雷,かみなり
きおん	気温,きおん
しつど	湿度,しつど
そら	空,そら
くも	雲,蜘蛛
たいよう	太陽,たいよう
つき	月,つき
ほし	星,ほし
うみ	海,うみ
やま	山,やま
かわ	川,皮,革
みずうみ	湖,みずうみ
もり	森,盛り
はやし	林,はやし
はな	花,鼻
き	木,気
くさ	草,臭
いし	石,医師,意思
つち	土,つち
ひ	火,日,灯
みず	水,みず
おゆ	お湯,おゆ
こおり	氷,こおり
ごはん	ご飯,ごはん
あさごはん	朝ご飯,朝食
ひるごはん	昼ご飯,昼食
ばんごはん	晩ご飯,夕食
ちょうしょく	朝食,ちょうしょく
ちゅうしょく	昼食,ちゅうしょく
ゆうしょく	夕食,ゆうしょく
しょくじ	食事,しょくじ
りょうり	料理,りょうり
おべんとう	お弁当,おべんとう
おかし	お菓子,おかし
おちゃ	お茶,おちゃ
こうちゃ	紅茶,こうちゃ
ぎゅうにゅう	牛乳,ぎゅうにゅう
おさけ	お酒,おさけ
にく	肉,にく
ぎゅうにく	牛肉,ぎゅうにく
ぶたにく	豚肉,ぶたにく
とりにく	鶏肉,とりにく
さかな	魚,さかな
やさい	野菜,やさい
くだもの	果物,くだもの
たまご	卵,玉子
こめ	米,こめ
むぎ	麦,むぎ
しお	塩,潮
さとう	砂糖,佐藤
しょうゆ	醤油,しょうゆ
みそ	味噌,みそ
あぶら	油,脂
おかね	お金,おかね
げんきん	現金,げんきん
さいふ	財布,さいふ
かばん	鞄,かばん
くつ	靴,くつ
ふく	服,吹く
ようふく	洋服,ようふく
めがね	眼鏡,めがね
とけい	時計,とけい
かさ	傘,かさ
ほん	本,ほん
ざっし	雑誌,ざっし
しんぶん	新聞,しんぶん
てがみ	手紙,てがみ
はがき	葉書,はがき
きって	切手,きって
にもつ	荷物,にもつ
たくはいびん	宅配便,たくはいびん
おくりもの	贈り物,おくりもの
しゃしん	写真,しゃしん
どうが	動画,どうが
おんがく	音楽,おんがく
えいが	映画,えいが
びじゅつ	美術,びじゅつ
うんどう	運動,うんどう
さんぽ	散歩,さんぽ
りょこう	旅行,りょこう
かんこう	観光,かんこう
おんせん	温泉,おんせん
かいもの	買い物,かいもの
そうじ	掃除,そうじ
せんたく	洗濯,選択
べんきょう	勉強,べんきょう
しゅくだい	宿題,しゅくだい
しけん	試験,私見
じゅぎょう	授業,じゅぎょう
けんきゅう	研究,けんきゅう
もじ	文字,もじ
ことば	言葉,ことば
かんじ	漢字,感じ,幹事
ひらがな	ひらがな,平仮名
かたかな	カタカナ,片仮名
えいご	英語,えいご
にほんご	日本語,にほんご
いみ	意味,いみ
りゆう	理由,りゆう
ほうほう	方法,ほうほう
ないよう	内容,ないよう
けっか	結果,けっか
げんいん	原因,げんいん
もくてき	目的,もくてき
もくひょう	目標,もくひょう
けいかく	計画,けいかく
よてい	予定,よてい
やくそく	約束,やくそく
きぼう	希望,きぼう
あんしん	安心,あんしん
しんぱい	心配,しんぱい
ふあん	不安,ふあん
きもち	気持ち,きもち
きぶん	気分,きぶん
たいちょう	体調,たいちょう
けんこう	健康,けんこう
びょうき	病気,びょうき
けが	怪我,けが
くすり	薬,くすり
あたま	頭,あたま
かお	顔,かお
め	目,芽
みみ	耳,みみ
くち	口,くち
は	歯,葉
のど	喉,のど
くび	首,くび
かた	肩,方,型
うで	腕,うで
て	手,て
ゆび	指,ゆび
むね	胸,むね
おなか	お腹,おなか
せなか	背中,せなか
こし	腰,こし
あし	足,脚
ひざ	膝,ひざ
こころ	心,こころ
からだ	体,身体
いのち	命,いのち
せかい	世界,せかい
くに	国,くに
しゃかい	社会,しゃかい
せいかつ	生活,せいかつ
ぶんか	文化,ぶんか
れきし	歴史,れきし
かがく	科学,化学
しぜん	自然,しぜん
かんきょう	環境,かんきょう
あんぜん	安全,あんぜん
きけん	危険,きけん
じこ	事故,自己
じしん	地震,自信
かじ	火事,家事
けいさつ	警察,けいさつ
しょうぼう	消防,しょうぼう
いち	一,1,位置
に	に,二,2
さん	さん,三,3
よん	四,4,よん
し	し,四,市
ご	五,5,後,語
ろく	六,6,ろく
なな	七,7,なな
しち	七,7,しち
はち	八,8,はち
きゅう	九,9,急
く	九,区,苦
じゅう	十,10,重
ひゃく	百,100
せん	千,1000,線
まん	万,10000
ぜんぶ	全部,ぜんぶ
すべて	全て,すべて
みんな	みんな,皆
たくさん	たくさん,沢山
おおぜい	大勢,おおぜい
すこし	少し,すこし
ちょっと	ちょっと,一寸
ぜんぜん	全然,ぜんぜん
まったく	全く,まったく
とても	とても,迚も
すごく	凄く,すごく
たいへん	大変,たいへん
かなり	かなり,可成り
けっこう	結構,けっこう
ちょうど	丁度,ちょうど
だいたい	大体,だいたい
ほぼ	ほぼ,略
おそらく	恐らく,おそらく
たぶん	多分,たぶん
きっと	きっと,屹度
かならず	必ず,かならず
ぜったい	絶対,ぜったい
とくに	特に,とくに
べつに	別に,べつに
じつは	実は,じつは
やはり	やはり,矢張り
やっぱり	やっぱり,矢張り
もちろん	勿論,もちろん
とりあえず	取り敢えず,とりあえず
そろそろ	そろそろ,徐々
ようやく	漸く,ようやく
やっと	やっと,漸と
ついに	遂に,ついに
いきなり	いきなり,行き成り
とつぜん	突然,とつぜん
きゅうに	急に,きゅうに
すぐに	直ぐに,すぐに
すぐ	直ぐ,すぐ
いつも	いつも,何時も
ときどき	時々,ときどき
たまに	たまに,偶に
めったに	滅多に,めったに
ふだん	普段,ふだん
つねに	常に,つねに
ずっと	ずっと,直っと
まだ	まだ,未だ
もう	もう,既に
すでに	既に,すでに
これから	これから,此れから
いままで	今まで,いままで
さいきん	最近,さいきん
このあいだ	この間,此の間
こないだ	こないだ,この間
さきほど	先ほど,先程
これ	これ,此れ
それ	それ,其れ
あれ	あれ,彼れ
どれ	どれ,何れ
この	この,此の
その	その,其の
あの	あの,彼の
どの	どの,何の
ここ	ここ,此処
そこ	そこ,其処
あそこ	あそこ,彼処
どこ	どこ,何処
こちら	こちら,此方
そちら	そちら,其方
あちら	あちら,彼方
どちら	どちら,何方
こっち	こっち,此方
そっち	そっち,其方
あっち	あっち,彼方
どっち	どっち,何方
いつ	いつ,何時
だれ	誰,だれ
どなた	どなた,何方
なに	何,なに
なん	何,なん
なぜ	なぜ,何故
どうして	どうして,如何して
どう	どう,如何
いかが	如何,いかが
どのくらい	どのくらい,どの位
いくら	幾ら,いくら
いくつ	幾つ,いくつ
なぜなら	なぜなら,何故なら
しかし	しかし,然し
だが	だが,然し
けれど	けれど,けれど
けれども	けれども,けれども
でも	でも,然し
だけど	だけど,然し
そして	そして,然して
それから	それから,其れから
それに	それに,其れに
さらに	更に,さらに
また	また,又
または	又は,または
あるいは	或いは,あるいは
もしくは	若しくは,もしくは
つまり	つまり,詰まり
すなわち	即ち,すなわち
たとえば	例えば,たとえば
ちなみに	因みに,ちなみに
ところで	所で,ところで
さて	さて,扨
では	では,それでは
それでは	それでは,其れでは
だから	だから,其れ故
したがって	従って,したがって
そのため	そのため,其の為
なのに	なのに,其れなのに
ただ	ただ,唯,無料
もっとも	最も,尤も
せめて	せめて,攻めて
もし	もし,若し
まんがいち	万が一,まんがいち
        """)
    }

    private fun loadPlacesAndBusiness() {
        loadBlock("""
がっこう	学校,がっこう
しょうがっこう	小学校,しょうがっこう
ちゅうがっこう	中学校,ちゅうがっこう
こうこう	高校,高等学校
だいがく	大学,だいがく
かいしゃ	会社,かいしゃ
ほんしゃ	本社,ほんしゃ
してん	支店,視点
えいぎょうしょ	営業所,えいぎょうしょ
こうじょう	工場,向上
そうこ	倉庫,そうこ
じむしょ	事務所,じむしょ
おふぃす	オフィス,おふぃす
みせ	店,みせ
びょういん	病院,美容院
いいん	医院,委員
やっきょく	薬局,やっきょく
ぎんこう	銀行,ぎんこう
ゆうびんきょく	郵便局,ゆうびんきょく
やくしょ	役所,やくしょ
しやくしょ	市役所,しやくしょ
けんちょう	県庁,けんちょう
としょかん	図書館,としょかん
びじゅつかん	美術館,びじゅつかん
はくぶつかん	博物館,はくぶつかん
こうえん	公園,公演,講演
えき	駅,液
くうこう	空港,くうこう
みなと	港,みなと
どうろ	道路,どうろ
こうそくどうろ	高速道路,こうそくどうろ
ちゅうしゃじょう	駐車場,ちゅうしゃじょう
でんしゃ	電車,でんしゃ
しんかんせん	新幹線,しんかんせん
ちかてつ	地下鉄,ちかてつ
くるま	車,くるま
じどうしゃ	自動車,じどうしゃ
じてんしゃ	自転車,じてんしゃ
ひこうき	飛行機,ひこうき
ふね	船,舟
ばしょ	場所,ばしょ
ちず	地図,ちず
ほうこう	方向,ほうこう
みぎ	右,みぎ
ひだり	左,ひだり
まえ	前,まえ
うしろ	後ろ,うしろ
うえ	上,うえ
した	下,した
なか	中,仲
そと	外,そと
となり	隣,となり
ちかく	近く,知覚
とおく	遠く,とおく
きた	北,来た
みなみ	南,みなみ
ひがし	東,ひがし
にし	西,にし
にほん	日本,二本
にっぽん	日本,にっぽん
ほっかいどう	北海道,ほっかいどう
あおもり	青森,あおもり
いわて	岩手,いわて
みやぎ	宮城,みやぎ
せんだい	仙台,せんだい
あきた	秋田,あきた
やまがた	山形,やまがた
ふくしま	福島,ふくしま
いばらき	茨城,いばらき
いばらきけん	茨城県,いばらきけん
こが	古河,こが
こがし	古河市,こがし
みと	水戸,みと
つくば	つくば,筑波
とちぎ	栃木,とちぎ
うつのみや	宇都宮,うつのみや
ぐんま	群馬,ぐんま
さいたま	埼玉,さいたま
ちば	千葉,ちば
とうきょう	東京,とうきょう
とうきょうと	東京都,とうきょうと
しんじゅく	新宿,しんじゅく
しぶや	渋谷,しぶや
いけぶくろ	池袋,いけぶくろ
ぎんざ	銀座,ぎんざ
あきはばら	秋葉原,あきはばら
うえの	上野,うえの
しながわ	品川,しながわ
かながわ	神奈川,かながわ
よこはま	横浜,よこはま
かわさき	川崎,かわさき
にいがた	新潟,にいがた
とやま	富山,とやま
いしかわ	石川,いしかわ
かなざわ	金沢,かなざわ
ふくい	福井,ふくい
やまなし	山梨,やまなし
ながの	長野,ながの
ぎふ	岐阜,ぎふ
しずおか	静岡,しずおか
あいち	愛知,あいち
なごや	名古屋,なごや
みえ	三重,みえ
しが	滋賀,しが
きょうと	京都,きょうと
おおさか	大阪,おおさか
おおさかふ	大阪府,おおさかふ
うめだ	梅田,うめだ
なんば	難波,なんば
ひょうご	兵庫,ひょうご
こうべ	神戸,こうべ
なら	奈良,なら
わかやま	和歌山,わかやま
とっとり	鳥取,とっとり
しまね	島根,しまね
おかやま	岡山,おかやま
ひろしま	広島,ひろしま
やまぐち	山口,やまぐち
とくしま	徳島,とくしま
かがわ	香川,かがわ
えひめ	愛媛,えひめ
こうち	高知,こうち
ふくおか	福岡,ふくおか
はかた	博多,はかた
さが	佐賀,さが
ながさき	長崎,ながさき
くまもと	熊本,くまもと
おおいた	大分,おおいた
みやざき	宮崎,みやざき
かごしま	鹿児島,かごしま
おきなわ	沖縄,おきなわ
しごと	仕事,しごと
ぎょうむ	業務,ぎょうむ
さぎょう	作業,さぎょう
かいぎ	会議,かいぎ
うちあわせ	打ち合わせ,打合せ
しょうだん	商談,しょうだん
えいぎょう	営業,えいぎょう
はんばい	販売,はんばい
こうにゅう	購入,こうにゅう
ちゅうもん	注文,ちゅうもん
よやく	予約,よやく
けいやく	契約,けいやく
せいきゅう	請求,せいきゅう
しはらい	支払い,支払
ふりこみ	振込,振り込み
りょうしゅうしょ	領収書,りょうしゅうしょ
みつもり	見積もり,見積
のうひん	納品,のうひん
はっそう	発送,発想
はいそう	配送,はいそう
うけとり	受け取り,受取
へんぴん	返品,へんぴん
こうかん	交換,好感
しゅうり	修理,しゅうり
れんらく	連絡,れんらく
ほうこく	報告,ほうこく
そうだん	相談,そうだん
かくにん	確認,かくにん
せつめい	説明,せつめい
あんない	案内,あんない
しょうかい	紹介,照会
しつもん	質問,しつもん
かいとう	回答,解答
へんしん	返信,変身
そうしん	送信,そうしん
じゅしん	受信,じゅしん
でんわ	電話,でんわ
つうわ	通話,つうわ
じゅんび	準備,じゅんび
かいし	開始,かいし
しゅうりょう	終了,しゅうりょう
かんりょう	完了,かんりょう
ちゅうし	中止,ちゅうし
えんき	延期,演技
へんこう	変更,へんこう
しゅうせい	修正,しゅうせい
ついか	追加,ついか
さくじょ	削除,さくじょ
こうしん	更新,行進
ほぞん	保存,ほぞん
せってい	設定,せってい
とうろく	登録,とうろく
けんさく	検索,けんさく
にゅうりょく	入力,にゅうりょく
へんかん	変換,返還
かくてい	確定,かくてい
せんたく	選択,洗濯
けってい	決定,けってい
しょうにん	承認,証人
きょか	許可,きょか
きんし	禁止,きんし
ちゅうい	注意,ちゅうい
たいおう	対応,たいおう
かいけつ	解決,かいけつ
もんだい	問題,もんだい
かだい	課題,かだい
ひつよう	必要,ひつよう
ふよう	不要,ふよう
じゅうよう	重要,じゅうよう
たいせつ	大切,たいせつ
だいじ	大事,だいじ
しりょう	資料,飼料
しょるい	書類,しょるい
ほうこくしょ	報告書,ほうこくしょ
ぎじろく	議事録,ぎじろく
めいし	名刺,名詞
いんさつ	印刷,いんさつ
がめん	画面,がめん
でんげん	電源,でんげん
じゅうでん	充電,じゅうでん
さいきどう	再起動,さいきどう
つうしん	通信,つうしん
せつぞく	接続,せつぞく
あんしょうばんごう	暗証番号,あんしょうばんごう
        """)
    }

    private fun loadKatakanaWords() {
        loadBlock("""
すまほ	スマホ
すまーとふぉん	スマートフォン
ぱそこん	パソコン
のーとぱそこん	ノートパソコン
たぶれっと	タブレット
あぷり	アプリ
しすてむ	システム
でーた	データ
ふぁいる	ファイル
ふぉるだ	フォルダ
だうんろーど	ダウンロード
いんすとーる	インストール
あっぷろーど	アップロード
あっぷでーと	アップデート
いんたーねっと	インターネット
わいふぁい	Wi-Fi,ワイファイ
ぶるーとぅーす	Bluetooth,ブルートゥース
めーる	メール
めっせーじ	メッセージ
ちゃっと	チャット
らいん	LINE,ライン
すけじゅーる	スケジュール
かれんだー	カレンダー
みーてぃんぐ	ミーティング
ぷろじぇくと	プロジェクト
ぷれぜん	プレゼン
こぴー	コピー
ぺーすと	ペースト
くりっぷぼーど	クリップボード
ばってりー	バッテリー
かめら	カメラ
びでお	ビデオ
てれび	テレビ
らじお	ラジオ
にゅーす	ニュース
すぽーつ	スポーツ
さっかー	サッカー
やきゅう	野球
てにす	テニス
ごるふ	ゴルフ
ほてる	ホテル
れすとらん	レストラン
かふぇ	カフェ
こんびに	コンビニ
すーぱー	スーパー
でぱーと	デパート
えれべーたー	エレベーター
えすかれーたー	エスカレーター
えあこん	エアコン
といれ	トイレ
べっど	ベッド
てーぶる	テーブル
そふぁ	ソファ
どあ	ドア
ぱん	パン
こーひー	コーヒー,珈琲
じゅーす	ジュース
みるく	ミルク
びーる	ビール
わいん	ワイン
らーめん	ラーメン
かれー	カレー
はんばーぐ	ハンバーグ
すてーき	ステーキ
さらだ	サラダ
けーき	ケーキ
ちょこれーと	チョコレート
あいすくりーむ	アイスクリーム
あいす	アイス
ふるーつ	フルーツ
ばなな	バナナ
りんご	リンゴ,林檎
おれんじ	オレンジ
いちご	イチゴ,苺
れもん	レモン
とまと	トマト
きゃべつ	キャベツ
れたす	レタス
ぽてと	ポテト
ちきん	チキン
ぽーく	ポーク
びーふ	ビーフ
さーもん	サーモン
まぐろ	マグロ,鮪
えび	エビ,海老
かに	カニ,蟹
ちーず	チーズ
ばたー	バター
よーぐると	ヨーグルト
さんどいっち	サンドイッチ
ぴざ	ピザ
ぱすた	パスタ
すーぷ	スープ
そーす	ソース
まよねーず	マヨネーズ
けちゃっぷ	ケチャップ
ちけっと	チケット
ぱすぽーと	パスポート
くれじっとかーど	クレジットカード
かーど	カード
ぽいんと	ポイント
くーぽん	クーポン
せーる	セール
ぷれぜんと	プレゼント
ぎふと	ギフト
いべんと	イベント
ぱーてぃー	パーティー
くりすます	クリスマス
はろうぃん	ハロウィン
ばれんたいん	バレンタイン
ごーるでんうぃーく	ゴールデンウィーク
        """)
    }

    private enum class VerbType {
        ICHIDAN, GODAN_K, GODAN_G, GODAN_S, GODAN_T, GODAN_N, GODAN_B, GODAN_M, GODAN_R, GODAN_W, SURU, KURU
    }

    private fun registerVerb(kanaStem: String, kanjiStem: String, type: VerbType) {
        when (type) {
            VerbType.ICHIDAN -> {
                addEntry(kanaStem + "る", kanjiStem + "る")
                addEntry(kanaStem + "ます", kanjiStem + "ます")
                addEntry(kanaStem + "ました", kanjiStem + "ました")
                addEntry(kanaStem + "ません", kanjiStem + "ません")
                addEntry(kanaStem + "ない", kanjiStem + "ない")
                addEntry(kanaStem + "なかった", kanjiStem + "なかった")
                addEntry(kanaStem + "た", kanjiStem + "た")
                addEntry(kanaStem + "て", kanjiStem + "て")
                addEntry(kanaStem + "てる", kanjiStem + "てる")
                addEntry(kanaStem + "ている", kanjiStem + "ている")
                addEntry(kanaStem + "ています", kanjiStem + "ています")
                addEntry(kanaStem + "てます", kanjiStem + "てます")
                addEntry(kanaStem + "たい", kanjiStem + "たい")
                addEntry(kanaStem + "たかった", kanjiStem + "たかった")
                addEntry(kanaStem + "られる", kanjiStem + "られる")
                addEntry(kanaStem + "られない", kanjiStem + "られない")
                addEntry(kanaStem + "よう", kanjiStem + "よう")
                addEntry(kanaStem + "れば", kanjiStem + "れば")
                addEntry(kanaStem + "ろ", kanjiStem + "ろ")
            }
            VerbType.GODAN_K -> {
                addEntry(kanaStem + "く", kanjiStem + "く")
                addEntry(kanaStem + "きます", kanjiStem + "きます")
                addEntry(kanaStem + "きました", kanjiStem + "きました")
                addEntry(kanaStem + "きません", kanjiStem + "きません")
                addEntry(kanaStem + "かない", kanjiStem + "かない")
                addEntry(kanaStem + "かなかった", kanjiStem + "かなかった")
                addEntry(kanaStem + "いた", kanjiStem + "いた")
                addEntry(kanaStem + "いて", kanjiStem + "いて")
                addEntry(kanaStem + "いてる", kanjiStem + "いてる")
                addEntry(kanaStem + "いている", kanjiStem + "いている")
                addEntry(kanaStem + "いています", kanjiStem + "いています")
                addEntry(kanaStem + "きたい", kanjiStem + "きたい")
                addEntry(kanaStem + "ける", kanjiStem + "ける")
                addEntry(kanaStem + "けない", kanjiStem + "けない")
                addEntry(kanaStem + "こう", kanjiStem + "こう")
                addEntry(kanaStem + "けば", kanjiStem + "けば")
            }
            VerbType.GODAN_G -> {
                addEntry(kanaStem + "ぐ", kanjiStem + "ぐ")
                addEntry(kanaStem + "ぎます", kanjiStem + "ぎます")
                addEntry(kanaStem + "ぎました", kanjiStem + "ぎました")
                addEntry(kanaStem + "ぎません", kanjiStem + "ぎません")
                addEntry(kanaStem + "がない", kanjiStem + "がない")
                addEntry(kanaStem + "いだ", kanjiStem + "いだ")
                addEntry(kanaStem + "いで", kanjiStem + "いで")
                addEntry(kanaStem + "いでいる", kanjiStem + "いでいる")
                addEntry(kanaStem + "ぎたい", kanjiStem + "ぎたい")
                addEntry(kanaStem + "げる", kanjiStem + "げる")
                addEntry(kanaStem + "ごう", kanjiStem + "ごう")
                addEntry(kanaStem + "げば", kanjiStem + "げば")
            }
            VerbType.GODAN_S -> {
                addEntry(kanaStem + "す", kanjiStem + "す")
                addEntry(kanaStem + "します", kanjiStem + "します")
                addEntry(kanaStem + "しました", kanjiStem + "しました")
                addEntry(kanaStem + "しません", kanjiStem + "しません")
                addEntry(kanaStem + "さない", kanjiStem + "さない")
                addEntry(kanaStem + "した", kanjiStem + "した")
                addEntry(kanaStem + "して", kanjiStem + "して")
                addEntry(kanaStem + "してる", kanjiStem + "してる")
                addEntry(kanaStem + "している", kanjiStem + "している")
                addEntry(kanaStem + "しています", kanjiStem + "しています")
                addEntry(kanaStem + "したい", kanjiStem + "したい")
                addEntry(kanaStem + "せる", kanjiStem + "せる")
                addEntry(kanaStem + "そう", kanjiStem + "そう")
                addEntry(kanaStem + "せば", kanjiStem + "せば")
            }
            VerbType.GODAN_T -> {
                addEntry(kanaStem + "つ", kanjiStem + "つ")
                addEntry(kanaStem + "ちます", kanjiStem + "ちます")
                addEntry(kanaStem + "ちました", kanjiStem + "ちました")
                addEntry(kanaStem + "ちません", kanjiStem + "ちません")
                addEntry(kanaStem + "たない", kanjiStem + "たない")
                addEntry(kanaStem + "った", kanjiStem + "った")
                addEntry(kanaStem + "って", kanjiStem + "って")
                addEntry(kanaStem + "ってる", kanjiStem + "ってる")
                addEntry(kanaStem + "っている", kanjiStem + "っている")
                addEntry(kanaStem + "っています", kanjiStem + "っています")
                addEntry(kanaStem + "ちたい", kanjiStem + "ちたい")
                addEntry(kanaStem + "てる", kanjiStem + "てる")
                addEntry(kanaStem + "とう", kanjiStem + "とう")
                addEntry(kanaStem + "てば", kanjiStem + "てば")
            }
            VerbType.GODAN_N -> {
                addEntry(kanaStem + "ぬ", kanjiStem + "ぬ")
                addEntry(kanaStem + "にます", kanjiStem + "にます")
                addEntry(kanaStem + "なない", kanjiStem + "なない")
                addEntry(kanaStem + "んだ", kanjiStem + "んだ")
                addEntry(kanaStem + "んで", kanjiStem + "んで")
            }
            VerbType.GODAN_B -> {
                addEntry(kanaStem + "ぶ", kanjiStem + "ぶ")
                addEntry(kanaStem + "びます", kanjiStem + "びます")
                addEntry(kanaStem + "びました", kanjiStem + "びました")
                addEntry(kanaStem + "ばない", kanjiStem + "ばない")
                addEntry(kanaStem + "んだ", kanjiStem + "んだ")
                addEntry(kanaStem + "んで", kanjiStem + "んで")
                addEntry(kanaStem + "んでいる", kanjiStem + "んでいる")
                addEntry(kanaStem + "びたい", kanjiStem + "びたい")
                addEntry(kanaStem + "べる", kanjiStem + "べる")
                addEntry(kanaStem + "ぼう", kanjiStem + "ぼう")
            }
            VerbType.GODAN_M -> {
                addEntry(kanaStem + "む", kanjiStem + "む")
                addEntry(kanaStem + "みます", kanjiStem + "みます")
                addEntry(kanaStem + "みました", kanjiStem + "みました")
                addEntry(kanaStem + "みません", kanjiStem + "みません")
                addEntry(kanaStem + "まない", kanjiStem + "まない")
                addEntry(kanaStem + "んだ", kanjiStem + "んだ")
                addEntry(kanaStem + "んで", kanjiStem + "んで")
                addEntry(kanaStem + "んでる", kanjiStem + "んでる")
                addEntry(kanaStem + "んでいる", kanjiStem + "んでいる")
                addEntry(kanaStem + "んでいます", kanjiStem + "んでいます")
                addEntry(kanaStem + "みたい", kanjiStem + "みたい")
                addEntry(kanaStem + "める", kanjiStem + "める")
                addEntry(kanaStem + "もう", kanjiStem + "もう")
                addEntry(kanaStem + "めば", kanjiStem + "めば")
            }
            VerbType.GODAN_R -> {
                addEntry(kanaStem + "る", kanjiStem + "る")
                addEntry(kanaStem + "ります", kanjiStem + "ります")
                addEntry(kanaStem + "りました", kanjiStem + "りました")
                addEntry(kanaStem + "りません", kanjiStem + "りません")
                addEntry(kanaStem + "らない", kanjiStem + "らない")
                addEntry(kanaStem + "らなかった", kanjiStem + "らなかった")
                addEntry(kanaStem + "った", kanjiStem + "った")
                addEntry(kanaStem + "って", kanjiStem + "って")
                addEntry(kanaStem + "ってる", kanjiStem + "ってる")
                addEntry(kanaStem + "っている", kanjiStem + "っている")
                addEntry(kanaStem + "っています", kanjiStem + "っています")
                addEntry(kanaStem + "りたい", kanjiStem + "りたい")
                addEntry(kanaStem + "れる", kanjiStem + "れる")
                addEntry(kanaStem + "れない", kanjiStem + "れない")
                addEntry(kanaStem + "ろう", kanjiStem + "ろう")
                addEntry(kanaStem + "れば", kanjiStem + "れば")
            }
            VerbType.GODAN_W -> {
                addEntry(kanaStem + "う", kanjiStem + "う")
                addEntry(kanaStem + "います", kanjiStem + "います")
                addEntry(kanaStem + "いました", kanjiStem + "いました")
                addEntry(kanaStem + "いません", kanjiStem + "いません")
                addEntry(kanaStem + "わない", kanjiStem + "わない")
                addEntry(kanaStem + "わなかった", kanjiStem + "わなかった")
                addEntry(kanaStem + "った", kanjiStem + "った")
                addEntry(kanaStem + "って", kanjiStem + "って")
                addEntry(kanaStem + "ってる", kanjiStem + "ってる")
                addEntry(kanaStem + "っている", kanjiStem + "っている")
                addEntry(kanaStem + "っています", kanjiStem + "っています")
                addEntry(kanaStem + "いたい", kanjiStem + "いたい")
                addEntry(kanaStem + "える", kanjiStem + "える")
                addEntry(kanaStem + "えない", kanjiStem + "えない")
                addEntry(kanaStem + "おう", kanjiStem + "おう")
                addEntry(kanaStem + "えば", kanjiStem + "えば")
            }
            VerbType.SURU -> {
                addEntry(kanaStem, kanjiStem)
                addEntry(kanaStem + "する", kanjiStem + "する")
                addEntry(kanaStem + "します", kanjiStem + "します")
                addEntry(kanaStem + "しました", kanjiStem + "しました")
                addEntry(kanaStem + "しません", kanjiStem + "しません")
                addEntry(kanaStem + "しない", kanjiStem + "しない")
                addEntry(kanaStem + "しなかった", kanjiStem + "しなかった")
                addEntry(kanaStem + "した", kanjiStem + "した")
                addEntry(kanaStem + "して", kanjiStem + "して")
                addEntry(kanaStem + "してる", kanjiStem + "してる")
                addEntry(kanaStem + "している", kanjiStem + "している")
                addEntry(kanaStem + "しています", kanjiStem + "しています")
                addEntry(kanaStem + "したい", kanjiStem + "したい")
                addEntry(kanaStem + "できる", kanjiStem + "できる")
                addEntry(kanaStem + "できます", kanjiStem + "できます")
                addEntry(kanaStem + "される", kanjiStem + "される")
                addEntry(kanaStem + "しよう", kanjiStem + "しよう")
                addEntry(kanaStem + "すれば", kanjiStem + "すれば")
            }
            VerbType.KURU -> {
                addEntry("くる", "来る")
                addEntry("きます", "来ます")
                addEntry("きました", "来ました")
                addEntry("きません", "来ません")
                addEntry("こない", "来ない")
                addEntry("こなかった", "来なかった")
                addEntry("きた", "来た")
                addEntry("きて", "来て")
                addEntry("きてる", "来てる")
                addEntry("きている", "来ている")
                addEntry("きています", "来ています")
                addEntry("きたい", "来たい")
                addEntry("こられる", "来られる")
                addEntry("こよう", "来よう")
                addEntry("くれば", "来れば")
            }
        }
    }

    private fun loadConjugatedVerbs() {
        registerVerb("い", "行", VerbType.GODAN_K)
        addEntry("いった", "行った", "言った")
        addEntry("いって", "行って", "言って")
        addEntry("いってる", "行ってる", "言ってる")
        addEntry("いっている", "行っている", "言っている")
        addEntry("いっています", "行っています", "言っています")
        registerVerb("", "", VerbType.KURU)

        val ichidan = listOf(
            "たべ" to "食べ", "み" to "見", "おき" to "起き", "ね" to "寝",
            "あけ" to "開け", "しめ" to "閉め", "はじめ" to "始め", "おえ" to "終え",
            "おしえ" to "教え", "おぼえ" to "覚え", "わすれ" to "忘れ", "かんがえ" to "考え",
            "しらべ" to "調べ", "つたえ" to "伝え", "とどけ" to "届け", "つづけ" to "続け",
            "きめ" to "決め", "かえ" to "変え", "たすけ" to "助け", "しんじ" to "信じ",
            "かんじ" to "感じ", "でき" to "出来", "で" to "出", "いれ" to "入れ",
            "かり" to "借り", "き" to "着", "おり" to "降り", "すぎ" to "過ぎ",
            "たり" to "足り", "のび" to "伸び", "おち" to "落ち", "あつめ" to "集め",
            "ならべ" to "並べ", "くらべ" to "比べ", "そだて" to "育て", "たて" to "建て",
            "すて" to "捨て", "まけ" to "負け", "にげ" to "逃げ", "はれ" to "晴れ",
            "ぬれ" to "濡れ", "こわれ" to "壊れ", "おれ" to "折れ", "きれ" to "切れ",
            "われ" to "割れ", "よごれ" to "汚れ", "つかれ" to "疲れ", "なれ" to "慣れ",
            "うまれ" to "生まれ", "いき" to "生き", "かけ" to "掛け", "つけ" to "付け",
            "とめ" to "止め", "あきらめ" to "諦め", "みつけ" to "見つけ", "うけ" to "受け",
            "あげ" to "上げ", "さげ" to "下げ", "ひろげ" to "広げ", "まとめ" to "まとめ",
            "ふえ" to "増え", "へり" to "減り", "もえ" to "燃え", "きえ" to "消え"
        )
        for ((k, j) in ichidan) registerVerb(k, j, VerbType.ICHIDAN)

        val godanK = listOf(
            "か" to "書", "き" to "聞", "はたら" to "働", "ある" to "歩",
            "な" to "泣", "さ" to "咲", "ひら" to "開", "うご" to "動",
            "とど" to "届", "つづ" to "続", "お" to "置", "ひ" to "引",
            "ふ" to "吹", "や" to "焼", "た" to "炊", "ま" to "巻",
            "は" to "履", "だ" to "抱", "みが" to "磨", "かがや" to "輝",
            "おどろ" to "驚", "きづ" to "気づ", "おちつ" to "落ち着", "ちかづ" to "近づ",
            "かたづ" to "片づ", "つ" to "着", "と" to "解", "わ" to "沸"
        )
        for ((k, j) in godanK) registerVerb(k, j, VerbType.GODAN_K)

        val godanG = listOf(
            "いそ" to "急", "およ" to "泳", "ぬ" to "脱", "さわ" to "騒",
            "そそ" to "注", "ふせ" to "防", "かせ" to "稼", "つな" to "繋"
        )
        for ((k, j) in godanG) registerVerb(k, j, VerbType.GODAN_G)

        val godanS = listOf(
            "はな" to "話", "だ" to "出", "かえ" to "返", "わた" to "渡",
            "さが" to "探", "なお" to "直", "お" to "押", "け" to "消",
            "か" to "貸", "さ" to "指", "た" to "足", "ふや" to "増や",
            "へら" to "減ら", "ひや" to "冷や", "もや" to "燃や", "ぬら" to "濡ら",
            "かわか" to "乾か", "うごか" to "動か", "おこ" to "起こ", "おと" to "落と",
            "のこ" to "残", "こわ" to "壊", "たお" to "倒", "なが" to "流",
            "とば" to "飛ば", "のば" to "伸ば", "まわ" to "回", "とお" to "通",
            "ゆる" to "許", "ため" to "試", "しめ" to "示", "あらわ" to "表",
            "くら" to "暮ら", "すご" to "過ご", "めざ" to "目指", "おもいだ" to "思い出",
            "とりだ" to "取り出", "ひきだ" to "引き出"
        )
        for ((k, j) in godanS) registerVerb(k, j, VerbType.GODAN_S)

        val godanT = listOf(
            "ま" to "待", "も" to "持", "た" to "立", "か" to "勝",
            "う" to "打", "そだ" to "育", "やくだ" to "役立", "めだ" to "目立"
        )
        for ((k, j) in godanT) registerVerb(k, j, VerbType.GODAN_T)

        val godanB = listOf(
            "あそ" to "遊", "えら" to "選", "よ" to "呼", "と" to "飛",
            "はこ" to "運", "なら" to "並", "よろこ" to "喜", "まな" to "学",
            "むす" to "結", "さけ" to "叫", "ころ" to "転", "うか" to "浮か"
        )
        for ((k, j) in godanB) registerVerb(k, j, VerbType.GODAN_B)

        val godanM = listOf(
            "よ" to "読", "の" to "飲", "やす" to "休", "す" to "住",
            "すす" to "進", "たの" to "頼", "たのし" to "楽し", "かなし" to "悲し",
            "くるし" to "苦し", "なや" to "悩", "いた" to "痛", "ぬす" to "盗",
            "つつ" to "包", "く" to "組", "ふ" to "踏", "か" to "噛",
            "しず" to "沈", "つ" to "積", "のぞ" to "望", "かこ" to "囲", "こ" to "込"
        )
        for ((k, j) in godanM) registerVerb(k, j, VerbType.GODAN_M)

        val godanR = listOf(
            "かえ" to "帰", "つく" to "作", "う" to "売", "し" to "知",
            "の" to "乗", "ふ" to "降", "と" to "取", "き" to "切",
            "はし" to "走", "はい" to "入", "い" to "要", "おく" to "送",
            "おわ" to "終わ", "はじま" to "始ま", "かわ" to "変わ", "たすか" to "助か",
            "みつか" to "見つか", "うか" to "受か", "かか" to "かか", "あが" to "上が",
            "さが" to "下が", "ひろが" to "広が", "あつま" to "集ま", "きま" to "決ま",
            "しま" to "閉ま", "とま" to "止ま", "もど" to "戻", "とお" to "通",
            "まも" to "守", "やぶ" to "破", "お" to "折", "わ" to "割",
            "は" to "貼", "ぬ" to "塗", "つ" to "釣", "さわ" to "触",
            "すわ" to "座", "ねむ" to "眠", "おこ" to "怒", "いの" to "祈",
            "ひか" to "光", "すべ" to "滑", "しゃべ" to "喋", "がんば" to "頑張",
            "こま" to "困", "あま" to "余", "くも" to "曇", "こお" to "凍",
            "ふと" to "太", "のこ" to "残", "のぼ" to "登", "わた" to "渡",
            "あた" to "当た", "はか" to "測", "くば" to "配", "かざ" to "飾",
            "にぎ" to "握", "け" to "蹴", "けず" to "削", "しぼ" to "絞",
            "しば" to "縛", "あやま" to "謝", "ことわ" to "断", "うけたまわ" to "承"
        )
        for ((k, j) in godanR) registerVerb(k, j, VerbType.GODAN_R)

        val godanW = listOf(
            "か" to "買", "つか" to "使", "あ" to "会", "い" to "言",
            "おも" to "思", "わら" to "笑", "あら" to "洗", "はら" to "払",
            "うた" to "歌", "てつだ" to "手伝", "たたか" to "戦", "あらそ" to "争",
            "きそ" to "競", "まよ" to "迷", "かよ" to "通", "いわ" to "祝",
            "ねが" to "願", "ねら" to "狙", "ひろ" to "拾", "す" to "吸",
            "ぬ" to "縫", "よ" to "酔", "きら" to "嫌", "うたが" to "疑",
            "したが" to "従", "ともな" to "伴", "おぎな" to "補", "やしな" to "養",
            "うしな" to "失", "あつか" to "扱", "やと" to "雇", "さそ" to "誘"
        )
        for ((k, j) in godanW) registerVerb(k, j, VerbType.GODAN_W)

        val suruVerbs = listOf(
            "べんきょう" to "勉強", "れんらく" to "連絡", "かくにん" to "確認", "じゅんび" to "準備",
            "よやく" to "予約", "そうだん" to "相談", "ほうこく" to "報告", "せつめい" to "説明",
            "あんない" to "案内", "しょうかい" to "紹介", "しつもん" to "質問", "かいとう" to "回答",
            "へんしん" to "返信", "そうしん" to "送信", "じゅしん" to "受信", "ほぞん" to "保存",
            "さくじょ" to "削除", "へんこう" to "変更", "ついか" to "追加", "こうしん" to "更新",
            "せってい" to "設定", "けんさく" to "検索", "とうろく" to "登録", "いんさつ" to "印刷",
            "じゅうでん" to "充電", "さいきどう" to "再起動", "うんてん" to "運転", "いどう" to "移動",
            "しゅっぱつ" to "出発", "とうちゃく" to "到着", "きたく" to "帰宅", "がいしゅつ" to "外出",
            "かいもの" to "買い物", "りょうり" to "料理", "そうじ" to "掃除", "せんたく" to "洗濯",
            "うんどう" to "運動", "さんぽ" to "散歩", "りょこう" to "旅行", "しゅくはく" to "宿泊",
            "きゅうけい" to "休憩", "すいみん" to "睡眠", "しょくじ" to "食事", "ちゅうもん" to "注文",
            "しはらい" to "支払い", "けいさん" to "計算", "けいかく" to "計画", "かいし" to "開始",
            "しゅうりょう" to "終了", "かんりょう" to "完了", "せいこう" to "成功", "しっぱい" to "失敗",
            "どりょく" to "努力", "おうえん" to "応援", "かんしゃ" to "感謝", "しゃざい" to "謝罪",
            "やくそく" to "約束", "さんか" to "参加", "しゅっせき" to "出席", "けっせき" to "欠席",
            "ちこく" to "遅刻", "そうたい" to "早退", "ざんぎょう" to "残業", "しゅっちょう" to "出張",
            "かいぎ" to "会議", "うちあわせ" to "打ち合わせ", "ていあん" to "提案", "しょうにん" to "承認",
            "けいやく" to "契約", "こうにゅう" to "購入", "はんばい" to "販売", "しゅうり" to "修理",
            "こうかん" to "交換", "へんぴん" to "返品", "かいけつ" to "解決", "たいおう" to "対応",
            "ちゅうい" to "注意", "いしき" to "意識", "しゅうちゅう" to "集中", "りかい" to "理解",
            "きおく" to "記憶", "はんだん" to "判断", "せんたく" to "選択", "けってい" to "決定"
        )
        for ((k, j) in suruVerbs) registerVerb(k, j, VerbType.SURU)
    }

    private fun registerIAdj(kanaStem: String, kanjiStem: String) {
        addEntry(kanaStem + "い", kanjiStem + "い")
        addEntry(kanaStem + "いです", kanjiStem + "いです")
        addEntry(kanaStem + "く", kanjiStem + "く")
        addEntry(kanaStem + "くない", kanjiStem + "くない")
        addEntry(kanaStem + "くないです", kanjiStem + "くないです")
        addEntry(kanaStem + "かった", kanjiStem + "かった")
        addEntry(kanaStem + "かったです", kanjiStem + "かったです")
        addEntry(kanaStem + "くなかった", kanjiStem + "くなかった")
        addEntry(kanaStem + "くて", kanjiStem + "くて")
        addEntry(kanaStem + "ければ", kanjiStem + "ければ")
        addEntry(kanaStem + "さ", kanjiStem + "さ")
    }

    private fun registerNaAdj(kanaStem: String, kanjiStem: String) {
        addEntry(kanaStem, kanjiStem)
        addEntry(kanaStem + "な", kanjiStem + "な")
        addEntry(kanaStem + "に", kanjiStem + "に")
        addEntry(kanaStem + "だ", kanjiStem + "だ")
        addEntry(kanaStem + "です", kanjiStem + "です")
        addEntry(kanaStem + "でした", kanjiStem + "でした")
        addEntry(kanaStem + "じゃない", kanjiStem + "じゃない")
        addEntry(kanaStem + "ではない", kanjiStem + "ではない")
    }

    private fun loadConjugatedAdjectives() {
        val iAdjs = listOf(
            "あたらし" to "新し", "ふる" to "古", "おおき" to "大き", "ちいさ" to "小さ",
            "たか" to "高", "ひく" to "低", "やす" to "安", "はや" to "早",
            "おそ" to "遅", "よ" to "良", "わる" to "悪", "なが" to "長",
            "みじか" to "短", "ひろ" to "広", "せま" to "狭", "おも" to "重",
            "かる" to "軽", "つよ" to "強", "よわ" to "弱", "あかる" to "明る",
            "くら" to "暗", "あたたか" to "暖か", "すずし" to "涼し", "さむ" to "寒",
            "あつ" to "暑", "つめた" to "冷た", "あま" to "甘", "から" to "辛",
            "すっぱ" to "酸っぱ", "にが" to "苦", "おいし" to "美味し", "まず" to "不味",
            "たのし" to "楽し", "うれし" to "嬉し", "かなし" to "悲し", "さびし" to "寂し",
            "はずかし" to "恥ずかし", "うらやまし" to "羨まし", "くやし" to "悔し", "こわ" to "怖",
            "いた" to "痛", "かゆ" to "痒", "ねむ" to "眠", "いそがし" to "忙し",
            "むずかし" to "難し", "やさし" to "優し", "きびし" to "厳し", "ただし" to "正し",
            "おもしろ" to "面白", "すばらし" to "素晴らし", "すご" to "凄", "かわい" to "可愛",
            "うつくし" to "美し", "きたな" to "汚", "くさ" to "臭", "あぶな" to "危な",
            "わか" to "若", "おさな" to "幼", "かしこ" to "賢", "するど" to "鋭",
            "にぶ" to "鈍", "こまか" to "細か", "ふと" to "太", "ほそ" to "細",
            "あつ" to "厚", "うす" to "薄", "ふか" to "深", "あさ" to "浅",
            "とお" to "遠", "ちか" to "近", "おお" to "多", "すくな" to "少な",
            "めずらし" to "珍し", "ほし" to "欲し", "まる" to "丸", "しろ" to "白",
            "くろ" to "黒", "あか" to "赤", "あお" to "青", "きいろ" to "黄色", "ちゃいろ" to "茶色"
        )
        for ((k, j) in iAdjs) registerIAdj(k, j)
        addEntry("いい", "いい", "良い")
        addEntry("はやい", "早い", "速い")
        addEntry("あつい", "暑い", "熱い", "厚い")
        addEntry("やさしい", "優しい", "易しい")

        val naAdjs = listOf(
            "げんき" to "元気", "しずか" to "静か", "にぎやか" to "賑やか", "べんり" to "便利",
            "ふべん" to "不便", "かんたん" to "簡単", "ふくざつ" to "複雑", "じゅうよう" to "重要",
            "ひつよう" to "必要", "ふよう" to "不要", "たいせつ" to "大切", "だいじ" to "大事",
            "あんぜん" to "安全", "きけん" to "危険", "あんしん" to "安心", "ふあん" to "不安",
            "じゆう" to "自由", "しぜん" to "自然", "とくべつ" to "特別", "ふつう" to "普通",
            "いっぱん" to "一般", "ゆうめい" to "有名", "にんき" to "人気", "すてき" to "素敵",
            "きれい" to "綺麗", "せいけつ" to "清潔", "ていねい" to "丁寧", "しんせつ" to "親切",
            "りっぱ" to "立派", "じょうず" to "上手", "へた" to "下手", "とくい" to "得意",
            "にがて" to "苦手", "すき" to "好き", "だいすき" to "大好き", "きらい" to "嫌い",
            "だいじょうぶ" to "大丈夫", "むり" to "無理", "むだ" to "無駄", "たいくつ" to "退屈",
            "ひま" to "暇", "まじめ" to "真面目", "しょうじき" to "正直", "すなお" to "素直",
            "おだやか" to "穏やか", "さわやか" to "爽やか", "あざやか" to "鮮やか", "ゆたか" to "豊か",
            "たしか" to "確か", "あきらか" to "明らか", "せいかく" to "正確", "てきとう" to "適当",
            "しんけん" to "真剣", "ひっし" to "必死", "まんぞく" to "満足", "ふまん" to "不満",
            "しあわせ" to "幸せ", "けんこう" to "健康", "しんせん" to "新鮮", "ほうふ" to "豊富",
            "きちょう" to "貴重", "かいてき" to "快適", "かんぺき" to "完璧"
        )
        for ((k, j) in naAdjs) registerNaAdj(k, j)
    }


    private fun loadCommonPhrasesAndIdioms() {
        loadBlock("""
いい	いい,良い
よい	よい,良い
よく	よく,良く
よかった	よかった,良かった
よかったです	よかったです,良かったです
よくない	よくない,良くない
です	です
でした	でした
ます	ます
ました	ました
ません	ません
ませんでした	ませんでした
ください	ください,下さい
くださる	くださる,下さる
くださった	くださった,下さった
くださいます	くださいます,下さいます
いただく	いただく,頂く
いただきます	いただきます,頂きます
いただきました	いただきました,頂きました
いたします	いたします,致します
いたしました	いたしました,致しました
おります	おります,居ります
おりました	おりました,居りました
あります	あります,有ります
ありました	ありました,有りました
います	います,居ます
いました	いました,居ました
なる	なる,成る
なります	なります,成ります
なりました	なりました,成りました
なった	なった,成った
なって	なって,成って
ならない	ならない,成らない
おまち	お待ち,おまち
おまちください	お待ちください,お待ち下さい
おまちしております	お待ちしております
おねがい	お願い,おねがい
おねがいします	お願いします,お願い致します
おねがいいたします	お願いいたします,お願い致します
おせわになっております	お世話になっております
よろしくおねがいします	よろしくお願いします,宜しくお願いします
よろしくおねがいいたします	よろしくお願いいたします,宜しくお願い致します
ありがとうございます	ありがとうございます,有難うございます
ありがとうございました	ありがとうございました,有難うございました
おつかれさまです	お疲れ様です,お疲れさまです
おつかれさまでした	お疲れ様でした,お疲れさまでした
しょうちいたしました	承知いたしました,承知致しました
かしこまりました	かしこまりました,畏まりました
もうしわけございません	申し訳ございません
もうしわけありません	申し訳ありません
しつれいいたします	失礼いたします,失礼致します
しつれいします	失礼します
ごかくにんおねがいします	ご確認お願いします,ご確認をお願い致します
ごれんらくありがとうございます	ご連絡ありがとうございます
ごへんしんありがとうございます	ご返信ありがとうございます
おへんじおまちしております	お返事お待ちしております
よろしくおつたえください	よろしくお伝えください
きをつけて	気をつけて,気を付けて
おだいじに	お大事に
がんばってください	頑張ってください
たのしみにしています	楽しみにしています
だいじょうぶです	大丈夫です
問題ありません	問題ありません
もんだいありません	問題ありません
わかりました	分かりました,わかりました
わかりません	分かりません,わかりません
しりません	知りません,しりません
おしえてください	教えてください
おしえていただけますか	教えていただけますか
かくにんします	確認します
かくにんいたします	確認いたします
へんしんします	返信します
れんらくします	連絡します
おくれます	遅れます
まにあいます	間に合います
いってきます	行ってきます
ただいま	ただいま,只今
おかえりなさい	おかえりなさい,お帰りなさい
いただきます	いただきます,頂きます
ごちそうさまでした	ごちそうさまでした
おめでとうございます	おめでとうございます
おたんじょうびおめでとうございます	お誕生日おめでとうございます
あけましておめでとうございます	あけましておめでとうございます
ことしもよろしくおねがいします	今年もよろしくお願いします
        """)
    }

    private val PURE_PARTICLES_AND_AUX: Map<String, String> = mapOf(
        "は" to "は", "が" to "が", "を" to "を", "に" to "に", "で" to "で",
        "と" to "と", "も" to "も", "の" to "の", "へ" to "へ", "か" to "か",
        "よ" to "よ", "ね" to "ね", "な" to "な", "わ" to "わ", "ぞ" to "ぞ",
        "から" to "から", "まで" to "まで", "より" to "より", "だけ" to "だけ",
        "しか" to "しか", "ほど" to "程", "くらい" to "くらい", "ぐらい" to "ぐらい",
        "など" to "など", "って" to "って", "ても" to "ても", "でも" to "でも",
        "のに" to "のに", "ので" to "ので", "けど" to "けど", "けれど" to "けれど",
        "ながら" to "ながら", "たり" to "たり", "だり" to "だり",
        "です" to "です", "でした" to "でした", "ます" to "ます",
        "ました" to "ました", "ません" to "ません", "でしたら" to "でしたら",
        "だろう" to "だろう", "でしょう" to "でしょう",
        "ください" to "ください", "くださる" to "くださる",
        "いただく" to "いただく", "いただきます" to "いただきます",
        "いたします" to "いたします", "おります" to "おります",
        "あります" to "あります", "います" to "います", "いない" to "いない",
        "なかった" to "なかった", "ている" to "ている", "てる" to "てる",
        "ていく" to "ていく", "てくる" to "てくる", "ておく" to "ておく",
        "てしまう" to "てしまう", "ちゃう" to "ちゃう", "じゃう" to "じゃう",
        "らしい" to "らしい", "みたい" to "みたい"
    )

    private val NUMERIC_COUNTERS: Map<String, String> = mapOf(
        "えん" to "円", "じ" to "時", "ふん" to "分", "ぷん" to "分",
        "びょう" to "秒", "にち" to "日", "がつ" to "月", "ねん" to "年", "しゅう" to "週",
        "かい" to "回", "こ" to "個", "まい" to "枚", "ほん" to "本", "ぽん" to "本",
        "ぼん" to "本", "さつ" to "冊", "だい" to "台", "ひき" to "匹", "ぴき" to "匹",
        "びき" to "匹", "にん" to "人", "めい" to "名", "ばん" to "番", "ごう" to "号",
        "さい" to "歳", "わり" to "割", "ばい" to "倍", "ど" to "度", "けん" to "件",
        "てん" to "点", "しゅるい" to "種類", "いろ" to "色"
    )

    private val NAME_AND_PLACE_SUFFIXES: Map<String, String> = mapOf(
        "さん" to "さん", "さま" to "様", "くん" to "君", "ちゃん" to "ちゃん",
        "たち" to "たち", "えき" to "駅",
        "けん" to "県", "し" to "市", "く" to "区", "まち" to "町", "むら" to "村"
    )

    private val JAPANESE_NUMERALS: Map<String, String> = mapOf(
        "いち" to "一", "に" to "二", "さん" to "三", "よん" to "四", "し" to "四",
        "ご" to "五", "ろく" to "六", "なな" to "七", "しち" to "七", "はち" to "八",
        "きゅう" to "九", "く" to "九", "じゅう" to "十", "ひゃく" to "百",
        "せん" to "千", "まん" to "万"
    )

    private const val HOMOPHONE_KANJI_TSV = """
あい	愛,合,相,哀,藍,挨
あく	悪,握,飽,開,空
あつ	圧,熱,厚,集,暑
あん	案,安,暗,行,杏,庵
い	意,以,医,位,異,衣,胃,井,移,依,偉,威,委,囲,緯,維,遺,慰,為,易
いき	息,域,粋,生,行
いく	育,幾,生,行
いち	一,市,位,壱
いつ	一,逸,乙,五
いん	員,院,飲,引,印,因,音,陰,隠,韻,姻
う	有,右,雨,宇,羽,得,産,生
うん	運,雲,温
えい	英,映,永,営,栄,衛,影,泳,鋭,詠,嬰
えき	駅,液,役,益,易,疫
えつ	越,閲,悦,謁
えん	円,園,遠,塩,演,縁,延,炎,煙,援,鉛,宴,艶,沿,猿
おう	王,応,横,押,往,央,桜,皇,黄,欧,奥,追,負
おく	奥,億,屋,置,贈,送
おん	音,温,恩,穏,遠,御
か	化,科,花,家,下,加,可,歌,夏,火,貨,課,河,過,価,仮,果,架,華,菓,蚊,暇,禍,嫁,稼,寡,箇
かい	会,回,海,開,界,改,解,階,買,快,絵,怪,悔,懐,塊,壊,械,灰,戒,貝,介,皆
かく	学,各,確,格,角,客,画,核,拡,革,閣,覚,隔,獲,較,隠,書,描
がく	学,楽,額,岳
かつ	活,勝,割,滑,渇,括,喝,褐,轄
かん	間,関,感,観,管,完,官,館,漢,刊,換,環,監,看,艦,乾,寒,勧,巻,歓,汗,甘,缶,肝,貫,還,鑑,閑,韓,簡,緩,幹
がん	願,元,眼,顔,岩,岸,丸,含,玩,癌,頑
き	気,機,期,記,木,来,起,帰,基,寄,規,喜,器,季,希,貴,旗,既,揮,棋,棄,輝,騎,鬼,奇,祈,軌,危,飢,幾
ぎ	議,技,義,疑,儀,擬,犠,欺,戯
きく	聞,聴,菊,効,利
きち	吉,基,機
きゃく	客,脚,却
ぎゃく	逆,虐
きゅう	急,九,休,級,球,求,給,究,旧,救,吸,宮,弓,泣,丘,朽,糾,窮,及
きょ	去,居,許,巨,挙,虚,距,拠
ぎょ	魚,漁,御
きょう	今日,京,強,教,共,協,境,橋,競,経,興,鏡,胸,響,驚,郷,供,狂,況,狭,脅,凶,恭,矯,矯正
ぎょう	業,行,仰,凝,暁
きょく	局,曲,極,玉
ぎょく	玉,局
きん	金,近,今,勤,禁,均,菌,筋,緊,錦,襟,琴
ぎん	銀,吟
く	区,九,苦,句,口,工,供,久,駆,駒
ぐ	具,愚,偶,遇
くう	空,食,宮
ぐう	偶,遇,隅,宮
くん	君,訓,薫,勲
ぐん	軍,群,郡
け	毛,気,家,化,仮
けい	計,経,京,系,形,型,警,敬,軽,景,慶,掲,携,継,傾,恵,契,渓,蛍,鶏,刑,径,啓,憩,茎,鯨
げい	芸,迎,鯨
けき	劇,撃,激
げき	劇,撃,激,隙
けつ	決,結,血,欠,潔,穴,傑
げつ	月,結
けん	件,見,権,研,県,健,建,検,券,験,険,憲,賢,謙,軒,肩,犬,剣,圏,堅,嫌,献,絹,遣,賢,顕,懸,繭
げん	原,現,言,元,減,限,源,厳,玄,弦,幻,舷,諺
こ	子,個,古,戸,故,固,庫,湖,己,呼,弧,枯,雇,顧,誇,鼓,孤,粉,個
ご	後,語,五,御,午,誤,護,碁,互,呉,悟,娯
こう	高,行,校,考,公,工,口,光,向,交,好,合,広,江,港,構,講,航,興,香,厚,効,幸,候,功,皇,耕,鉱,鋼,項,抗,攻,更,硬,紅,荒,郊,降,控,慌,肯,絞,稿,購,衡,綱,酵,こう
ごう	合,号,強,業,郷,豪,剛,拷,傲,轟
こく	国,黒,告,刻,穀,酷,獄,克
ごく	極,獄,語
こつ	骨,乞,忽
こん	今,婚,混,根,困,魂,懇,紺,痕
ごん	言,権,勤
さ	差,作,左,査,茶,砂,鎖,詐,唆
ざ	座,坐
さい	最,再,際,細,才,採,済,歳,菜,祭,妻,災,債,催,彩,裁,斎,載,砕,宰,栽,塞
ざい	在,材,財,罪,剤
さく	作,策,昨,削,錯,咲,冊,索,柵,搾,酢
さつ	札,察,殺,冊,撮,刷,擦,察
ざつ	雑,刷
さん	三,山,産,参,算,散,賛,酸,残,惨,蚕,桟
ざん	残,斬,暫,慚
し	市,士,史,司,四,子,師,志,思,指,支,枝,止,死,氏,私,紙,紫,視,詞,試,詩,資,誌,雌,飼,歯,事,治,示,自,使,始,姉,姿,施,刺,嗣,姿,脂,諮,賜,恣
じ	字,自,時,事,次,地,治,児,持,辞,寺,耳,似,示,滋,磁,慈,侍,爾,璽,痔
しき	式,色,識,四季,指揮,士気
じき	時期,直,食,磁気
しつ	室,質,失,湿,疾,執,漆,嫉
じつ	実,日
しゃ	社,者,車,写,射,捨,謝,斜,煮,遮,赦,邪,蛇
じゃ	邪,蛇,弱
しゃく	借,釈,酌,爵,尺,しゃく
じゃく	弱,若,寂
しゅ	主,手,種,取,守,酒,首,趣,殊,珠,狩,腫,種
じゅ	受,授,樹,寿,需,儒,呪,樹
しゅう	週,集,終,修,習,収,州,衆,秋,住,拾,秀,周,宗,就,執,臭,醜,愁,酬,襲,舟,袖,蹴
じゅう	十,重,住,従,充,柔,銃,獣,縦,渋,汁
しゅく	宿,祝,縮,粛,塾,熟
じゅく	熟,塾
しゅつ	出,術,述
じゅつ	術,述,出
しゅん	春,瞬,旬,俊,峻,竣,準
じゅん	準,順,純,巡,潤,盾,殉,遵,旬
しょ	所,書,署,諸,初,処,暑,緒,庶,書
じょ	女,助,除,序,徐,叙,如,恕
しょう	小,生,正,省,勝,商,消,章,賞,焼,照,象,相,将,常,情,条,状,場,城,乗,称,証,招,承,詳,障,傷,奨,衝,晶,焦,硝,症,祥,称,粧,紹,訟,詔,詳,鐘,昇,松,沼,宵,尚,床,姓,性,星,声,精,請,青,静
じょう	上,場,情,条,状,乗,常,城,定,静,成,盛,整,浄,丈,冗,剰,嬢,錠,譲,醸,蒸,畳,縄,杖,尉
しょく	食,職,色,植,織,飾,触,嘱,殖,拭
じょく	辱,褥
しん	新,心,真,信,神,進,親,身,深,申,森,針,振,寝,審,震,慎,臣,薪,診,辛,侵,津,浸,紳,芯,辰,娠
じん	人,神,陣,尋,尽,迅,甚,塵,仁,刃,腎
す	素,数,巣,酢,州,須,図
ず	図,頭,豆,途
すい	水,推,吸,吹,炊,睡,粋,衰,酔,遂,錘,随,穂
すう	数,吸,崇,枢,趨
すん	寸
せ	世,背,瀬,施,畝
ぜ	是,世
せき	席,石,赤,積,績,責,跡,関,籍,惜,析,昔,夕,隻,咳
ぜき	籍,寂
せつ	説,節,設,切,雪,接,絶,折,拙,摂,窃,舌
ぜつ	絶,舌,説
せん	千,先,戦,線,選,船,専,浅,泉,洗,銭,潜,占,宣,染,扇,栓,旋,繊,羨,腺,践,遷,銑,鮮
ぜん	前,全,善,然,禅,漸,繕,膳
そ	素,組,祖,そ,粗,措,疎,訴,塑,礎,蘇,阻
ぞ	俗,族,属,存
そう	相,想,総,送,早,走,草,争,装,層,操,造,増,像,蔵,臓,騒,捜,掃,創,双,壮,奏,宗,巣,爽,窓,荘,葬,藻,遭,霜,槽
ぞう	増,造,像,蔵,臓,雑,贈,象
そく	側,足,速,息,測,束,則,即,促,塞
ぞく	族,続,属,俗,賊
そつ	卒,率
そん	存,損,村,尊,孫
ぞん	存
た	他,多,田,太,打,妥,堕,駄,惰
だ	打,妥,堕,駄,惰,蛇
たい	対,体,大,代,台,待,態,貸,退,帯,隊,太,耐,胎,泰,袋,替,滞,逮,怠
だい	大,代,第,題,台,内,弟
たく	宅,択,卓,沢,託,拓,濯,琢
だく	諾,濁,抱
たつ	達,立,建,経,断,絶,奪
たん	単,短,担,探,炭,談,淡,端,誕,鍛,胆,嘆,丹
だん	男,団,断,段,談,暖,弾,壇
ち	地,知,治,値,池,置,血,乳,千,智,致,遅,痴,稚,恥,緻,秩
ちく	築,蓄,竹,畜,逐
ちゃく	着,嫡
ちゅう	中,注,柱,虫,昼,忠,抽,駐,仲,宙,鋳,衷
ちょ	著,貯,緒,猪
ちょう	長,調,町,朝,超,張,鳥,重,頂,聴,庁,兆,挑,眺,釣,腸,跳,徴,懲,潮,澄,蝶,彫,脹
ちょく	直,勅,捗
ちん	賃,珍,沈,陳,鎮,椿
つ	津,都,通,対,図,徒,途,追
つう	通,痛
てい	定,低,庭,停,提,程,弟,底,丁,帝,訂,呈,抵,邸,貞,堤,艇,締,泥
てき	的,敵,適,滴,摘,笛
てつ	鉄,哲,徹,撤,迭
てん	点,天,店,転,展,典,添,填,殿
でん	電,伝,田,殿,伝統
と	都,土,度,戸,図,徒,途,登,渡,塗,吐,賭
ど	度,土,怒,奴,努
とう	東,当,等,党,頭,答,島,投,統,湯,灯,登,道,通,動,同,働,導,討,逃,倒,凍,唐,塔,桃,盗,稲,豆,踏,透,陶,騰,闘,糖,筒
どう	動,同,道,働,導,童,堂,銅,洞,胴,瞳
とく	特,得,徳,読,独,督,篤,匿
どく	読,独,毒,督
とつ	突,凸
とん	豚,頓,鈍
どん	鈍,丼,曇
な	名,菜,無,南,納,那
ない	内,無,亡
なん	何,南,男,難,軟
に	二,荷,似,煮,仁,尼,弐
にく	肉,憎
にち	日
にゅう	入,乳,柔
にん	人,任,認,忍,妊
ねつ	熱
ねん	年,念,燃,粘,捻
の	野,能,農,濃,脳,納
のう	能,農,濃,脳,納
はい	配,敗,拝,杯,背,肺,排,輩,灰,廃,俳
はく	白,博,泊,拍,迫,伯,舶,薄,剥,漠
はち	八,鉢,蜂
はつ	発,初,髪,罰,閥,抜
はん	半,反,判,版,販,飯,犯,班,繁,般,搬,範,盤,藩,伴,帆
ば	場,馬,葉,歯,刃,羽,波,派
ばい	倍,売,買,梅,培,媒,賠,陪
ばく	爆,幕,麦,縛,漠,博
ばつ	罰,閥,抜,伐
ばん	番,晩,万,板,盤,蛮,伴
ひ	日,火,非,比,費,飛,悲,皮,被,避,秘,碑,疲,批,否,彼,肥,卑,妃,扉,泌,罷,灯,氷
び	美,微,備,鼻,尾,眉,媚
ひゃく	百
ひょう	表,票,評,標,氷,秒,兵,拍,俵,漂,憑
ひん	品,貧,賓,頻,浜
びょう	秒,病,平,描,苗,廟
びん	便,瓶,敏,貧
ふ	不,府,負,部,婦,富,布,付,夫,父,武,風,符,普,腐,浮,膚,譜,附,赴,敷,怖,扶,捕,哺,侮
ふう	風,封,夫
ふく	服,福,副,復,複,幅,腹,吹,伏,覆
ぶ	部,武,分,無,舞,侮,撫
ぶつ	物,仏
ぶん	分,文,聞
ふん	分,粉,噴,奮,憤,雰,紛
へ	辺,部,経,戸,屁
へい	平,兵,閉,並,丙,柄,弊,塀,陛,幣,蔽,聘,餅
べい	米,皿
へき	壁,癖,碧
へん	変,辺,編,返,片,偏,遍
べん	便,勉,弁
ほ	保,歩,補,捕,舗,穂,募,墓,母,暮,慕
ほう	方,法,報,放,訪,豊,宝,抱,包,防,亡,忙,忘,望,暴,棒,某,邦,砲,縫,胞,芳,褒,飽,崩,萌
ほく	北,僕,牧,撲,朴
ほん	本,翻,奔
ぼ	母,暮,墓,募,慕,簿
ぼう	防,望,忘,忙,亡,暴,棒,某,冒,坊,妨,帽,房,某,紡,膨,謀,貿,傍,剖,乏
ぼく	僕,木,牧,墨,撲,朴
ぼつ	没,勃
ぼん	盆,凡
ま	間,真,魔,麻,摩,磨
まい	毎,枚,米,妹,埋,舞
まく	幕,膜,巻,蒔
まつ	松,末,待,祭
まん	万,満,漫,慢
み	見,身,実,味,未,美,三,魅,巳
みょう	妙,明,名,苗
みん	民,眠
む	無,務,夢,武,六,霧,矛,娘
めい	明,名,命,迷,鳴,銘,盟,滅,免,綿,面
めん	面,綿,免,麺
もう	毛,猛,盲,網,耗,妄,儲
もく	目,木,黙
もん	問,門,文,紋
やく	約,役,薬,訳,躍,厄,焼
ゆう	有,友,右,由,優,勇,郵,遊,夕,裕,融,雄,誘,憂,猶,幽,湧
よう	用,要,様,洋,陽,容,葉,曜,養,幼,余,予,預,妖,溶,窯,擁,揺,遥,謡
よく	浴,欲,翌,翼,抑,良,善
らい	来,雷,頼,礼
らく	楽,落,絡,酪
らん	乱,卵,覧,欄,嵐,藍,蘭
り	理,利,里,離,履,裏,吏,痢
りき	力
りつ	率,立,律
りゅう	流,留,竜,粒,隆,硫
りょう	両,料,量,領,良,療,涼,寮,猟,陵,糧
りょく	力,緑
りん	林,臨,輪,隣,鈴,倫
るい	類,涙,累,塁
れい	例,礼,冷,令,零,齢,霊,励,麗,隷
れき	歴,暦
れつ	列,烈,劣,裂
れん	連,練,恋,廉,錬
ろ	路,炉,露,櫓,呂
ろう	労,老,郎,浪,廊,漏,朗,楼,籠,牢
ろく	六,録,緑,鹿,麓
ろん	論
わ	和,輪,話,羽,環,我,割
わく	枠,惑,湧,沸
わん	湾,腕,碗
"""

    private const val SINGLE_KANJI_PRIORITY_TSV = """
# 基本指示語・連体詞（文節区切り精度向上）
どんな	どんな
こんな	こんな
そんな	そんな
あんな	あんな

# 一文字漢字を最優先で出す基本訓読み・音読み名詞
とき	時,とき
こと	事,こと
もの	物,者,もの
ところ	所,処,ところ
ひと	人,ひと
いま	今,居間
なか	中,仲
そと	外,そと
うえ	上,うえ
した	下,した
まえ	前,まえ
あと	後,跡,あと
よこ	横,よこ
となり	隣,となり
あいだ	間,あいだ
いえ	家,いえ
みせ	店,みせ
まち	町,街,まち
むら	村,むら
くに	国,くに
やま	山,やま
かわ	川,皮,革
うみ	海,うみ
そら	空,そら
ほし	星,ほし
つき	月,つき
ひ	日,火,灯
はな	花,鼻,はな
き	木,気,き
もり	森,盛り
はやし	林,はやし
くさ	草,臭
いし	石,意思,意志,医師
つち	土,つち
みず	水,みず
かぜ	風,風邪
あめ	雨,飴
ゆき	雪,行き
くも	雲,蜘蛛
て	手,て
あし	足,脚
め	目,芽
みみ	耳,みみ
くち	口,くち
かお	顔,かお
こころ	心,こころ
いのち	命,いのち
こえ	声,こえ
ちから	力,ちから
うた	歌,詩,うた
おと	音,おと
いろ	色,いろ
かたち	形,かたち
わけ	訳,分け,わけ
みち	道,みち
はし	橋,箸,端
くるま	車,くるま
ふね	船,舟
えき	駅,液
まど	窓,まど
かぎ	鍵,かぎ
かみ	紙,髪,神
ほん	本,ほん
え	絵,柄
じ	字,地,時
かね	金,鐘
たび	旅,度,たび
うそ	嘘,うそ
まこと	誠,真,まこと
おとこ	男,おとこ
おんな	女,おんな
こ	子,個,粉
おや	親,おや
とも	友,共
てき	敵,適
かた	方,肩,型
だれ	誰,だれ
なに	何,なに
なん	何,なん
とし	年,歳
ばん	晩,番
くび	首,くび
むね	胸,棟
はら	腹,原
ゆび	指,ゆび
つめ	爪,つめ
け	毛,気
ほね	骨,ほね
ち	血,地,乳
あせ	汗,あせ
かげ	影,陰
やみ	闇,病
なみ	波,並
しま	島,縞
たに	谷,たに
さか	坂,さか
いけ	池,いけ
ぬま	沼,ぬま
たき	滝,たき
しろ	城,白
てら	寺,てら
はか	墓,はか
にわ	庭,にわ
かべ	壁,かべ
ゆか	床,ゆか
もん	門,文
さら	皿,さら
なべ	鍋,なべ
ふく	服,福
くつ	靴,くつ
かさ	傘,笠
ふで	筆,ふで
すみ	隅,墨,炭
いと	糸,意図
ぬの	布,ぬの
はり	針,張り
たま	玉,球,弾
わ	輪,和,話
せん	線,千,戦
てん	点,天
めん	面,綿
かど	角,門
おく	奥,億
ふち	縁,淵
そこ	底,其処
ふた	蓋,二
み	実,身,味
たね	種,たね
ね	根,音,値
えだ	枝,えだ
は	葉,歯,刃
とり	鳥,鶏
むし	虫,蒸し
いぬ	犬,いぬ
ねこ	猫,ねこ
うま	馬,うま
うし	牛,うし
ぶた	豚,ぶた
さる	猿,去る
くま	熊,隈
しか	鹿,歯科
かめ	亀,瓶
へび	蛇,へび
かい	貝,回,会
こめ	米,込め
むぎ	麦,むぎ
まめ	豆,まめ
しお	塩,潮
す	酢,巣,素
あぶら	油,脂
さけ	酒,鮭
ちゃ	茶,ちゃ
ゆ	湯,ゆ
きり	霧,切り,桐
しも	霜,下
つゆ	露,梅雨
にじ	虹,二時
すな	砂,すな
どろ	泥,どろ
いわ	岩,いわ
みね	峰,嶺
おか	丘,岡
"""

    private const val DEFAULT_PRESET_WORDS = """
おは おはようございます
おつ お疲れ様です
よろ よろしくお願いします
あり ありがとうございます
すみ すみません
ごめん ごめんなさい
りょう 了解です
しょうち 承知いたしました
おね お願いします
おせわ お世話になっております
おまた お待たせしました
おめで おめでとうございます
だいじょ 大丈夫です
ただ ただいま
おか おかえりなさい
いって いってきます
いってら いってらっしゃい
おやす おやすみなさい
おさき お先に失礼します
おだいじ お大事にしてください
いそがしい 忙しい
たのしい 楽しい
うれしい 嬉しい
かなしい 悲しい
さびしい 寂しい
うらやましい 羨ましい
なつかしい 懐かしい
はずかしい 恥ずかしい
めんどくさい 面倒くさい
もったいない 勿体ない
えがお 笑顔
かんしゃ 感謝
おうえん 応援
あんしん 安心
しんぱい 心配
きぶん 気分
たいちょう 体調
すいみん 睡眠
つかれた 疲れた
ねむい 眠い
おみやげ お土産
のみもの 飲み物
たべもの 食べ物
おかし お菓子
れいぞうこ 冷蔵庫
せんたく 洗濯
そうじ 掃除
かいもの 買い物
わりびき 割引
ぽいんと ポイント
れしーと レシート
ちゅうしゃじょう 駐車場
こうさてん 交差点
しんごう 信号
じゅうたい 渋滞
きっぷ 切符
のりかえ 乗り換え
ちこく 遅刻
やくそく 約束
よてい 予定
すくしょ スクリーンショット
あかうんと アカウント
ぱすわーど パスワード
ろぐいん ログイン
だうんろーど ダウンロード
あっぷでーと アップデート
つうち 通知
ばっくあっぷ バックアップ
りんく リンク
しゃしん 写真
どうが 動画
しりょう 資料
かいぎ 会議
うちあわせ 打ち合わせ
よやく 予約
きゃんせる キャンセル
へんこう 変更
ていしゅつ 提出
しめきり 締切
りょうしゅうしょ 領収書
はる 春
なつ 夏
あき 秋
ふゆ 冬
あけおめ あけましておめでとうございます
ことよろ 今年もよろしくお願いします
たんじょうび 誕生日
おいわい お祝い
くりすます クリスマス
おしょうがつ お正月
おぼん お盆
ねんまつ 年末
ねんし 年始
ゆううつ 憂鬱
しょうゆ 醤油
ばら 薔薇
きれい 綺麗
あいさつ 挨拶
けんお 嫌悪
しっと 嫉妬
ひぼう 誹謗
ちゅうしょう 中傷
ざんこく 残酷
ぼうだい 膨大
ぼうちょう 膨張
ほころび 綻び
ちゅうちょ 躊躇
あいまい 曖昧
ぎまん 欺瞞
むじゅん 矛盾
こんとん 混沌
けんそん 謙遜
ひくつ 卑屈
ごうまん 傲慢
けんちょ 顕著
ひっす 必須
もうら 網羅
はあく 把握
てってい 徹底
じゅんしゅ 遵守
はんざつ 煩雑
もうまく 網膜
けいれん 痙攣
さすが 流石
やっぱり 矢張り
わざわざ 態々
そもそも 抑々
いわゆる 所謂
ほとんど 殆ど
おおよそ 凡そ
たちまち 忽ち
すなわち 即ち
ちなみに 因みに
せっかく 折角
とりあえず 取り敢えず
おかげさま お陰様
あいにく 生憎
なにげない 何気ない
さりげない 然り気ない
けなげ 健気
けはい 気配
すがすがしい 清々しい
うっとうしい 鬱陶しい
わずらわしい 煩わしい
いさぎよい 潔い
おぼつかない 覚束ない
いたたまれない 居た堪れない
やむをえない 已むを得ない
もどかしい 歯痒い
ふさわしい 相応しい
たくましい 逞しい
いとおしい 愛おしい
なごりおしい 名残惜しい
ごぶさた ご無沙汰しております
ごじあい ご自愛ください
ごめいふく ご冥福をお祈りいたします
せんえつ 僭越ながら
きょうしゅく 恐縮ですが
ぞんじあげます 存じ上げます
おめにかかる お目にかかる
はいけん 拝見いたします
はいじゅ 拝受いたしました
しょうだく 承諾
りんぎ 稟議
けっさい 決裁
てんぷ 添付
べっし 別紙
ごらん ご覧
ごちそうさま ご馳走様でした
おそまつ お粗末様でした
ごきょうりょく ご協力
ごりかい ご理解
ごけんとう ご検討
いちごいちえ 一期一会
いっしょうけんめい 一生懸命
いっしんふらん 一心不乱
いしんでんしん 以心伝心
おんこちしん 温故知新
かちょうふうげつ 花鳥風月
がりょうてんせい 画竜点睛
きどあいらく 喜怒哀楽
きゅうてんちょっか 急転直下
ごりむちゅう 五里霧中
しこうさくご 試行錯誤
しちてんはっき 七転八起
じごうじとく 自業自得
じゅんぷうまんぱん 順風満帆
しょうしんしょうめい 正真正銘
せいせいどうどう 正々堂々
ぜんりょくとうきゅう 全力投球
ちみもうりょう 魑魅魍魎
てんしんらんまん 天真爛漫
はんしんはんぎ 半信半疑
ひゃくはつひゃくちゅう 百発百中
むがむちゅう 無我夢中
ゆだんたいてき 油断大敵
りんきおうへん 臨機応変
ろうにゃくなんにょ 老若男女
じゅうみんひょう 住民票
いんかんしょうめい 印鑑証明書
まいなんばー マイナンバー
こうざふりかえ 口座振替
ふりこみ 振込
ひきおとし 引き落とし
ねんまつちょうせい 年末調整
かくていしんこく 確定申告
こうじょ 控除
いりょうひこうじょ 医療費控除
けんこうほけんしょう 健康保険証
しょほうせん 処方箋
しんだんしょ 診断書
しょうかいじょう 紹介状
よぼうせっしゅ 予防接種
じんましん 蕁麻疹
へんずつう 偏頭痛
こうけつあつ 高血圧
とうにょうびょう 糖尿病
ちんたいしゃく 賃貸借
ぶどう 葡萄
いちご 苺
りんご 林檎
みかん 蜜柑
すいか 西瓜
かぼちゃ 南瓜
じゃがいも 馬鈴薯
たまねぎ 玉葱
にんにく 大蒜
しょうが 生姜
わさび 山葵
こしょう 胡椒
みそ 味噌
とうふ 豆腐
なっとう 納豆
うどん 饂飩
そば 蕎麦
らーめん 拉麺
ぎょうざ 餃子
しゅうまい 焼売
てんぷら 天麩羅
ひまわり 向日葵
あじさい 紫陽花
たんぽぽ 蒲公英
すずらん 鈴蘭
かっこ （）
すみつき 【】
かぎ 「」
にじゅうかぎ 『』
やじるし →
ひだりやじるし ←
うえやじるし ↑
したやじるし ↓
こめ ※
ほし ★
しろほし ☆
はーと ♥
ちぇっく ✔
ばつ ✕
まる ◯
さんかく △
にじゅうまる ◎
ゆうびん 〒
でんわ ☎
"""
}
