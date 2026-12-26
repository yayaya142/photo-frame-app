package io.github.yayaya142.photoframe.system

object NightSchedule {
    /** Times are minutes since midnight. The night may cross midnight; equal times mean no night. */
    fun isNight(nowMin: Int, startMin: Int, endMin: Int): Boolean = when {
        startMin == endMin -> false
        startMin < endMin -> nowMin in startMin until endMin
        else -> nowMin >= startMin || nowMin < endMin
    }
}
