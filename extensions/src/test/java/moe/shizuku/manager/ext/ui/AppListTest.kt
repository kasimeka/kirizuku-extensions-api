package moe.shizuku.manager.ext.ui

import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.api.record
import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppListTest {
    private fun state(id: String) = record("id" to id.lua(), "label" to id.uppercase().lua())

    private fun parsed(vararg fields: Pair<String, LuaValue>): UiNode =
        UiNodeParser.parseNode(record("type" to "app_list".lua(), "id" to "list".lua(), *fields))

    private fun states(vararg ids: String) = "states" to ids.asList().lua { state(it) }

    @Test
    fun `a switch is off in the first state and on in the second`() {
        assertEquals(
            AppListStates.Switched(
                AppListState("thawed", "THAWED"),
                AppListState("frozen", "FROZEN"),
            ),
            (parsed(states("thawed", "frozen"), "switch" to true.lua()) as UiNode.AppList).states,
        )
    }

    @Test
    fun `a switch with other than two states is refused`() {
        for (node in
            listOf(
                parsed("switch" to true.lua()),
                parsed(states("a", "b", "c"), "switch" to true.lua()),
            )) {
            assertTrue("$node", node is UiNode.Note && node.error)
        }
    }

    @Test
    fun `an app keeps its state and at most three short chips`() {
        val app =
            record(
                "package_name" to "com.example".lua(),
                "user_id" to 10.lua(),
                "state" to "frozen".lua(),
                "chips" to listOf(" ", "x".repeat(40), "two", "three").lua { it.lua() },
            )
        val list =
            parsed(states("thawed", "frozen"), "apps" to listOf(app).lua { it }) as UiNode.AppList
        assertEquals(
            mapOf(
                AppListKey("com.example", 10) to AppListApp("frozen", listOf("x".repeat(24), "two"))
            ),
            list.apps,
        )
    }

    @Test
    fun `an action is for installed apps unless it says otherwise`() {
        val restore = record("id" to "restore".lua(), "uninstalled" to true.lua())
        val list =
            parsed("actions" to listOf(record("id" to "remove".lua()), restore).lua { it })
                as UiNode.AppList
        assertEquals(
            listOf(AppListAction.Applies.INSTALLED, AppListAction.Applies.UNINSTALLED),
            list.actions.map { it.applies },
        )
    }

    @Test
    fun `an action's event names the list, the action and the apps that were picked`() {
        val row = AppListRow(AppListKey("com.example", 10), "Example", isInstalled = false)
        assertEquals(
            record(
                "type" to "app_action".lua(),
                "id" to "list".lua(),
                "action" to "restore".lua(),
                "apps" to
                    listOf(row).lua {
                        record(
                            "package_name" to "com.example".lua(),
                            "user_id" to 10.lua(),
                            "label" to "Example".lua(),
                            "installed" to false.lua(),
                        )
                    },
            ),
            AppListEvent.Acted("list", "restore", listOf(row)).lua(),
        )
    }

    @Test
    fun `the top bar works for the list of the selected tab, in a column or not`() {
        fun list(id: String) = record("type" to "app_list".lua(), "id" to id.lua())
        fun tab(id: String, content: LuaValue) =
            record("id" to id.lua(), "label" to id.lua(), "content" to content)
        fun front(selected: Int): String? {
            val column =
                record(
                    "type" to "column".lua(),
                    "children" to listOf(record("type" to "note".lua()), list("second")).lua { it },
                )
            val tabs =
                record(
                    "items" to
                        listOf(
                                tab("a", list("first")),
                                tab("b", column),
                                tab("c", record("type" to "empty".lua())),
                            )
                            .lua { it },
                    "selected_index" to selected.lua(),
                )
            return UiNodeParser.parseScreen(record("tabs" to tabs)).appListInFront()?.id
        }
        assertEquals("first", front(0))
        assertEquals("second", front(1))
        assertNull(front(2))
    }
}
