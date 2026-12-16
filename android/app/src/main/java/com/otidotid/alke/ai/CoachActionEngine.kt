package com.otidotid.alke.ai

/** Single local routing boundary. A model reply alone can never execute a mutation. */
internal object CoachActionEngine {
    sealed interface Intent {
        data class Reminder(val action:TrainingReminderCommand.Action):Intent
        data object Food:Intent
        data object Block:Intent
        data object ResolveCondition:Intent
        data object Chat:Intent
    }
    private val resolved=Regex("""^(?:(?:coach|alke|tolong|please)[,:\s]+)*(?:saya (?:sudah|udah|telah) (?:sembuh|pulih)(?: dari (?:sakit|cedera)(?: saya)?)?|(?:hapus|akhiri|clear|reset) (?:catatan )?(?:kondisi sakit|kondisi cedera|kondisi kesehatan|current condition)|(?:i have recovered|i am fully recovered))[.! ]*$""",RegexOption.IGNORE_CASE)
    fun route(question:String, previousUser:String=""):Intent {
        TrainingReminderCommand.parse(question)?.let { return Intent.Reminder(it) }
        if(resolved.matches(question.trim())) return Intent.ResolveCondition
        if(CoachBlockAction.requested(question)) return Intent.Block
        if(CoachFoodAction.requested(question,previousUser)) return Intent.Food
        return Intent.Chat
    }
}
