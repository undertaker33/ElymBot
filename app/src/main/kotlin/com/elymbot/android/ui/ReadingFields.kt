package com.elymbot.android.ui

import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import com.elymbot.android.R
import com.elymbot.core.contract.*
import kotlinx.coroutines.CancellationException

private enum class ReadingSource(val label: Int) {
    Search(R.string.tc_theme), Section(R.string.tc_section), Author(R.string.tc_author),
}

@Composable
private fun ReadingSourceFields(
    service: ElymBotUiService,
    sessionId: String,
    option: ScheduledReadingOption,
    initial: ScheduledReadingSource?,
): ScheduledReadingSource? {
    var type by rememberSaveable {
        mutableStateOf(when (initial) {
            is ScheduledReadingSource.Section -> ReadingSource.Section
            is ScheduledReadingSource.Author -> ReadingSource.Author
            else -> ReadingSource.Search
        })
    }
    var theme by rememberSaveable { mutableStateOf((initial as? ScheduledReadingSource.Search)?.theme.orEmpty()) }
    var tag by rememberSaveable { mutableStateOf((initial as? ScheduledReadingSource.Search)?.tag.orEmpty()) }
    var profile by rememberSaveable { mutableStateOf((initial as? ScheduledReadingSource.Author)?.profileUrl.orEmpty()) }
    var section by rememberSaveable { mutableStateOf((initial as? ScheduledReadingSource.Section)?.name) }
    TagStrip(rememberScrollState()) {
        ReadingSource.entries.forEach { choice ->
            TagChip(stringResource(choice.label), type == choice) { type = choice }
        }
    }
    return when (type) {
        ReadingSource.Search -> {
            Field(stringResource(R.string.tc_theme), theme, { theme = it.take(100) })
            Field(stringResource(R.string.tc_tag), tag, { tag = it.take(50) })
            if (theme.isBlank() && tag.isBlank()) null
            else ScheduledReadingSource.Search(theme.trim(), tag.trim().ifEmpty { null })
        }
        ReadingSource.Author -> {
            Field(stringResource(R.string.tc_profile), profile, { profile = it.take(1000) })
            profile.trim().takeIf { it.startsWith("https://") && it.length > 8 }?.let { ScheduledReadingSource.Author(it) }
        }
        ReadingSource.Section -> {
            var attempt by remember { mutableIntStateOf(0) }
            val result by produceState<ScheduledReadingSections?>(null, option.readGrant, attempt) {
                value = null
                value = try {
                    service.scheduledReadingSections(sessionId, option.readGrant)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    ScheduledReadingSections(emptyList(), false)
                }
            }
            val names = result?.names.orEmpty().distinct()
            when {
                result == null -> LinearProgressIndicator()
                names.isEmpty() -> Text(stringResource(R.string.tc_no_sections), color = Muted)
                result?.complete != true -> Text(stringResource(R.string.tc_partial), color = Muted)
            }
            section?.let { Text(it, color = Ink) }
            if (names.isNotEmpty()) TagStrip(rememberScrollState()) {
                names.forEach { name -> TagChip(name, name == section) { section = name } }
            }
            if (result != null && (names.isEmpty() || result?.complete != true)) {
                Action(stringResource(R.string.elym_retry), { attempt++ })
            }
            section?.takeIf { it in names || it == (initial as? ScheduledReadingSource.Section)?.name }
                ?.let { ScheduledReadingSource.Section(it) }
        }
    }
}

@Composable
private fun ScheduledReadingSource.description(): String = when (this) {
    is ScheduledReadingSource.Search -> when {
        theme.isBlank() -> stringResource(R.string.tc_tag_only, tag.orEmpty())
        tag.isNullOrBlank() -> stringResource(R.string.tc_search_value, theme)
        else -> stringResource(R.string.tc_tag_value, theme, tag.orEmpty())
    }
    is ScheduledReadingSource.Section -> stringResource(R.string.tc_section_value, name)
    is ScheduledReadingSource.Author -> stringResource(R.string.tc_author_value, profileUrl)
}

@Composable
internal fun ImmediateReadingSheet(
    service: ElymBotUiService,
    sessionId: String,
    options: List<ScheduledReadingOption>,
    canSend: Boolean,
    dismiss: () -> Unit,
    onPermissions: (() -> Unit)?,
    send: (String) -> Unit,
) {
    var selected by remember { mutableStateOf(options.singleOrNull()?.readGrant) }
    Sheet(stringResource(R.string.tc_read), dismiss, maxContentHeightFraction = 0.88f, deliberateSwipe = true) {
        if (options.isEmpty()) {
            Text(stringResource(R.string.tc_unavailable), color = Muted)
            if (onPermissions != null) Action(stringResource(R.string.tp_title), { dismiss(); onPermissions() })
        }
        options.forEach { option ->
            ListRow(pluginName(option.platformId), R.drawable.elym_platform, { selected = option.readGrant },
                selected = selected == option.readGrant, subtitle = option.readGrant.accountId, trailing = false)
        }
        val option = options.firstOrNull { it.readGrant == selected } ?: return@Sheet
        key(option.readGrant) {
            val source = ReadingSourceFields(service, sessionId, option, null)
            var body by rememberSaveable { mutableStateOf(true) }
            var images by rememberSaveable { mutableStateOf(false) }
            var comments by rememberSaveable { mutableStateOf(false) }
            val bodyLabel = stringResource(R.string.tc_body)
            val imageLabel = stringResource(R.string.tc_images)
            val commentLabel = stringResource(R.string.tc_comments)
            TagStrip(rememberScrollState()) {
                TagChip(bodyLabel, body) { body = !body }
                TagChip(imageLabel, images) { images = !images }
                TagChip(commentLabel, comments) { comments = !comments }
            }
            val parts = listOfNotNull(bodyLabel.takeIf { body }, imageLabel.takeIf { images }, commentLabel.takeIf { comments })
            val prompt = stringResource(R.string.tc_request, pluginName(option.platformId), source?.description().orEmpty(),
                parts.joinToString(stringResource(R.string.pc_separator)))
            Action(stringResource(R.string.tc_read), { send(prompt) }, primary = true,
                enabled = canSend && source != null && parts.isNotEmpty())
        }
    }
}

private enum class DeliveryChoice { App, Mention }

@Composable
internal fun ReadingFields(
    service: ElymBotUiService,
    sessionId: String,
    option: ScheduledReadingOption,
    kind: ScheduledReadingKind,
    initial: ScheduledTaskReadingPlan?,
): ScheduledTaskReadingPlan? {
    Text(listOfNotNull(pluginName(option.platformId), option.readGrant.accountId).joinToString(" · "), color = Ink)
    val source = ReadingSourceFields(service, sessionId, option, initial?.source)
    var count by rememberSaveable { mutableStateOf(initial?.postsPerRun?.toString().orEmpty()) }
    Field(stringResource(R.string.tc_count), count, { count = it.filter(Char::isDigit) }, stringResource(R.string.tc_range))
    val original = initial?.delivery as? ScheduledReadingDelivery.PublicMention
    var mention by rememberSaveable { mutableStateOf(original?.accountId.orEmpty()) }
    var choice by rememberSaveable {
        mutableStateOf(when (initial?.delivery) {
            ScheduledReadingDelivery.AppLink -> DeliveryChoice.App
            is ScheduledReadingDelivery.PublicMention -> DeliveryChoice.Mention
            else -> null
        })
    }
    val delivery = if (kind == ScheduledReadingKind.DAILY_BROWSING) ScheduledReadingDelivery.None else {
        Text(stringResource(R.string.tc_delivery), color = Ink)
        val write = option.writeGrants.singleOrNull()
        TagStrip(rememberScrollState()) {
            TagChip(stringResource(R.string.tc_app), choice == DeliveryChoice.App) { choice = DeliveryChoice.App }
            if (write != null) {
                TagChip(stringResource(R.string.tc_mention), choice == DeliveryChoice.Mention) { choice = DeliveryChoice.Mention }
            }
        }
        when (choice) {
            DeliveryChoice.App -> ScheduledReadingDelivery.AppLink
            DeliveryChoice.Mention -> {
                if (write != null) Field(stringResource(R.string.tc_account), mention, { mention = it })
                if (write == null || mention.isBlank()) null else ScheduledReadingDelivery.PublicMention(mention.trim(), write)
            }
            null -> null
        }
    }
    val posts = count.toIntOrNull()?.takeIf { it in 1..8 }
    if (count.isNotEmpty() && posts == null) Text(stringResource(R.string.elym_invalid_input), color = Danger)
    if (posts == null || source == null || delivery == null) return null
    return ScheduledTaskReadingPlan(kind, option.readGrant, source, posts, delivery)
}

@Composable
internal fun ReadingSummary(plan: ScheduledTaskReadingPlan) {
    MonitorGroup(if (plan.kind == ScheduledReadingKind.DAILY_BROWSING) R.string.tc_daily else R.string.elym_task_plan) {
        Text(pluginName(plan.readGrant.installationIdentity.pluginId), color = Ink)
        Text(plan.source.description(), color = Ink)
        Text(stringResource(R.string.tc_count_value, plan.postsPerRun), color = Ink)
        when (val delivery = plan.delivery) {
            ScheduledReadingDelivery.None -> Unit
            ScheduledReadingDelivery.AppLink -> Text(stringResource(R.string.tc_app), color = Ink)
            is ScheduledReadingDelivery.PublicMention -> Text(stringResource(R.string.tc_target, delivery.accountId), color = Ink)
        }
    }
}
