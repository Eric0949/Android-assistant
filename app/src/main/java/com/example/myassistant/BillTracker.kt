package com.example.myassistant

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

// Bill due-date tracker. Stores bills locally and reminds on the due date.
object BillTracker {
    data class Bill(
        val id: String,
        val name: String,
        val amount: String,
        val dueDate: String,
        val paid: Boolean
    )

    private const val PREFS = "maple_bill_tracker"
    private const val KEY_BILLS = "bills_json"
    private const val KEY_LAST_REMINDER_DAY = "last_reminder_day"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun today(): Calendar = Calendar.getInstance()

    private fun formatDay(cal: Calendar): String =
        SimpleDateFormat("yyyy-MM-dd", Locale.US).format(cal.time)

    private fun parseDay(raw: String): String? {
        val text = raw.trim().lowercase().replace(",", " ")
            .replace(Regex("\\s+"), " ")
        if (text.isEmpty()) return null
        // Year-month-day, for example 2027-01-05.
        Regex("^(\\d{4})[-/](\\d{1,2})[-/](\\d{1,2})$").find(text)?.let { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return null
            val mo = m.groupValues[2].toIntOrNull() ?: return null
            val d = m.groupValues[3].toIntOrNull() ?: return null
            return checkedDate(y, mo, d)
        }
        // Month name and day, for example jan 5 or january 5 2027.
        val monthNames = listOf(
            "january", "february", "march", "april", "may", "june",
            "july", "august", "september", "october", "november", "december"
        )
        Regex("^([a-z]+) (\\d{1,2})(?: (\\d{4}))?$").find(text)?.let { m ->
            val name = m.groupValues[1]
            val mo = monthNames.indexOfFirst { it == name || it.startsWith(name) && name.length >= 3 } + 1
            if (mo <= 0) return null
            val d = m.groupValues[2].toIntOrNull() ?: return null
            val year = m.groupValues[3].toIntOrNull()
            if (year != null) return checkedDate(year, mo, d)
            val now = today()
            var cal = Calendar.getInstance().apply {
                set(Calendar.YEAR, now.get(Calendar.YEAR))
                set(Calendar.MONTH, mo - 1)
                set(Calendar.DAY_OF_MONTH, d)
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            if (cal.before(now)) {
                cal = Calendar.getInstance().apply {
                    set(Calendar.YEAR, now.get(Calendar.YEAR) + 1)
                    set(Calendar.MONTH, mo - 1)
                    set(Calendar.DAY_OF_MONTH, d)
                }
            }
            return formatDay(cal)
        }
        // Month/day, for example 1/5.
        Regex("^(\\d{1,2})/(\\d{1,2})$").find(text)?.let { m ->
            val mo = m.groupValues[1].toIntOrNull() ?: return null
            val d = m.groupValues[2].toIntOrNull() ?: return null
            val now = today()
            var cal = Calendar.getInstance().apply {
                set(Calendar.YEAR, now.get(Calendar.YEAR))
                set(Calendar.MONTH, mo - 1)
                set(Calendar.DAY_OF_MONTH, d)
            }
            if (cal.before(now)) cal.set(Calendar.YEAR, now.get(Calendar.YEAR) + 1)
            return checkedDate(cal.get(Calendar.YEAR), mo, d)
        }
        return null
    }

    private fun checkedDate(year: Int, month: Int, day: Int): String? {
        return try {
            val cal = Calendar.getInstance().apply {
                isLenient = false
                set(year, month - 1, day, 0, 0, 0)
                set(Calendar.MILLISECOND, 0)
            }
            formatDay(cal)
        } catch (ignored: Exception) {
            null
        }
    }

    fun bills(context: Context): List<Bill> {
        return try {
            val raw = prefs(context).getString(KEY_BILLS, "[]").orEmpty()
            val arr = JSONArray(raw)
            val out = ArrayList<Bill>()
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val name = obj.optString("name").trim()
                val due = obj.optString("due").trim()
                if (name.isEmpty() || due.isEmpty()) continue
                out.add(
                    Bill(
                        id = obj.optString("id", "bill_$i"),
                        name = name,
                        amount = obj.optString("amount").trim(),
                        dueDate = due,
                        paid = obj.optBoolean("paid", false)
                    )
                )
            }
            out.sortedWith(compareBy<Bill> { it.paid }.thenBy { it.dueDate })
        } catch (ignored: Exception) {
            emptyList()
        }
    }

    private fun save(context: Context, list: List<Bill>) {
        try {
            val arr = JSONArray()
            for (b in list) {
                arr.put(
                    JSONObject()
                        .put("id", b.id)
                        .put("name", b.name)
                        .put("amount", b.amount)
                        .put("due", b.dueDate)
                        .put("paid", b.paid)
                )
            }
            prefs(context).edit().putString(KEY_BILLS, arr.toString()).apply()
        } catch (ignored: Exception) {
        }
    }

    @Synchronized
    fun add(context: Context, name: String, amount: String, dueDate: String): Bill {
        val cleanName = name.trim().take(60)
        val list = bills(context).toMutableList()
        val existing = list.indexOfFirst { it.name.equals(cleanName, ignoreCase = true) && !it.paid }
        val id = if (existing >= 0) list[existing].id else "bill_${System.currentTimeMillis()}"
        val bill = Bill(id, cleanName, amount.trim().take(20), dueDate, false)
        if (existing >= 0) list[existing] = bill else list.add(bill)
        save(context, list)
        return bill
    }

    @Synchronized
    fun markPaid(context: Context, name: String): Boolean {
        val list = bills(context).toMutableList()
        val pos = list.indexOfFirst { it.name.equals(name.trim(), ignoreCase = true) }
        if (pos < 0) return false
        list[pos] = list[pos].copy(paid = true)
        save(context, list)
        return true
    }

    @Synchronized
    fun remove(context: Context, name: String): Boolean {
        val list = bills(context).toMutableList()
        val before = list.size
        list.removeAll { it.name.equals(name.trim(), ignoreCase = true) }
        if (list.size == before) return false
        save(context, list)
        return true
    }

    fun clear(context: Context) {
        prefs(context).edit().remove(KEY_BILLS).apply()
    }

    private fun daysUntil(dueDate: String): Int? {
        return try {
            val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
            val due = fmt.parse(dueDate) ?: return null
            val todayCal = today().apply {
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            val dueCal = Calendar.getInstance().apply {
                time = due
                set(Calendar.HOUR_OF_DAY, 0)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }
            ((dueCal.timeInMillis - todayCal.timeInMillis) / 86400000L).toInt()
        } catch (ignored: Exception) {
            null
        }
    }

    private fun statusText(bill: Bill): String {
        if (bill.paid) return "paid"
        val days = daysUntil(bill.dueDate) ?: return "due ${bill.dueDate}"
        return when {
            days < 0 -> "OVERDUE by ${-days} day${if (days == -1) "" else "s"}"
            days == 0 -> "DUE TODAY"
            days == 1 -> "due tomorrow"
            else -> "due in $days days"
        }
    }

    fun summary(context: Context): String {
        val list = bills(context)
        if (list.isEmpty()) {
            return "No bills saved. Say: add bill electric 1500 due 2027-01-05."
        }
        val sb = StringBuilder("Bills (${list.size}): ")
        sb.append(
            list.joinToString("; ") { b ->
                val amount = if (b.amount.isBlank()) "" else " ${b.amount}"
                "${b.name}$amount - ${statusText(b)} (${b.dueDate})"
            }
        )
        return sb.toString()
    }

    // Reminder text for due today or overdue bills. Returns null once per day if nothing is due.
    fun dueReminder(context: Context): String? {
        val day = formatDay(today())
        if (prefs(context).getString(KEY_LAST_REMINDER_DAY, "").orEmpty() == day) return null
        val due = bills(context).filter {
            !it.paid && (daysUntil(it.dueDate) ?: 99) <= 0
        }
        if (due.isEmpty()) return null
        prefs(context).edit().putString(KEY_LAST_REMINDER_DAY, day).apply()
        return "Bill reminder: " + due.joinToString("; ") { b ->
            val amount = if (b.amount.isBlank()) "" else " ${b.amount}"
            "${b.name}$amount ${statusText(b)}"
        }
    }

    // Voice and typed commands. Returns null when the text is not a bill command.
    fun handleCommand(context: Context, rawQuery: String): String? {
        val q = rawQuery.trim()
        val lower = q.lowercase().trim('.', '!', '?', ',')
        val isBill = lower == "bills" || lower == "due bills" || lower == "my bills" ||
            lower == "bill list" || lower == "list bills" || lower == "show bills" ||
            lower == "clear bills" || lower == "delete all bills" ||
            lower.startsWith("add bill ") || lower.startsWith("new bill ") ||
            lower.startsWith("paid bill ") || lower.startsWith("mark bill ") ||
            lower.startsWith("mark ") || lower.startsWith("delete bill ") ||
            lower.startsWith("remove bill ")
        if (!isBill) return null
        if (lower == "clear bills" || lower == "delete all bills") {
            clear(context)
            return "All bills cleared."
        }
        if (lower == "bills" || lower == "due bills" || lower == "my bills" ||
            lower == "bill list" || lower == "list bills" || lower == "show bills"
        ) {
            return summary(context)
        }
        if (lower.startsWith("paid bill ") || lower.startsWith("mark bill ") ||
            lower.startsWith("mark ")
        ) {
            var name = q.substringAfter("bill ", "").trim()
            if (name.isEmpty()) name = q.substringAfter("mark ", "").trim()
            name = name.removeSuffix(" paid").removeSuffix(" as paid").trim()
            if (name.isEmpty()) return "Say: paid bill electric."
            return if (markPaid(context, name)) "$name marked as paid."
            else "I have no bill named $name."
        }
        if (lower.startsWith("delete bill ") || lower.startsWith("remove bill ")) {
            val name = q.substringAfter("bill ", "").trim()
            if (name.isEmpty()) return "Say: delete bill electric."
            return if (remove(context, name)) "Deleted bill $name."
            else "I have no bill named $name."
        }
        // Add a bill: "add bill electric 1500 due 2027-01-05" or "add bill rent due jan 5".
        val addPrefix = if (lower.startsWith("new bill ")) "new bill " else "add bill "
        val rest = q.substring(addPrefix.length).trim()
        val dueMatch = Regex("(?i)^(.+?)\\s+due\\s+(.+)$").find(rest)
            ?: return "Say: add bill electric 1500 due 2027-01-05."
        val head = dueMatch.groupValues[1].trim()
        val rawDate = dueMatch.groupValues[2].trim()
        val due = parseDay(rawDate) ?: return "I could not read the due date. Use a format like 2027-01-05 or jan 5."
        // Trailing number is the amount.
        val amountMatch = Regex("^(.*?)\\s+(?:p|php|₱)?\\s*(\\d+(?:[.,]\\d+)?)$").find(head)
        val name: String
        val amount: String
        if (amountMatch != null && amountMatch.groupValues[1].trim().isNotEmpty()) {
            name = amountMatch.groupValues[1].trim()
            amount = amountMatch.groupValues[2].replace(',', '.')
        } else {
            name = head
            amount = ""
        }
        if (name.isEmpty()) return "Say: add bill electric 1500 due 2027-01-05."
        val bill = add(context, name, amount, due)
        val amountText = if (bill.amount.isBlank()) "" else " for ${bill.amount}"
        return "Saved bill ${bill.name}$amountText, due ${bill.dueDate}."
    }
}
