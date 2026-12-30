package dev.utap.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import dev.utap.R
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PacketDetailSheet(
    onDismiss: () -> Unit,
    content: @Composable (expanded: Boolean, dismiss: () -> Unit) -> Unit,
) {
    val sheet = rememberStandardBottomSheetState(initialValue = SheetValue.Hidden, skipHiddenState = false)
    val scope = rememberCoroutineScope()
    val dismiss: () -> Unit = { scope.launch { sheet.hide() } }
    val stopAtTop = remember(sheet) {
        object : NestedScrollConnection {
            override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
                // A fling ending at a content edge must not restart the sheet spring at its top anchor.
                return if (sheet.requireOffset() <= 0f) Velocity(0f, available.y) else Velocity.Zero
            }
        }
    }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(
        usePlatformDefaultWidth = false, decorFitsSystemWindows = false,
    )) {
        val insets = WindowInsets.safeDrawing
        BoxWithConstraints(Modifier.fillMaxSize().windowInsetsPadding(
            insets.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
        )) {
            val gap = minOf(72.dp, maxHeight * .3f)
            val shortWindow = maxHeight < 480.dp
            BottomSheetScaffold(
                scaffoldState = rememberBottomSheetScaffoldState(sheet),
                sheetPeekHeight = maxHeight - gap,
                sheetSwipeEnabled = sheet.isVisible,
                sheetContainerColor = MaterialTheme.colorScheme.surface,
                containerColor = Color.Transparent,
                sheetContent = {
                    val expanded = sheet.currentValue == SheetValue.Expanded || sheet.targetValue == SheetValue.Expanded
                    val bottomGap by animateDpAsState(if (expanded) 0.dp else gap, label = "detailBottomGap")
                    // Keep both anchors independent of tab, payload size and toolbar visibility.
                    Box(Modifier.fillMaxSize().nestedScroll(stopAtTop)
                        .windowInsetsPadding(insets.only(WindowInsetsSides.Bottom)).padding(bottom = bottomGap)) {
                        content(expanded || shortWindow, dismiss)
                    }
                },
            ) {
                Box(Modifier.fillMaxSize().clickable(
                    interactionSource = null, indication = null,
                    onClickLabel = stringResource(R.string.detail_close), onClick = dismiss,
                ))
            }
            LaunchedEffect(sheet) {
                if (!sheet.isVisible) launch { sheet.show() }.join()
                snapshotFlow { sheet.currentValue }.first { it == SheetValue.Hidden }
                onDismiss()
            }
        }
    }
}
