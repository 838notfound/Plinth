package com.plinth.clock.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.plinth.clock.R
import com.plinth.clock.databinding.ActivitySettingsBinding
import com.plinth.clock.prefs.PlinthPrefs

class SettingsActivity : AppCompatActivity() {

    private lateinit var binding: ActivitySettingsBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        setTheme(PlinthPrefs.getAccentOption(this).appThemeRes)
        super.onCreate(savedInstanceState)

        binding = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.toolbar.setNavigationOnClickListener { finish() }

        if (savedInstanceState == null) {
            supportFragmentManager
                .beginTransaction()
                .replace(R.id.settings_container, SettingsFragment())
                .commit()
        }
    }
}
