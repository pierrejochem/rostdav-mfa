package app.rustmfa.android.ui.design

enum class RingState { Normal, Urgent }

/** The last five seconds of a countdown are urgent. */
fun isUrgent(secondsLeft: Long): Boolean = secondsLeft <= 5

fun ringColor(secondsLeft: Int, total: Int): RingState = if (isUrgent(secondsLeft.toLong())) RingState.Urgent else RingState.Normal

fun ringProgress(secondsLeft: Int, total: Int): Float = if (total <= 0) 0f else (secondsLeft.toFloat() / total).coerceIn(0f, 1f)

/** "482731" becomes "482 731", "48217316" becomes "4821 7316"; other lengths stay as they are. */
fun groupCode(code: String): String = if (code.length == 6 || code.length == 8) code.substring(0, code.length / 2) + " " + code.substring(code.length / 2) else code
