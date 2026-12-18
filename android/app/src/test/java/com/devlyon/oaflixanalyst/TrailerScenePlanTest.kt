package com.devlyon.oaflixanalyst

import org.junit.Assert.*
import org.junit.Test
class TrailerScenePlanTest {
 @Test fun suggestionsStayInsideOpeningAndDoNotOverlap() {
  val ranges = TrailerScenePlan.suggest(600000, (1L..100L).map { it * 6000 })
  assertTrue(ranges.isNotEmpty())
  assertTrue(ranges.size <= 7)
  assertTrue(ranges.all { it.startMs >= 0 && it.endMs <= 210000 && it.endMs - it.startMs <= 6500 })
  assertTrue(ranges.zipWithNext().all { (a,b) -> a.endMs <= b.startMs })
 }
 @Test fun noUnsafeRangesForVeryShortFootage() {
  assertTrue(TrailerScenePlan.suggest(1000, emptyList()).isEmpty())
 }
}
