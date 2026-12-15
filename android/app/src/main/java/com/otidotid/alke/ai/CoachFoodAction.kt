package com.otidotid.alke.ai
import org.json.JSONObject
import java.util.Locale

internal object CoachFoodAction {
    private val food=Regex("""\b(makan|minum|ate|drank|consumed|food|meal|kalori|calories|sarapan|snack|makanan|gram|grams|kcal|porsi|g)\b""",RegexOption.IGNORE_CASE)
    private val save=Regex("""\b(catat|simpan|masukin|masukkan|masukan|input|tambahkan|add|record|save|log)\b""",RegexOption.IGNORE_CASE)
    private val reference=Regex("""\b(ini|itu|tadi|this|that|it|tersebut)\b""",RegexOption.IGNORE_CASE)
    fun requested(text:String, previousUser:String=""):Boolean {
        if(Regex("""\b(jangan|don't|do not|tidak perlu|ga usah|gak usah|misalnya|contoh|kalau saya)\b""",RegexOption.IGNORE_CASE).containsMatchIn(text)) return false
        return TrainingReminderCommand.parse(text)==null && !CoachBlockAction.requested(text) &&
            save.containsMatchIn(text) && (food.containsMatchIn(text) || (reference.containsMatchIn(text) && food.containsMatchIn(previousUser)))
    }
    data class Draft(val answer:String,val nutrition:CloudCoachClient.NutritionEstimate?)
    fun parse(raw:String):Draft?=runCatching {
        val fence=96.toChar().toString().repeat(3)
        val clean=raw.trim().removePrefix(fence+"json").removePrefix(fence).removeSuffix(fence).trim()
        require(clean.length<=16000)
        val j=JSONObject(clean)
        if(j.optString("intent")=="clarify") return Draft(j.optString("answer").trim().take(500).ifBlank { "Berapa banyak makanan yang Anda konsumsi?" },null)
        if(j.optString("intent")!="food_log") return null
        val x=j.getJSONObject("nutrition")
        fun n(key:String,max:Double):Double? {
            if(!x.has(key)||x.isNull(key)) return null
            return x.optDouble(key,Double.NaN).also { require(it.isFinite() && it in 0.0..max) }
        }
        val name=x.getString("foodName").trim()
        val portion=x.getString("servingDescription").trim()
        require(name.length in 1..200 && portion.length in 1..250)
        val kcal=n("caloriesKcal",20000.0) ?: return null
        val low=n("minimumCaloriesKcal",20000.0)
        val high=n("maximumCaloriesKcal",20000.0)
        require(low==null||low<=kcal); require(high==null||high>=kcal)
        val grams=n("servingGrams",10000.0)
        require(grams==null||grams>0)
        val p=n("proteinGrams",2000.0); val c=n("carbohydrateGrams",3000.0); val f=n("fatGrams",2000.0)
        if(grams!=null) require(listOfNotNull(p,c,f).sum()<=grams*1.1)
        val assumptions=x.optJSONArray("assumptions")?.let { a -> (0 until minOf(a.length(),5)).map { a.optString(it).take(240) }.filter { it.isNotBlank() } }.orEmpty()
        val meal=x.optString("mealType","other").lowercase(Locale.ROOT).takeIf { it in setOf("breakfast","brunch","lunch","snack","afternoon_snack","dinner","evening_snack","late_night_snack","other") } ?: "other"
        Draft("Estimasi $name ($portion) siap. Periksa lalu simpan ke Calories Intake.",
            CloudCoachClient.NutritionEstimate(meal,name,portion,grams,kcal,low,high,p,c,f,n("fiberGrams",1000.0),
                x.optString("confidence").takeIf { it in setOf("low","medium","high") },assumptions,listOf("ChatGPT estimate; label not independently verified")))
    }.getOrNull()
}
