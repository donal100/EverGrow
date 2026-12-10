package com.niki914.zafiro.app.ui.route

import androidx.compose.runtime.Composable
import com.niki914.zafiro.app.R
import com.niki914.zafiro.app.ui.content.SettingsHomePageContent
import com.niki914.zafiro.app.ui.nav.PageTitleSpec
import com.niki914.zafiro.app.ui.nav.ResTitle
import com.niki914.zafiro.app.ui.nav.SettingsDetailPage
import com.niki914.zafiro.app.ui.nav.EvergrowPage
import com.niki914.zafiro.app.ui.nav.EvergrowSettingsGroup

@Composable
internal fun SettingsHomePageRoute(
    onPush: (EvergrowPage) -> Unit,
) {
    SettingsHomePageContent(
        onOpenGroup = { group ->
            onPush(
                SettingsDetailPage(
                    group = group,
                    explicitTitleSpec = settingsDetailTitleSpec(group),
                )
            )
        },
    )
}

private fun settingsDetailTitleSpec(group: EvergrowSettingsGroup): PageTitleSpec? {
    return when (group) {
        EvergrowSettingsGroup.Mcp -> ResTitle(R.string.ui_settings_mcp_config)
        else -> null
    }
}
