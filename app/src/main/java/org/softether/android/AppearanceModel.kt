package org.softether.android

import android.app.Application
import android.content.Context
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

internal enum class Handedness(@StringRes val title: Int) {
    LEFT(R.string.handedness_left),
    RIGHT(R.string.handedness_right);

    companion object {
        fun fromPreference(value: String?) = entries.firstOrNull { it.name == value }
    }
}

internal class AppearanceModel(application: Application) : AndroidViewModel(application) {
    private val preferences = application.getSharedPreferences("appearance", Context.MODE_PRIVATE)
    private val selectedHand = MutableStateFlow(Handedness.fromPreference(preferences.getString("handedness", null)))
    val handedness = selectedHand.asStateFlow()

    fun chooseHandedness(choice: Handedness) {
        preferences.edit().putString("handedness", choice.name).apply()
        selectedHand.value = choice
    }
}
