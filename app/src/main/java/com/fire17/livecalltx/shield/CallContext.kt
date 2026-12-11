package com.fire17.livecalltx.shield

import org.json.JSONObject

/**
 * v0.4.0: who is on the other side of this call. Pure JVM: built from whatever Android gave us (the number needs
 * READ_CALL_LOG, the name needs READ_CONTACTS). Every field degrades gracefully when a permission is denied:
 * no number -> "מספר לא מזוהה", number but no contact access -> the formatted number.
 *
 * Privacy: the number and the name are shown on the local call screen only. The judge gets only
 * [direction], [known] and [kind] (never the number), and diag/Genie Link get nothing from here.
 */
data class CallContext(
    val direction: Direction = Direction.UNKNOWN,
    val number: String? = null,
    val displayName: String? = null,
    val known: Boolean? = null,       // null = we could not check (no READ_CONTACTS or no number)
    val kind: NumberKind = NumberKind.UNKNOWN,
) {
    enum class Direction(val id: String, val he: String) {
        INCOMING("incoming", "שיחה נכנסת"), OUTGOING("outgoing", "שיחה יוצאת"), UNKNOWN("unknown", "שיחה")
    }

    enum class NumberKind(val id: String, val he: String) {
        LOCAL("local", "מספר ישראלי"), FOREIGN("foreign", "מספר מחו״ל"), HIDDEN("hidden", "מספר חסוי"), UNKNOWN("unknown", "לא ידוע")
    }

    /** The far side's name on screen: contact name, else the formatted number, else a clean fallback. */
    val title: String get() = displayName?.takeIf { it.isNotBlank() }
        ?: when (kind) {
            NumberKind.HIDDEN -> HIDDEN_TITLE
            else -> number?.takeIf { it.isNotBlank() }?.let { format(it) } ?: UNKNOWN_TITLE
        }

    /** A short subtitle under the name, e.g. "שיחה נכנסת · מספר מחו״ל". */
    val subtitle: String get() = listOfNotNull(
        direction.he,
        when {
            kind == NumberKind.FOREIGN -> kind.he
            known == false && kind != NumberKind.HIDDEN -> "לא באנשי הקשר"
            displayName != null && number != null -> format(number)
            else -> null
        },
    ).joinToString(" · ")

    /** Unknown caller = not a saved contact (or we can't tell) and not an outgoing call we placed ourselves. */
    val isStranger: Boolean get() = known != true

    fun toJson(): JSONObject = JSONObject().put("title", title).put("subtitle", subtitle)
        .put("direction", direction.id).put("known", known ?: JSONObject.NULL).put("kind", kind.id)
        // shield-ui's short fields (local screen only): name, number ("" when hidden), dir "in"|"out"|"".
        .put("name", displayName.orEmpty()).put("number", if (kind == NumberKind.HIDDEN) "" else number?.let { format(it) }.orEmpty())
        .put("dir", when (direction) { Direction.INCOMING -> "in"; Direction.OUTGOING -> "out"; else -> "" })

    companion object {
        const val UNKNOWN_TITLE = "מספר לא מזוהה"
        const val HIDDEN_TITLE = "מספר חסוי"
        val NONE = CallContext()

        /** Build from raw platform values. [number] may be null (permission denied / hidden) or a provider marker. */
        fun of(direction: Direction, number: String?, displayName: String?, contactsReadable: Boolean): CallContext {
            val kind = classify(number)
            val clean = if (kind == NumberKind.HIDDEN || kind == NumberKind.UNKNOWN) null else number?.trim()
            val name = displayName?.trim()?.takeIf { it.isNotEmpty() }
            val known = when {
                name != null -> true
                clean == null || !contactsReadable -> null
                else -> false
            }
            return CallContext(direction, clean, name, known, kind)
        }

        /** Israeli-centric classification; anything not local and not hidden that carries an international prefix is foreign. */
        fun classify(raw: String?): NumberKind {
            if (raw == null) return NumberKind.UNKNOWN
            val s = raw.trim()
            if (s.isEmpty()) return NumberKind.UNKNOWN
            val u = s.uppercase()
            if (u in HIDDEN_MARKERS || s.startsWith("-")) return NumberKind.HIDDEN
            val digits = s.filter { it.isDigit() || it == '+' }
            if (digits.isEmpty() || digits.count { it.isDigit() } < 3) return NumberKind.HIDDEN
            return when {
                digits.startsWith("+972") || digits.startsWith("00972") -> NumberKind.LOCAL
                digits.startsWith("+") || digits.startsWith("00") -> NumberKind.FOREIGN
                else -> NumberKind.LOCAL
            }
        }

        /** 0521234567 -> 052-123-4567, +972521234567 -> 052-123-4567; anything else is returned as-is. */
        fun format(raw: String): String {
            val d = raw.filter { it.isDigit() || it == '+' }
            val local = when {
                d.startsWith("+972") -> "0" + d.removePrefix("+972")
                d.startsWith("00972") -> "0" + d.removePrefix("00972")
                else -> d
            }
            if (local.startsWith("+") || local.startsWith("00")) return raw.trim()
            return when {
                local.length == 10 && local.startsWith("05") -> "${local.take(3)}-${local.substring(3, 6)}-${local.substring(6)}"
                local.length == 9 && local.startsWith("0") -> "${local.take(2)}-${local.substring(2, 5)}-${local.substring(5)}"
                else -> raw.trim()
            }
        }

        private val HIDDEN_MARKERS = setOf("PRIVATE", "UNKNOWN", "RESTRICTED", "ANONYMOUS", "WITHHELD", "P", "חסוי")
    }
}
