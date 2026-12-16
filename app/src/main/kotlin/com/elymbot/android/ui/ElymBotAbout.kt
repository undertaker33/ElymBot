package com.elymbot.android.ui

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import com.elymbot.android.BuildConfig
import com.elymbot.android.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private const val ProjectUrl = "https://github.com/undertaker33/ElymBot"

internal data class InstalledVersionInfo(
    val versionName: String,
    val versionCode: Long,
)

@Composable
internal fun rememberInstalledVersionInfo(): InstalledVersionInfo? {
    val context = LocalContext.current
    val versionInfo by produceState<InstalledVersionInfo?>(null, context) {
        value = withContext(Dispatchers.IO) { context.installedVersionInfo() }
    }
    return versionInfo
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AboutPage(
    back: () -> Unit,
    update: AppUpdateState,
    onCheckForUpdate: () -> Unit,
    onShowUpdate: () -> Unit,
) {
    val context = LocalContext.current
    val versionInfo = rememberInstalledVersionInfo()
    val license = stringResource(R.string.elym_about_mit)

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back)
            Text(
                stringResource(R.string.elym_about), color = Ink, fontSize = 20.sp,
                fontWeight = FontWeight.Bold, modifier = Modifier.semantics { heading() },
            )
        }
        Column(
            Modifier.fillMaxWidth().then(LocalPageBodyMotion.current)
                .verticalScroll(rememberScrollState()).padding(horizontal = 18.dp)
                .padding(top = 36.dp, bottom = 24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                painterResource(R.mipmap.icon), contentDescription = null,
                modifier = Modifier.size(106.dp).clip(RoundedCornerShape(26.dp)),
            )
            Spacer(Modifier.height(20.dp))
            Text(
                stringResource(R.string.app_name), color = Ink, fontSize = 30.sp,
                fontWeight = FontWeight.Bold, textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                versionInfo?.let { info ->
                    AboutChip(stringResource(R.string.elym_about_version, shortDisplayVersion(info.versionName)), Accent, AccentInk)
                }
                AboutChip(license, Soft, Ink)
            }
            Spacer(Modifier.height(40.dp))

            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth()) {
                Group {
                    versionInfo?.let { info ->
                        val fullVersion = formatFullVersionLabel(
                            versionName = info.versionName,
                            versionCode = info.versionCode,
                            releaseChannel = BuildConfig.RELEASE_CHANNEL,
                            isDebug = BuildConfig.DEBUG,
                        )
                        AboutVersionRow(
                            title = stringResource(R.string.elym_about_version_number),
                            value = fullVersion,
                        )
                        HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
                    }
                    ListRow(
                        stringResource(R.string.elym_update_check), R.drawable.elym_clock, onCheckForUpdate,
                        subtitle = stringResource(update.status.label), enabled = update.status != AppUpdateUiStatus.Checking,
                    )
                    val candidate = update.availableUpdate
                    if (update.status == AppUpdateUiStatus.UpdateAvailable && candidate != null) {
                        HorizontalDivider(color = Line)
                        ListRow(
                            stringResource(R.string.elym_update_view), R.drawable.elym_box, onShowUpdate,
                            subtitle = formatUpdateCandidateVersionLabel(
                                versionName = candidate.versionName,
                                versionCode = candidate.versionCode,
                                releaseChannel = BuildConfig.RELEASE_CHANNEL,
                            ),
                        )
                    }
                }
                Spacer(Modifier.height(18.dp))
                Section(stringResource(R.string.elym_about_links)) {
                    ListRow(
                        stringResource(R.string.elym_about_repository), R.drawable.elym_sliders,
                        { context.openProjectLink(ProjectUrl) }, subtitle = ProjectUrl.removePrefix("https://"),
                    )
                    HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
                    ListRow(
                        stringResource(R.string.elym_about_releases), R.drawable.elym_box,
                        { context.openProjectLink("$ProjectUrl/releases") },
                    )
                    HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
                    ListRow(
                        stringResource(R.string.elym_about_license), R.drawable.elym_info,
                        { context.openProjectLink("$ProjectUrl/blob/main/LICENSE") },
                    )
                }
            }
        }
    }
}

internal val AppUpdateUiStatus.label: Int get() = when (this) {
    AppUpdateUiStatus.Checking -> R.string.elym_update_checking
    AppUpdateUiStatus.UpToDate -> R.string.elym_update_current
    AppUpdateUiStatus.UpdateAvailable -> R.string.elym_update_available
    AppUpdateUiStatus.MetadataMissing -> R.string.elym_update_missing
    AppUpdateUiStatus.NetworkError -> R.string.elym_update_network_error
    AppUpdateUiStatus.InvalidRelease -> R.string.elym_update_invalid
    AppUpdateUiStatus.IncompatiblePackage, AppUpdateUiStatus.IncompatibleInstallation -> R.string.elym_update_incompatible
}

private fun stripLeadingVersionPrefix(versionName: String): String {
    val trimmed = versionName.trim()
    return if (
        trimmed.length >= 2 &&
        (trimmed[0] == 'v' || trimmed[0] == 'V') &&
        trimmed[1].isDigit()
    ) {
        trimmed.substring(1)
    } else {
        trimmed
    }
}

internal fun shortDisplayVersion(versionName: String): String =
    stripLeadingVersionPrefix(versionName).substringBefore('-').substringBefore('+').trim()

internal fun formatFullVersionLabel(
    versionName: String,
    versionCode: Long?,
    releaseChannel: String,
    isDebug: Boolean,
): String {
    val trimmed = stripLeadingVersionPrefix(versionName)
    if (trimmed.isEmpty()) return ""
    if (!releaseChannel.equals("alpha", ignoreCase = true)) {
        return shortDisplayVersion(trimmed)
    }
    val lower = trimmed.lowercase()
    val full = buildString {
        append(trimmed)
        if (!lower.contains("-alpha")) {
            append("-alpha")
        }
        if (isDebug && !lower.contains("-debug")) {
            append("-debug")
        }
    }
    return if (versionCode != null && versionCode > 0L) "$full ($versionCode)" else full
}

internal fun formatUpdateCandidateVersionLabel(
    versionName: String,
    versionCode: Long?,
    releaseChannel: String,
): String {
    val trimmed = stripLeadingVersionPrefix(versionName)
    if (trimmed.isEmpty()) return ""
    if (!releaseChannel.equals("alpha", ignoreCase = true)) {
        return shortDisplayVersion(trimmed)
    }
    val lower = trimmed.lowercase()
    val full = if (!lower.contains("-alpha")) {
        "$trimmed-alpha"
    } else {
        trimmed
    }
    return if (versionCode != null && versionCode > 0L) "$full ($versionCode)" else full
}

internal fun resolveCurrentVersionLabel(
    installedVersionName: String?,
    installedVersionCode: Long?,
    fallbackVersionName: String?,
    fallbackVersionCode: Long?,
    releaseChannel: String,
    isDebug: Boolean,
): String? {
    val nameFromUpdate = installedVersionName?.trim()?.takeIf { it.isNotEmpty() }
    val name: String
    val code: Long?
    if (nameFromUpdate != null) {
        name = nameFromUpdate
        code = installedVersionCode ?: fallbackVersionCode?.takeIf {
            fallbackVersionName?.trim() == nameFromUpdate
        }
    } else {
        name = fallbackVersionName?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        code = fallbackVersionCode
    }
    return formatFullVersionLabel(
        versionName = name,
        versionCode = code,
        releaseChannel = releaseChannel,
        isDebug = isDebug,
    ).takeIf { it.isNotEmpty() }
}

@Composable
private fun AboutVersionRow(title: String, value: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 63.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(34.dp).background(Soft, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.elym_info), null, Modifier.size(18.dp), tint = Accent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(value, fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun AboutChip(label: String, background: Color, foreground: Color) {
    Text(
        label, color = foreground, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
        modifier = Modifier.background(background, CircleShape).padding(horizontal = 13.dp, vertical = 5.dp),
    )
}

@Suppress("DEPRECATION")
internal fun Context.installedVersionInfo(): InstalledVersionInfo? = try {
    val info = packageManager.getPackageInfo(packageName, 0)
    val name = info.versionName?.takeIf { it.isNotBlank() } ?: return null
    val code = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
    InstalledVersionInfo(versionName = name, versionCode = code)
} catch (_: PackageManager.NameNotFoundException) {
    null
}

private fun Context.openProjectLink(url: String) {
    try {
        startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (_: ActivityNotFoundException) {
        Toast.makeText(this, R.string.elym_about_browser_unavailable, Toast.LENGTH_SHORT).show()
    }
}
