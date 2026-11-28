package com.chahan.eyes


/**
 * 休息腳本：第幾秒說哪一句。以「看遠處」「完整眨眼」為主，眼球運動放中間當放鬆。
 * 眼球運動用語音帶，眼睛不必看螢幕。
 */
object Guide {
    fun script(type: Int, durSec: Int): List<Pair<Int, String>> {
        val s = mutableListOf<Pair<Int, String>>()
        if (type == EyeService.REST_LONG) {
            s += 0 to "好，我們休息一下。放下手機，慢慢站起來，走一走。"
            val cycle = listOf(
                "走到窗邊，看看最遠的地方……讓眼睛停在那裡。",
                "輕輕地眨眼……慢慢眨，眨十下。",
                "眼睛慢慢往左看……", "再慢慢往右看……", "往上看……", "往下看……", "回到遠方，放鬆。",
                "轉一轉肩膀……輕輕伸展脖子。",
                "深深吸一口氣……再慢慢吐出來。",
                "閉上眼睛，休息一下……",
                "慢慢睜開眼睛，再看向遠方。",
            )
            val gaps = listOf(15, 15, 4, 4, 4, 4, 10, 15, 12, 15, 15)  // 每句之後隔幾秒
            var t = 12
            var i = 0
            while (t < durSec - 20) {
                s += t to cycle[i % cycle.size]
                t += gaps[i % gaps.size]
                i++
            }
            s += (durSec - 15).coerceAtLeast(1) to "休息快結束了……最後再看一次遠方。"
        } else {
            val base = listOf(
                0 to "讓眼睛離開螢幕……看向遠方。",
                8 to "輕輕地眨眼……慢慢的。",
                16 to "眼睛慢慢往左看……",
                20 to "再往右看……",
                24 to "往上看……",
                28 to "往下看……",
                32 to "回到遠方，放鬆。",
                40 to "閉上眼睛，休息一下……",
                55 to "慢慢睜開眼睛，看向遠方。",
                65 to "輕輕眨眼……",
                75 to "眼睛慢慢往左看……", 79 to "再往右看……", 83 to "往上看……", 87 to "往下看……",
                91 to "回到遠方，放鬆。",
                100 to "深深吸一口氣……再看遠一點。",
            )
            s += base.filter { it.first == 0 || it.first <= durSec - 5 }
        }
        return s
    }
}

