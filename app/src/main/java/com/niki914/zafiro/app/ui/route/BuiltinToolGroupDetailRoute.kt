package com.niki914.zafiro.app.ui.route

import androidx.compose.runtime.Composable
import com.niki914.zafiro.app.ui.content.BuiltinToolGroupDetailContent
import com.niki914.zafiro.app.ui.nav.BuiltinToolGroupDetailPage
import com.niki914.zafiro.app.ui.nav.EvergrowPage

@Composable
internal fun BuiltinToolGroupDetailRoute(
    page: BuiltinToolGroupDetailPage,
    onBack: () -> Unit,
    onPush: (EvergrowPage) -> Unit,
) {
    BuiltinToolGroupDetailContent(
        page = page,
        onBack = onBack,
        onPush = onPush,
    )
}
