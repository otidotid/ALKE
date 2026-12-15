package com.otidotid.alke.ai
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
@RunWith(RobolectricTestRunner::class)
class CoachFoodActionTest {
    @Test fun casualLog() {
        assertTrue(CoachFoodAction.requested("Barusan makan 50 gram martabak coklat masukin ya ke ALKE"))
        assertTrue(CoachFoodAction.requested("Tadi saya makan 500 gram roti coklat masukin ya ke aplikasi ALKE"))
        assertTrue(CoachFoodAction.requested("masukin ke alke utk log calories","Tadi makan 500 gram roti coklat"))
        assertTrue(CoachFoodAction.requested("catat yang tadi","Tadi makan 500 gram roti coklat"))
        assertFalse(CoachFoodAction.requested("Berapa kalori martabak coklat?"))
        assertFalse(CoachFoodAction.requested("Jangan catat makanan ini"))
        assertFalse(CoachFoodAction.requested("Remind saya log food jam 12 siang"))
    }
    @Test fun draftValidation() {
        val d=CoachFoodAction.parse("""{"intent":"food_log","nutrition":{"foodName":"Martabak coklat","servingDescription":"50 g","servingGrams":50,"caloriesKcal":180,"proteinGrams":4,"carbohydrateGrams":25,"fatGrams":7}}""")
        assertEquals(50.0,d?.nutrition?.servingGrams ?: 0.0,0.0)
        assertNull(CoachFoodAction.parse("""{"intent":"food_log","nutrition":{"foodName":"A","servingDescription":"50 g","caloriesKcal":-1}}"""))
        assertNull(CoachFoodAction.parse("Saved"))
    }
}
