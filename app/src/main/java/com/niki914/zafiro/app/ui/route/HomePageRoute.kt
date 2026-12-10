package com.niki914.zafiro.app.ui.route

import androidx.compose.runtime.Composable
import com.niki914.zafiro.app.ui.content.HomePageContent
import com.niki914.zafiro.app.ui.nav.ConversationHistoryPage
import com.niki914.zafiro.app.ui.nav.SettingsHomePage
import com.niki914.zafiro.app.ui.nav.EvergrowPage

@Composable
internal fun HomePageRoute(
    isCurrentPage: Boolean = true,
    onPush: (EvergrowPage) -> Unit,
    onPushFromLeft: (EvergrowPage) -> Unit,
    selectedConversationId: String?,
    onConversationSelectionConsumed: (String) -> Unit,
    onActiveConversationChanged: (String?) -> Unit,
) {
    HomePageContent(
        isCurrentPage = isCurrentPage,
        selectedConversationId = selectedConversationId,
        onConversationSelectionConsumed = onConversationSelectionConsumed,
        onActiveConversationChanged = onActiveConversationChanged,
        onOpenHistory = {
            onPushFromLeft(ConversationHistoryPage)
        },
        onOpenSettings = {
            onPush(SettingsHomePage)
        },
    )
}
