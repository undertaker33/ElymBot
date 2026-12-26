package com.elymbot.android.ui

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.elymbot.android.R

internal sealed interface MediaSpaceTreePickResult {
    data class Selected(val treeUri: Uri, val grantFlags: Int) : MediaSpaceTreePickResult
    data object Cancelled : MediaSpaceTreePickResult
    data object Invalid : MediaSpaceTreePickResult
}

internal class OpenMediaSpaceTreeContract : ActivityResultContract<Unit, MediaSpaceTreePickResult>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            )
        }

    override fun parseResult(resultCode: Int, intent: Intent?): MediaSpaceTreePickResult {
        if (resultCode == Activity.RESULT_CANCELED) return MediaSpaceTreePickResult.Cancelled
        if (resultCode != Activity.RESULT_OK) return MediaSpaceTreePickResult.Invalid
        val uri = intent?.data ?: return MediaSpaceTreePickResult.Invalid
        return MediaSpaceTreePickResult.Selected(uri, intent.flags)
    }
}

@Composable
internal fun mediaSpaceSummaryLabel(state: MediaSpaceUiState): String {
    if (!state.configured) return stringResource(R.string.media_space_not_selected)
    val name = state.directoryName?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        state.available && name != null -> stringResource(R.string.media_space_status_available_named, name)
        state.available -> stringResource(R.string.media_space_status_available)
        name != null -> stringResource(R.string.media_space_status_unavailable_named, name)
        else -> stringResource(R.string.media_space_status_unavailable)
    }
}
