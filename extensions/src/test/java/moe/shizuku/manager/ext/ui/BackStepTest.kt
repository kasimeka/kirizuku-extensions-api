package moe.shizuku.manager.ext.ui

import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Test

class BackStepTest {
    private fun screen(
        topBar: UiTopBar? = UiTopBar(title = "Folder", backId = "up"),
        selection: UiSelectionTopBar? = null,
        dialog: UiDialog? = null,
        sheet: UiSheet? = null,
        fabMenu: UiFabMenu? = null,
        drawer: UiDrawer? = null,
        viewer: UiImageViewer? = null,
    ): UiScreenNode =
        UiScreenNode(
            topBar = topBar,
            selectionTopBar = selection,
            tabs = null,
            body = null,
            dialog = dialog,
            sheet = sheet,
            fabMenu = fabMenu,
            drawer = drawer,
            viewer = viewer,
        )

    private fun click(id: String): BackStep =
        BackStep.Send(LuaValue.map("type" to LuaValue.of("click"), "id" to LuaValue.of(id)))

    private fun closed(id: String): BackStep =
        BackStep.Send(
            LuaValue.map(
                "type" to LuaValue.of("change"),
                "id" to LuaValue.of(id),
                "value" to LuaValue.Bool(false),
            )
        )

    @Test
    fun `only a screen with nothing to close and no back_id is left`() {
        assertEquals(BackStep.Leave, screen(topBar = UiTopBar(title = "Root")).backStep())
        assertEquals(BackStep.Leave, screen(topBar = null).backStep())
        assertEquals(click("up"), screen().backStep())
    }

    @Test
    fun `what is open closes before the screen steps back`() {
        assertEquals(
            closed("fab"),
            screen(fabMenu = UiFabMenu("fab", "Create", expanded = true)).backStep(),
        )
        assertEquals(closed("nav"), screen(drawer = UiDrawer("nav", open = true)).backStep())
        assertEquals(
            click("done"),
            screen(selection = UiSelectionTopBar(1, 2, closeId = "done")).backStep(),
        )
        assertEquals(
            click("info:dismiss"),
            screen(sheet = UiSheet("info", "Info", UiNode.Empty(""))).backStep(),
        )
        assertEquals(
            click("sure:dismiss"),
            screen(dialog = UiDialog.Confirm("sure", "Sure?", "", "OK")).backStep(),
        )
    }

    @Test
    fun `a viewer closes before what it covers and after what stands on it`() {
        val viewer = UiImageViewer("pictures", listOf(UiPicture("a", "a.png")), index = 0)
        val covering = screen(selection = UiSelectionTopBar(1, 2), viewer = viewer)
        assertEquals(click("pictures:close"), covering.backStep())
        val asking = screen(viewer = viewer, dialog = UiDialog.Confirm("sure", "Sure?", "", "OK"))
        assertEquals(click("sure:dismiss"), asking.backStep())
    }

    @Test
    fun `what is closed takes no step`() {
        val idle = screen(fabMenu = UiFabMenu("fab", "Create"), drawer = UiDrawer("nav"))
        assertEquals(click("up"), idle.backStep())
    }

    @Test
    fun `a search the extension owns closes by its id or the default one`() {
        val bar = UiTopBar(title = "", searchId = "find", searchMode = true)
        assertEquals(click("find_close"), screen(topBar = bar).backStep())
        assertEquals(click("stop"), screen(topBar = bar.copy(searchCloseId = "stop")).backStep())
    }

    @Test
    fun `running work is cancelled when it can be and otherwise kept in front`() {
        assertEquals(BackStep.Stay, screen(dialog = UiDialog.Progress("job", "Copying")).backStep())
        assertEquals(
            click("job:cancel"),
            screen(dialog = UiDialog.Progress("job", "Copying", cancellable = true)).backStep(),
        )
    }
}
