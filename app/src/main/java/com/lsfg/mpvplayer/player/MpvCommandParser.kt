package com.lsfg.mpvplayer.player

/**
 * Splits an mpv command line into argv, honouring double quotes, single quotes
 * and backslash escapes (mirrors mpv's own command string parsing closely enough
 * for user-authored macros).
 */
object MpvCommandParser {
    fun parse(line: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var inSingle = false
        var inDouble = false
        var hasToken = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            when {
                inSingle -> {
                    if (c == '\'') inSingle = false else cur.append(c)
                }
                inDouble -> {
                    when (c) {
                        '\\' -> {
                            if (i + 1 < line.length) {
                                val n = line[i + 1]
                                if (n == '"' || n == '\\' || n == '$' || n == '`') {
                                    cur.append(n); i++
                                } else cur.append(c)
                            }
                        }
                        '"' -> inDouble = false
                        else -> cur.append(c)
                    }
                }
                c == '\'' -> { inSingle = true; hasToken = true }
                c == '"' -> { inDouble = true; hasToken = true }
                c == '\\' -> {
                    if (i + 1 < line.length) { cur.append(line[i + 1]); i++ } else cur.append(c)
                    hasToken = true
                }
                c.isWhitespace() -> {
                    if (hasToken || cur.isNotEmpty()) {
                        out.add(cur.toString()); cur.setLength(0); hasToken = false
                    }
                }
                else -> { cur.append(c); hasToken = true }
            }
            i++
        }
        if (hasToken || cur.isNotEmpty()) out.add(cur.toString())
        return out
    }
}
