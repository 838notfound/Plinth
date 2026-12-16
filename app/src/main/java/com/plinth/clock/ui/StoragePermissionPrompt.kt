package com.plinth.clock.ui

import android.Manifest
import android.content.Context
import android.os.Build
import androidx.appcompat.app.AlertDialog
import com.plinth.clock.R
import com.plinth.clock.alarm.StorageAudioHelper

object StoragePermissionPrompt {

    val LEGACY_PERMISSIONS = arrayOf(
        Manifest.permission.READ_EXTERNAL_STORAGE,
        Manifest.permission.WRITE_EXTERNAL_STORAGE
    )

    fun showDialog(
        context: Context,
        onRequestLegacyRuntime: () -> Unit,
        onLater: (() -> Unit)? = null
    ) {
        AlertDialog.Builder(context)
            .setTitle(R.string.storage_perm_title)
            .setMessage(R.string.storage_perm_msg)
            .setPositiveButton(R.string.storage_grant_action) { _, _ ->
                launchGrantFlow(context, onRequestLegacyRuntime)
            }
            .setNegativeButton(R.string.storage_later_action) { _, _ ->
                onLater?.invoke()
            }
            .show()
    }

    fun launchGrantFlow(context: Context, onRequestLegacyRuntime: () -> Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                context.startActivity(StorageAudioHelper.buildAllFilesAccessIntent(context))
            } catch (_: Exception) {
                try {
                    context.startActivity(StorageAudioHelper.buildFallbackAllFilesAccessIntent())
                } catch (_: Exception) {
                }
            }
        } else {
            onRequestLegacyRuntime()
        }
    }
}
