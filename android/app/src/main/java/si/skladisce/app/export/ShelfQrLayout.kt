package si.skladisce.app.export

import com.google.gson.Gson

data class ShelfQrLayoutConfig(
    val letterFrom: Char = 'A',
    val letterTo: Char = 'R',
    val rackFrom: Int = 0,
    val rackTo: Int = 3,
    val defaultShelves: Int = 3,
    val rackShelfCounts: Map<String, Int> = emptyMap()
)

data class ParsedShelfCode(
    val letter: Char,
    val rack: Int,
    val shelf: Int,
    val rackKey: String,
    val code: String,
    val qrContent: String,
    val headerText: String
)

object ShelfQrLayoutHelper {
    val LETTERS: List<Char> = ('A'..'Z').toList()
    val RACKS: List<Int> = (0..5).toList()
    const val MAX_SHELVES: Int = 6
    private val gson = Gson()

    private data class SerializedLayout(
        val letterFrom: String? = null,
        val letterTo: String? = null,
        val rackFrom: Int? = null,
        val rackTo: Int? = null,
        val defaultShelves: Int? = null,
        val racks: Map<String, Int>? = null
    )

    fun createDefault(): ShelfQrLayoutConfig {
        return applyRange(
            ShelfQrLayoutConfig(),
            letterFrom = 'A',
            letterTo = 'R',
            rackFrom = 0,
            rackTo = 3,
            defaultShelves = 3
        )
    }

    fun applyRange(
        base: ShelfQrLayoutConfig,
        letterFrom: Char = base.letterFrom,
        letterTo: Char = base.letterTo,
        rackFrom: Int = base.rackFrom,
        rackTo: Int = base.rackTo,
        defaultShelves: Int = base.defaultShelves
    ): ShelfQrLayoutConfig {
        var l1 = letterFrom.uppercaseChar().let { if (it in 'A'..'Z') it else 'A' }
        var l2 = letterTo.uppercaseChar().let { if (it in 'A'..'Z') it else 'R' }
        if (l1 > l2) {
            val t = l1
            l1 = l2
            l2 = t
        }
        var r1 = rackFrom.coerceIn(0, 5)
        var r2 = rackTo.coerceIn(0, 5)
        if (r1 > r2) {
            val t = r1
            r1 = r2
            r2 = t
        }
        val defShelves = defaultShelves.coerceIn(1, MAX_SHELVES)
        val nextRacks = linkedMapOf<String, Int>()
        for (c in l1..l2) {
            for (r in r1..r2) {
                nextRacks["$c/$r"] = defShelves
            }
        }
        return ShelfQrLayoutConfig(
            letterFrom = l1,
            letterTo = l2,
            rackFrom = r1,
            rackTo = r2,
            defaultShelves = defShelves,
            rackShelfCounts = nextRacks
        )
    }

    fun sanitize(config: ShelfQrLayoutConfig): ShelfQrLayoutConfig {
        var l1 = config.letterFrom.uppercaseChar().let { if (it in 'A'..'Z') it else 'A' }
        var l2 = config.letterTo.uppercaseChar().let { if (it in 'A'..'Z') it else 'R' }
        if (l1 > l2) {
            val t = l1
            l1 = l2
            l2 = t
        }
        val r1 = config.rackFrom.coerceIn(0, 5)
        val r2 = config.rackTo.coerceIn(0, 5)
        val cleanMap = linkedMapOf<String, Int>()
        for ((k, v) in config.rackShelfCounts) {
            val m = Regex("^([A-Z])/([0-5])$").find(k.trim().uppercase()) ?: continue
            val cnt = v.coerceIn(0, MAX_SHELVES)
            if (cnt > 0) cleanMap["${m.groupValues[1]}/${m.groupValues[2]}"] = cnt
        }
        return ShelfQrLayoutConfig(
            letterFrom = l1,
            letterTo = l2,
            rackFrom = minOf(r1, r2),
            rackTo = maxOf(r1, r2),
            defaultShelves = config.defaultShelves.coerceIn(1, MAX_SHELVES),
            rackShelfCounts = cleanMap
        )
    }

    fun getRackCount(config: ShelfQrLayoutConfig, letter: Char, rack: Int): Int {
        val ch = letter.uppercaseChar()
        if (ch !in 'A'..'Z' || rack !in 0..5) return 0
        return (config.rackShelfCounts["$ch/$rack"] ?: 0).coerceIn(0, MAX_SHELVES)
    }

    fun withRackCount(config: ShelfQrLayoutConfig, letter: Char, rack: Int, count: Int): ShelfQrLayoutConfig {
        val ch = letter.uppercaseChar()
        if (ch !in 'A'..'Z' || rack !in 0..5) return config
        val next = config.rackShelfCounts.toMutableMap()
        val c = count.coerceIn(0, MAX_SHELVES)
        val key = "$ch/$rack"
        if (c > 0) next[key] = c else next.remove(key)
        return config.copy(rackShelfCounts = next)
    }

    fun withLetterAllRacks(config: ShelfQrLayoutConfig, letter: Char, count: Int): ShelfQrLayoutConfig {
        val ch = letter.uppercaseChar()
        if (ch !in 'A'..'Z') return config
        val next = config.rackShelfCounts.toMutableMap()
        val c = count.coerceIn(0, MAX_SHELVES)
        val activeRacks = RACKS.filter { (next["$ch/$it"] ?: 0) > 0 }
        val targets = activeRacks.ifEmpty { (config.rackFrom..config.rackTo).toList() }
        for (r in targets) {
            val key = "$ch/$r"
            if (c > 0) next[key] = c else next.remove(key)
        }
        return config.copy(rackShelfCounts = next)
    }

    fun toggleLetter(config: ShelfQrLayoutConfig, letter: Char): ShelfQrLayoutConfig {
        val ch = letter.uppercaseChar()
        if (ch !in 'A'..'Z') return config
        val next = config.rackShelfCounts.toMutableMap()
        val hasAny = RACKS.any { (next["$ch/$it"] ?: 0) > 0 }
        if (hasAny) {
            RACKS.forEach { next.remove("$ch/$it") }
        } else {
            for (r in config.rackFrom..config.rackTo) {
                next["$ch/$r"] = config.defaultShelves.coerceIn(1, MAX_SHELVES)
            }
        }
        return config.copy(rackShelfCounts = next)
    }

    fun clearAll(config: ShelfQrLayoutConfig): ShelfQrLayoutConfig =
        config.copy(rackShelfCounts = emptyMap())

    fun activeLetters(config: ShelfQrLayoutConfig): List<Char> =
        LETTERS.filter { ch -> RACKS.any { r -> getRackCount(config, ch, r) > 0 } }

    fun getShelfCodesForRack(letter: Char, rack: Int, count: Int): List<String> {
        val ch = letter.uppercaseChar()
        if (ch !in 'A'..'Z' || rack !in 0..5) return emptyList()
        val c = count.coerceIn(0, MAX_SHELVES)
        return (0 until c).map { s -> "$ch/$rack/$s" }
    }

    fun buildShelfCodes(config: ShelfQrLayoutConfig, onlyLetter: Char? = null): List<String> {
        val targetLetters = if (onlyLetter != null) listOf(onlyLetter.uppercaseChar()) else LETTERS
        val out = mutableListOf<String>()
        for (ch in targetLetters) {
            for (r in RACKS) {
                val cnt = getRackCount(config, ch, r)
                for (s in 0 until cnt) {
                    out.add("$ch/$r/$s")
                }
            }
        }
        return out
    }

    fun parseShelfCode(raw: String): ParsedShelfCode? {
        val cleaned = raw.trim()
            .replaceFirst(Regex("^(?:REGAL|LOC|SHELF|SKLADISCE:LOC):", RegexOption.IGNORE_CASE), "")
            .trim()
            .uppercase()
        val m = Regex("^([A-Z])/([0-5])/([0-5])$").find(cleaned) ?: return null
        val letter = m.groupValues[1][0]
        val rack = m.groupValues[2].toInt()
        val shelf = m.groupValues[3].toInt()
        val rackKey = "$letter/$rack"
        return ParsedShelfCode(
            letter = letter,
            rack = rack,
            shelf = shelf,
            rackKey = rackKey,
            code = cleaned,
            qrContent = "REGAL:$cleaned",
            headerText = "REGAL $rackKey  |  POLICA $shelf"
        )
    }

    fun toJson(config: ShelfQrLayoutConfig): String {
        val dto = SerializedLayout(
            letterFrom = config.letterFrom.toString(),
            letterTo = config.letterTo.toString(),
            rackFrom = config.rackFrom,
            rackTo = config.rackTo,
            defaultShelves = config.defaultShelves,
            racks = config.rackShelfCounts
        )
        return gson.toJson(dto)
    }

    fun fromJson(raw: String?): ShelfQrLayoutConfig {
        if (raw.isNullOrBlank()) return createDefault()
        return runCatching {
            val dto = gson.fromJson(raw, SerializedLayout::class.java) ?: return createDefault()
            sanitize(
                ShelfQrLayoutConfig(
                    letterFrom = dto.letterFrom?.firstOrNull() ?: 'A',
                    letterTo = dto.letterTo?.firstOrNull() ?: 'R',
                    rackFrom = dto.rackFrom ?: 0,
                    rackTo = dto.rackTo ?: 3,
                    defaultShelves = dto.defaultShelves ?: 3,
                    rackShelfCounts = dto.racks.orEmpty()
                )
            )
        }.getOrElse { createDefault() }
    }
}
