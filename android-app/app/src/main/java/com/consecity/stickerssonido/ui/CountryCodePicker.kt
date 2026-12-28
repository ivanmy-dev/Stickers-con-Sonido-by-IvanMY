package com.consecity.stickerssonido.ui

import android.content.Context
import android.text.InputType
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.widget.doAfterTextChanged
import com.consecity.stickerssonido.R

data class CountryDialCode(
    val flag: String,
    val iso: String,
    val name: String,
    val dialDigits: String
) {
    fun buttonLabel(): String = if (flag.isNotBlank()) "$flag +$dialDigits ▾" else "+$dialDigits ▾"
    fun listLabel(): String = "${flag.ifBlank { iso }} $name (+$dialDigits)"
}

/** Selector local de código telefónico de país sin requerir permisos del sistema. */
object CountryCodePicker {

    val DEFAULT_CHILE = CountryDialCode("🇨🇱", "CL", "Chile", "56")

    val COUNTRIES: List<CountryDialCode> = listOf(
        DEFAULT_CHILE,
        CountryDialCode("🇦🇷", "AR", "Argentina", "54"),
        CountryDialCode("🇲🇽", "MX", "México", "52"),
        CountryDialCode("🇵🇪", "PE", "Perú", "51"),
        CountryDialCode("🇨🇴", "CO", "Colombia", "57"),
        CountryDialCode("🇪🇸", "ES", "España", "34"),
        CountryDialCode("🇺🇸", "US", "Estados Unidos / Canadá", "1"),
        CountryDialCode("🇧🇷", "BR", "Brasil", "55"),
        CountryDialCode("🇺🇾", "UY", "Uruguay", "598"),
        CountryDialCode("🇵🇾", "PY", "Paraguay", "595"),
        CountryDialCode("🇧🇴", "BO", "Bolivia", "591"),
        CountryDialCode("🇪🇨", "EC", "Ecuador", "593"),
        CountryDialCode("🇻🇪", "VE", "Venezuela", "58"),
        CountryDialCode("🇨🇷", "CR", "Costa Rica", "506"),
        CountryDialCode("🇵🇦", "PA", "Panamá", "507"),
        CountryDialCode("🇬🇹", "GT", "Guatemala", "502"),
        CountryDialCode("🇭🇳", "HN", "Honduras", "504"),
        CountryDialCode("🇸🇻", "SV", "El Salvador", "503"),
        CountryDialCode("🇳🇮", "NI", "Nicaragua", "505"),
        CountryDialCode("🇨🇺", "CU", "Cuba", "53"),
        CountryDialCode("🇩🇴", "DO", "República Dominicana", "1809"),
        CountryDialCode("🇵🇷", "PR", "Puerto Rico", "1787"),
        CountryDialCode("🇫🇷", "FR", "Francia", "33"),
        CountryDialCode("🇩🇪", "DE", "Alemania", "49"),
        CountryDialCode("🇮🇹", "IT", "Italia", "39"),
        CountryDialCode("🇬🇧", "GB", "Reino Unido", "44"),
        CountryDialCode("🇵🇹", "PT", "Portugal", "351"),
        CountryDialCode("🇯🇵", "JP", "Japón", "81"),
        CountryDialCode("🇰🇷", "KR", "Corea del Sur", "82")
    )

    /** Combina el código elegido y el número ingresado, evitando duplicar el prefijo si pegaron +código. */
    fun buildFullPhoneNumber(selectedDialDigits: String, rawInput: String): String {
        val code = selectedDialDigits.filter { it.isDigit() }
        val trimmed = rawInput.trim()
        val inputDigits = trimmed.filter { it.isDigit() }
        if (inputDigits.isBlank()) return ""

        if (trimmed.startsWith("+")) {
            return if (inputDigits.length >= 8) "+$inputDigits" else "+$code$inputDigits"
        }

        val localDigits = if (code.isNotEmpty() && inputDigits.startsWith(code) && inputDigits.length - code.length >= 7) {
            inputDigits.removePrefix(code)
        } else {
            inputDigits
        }
        return "+$code$localDigits"
    }

    fun showPickerDialog(
        context: Context,
        onSelected: (CountryDialCode) -> Unit
    ) {
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        val container = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad / 2, pad, 0)
        }
        val searchInput = EditText(context).apply {
            hint = context.getString(R.string.picker_search_hint)
            setTextColor(ContextCompat.getColor(context, R.color.ivan_text_main))
            setHintTextColor(ContextCompat.getColor(context, R.color.ivan_text_subtle))
            isSingleLine = true
            maxLines = 1
        }
        val listView = ListView(context).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (280 * context.resources.displayMetrics.density).toInt()
            )
        }
        container.addView(searchInput)
        container.addView(listView)

        var filtered = COUNTRIES.toList()
        val adapter = ArrayAdapter(
            context,
            android.R.layout.simple_list_item_1,
            filtered.map { it.listLabel() }.toMutableList()
        )
        listView.adapter = adapter

        val dialog = AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.picker_title))
            .setView(container)
            .setNeutralButton(context.getString(R.string.picker_other_code)) { _, _ ->
                showManualCodeDialog(context, onSelected)
            }
            .setNegativeButton(context.getString(R.string.btn_cancel), null)
            .create()

        searchInput.doAfterTextChanged { text ->
            val q = text?.toString()?.trim()?.lowercase().orEmpty()
            filtered = if (q.isBlank()) {
                COUNTRIES
            } else {
                COUNTRIES.filter {
                    it.name.lowercase().contains(q) ||
                        it.iso.lowercase().contains(q) ||
                        it.dialDigits.contains(q.removePrefix("+"))
                }
            }
            adapter.clear()
            adapter.addAll(filtered.map { it.listLabel() })
            adapter.notifyDataSetChanged()
        }

        listView.setOnItemClickListener { _, _, position, _ ->
            filtered.getOrNull(position)?.let { chosen ->
                onSelected(chosen)
                dialog.dismiss()
            }
        }

        dialog.show()
    }

    private fun showManualCodeDialog(
        context: Context,
        onSelected: (CountryDialCode) -> Unit
    ) {
        val pad = (18 * context.resources.displayMetrics.density).toInt()
        val input = EditText(context).apply {
            hint = context.getString(R.string.picker_manual_hint)
            inputType = InputType.TYPE_CLASS_PHONE
            setTextColor(ContextCompat.getColor(context, R.color.ivan_text_main))
            setHintTextColor(ContextCompat.getColor(context, R.color.ivan_text_subtle))
            setPadding(pad, pad / 2, pad, pad / 2)
        }
        AlertDialog.Builder(context)
            .setTitle(context.getString(R.string.picker_manual_title))
            .setView(input)
            .setPositiveButton(context.getString(R.string.btn_use)) { _, _ ->
                val digits = input.text?.toString().orEmpty().filter { it.isDigit() }
                if (digits.isBlank() || digits.length > 4) {
                    Toast.makeText(context, context.getString(R.string.picker_invalid_code), Toast.LENGTH_SHORT).show()
                } else {
                    onSelected(CountryDialCode("", "INTL", context.getString(R.string.picker_other_name), digits))
                }
            }
            .setNegativeButton(context.getString(R.string.btn_cancel), null)
            .show()
    }
}
