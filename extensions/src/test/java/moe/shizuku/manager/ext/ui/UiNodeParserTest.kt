package moe.shizuku.manager.ext.ui

import moe.shizuku.manager.ext.vm.LuaValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UiNodeParserTest {

    @Test
    fun `a live log names one that the app draws, and any other is an error on the page`() {
        assertEquals(
            UiNode.LiveLog(LiveLogSource.LOGCAT_CAPTURE, query = "boom"),
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("live_log"),
                    "source" to LuaValue.of("logcat.capture"),
                    "query" to LuaValue.of("boom"),
                )
            ),
        )
        assertEquals(
            UiNode.Note("There is no log dmesg", error = true),
            UiNodeParser.parseNode(
                LuaValue.map("type" to LuaValue.of("live_log"), "source" to LuaValue.of("dmesg"))
            ),
        )
    }

    @Test
    fun `parses screen with top_bar filter_bar display_menu app_row and dialog`() {
        val tree =
            LuaValue.map(
                "top_bar" to
                    LuaValue.map(
                        "title" to LuaValue.of("Firewall"),
                        "back" to LuaValue.Bool(true),
                        "switch_id" to LuaValue.of("gate"),
                        "switch_checked" to LuaValue.Bool(true),
                        "filter_button" to
                            LuaValue.map(
                                "id" to LuaValue.of("open_filter"),
                                "active_count" to LuaValue.of(2),
                            ),
                        "display_menu" to
                            LuaValue.map(
                                "id" to LuaValue.of("sort"),
                                "selected_order" to LuaValue.of("name"),
                                "orders" to
                                    LuaValue.array(
                                        LuaValue.map(
                                            "value" to LuaValue.of("name"),
                                            "label" to LuaValue.of("Name"),
                                        )
                                    ),
                                "switches" to
                                    LuaValue.array(
                                        LuaValue.map(
                                            "id" to LuaValue.of("keep"),
                                            "label" to LuaValue.of("Keep"),
                                            "checked" to LuaValue.Bool(true),
                                        )
                                    ),
                            ),
                    ),
                "filter_bar" to
                    LuaValue.map(
                        "clear_id" to LuaValue.of("clear_filters"),
                        "pills" to
                            LuaValue.array(
                                LuaValue.map(
                                    "id" to LuaValue.of("p1"),
                                    "label" to LuaValue.of("Blocked"),
                                )
                            ),
                    ),
                "body" to
                    LuaValue.map(
                        "type" to LuaValue.of("list"),
                        "items" to
                            LuaValue.array(
                                LuaValue.map(
                                    "type" to LuaValue.of("app_row"),
                                    "id" to LuaValue.of("row:0:com.example"),
                                    "package_name" to LuaValue.of("com.example"),
                                    "user_id" to LuaValue.of(0),
                                    "chips" to
                                        LuaValue.array(
                                            LuaValue.map(
                                                "text" to LuaValue.of("User"),
                                                "emphasis" to LuaValue.of("user"),
                                            )
                                        ),
                                )
                            ),
                    ),
                "dialog" to
                    LuaValue.map(
                        "type" to LuaValue.of("confirm_dialog"),
                        "id" to LuaValue.of("confirm_bulk"),
                        "title" to LuaValue.of("Apply?"),
                        "message" to LuaValue.of("Update 3 apps"),
                    ),
            )

        val screen = UiNodeParser.parseScreen(tree)
        assertEquals("Firewall", screen.topBar?.title)
        assertEquals(2, screen.topBar?.filterButton?.activeCount)
        assertEquals("name", screen.topBar?.displayMenu?.selectedOrder)
        assertEquals(1, screen.filterBar?.pills?.size)
        val body = screen.body as UiNode.ListContainer
        val row = body.items.single() as UiNode.AppRow
        assertEquals("com.example", row.packageName)
        assertEquals(ChipEmphasis.USER, row.chips.single().emphasis)
        assertNotNull(screen.dialog)
        assertTrue(screen.dialog is UiDialog.Confirm)
    }

    @Test
    fun `bounds excessive nesting depth`() {
        var node: LuaValue =
            LuaValue.map("type" to LuaValue.of("empty"), "text" to LuaValue.of("leaf"))
        repeat(30) {
            node = LuaValue.map("type" to LuaValue.of("column"), "children" to LuaValue.array(node))
        }
        val parsed = UiNodeParser.parseNode(node)
        assertTrue(parsed is UiNode.Column)
    }

    @Test
    fun `parses sparkline metric cards progress tone card tone and app_row extras`() {
        val spark =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("sparkline"),
                    "caption" to LuaValue.of("Level"),
                    "detail" to LuaValue.of("80% → 70%"),
                    "tone" to LuaValue.of("tertiary"),
                    "values" to
                        LuaValue.array(
                            LuaValue.of(80.0),
                            LuaValue.of(Double.NaN),
                            LuaValue.of(70.0),
                        ),
                )
            ) as UiNode.Sparkline
        assertEquals(UiTone.TERTIARY, spark.tone)
        assertEquals(listOf(80f, 70f), spark.values)

        val styledText =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("text"),
                    "text" to LuaValue.of("85%"),
                    "style" to LuaValue.of("display_small"),
                    "muted" to LuaValue.Bool(true),
                    "max_lines" to LuaValue.of(2),
                )
            ) as UiNode.TextBlock
        assertEquals("85%", styledText.text)
        assertEquals(UiTextStyle.DISPLAY_SMALL, styledText.style)
        assertEquals(true, styledText.muted)
        assertEquals(2, styledText.maxLines)

        val progress =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("progress"),
                    "fraction" to LuaValue.of(0.7),
                    "tone" to LuaValue.of("error"),
                    "height_dp" to LuaValue.of(8),
                )
            ) as UiNode.Progress
        assertEquals(UiTone.ERROR, progress.tone)
        assertEquals(8, progress.heightDp)

        val card =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("segmented_card"),
                    "tone" to LuaValue.of("error"),
                    "child" to
                        LuaValue.map("type" to LuaValue.of("note"), "text" to LuaValue.of("Hot")),
                )
            ) as UiNode.SegmentedCard
        assertEquals(CardTone.ERROR, card.tone)

        val dropdown =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("dropdown"),
                    "id" to LuaValue.of("opt_dexopt"),
                    "label" to LuaValue.of("Dexopt"),
                    "selected" to LuaValue.of("speed"),
                    "supporting" to LuaValue.of("Compiler filter"),
                    "enabled" to LuaValue.Bool(true),
                    "options" to
                        LuaValue.Array(
                            listOf(
                                LuaValue.map(
                                    "value" to LuaValue.of("speed"),
                                    "label" to LuaValue.of("Speed"),
                                ),
                                LuaValue.map(
                                    "value" to LuaValue.of("verify"),
                                    "label" to LuaValue.of("Verify"),
                                ),
                            )
                        ),
                )
            ) as UiNode.Dropdown
        assertEquals("opt_dexopt", dropdown.id)
        assertEquals("Dexopt", dropdown.label)
        assertEquals("speed", dropdown.selected)
        assertEquals("Compiler filter", dropdown.supporting)
        assertTrue(dropdown.enabled)
        assertEquals(2, dropdown.options.size)

        val row =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("app_row"),
                    "id" to LuaValue.of("app:com.example"),
                    "package_name" to LuaValue.of("com.example"),
                    "also_in_text" to LuaValue.of("Also in user 10"),
                    "trailing_text" to LuaValue.of("Auto"),
                    "trailing_icon" to LuaValue.of("outlined.screen_rotation"),
                    "trailing_chevron" to LuaValue.Bool(true),
                    "action_id" to LuaValue.of("restart:com.example"),
                    "action_icon" to LuaValue.of("outlined.restart_alt"),
                    "action_label" to LuaValue.of("Restart"),
                )
            ) as UiNode.AppRow
        assertEquals("Also in user 10", row.alsoInText)
        assertEquals("Auto", row.trailingText)
        assertEquals("outlined.screen_rotation", row.trailingIcon)
        assertTrue(row.trailingChevron)
        assertEquals("restart:com.example", row.actionId)
    }

    @Test
    fun `parses breadcrumbs fab_menu and drawer on screen`() {
        val screen =
            UiNodeParser.parseScreen(
                LuaValue.map(
                    "breadcrumbs" to
                        LuaValue.map(
                            "items" to
                                LuaValue.array(
                                    LuaValue.map(
                                        "id" to LuaValue.of("crumb:0"),
                                        "label" to LuaValue.of("Internal"),
                                    ),
                                    LuaValue.map(
                                        "id" to LuaValue.of("crumb:1"),
                                        "label" to LuaValue.of("Download"),
                                    ),
                                )
                        ),
                    "fab_menu" to
                        LuaValue.map(
                            "id" to LuaValue.of("fab"),
                            "label" to LuaValue.of("New"),
                            "expanded" to LuaValue.Bool(true),
                            "items" to
                                LuaValue.array(
                                    LuaValue.map(
                                        "id" to LuaValue.of("mkdir"),
                                        "label" to LuaValue.of("New folder"),
                                    )
                                ),
                        ),
                    "drawer" to
                        LuaValue.map(
                            "id" to LuaValue.of("nav"),
                            "open" to LuaValue.Bool(true),
                            "title" to LuaValue.of("Files"),
                            "sections" to
                                LuaValue.array(
                                    LuaValue.map(
                                        "title" to LuaValue.of("Storages"),
                                        "items" to
                                            LuaValue.array(
                                                LuaValue.map(
                                                    "id" to LuaValue.of("go:/sdcard"),
                                                    "label" to LuaValue.of("Internal storage"),
                                                    "selected" to LuaValue.Bool(true),
                                                )
                                            ),
                                    )
                                ),
                        ),
                )
            )
        assertEquals(2, screen.breadcrumbs?.items?.size)
        assertEquals("Download", screen.breadcrumbs?.items?.last()?.label)
        assertEquals(true, screen.fabMenu?.expanded)
        assertEquals("mkdir", screen.fabMenu?.items?.single()?.id)
        assertEquals(true, screen.drawer?.open)
        assertEquals("Internal storage", screen.drawer?.sections?.single()?.items?.single()?.label)
    }

    @Test
    fun `a bottom bar holds buttons and what stands above them`() {
        fun button(id: String) =
            LuaValue.map(
                "type" to LuaValue.of("button"),
                "id" to LuaValue.of(id),
                "label" to LuaValue.of(id),
            )
        val note = LuaValue.map("type" to LuaValue.of("note"), "text" to LuaValue.of("Installing"))
        fun bar(vararg buttons: LuaValue) =
            UiNodeParser.parseScreen(
                    LuaValue.map(
                        "bottom_bar" to
                            LuaValue.map("buttons" to LuaValue.array(*buttons), "child" to note)
                    )
                )
                .bottomBar
        val parsed = bar(note, button("open"), button("go"))
        assertEquals(listOf("open", "go"), parsed?.buttons?.map { it.id })
        assertEquals("Installing", (parsed?.child as UiNode.Note).text)
        assertEquals(null, bar(note))
    }

    @Test
    fun `a paged list keeps its window inside the list and bounds its rows`() {
        val rows =
            List(ListWindow.ROWS_MAX + 20) {
                LuaValue.map("type" to LuaValue.of("list_item"), "headline" to LuaValue.of("r$it"))
            }
        val node =
            UiNodeParser.parseNode(
                LuaValue.map(
                    "type" to LuaValue.of("paged_list"),
                    "id" to LuaValue.of("files"),
                    "total" to LuaValue.of(9_000),
                    "offset" to LuaValue.of(500),
                    "items" to LuaValue.Array(rows),
                )
            )
        assertEquals(
            ListWindow(total = 9_000, offset = 500, loaded = ListWindow.ROWS_MAX),
            (node as UiNode.PagedList).window,
        )
        assertEquals(ListWindow.ROWS_MAX, node.items.size)
    }

    private fun navigationOf(vararg topBar: Pair<String, LuaValue>): UiNavigation? =
        UiNodeParser.parseScreen(
                LuaValue.map("top_bar" to LuaValue.map("title" to LuaValue.of("T"), *topBar))
            )
            .topBar
            ?.navigation

    @Test
    fun `a top bar says what its first button does, in the words of either API`() {
        assertEquals(UiNavigation.BACK, navigationOf())
        assertEquals(UiNavigation.NONE, navigationOf("back" to LuaValue.Bool(false)))
        assertEquals(UiNavigation.DRAWER, navigationOf("navigation" to LuaValue.of("drawer")))
        assertEquals(UiNavigation.NONE, navigationOf("navigation" to LuaValue.of("none")))
    }

    @Test
    fun `a drawer item can end in a button`() {
        val button = LuaValue.map("id" to LuaValue.of("remove"), "label" to LuaValue.of("Remove"))
        val item =
            LuaValue.map(
                "id" to LuaValue.of("go"),
                "label" to LuaValue.of("Go"),
                "action" to button,
            )
        val drawer =
            LuaValue.map(
                "id" to LuaValue.of("places"),
                "sections" to LuaValue.array(LuaValue.map("items" to LuaValue.array(item))),
            )

        val screen = UiNodeParser.parseScreen(LuaValue.map("drawer" to drawer))

        assertEquals("remove", screen.drawer?.sections?.single()?.items?.single()?.action?.id)
    }

    private fun slider(value: Double, min: Double, max: Double): UiNode =
        UiNodeParser.parseNode(
            LuaValue.map(
                "type" to LuaValue.of("slider"),
                "id" to LuaValue.of("s"),
                "value" to LuaValue.of(value),
                "min" to LuaValue.of(min),
                "max" to LuaValue.of(max),
            )
        )

    @Test
    fun `a slider without a range to slide in is an error on the page`() {
        assertEquals(UiNode.Slider("s", value = 3f, min = 2f, max = 5f), slider(3.0, 2.0, 5.0))
        val refused = UiNode.Note("slider needs a min below its max", error = true)
        assertEquals(refused, slider(1.0, 5.0, 2.0))
        assertEquals(refused, slider(1.0, 0.0, 0.0))
        assertEquals(refused, slider(1.0, 0.0, Double.NaN))
        assertEquals(refused, slider(1.0, 0.0, Double.POSITIVE_INFINITY))
        assertEquals(refused, slider(Double.NaN, 0.0, 1.0))
    }

    private fun lineIds(vararg ids: String?): List<String> {
        val lines = ids.map { id ->
            LuaValue.map(
                "text" to LuaValue.of("t"),
                "id" to (id?.let(LuaValue::of) ?: LuaValue.Nil),
            )
        }
        val log =
            UiNodeParser.parseNode(
                LuaValue.map("type" to LuaValue.of("code_log"), "lines" to LuaValue.Array(lines))
            )
        return (log as UiNode.CodeLog).lines.map { it.id }
    }

    @Test
    fun `each line of a log has an id of its own`() {
        assertEquals(listOf("a", "1", "b"), lineIds("a", null, "b"))
        for (ids in
            listOf(lineIds("a", "a", "a"), lineIds("1", null), lineIds("1", "1'", "1", "1"))) {
            assertEquals("$ids", ids.size, ids.toSet().size)
        }
    }

    private fun node(type: String, vararg fields: Pair<String, LuaValue>): LuaValue =
        LuaValue.map("type" to LuaValue.of(type), *fields)

    private fun list(vararg items: LuaValue): LuaValue =
        node("list", "items" to LuaValue.array(*items))

    private fun card(child: LuaValue): LuaValue = node("segmented_card", "child" to child)

    private fun column(vararg children: LuaValue): LuaValue =
        node("column", "children" to LuaValue.array(*children))

    private fun sheetOf(content: LuaValue): UiNode? =
        UiNodeParser.parseScreen(LuaValue.map("sheet" to LuaValue.map("content" to content)))
            .sheet
            ?.content

    private val scrollsTwice = UiNode.Note("a list cannot be inside what scrolls already", true)

    @Test
    fun `what scrolls inside a list is an error on the page, and the rest of the list stays`() {
        val text = node("section_title", "text" to LuaValue.of("Title"))
        val title = UiNode.SectionTitle("Title")
        val scrolling =
            listOf(
                list(text),
                node("paged_list", "id" to LuaValue.of("rows")),
                node("code_log"),
                node("live_log", "source" to LuaValue.of("logcat.capture")),
            )
        for (inner in scrolling) {
            val outer = UiNodeParser.parseNode(list(column(text, card(inner))))
            assertEquals(
                listOf(UiNode.Column(listOf(title, UiNode.SegmentedCard(scrollsTwice)))),
                (outer as UiNode.ListContainer).items,
            )
        }
        val paged =
            node("paged_list", "id" to LuaValue.of("p"), "items" to LuaValue.array(list(text)))
        assertEquals(
            listOf(scrollsTwice),
            (UiNodeParser.parseNode(paged) as UiNode.PagedList).items,
        )
    }

    @Test
    fun `a sheet scrolls by itself unless its content does`() {
        val inner = list()
        val parsed = UiNode.ListContainer(items = emptyList())
        assertEquals(parsed, sheetOf(inner))
        assertEquals(UiNode.Column(listOf(parsed)), sheetOf(column(inner)))
        assertEquals(UiNode.SegmentedCard(scrollsTwice), sheetOf(card(inner)))
    }

    @Test
    fun `a card on a page can hold a list`() {
        assertEquals(
            UiNode.SegmentedCard(UiNode.ListContainer(items = emptyList())),
            UiNodeParser.parseNode(card(list())),
        )
    }

    @Test
    fun `only the outer one of two rows scrolls sideways`() {
        fun row(vararg children: LuaValue) =
            node(
                "row",
                "scrollable" to LuaValue.Bool(true),
                "children" to LuaValue.array(*children),
            )
        val text = node("text", "text" to LuaValue.of("t"), "scrollable" to LuaValue.Bool(true))
        assertEquals(
            UiNode.Row(
                listOf(UiNode.SegmentedCard(UiNode.Row(listOf(UiNode.TextBlock("t"))))),
                scrollable = true,
            ),
            UiNodeParser.parseNode(row(card(row(text)))),
        )
    }

    private fun viewer(index: Int?, vararg sources: String): UiImageViewer? =
        UiNodeParser.parseScreen(
                LuaValue.map(
                    "viewer" to
                        LuaValue.map(
                            "id" to LuaValue.of("pictures"),
                            "index" to (index?.let { LuaValue.of(it.toLong()) } ?: LuaValue.Nil),
                            "pictures" to
                                LuaValue.Array(
                                    sources.map { LuaValue.map("source" to LuaValue.of(it)) }
                                ),
                        )
                )
            )
            .viewer

    @Test
    fun `a viewer counts from one and stays within its pictures`() {
        assertEquals(1, viewer(2, "a", "b")?.index)
        assertEquals(0, viewer(null, "a", "b")?.index)
        assertEquals(1, viewer(9, "a", "b")?.index)
        assertEquals(0, viewer(-3, "a", "b")?.index)
        assertNull(viewer(1))
    }
}
