package moe.shizuku.manager.ext.ui

import moe.shizuku.manager.ext.vm.LuaValue

/** What one Back press does to an extension's screen. */
sealed interface BackStep {
    /** The extension takes the step, told by [event]. */
    data class Send(val event: LuaValue) : BackStep

    /** What is in front cannot be dismissed. */
    data object Stay : BackStep

    data object Leave : BackStep
}

/**
 * The one place that decides about Back for every extension: what lies in front closes first, then
 * the screen's own `back_id`, and only a screen with neither is left.
 */
fun UiScreenNode.backStep(): BackStep {
    val drawer = drawer?.takeIf { it.open }
    val fabMenu = fabMenu?.takeIf { it.expanded }
    val searching = topBar?.takeIf { it.searchMode && it.searchId != null }
    return when {
        dialog != null -> dialog.backStep()
        sheet != null -> click("${sheet.id}:dismiss")
        viewer != null -> click("${viewer.id}:close")
        drawer != null -> close(drawer.id)
        fabMenu != null -> close(fabMenu.id)
        selectionTopBar != null -> click(selectionTopBar.closeId)
        searching != null -> click(searching.searchCloseId ?: "${searching.searchId}_close")
        topBar?.backId != null -> click(topBar.backId)
        else -> BackStep.Leave
    }
}

private fun UiDialog.backStep(): BackStep =
    when (this) {
        is UiDialog.Progress -> if (cancellable) click("$id:cancel") else BackStep.Stay
        is UiDialog.Confirm -> click("$id:dismiss")
        is UiDialog.Alert -> click("$id:dismiss")
        is UiDialog.Name -> click("$id:dismiss")
        is UiDialog.Done -> click("$id:dismiss")
        is UiDialog.Cancel -> click("$id:dismiss")
    }

private fun click(id: String): BackStep =
    BackStep.Send(LuaValue.map("type" to LuaValue.of("click"), "id" to LuaValue.of(id)))

private fun close(id: String): BackStep =
    BackStep.Send(
        LuaValue.map(
            "type" to LuaValue.of("change"),
            "id" to LuaValue.of(id),
            "value" to LuaValue.Bool(false),
        )
    )
