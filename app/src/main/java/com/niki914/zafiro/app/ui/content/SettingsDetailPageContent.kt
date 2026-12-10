package com.niki914.zafiro.app.ui.content

import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import com.niki914.uikit.infra.nav.pageViewModel
import com.niki914.zafiro.app.ui.content.mcp.McpServiceSettingsContent
import com.niki914.zafiro.app.ui.content.mcp.McpSettingsContent
import com.niki914.zafiro.app.ui.model.SettingsViewModel
import com.niki914.zafiro.app.ui.nav.BuiltinToolGroupDetailPage
import com.niki914.zafiro.app.ui.nav.ExecutionRuleDetailPage
import com.niki914.zafiro.app.ui.nav.McpServerDetailPage
import com.niki914.zafiro.app.ui.nav.PromptEditPage
import com.niki914.zafiro.app.ui.nav.SavedConfigDetailPage
import com.niki914.zafiro.app.ui.nav.SettingsProviderPickPage
import com.niki914.zafiro.app.ui.nav.SkillDetailPage
import com.niki914.zafiro.app.ui.nav.TextActionDetailPage
import com.niki914.zafiro.app.ui.nav.EvergrowPage
import com.niki914.zafiro.app.ui.nav.EvergrowSettingsGroup

@Composable
fun SettingsDetailPageContent(
    group: EvergrowSettingsGroup,
    onPush: (EvergrowPage) -> Unit,
    onBack: () -> Unit,
) {
    val viewModel = pageViewModel<SettingsViewModel>()
    val uiState by viewModel.uiStateFlow.collectAsState()
    val visibleGroups = uiState.sections.flatMap { it.groups }.toSet()
    if (group !in visibleGroups) {
        return
    }

    if (group == EvergrowSettingsGroup.ModelConfig) {
        ModelConfigSettingsContent(
            onBack = onBack,
            onOpenProviderPick = {
                onPush(SettingsProviderPickPage)
            },
            onOpenConfigDetail = { configId, configName ->
                onPush(SavedConfigDetailPage(configId = configId, configName = configName))
            },
            onOpenPromptEdit = {
                onPush(PromptEditPage)
            },
        )
        return
    }

    if (group == EvergrowSettingsGroup.Tools) {
        BuiltinToolsSettingsContent(
            onOpenGroupDetail = { groupId ->
                onPush(BuiltinToolGroupDetailPage(groupId))
            },
        )
        return
    }

    if (group == EvergrowSettingsGroup.Skills) {
        SkillsSettingsContent(
            onOpenSkillDetail = { id, title ->
                onPush(SkillDetailPage(id, title))
            },
        )
        return
    }

    if (group == EvergrowSettingsGroup.Mcp) {
        McpSettingsContent(
            onOpenServerDetail = { name, index, isCreating ->
                onPush(McpServerDetailPage(name, index, isCreating))
            },
        )
        return
    }

    if (group == EvergrowSettingsGroup.Actions) {
        TextActionsSettingsContent(
            onOpenActionDetail = { title, index, isCreating ->
                onPush(TextActionDetailPage(title, index, isCreating))
            },
        )
        return
    }

    if (group == EvergrowSettingsGroup.McpService) {
        McpServiceSettingsContent()
        return
    }

    if (group == EvergrowSettingsGroup.Theme) {
        ThemeSettingsContent(onPush = onPush)
        return
    }

    if (group == EvergrowSettingsGroup.GeneralSettings) {
        GeneralSettingsContent()
        return
    }

    if (group == EvergrowSettingsGroup.Storage) {
        StorageSettingsContent()
        return
    }

    if (group == EvergrowSettingsGroup.About) {
        AboutSettingsContent()
        return
    }

    if (group == EvergrowSettingsGroup.Memory) {
        MemorySettingsContent()
        return
    }

    if (group == EvergrowSettingsGroup.RuntimeControl) {
        RuntimeControlSettingsContent()
        return
    }

    if (group == EvergrowSettingsGroup.ExecutionRules) {
        ExecutionRulesSettingsContent(
            onOpenRuleDetail = { name, index, isCreating ->
                onPush(ExecutionRuleDetailPage(name, index, isCreating))
            },
        )
        return
    }

    TODOPageContent()
    return
}
