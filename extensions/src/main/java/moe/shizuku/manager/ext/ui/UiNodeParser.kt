package moe.shizuku.manager.ext.ui

import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asDoubleOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

/**
 * Parses declarative Lua UI tables into strongly typed [UiScreenNode] trees with depth/node bounds.
 */
object UiNodeParser {
    private const val NODES_MAX = 16_384
    private const val DEPTH_MAX = 24
    private const val SPARKLINE_POINTS_MAX = 512
    private const val GRID_CHILDREN_MAX = 32
    private const val CHILDREN_MAX = 256
    private const val STRIP_SWATCHES_MAX = 12
    private const val LOG_LINES_MAX = 3_000
    private const val BREADCRUMBS_MAX = 64
    private const val BOTTOM_BUTTONS_MAX = 3
    private const val FAB_ITEMS_MAX = 12
    private const val DRAWER_SECTIONS_MAX = 16
    private const val DRAWER_ITEMS_MAX = 128
    private const val TEXT_LINES_MAX = 200
    private const val PICTURES_MAX = 1_024

    private const val SPACING_DP = 8
    private const val SWATCH_RADIUS_DP = 12
    private const val SWATCH_PADDING_DP = 8
    private const val STRIP_HEIGHT_DP = 10
    private const val STRIP_RADIUS_DP = 4
    private const val BADGE_RADIUS_DP = 8
    private val PROGRESS_HEIGHTS_DP = 2..24
    private val STRIP_HEIGHTS_DP = 2..64
    private val BORDER_WIDTHS_DP = 0..8
    private val SWATCH_INSETS_DP = 0..32
    private val RADII_DP = 0..24

    fun parseScreen(root: LuaValue, counter: Counter = Counter()): UiScreenNode {
        val map =
            root.asMapOrNull()
                ?: return UiScreenNode(
                    null,
                    null,
                    null,
                    null,
                    null,
                    UiNode.ErrorCard("screen must be a table"),
                    null,
                    null,
                )
        return UiScreenNode(
            topBar = map["top_bar"]?.let { parseTopBar(it) },
            selectionTopBar = map["selection_top_bar"]?.let { parseSelectionTopBar(it) },
            tabs = map["tabs"]?.let { parseTabs(it, counter, 1) },
            filterBar = map["filter_bar"]?.let { parseFilterBar(it) },
            breadcrumbs = map["breadcrumbs"]?.let { parseBreadcrumbs(it) },
            body = map["body"]?.let { parseNode(it, counter, 1) },
            dialog = map["dialog"]?.let { parseDialog(it, counter, 1) },
            sheet = map["sheet"]?.let { parseSheet(it, counter, 1) },
            fabMenu = map["fab_menu"]?.let { parseFabMenu(it) },
            drawer = map["drawer"]?.let { parseDrawer(it) },
            bottomBar = map["bottom_bar"]?.let { parseBottomBar(it, counter) },
            viewer = map["viewer"]?.let(::parseImageViewer),
            dimmed = map["dimmed"].asBoolOrNull() == true,
        )
    }

    private fun parseImageViewer(raw: LuaValue): UiImageViewer? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: return null
        val pictures =
            m["pictures"].asArrayOrNull().orEmpty().take(PICTURES_MAX).map { entry ->
                val picture = entry.asMapOrNull().orEmpty()
                UiPicture(
                    source = picture["source"].asStrOrNull().orEmpty(),
                    title = picture["title"].asStrOrNull().orEmpty(),
                )
            }
        if (pictures.isEmpty()) return null
        val index = (m["index"].asIntOrNull() ?: 1).coerceIn(1, pictures.size) - 1
        return UiImageViewer(id, pictures, index, parseActions(m["actions"]))
    }

    private fun parseBottomBar(raw: LuaValue, counter: Counter): UiBottomBar? {
        val m = raw.asMapOrNull() ?: return null
        val buttons =
            m["buttons"]
                .asArrayOrNull()
                .orEmpty()
                .take(BOTTOM_BUTTONS_MAX)
                .map { parseNode(it, counter, 1) }
                .filterIsInstance<UiNode.Button>()
        if (buttons.isEmpty()) return null
        return UiBottomBar(buttons, m["child"]?.let { parseNode(it, counter, 1) })
    }

    private fun parseBreadcrumbs(raw: LuaValue): UiBreadcrumbs? {
        val m = raw.asMapOrNull() ?: return null
        val items =
            m["items"].asArrayOrNull().orEmpty().take(BREADCRUMBS_MAX).mapNotNull { entry ->
                val im = entry.asMapOrNull() ?: return@mapNotNull null
                val id = im["id"].asStrOrNull() ?: return@mapNotNull null
                val label = im["label"].asStrOrNull().orEmpty()
                UiBreadcrumbItem(id = id, label = label)
            }
        return UiBreadcrumbs(items = items)
    }

    private fun parseFabMenu(raw: LuaValue): UiFabMenu? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: return null
        return UiFabMenu(
            id = id,
            label = m["label"].asStrOrNull().orEmpty(),
            icon = m["icon"].asStrOrNull() ?: "outlined.add",
            expanded = m["expanded"].asBoolOrNull() == true,
            items = parseActions(m["items"]).take(FAB_ITEMS_MAX),
        )
    }

    private fun parseDrawer(raw: LuaValue): UiDrawer? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: return null
        val sections =
            m["sections"].asArrayOrNull().orEmpty().take(DRAWER_SECTIONS_MAX).mapNotNull { sec ->
                val sm = sec.asMapOrNull() ?: return@mapNotNull null
                val items =
                    sm["items"].asArrayOrNull().orEmpty().take(DRAWER_ITEMS_MAX).mapNotNull { item
                        ->
                        val im = item.asMapOrNull() ?: return@mapNotNull null
                        val itemId = im["id"].asStrOrNull() ?: return@mapNotNull null
                        UiDrawerItem(
                            id = itemId,
                            label = im["label"].asStrOrNull().orEmpty(),
                            icon = im["icon"].asStrOrNull(),
                            selected = im["selected"].asBoolOrNull() == true,
                            badge = im["badge"].asStrOrNull(),
                            action =
                                im["action"]?.let {
                                    parseActions(LuaValue.Array(listOf(it))).firstOrNull()
                                },
                        )
                    }
                UiDrawerSection(title = sm["title"].asStrOrNull(), items = items)
            }
        return UiDrawer(
            id = id,
            open = m["open"].asBoolOrNull() == true,
            title = m["title"].asStrOrNull(),
            sections = sections,
        )
    }

    class Counter {
        var count: Int = 0

        fun take(): Boolean {
            count++
            return count <= NODES_MAX
        }
    }

    private fun parseOptions(raw: LuaValue?): List<UiChoiceOption> =
        raw.asArrayOrNull().orEmpty().mapNotNull { entry ->
            val om = entry.asMapOrNull() ?: return@mapNotNull null
            val value = om["value"].asStrOrNull() ?: return@mapNotNull null
            UiChoiceOption(value, om["label"].asStrOrNull() ?: value)
        }

    private fun parseActions(raw: LuaValue?): List<UiAction> =
        raw.asArrayOrNull().orEmpty().mapNotNull { item ->
            val m = item.asMapOrNull() ?: return@mapNotNull null
            val id = m["id"].asStrOrNull() ?: return@mapNotNull null
            val label = m["label"].asStrOrNull().orEmpty()
            UiAction(
                id = id,
                label = label,
                icon = m["icon"].asStrOrNull(),
                enabled = m["enabled"].asBoolOrNull() ?: true,
            )
        }

    private fun parseNavigation(topBar: Map<String, LuaValue>): UiNavigation =
        when (topBar["navigation"].asStrOrNull()) {
            "none" -> UiNavigation.NONE
            "back" -> UiNavigation.BACK
            "drawer" -> UiNavigation.DRAWER
            else ->
                if (topBar["back"].asBoolOrNull() == false) UiNavigation.NONE else UiNavigation.BACK
        }

    private fun parseTopBar(raw: LuaValue): UiTopBar? {
        val m = raw.asMapOrNull() ?: return null
        val title = m["title"].asStrOrNull() ?: ""
        return UiTopBar(
            title = title,
            subtitle = m["subtitle"].asStrOrNull(),
            navigation = parseNavigation(m),
            backId = m["back_id"].asStrOrNull(),
            refresh = m["refresh"].asBoolOrNull() == true,
            refreshing = m["refreshing"].asBoolOrNull() == true,
            switchChecked = m["switch_checked"].asBoolOrNull(),
            switchEnabled = m["switch_enabled"].asBoolOrNull() ?: true,
            switchId = m["switch_id"].asStrOrNull(),
            searchQuery = m["search_query"].asStrOrNull(),
            searchHint = m["search_hint"].asStrOrNull(),
            searchOpen = m["search_open"].asBoolOrNull() == true,
            searchId = m["search_id"].asStrOrNull(),
            searchMode = m["search_mode"].asBoolOrNull() == true,
            searchMatchText = m["search_match_text"].asStrOrNull(),
            searchPrevId = m["search_prev_id"].asStrOrNull(),
            searchNextId = m["search_next_id"].asStrOrNull(),
            searchCloseId = m["search_close_id"].asStrOrNull(),
            filterButton = m["filter_button"]?.let { parseFilterButton(it) },
            displayMenu = m["display_menu"]?.let { parseDisplayMenu(it) },
            actions = parseActions(m["actions"]),
            menu = parseActions(m["menu"]),
        )
    }

    private fun parseFilterButton(raw: LuaValue): UiFilterButton? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: return null
        return UiFilterButton(id = id, activeCount = m["active_count"].asIntOrNull() ?: 0)
    }

    private fun parseFilterBar(raw: LuaValue): UiFilterBar? {
        val m = raw.asMapOrNull() ?: return null
        val pills =
            m["pills"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                val pm = entry.asMapOrNull() ?: return@mapNotNull null
                val id = pm["id"].asStrOrNull() ?: return@mapNotNull null
                val label = pm["label"].asStrOrNull() ?: return@mapNotNull null
                UiFilterPill(id = id, label = label, operatorLabel = pm["operator"].asStrOrNull())
            }
        return UiFilterBar(pills = pills, clearId = m["clear_id"].asStrOrNull())
    }

    private fun parseDisplayMenu(raw: LuaValue): UiDisplayMenu? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: "display"
        val orders =
            m["orders"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                val om = entry.asMapOrNull() ?: return@mapNotNull null
                val value = om["value"].asStrOrNull() ?: return@mapNotNull null
                UiChoiceOption(value = value, label = om["label"].asStrOrNull() ?: value)
            }
        val switches =
            m["switches"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                val sm = entry.asMapOrNull() ?: return@mapNotNull null
                val sid = sm["id"].asStrOrNull() ?: return@mapNotNull null
                UiDisplaySwitch(
                    id = sid,
                    label = sm["label"].asStrOrNull() ?: sid,
                    checked = sm["checked"].asBoolOrNull() == true,
                )
            }
        return UiDisplayMenu(
            id = id,
            orders = orders,
            selectedOrder = m["selected_order"].asStrOrNull().orEmpty(),
            switches = switches,
            actions = parseActions(m["actions"]),
        )
    }

    private fun parseSelectionTopBar(raw: LuaValue): UiSelectionTopBar? {
        val m = raw.asMapOrNull() ?: return null
        return UiSelectionTopBar(
            count = m["count"].asIntOrNull() ?: 0,
            total = m["total"].asIntOrNull() ?: 0,
            closeId = m["close_id"].asStrOrNull() ?: "selection_close",
            selectAllId = m["select_all_id"].asStrOrNull() ?: "selection_all",
            actions = parseActions(m["actions"]),
        )
    }

    private fun parseTabs(raw: LuaValue, counter: Counter, depth: Int): UiTabs? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: "tabs"
        val items =
            m["items"].asArrayOrNull().orEmpty().mapNotNull { entry ->
                val tabMap = entry.asMapOrNull() ?: return@mapNotNull null
                val tabId = tabMap["id"].asStrOrNull() ?: return@mapNotNull null
                val label = tabMap["label"].asStrOrNull() ?: tabId
                val content =
                    tabMap["content"]?.let { parseNode(it, counter, depth + 1) }
                        ?: return@mapNotNull null
                UiTabItem(id = tabId, label = label, content = content)
            }
        return UiTabs(
            id = id,
            selectedIndex =
                (m["selected_index"].asIntOrNull() ?: 0).coerceIn(
                    0,
                    (items.size - 1).coerceAtLeast(0),
                ),
            items = items,
            swipeEnabled = m["swipe_enabled"].asBoolOrNull() ?: true,
        )
    }

    private fun parseChip(raw: LuaValue): UiStatusChip? {
        val m = raw.asMapOrNull() ?: return null
        val text = m["text"].asStrOrNull() ?: return null
        return UiStatusChip(
            text = text,
            emphasis = ChipEmphasis.fromId(m["emphasis"].asStrOrNull()),
        )
    }

    private fun parseChildren(raw: LuaValue?, counter: Counter, depth: Int): List<UiNode> {
        val children = raw.asArrayOrNull().orEmpty()
        val shown = children.take(CHILDREN_MAX).map { parseNode(it, counter, depth + 1) }
        return if (children.size <= CHILDREN_MAX) shown
        else shown + UiNode.Note("more than $CHILDREN_MAX children; use ui.rows", error = true)
    }

    private fun parsePagedList(m: Map<String, LuaValue>, counter: Counter, depth: Int): UiNode {
        val id = m["id"].asStrOrNull() ?: return UiNode.Note("paged_list needs an id", error = true)
        val items =
            m["items"].asArrayOrNull().orEmpty().take(ListWindow.ROWS_MAX).map {
                parseNode(it, counter, depth + 1).insideList()
            }
        val offset = (m["offset"].asIntOrNull() ?: 0).coerceAtLeast(0)
        val total = (m["total"].asIntOrNull() ?: 0).coerceAtLeast(offset + items.size)
        return UiNode.PagedList(
            id = id,
            window = ListWindow(total = total, offset = offset, loaded = items.size),
            items = items,
            spacingDp = m["spacing_dp"].asIntOrNull(),
        )
    }

    private fun parseSlider(m: Map<String, LuaValue>): UiNode {
        val value = (m["value"].asDoubleOrNull() ?: 0.0).toFloat()
        val min = (m["min"].asDoubleOrNull() ?: 0.0).toFloat()
        val max = (m["max"].asDoubleOrNull() ?: 1.0).toFloat()
        if (!listOf(value, min, max).all(Float::isFinite) || min >= max)
            return UiNode.Note("slider needs a min below its max", error = true)
        return UiNode.Slider(
            id = m["id"].asStrOrNull().orEmpty(),
            value = value,
            min = min,
            max = max,
            label = m["label"].asStrOrNull(),
        )
    }

    /**
     * The app keys lines by their id, so one that is missing or repeated is made from its place.
     */
    private fun distinctIds(ids: List<String?>): List<String> {
        val given = ids.filterNotNull().toSet()
        val used = mutableSetOf<String>()
        return ids.mapIndexed { index, id ->
            if (id != null && used.add(id)) id
            else generateSequence(index.toString()) { "$it'" }.first { it !in given }
        }
    }

    fun parseNode(raw: LuaValue, counter: Counter = Counter(), depth: Int = 0): UiNode {
        if (depth > DEPTH_MAX || !counter.take())
            return UiNode.Note("UI tree limit exceeded", error = true)
        val m = raw.asMapOrNull() ?: return UiNode.Note("UI node must be a table", error = true)
        return when (val type = m["type"].asStrOrNull()) {
            "list" ->
                UiNode.ListContainer(
                    id = m["id"].asStrOrNull(),
                    items = parseChildren(m["items"], counter, depth).map(UiNode::insideList),
                    spacingDp = m["spacing_dp"].asIntOrNull() ?: 12,
                    refreshing = m["refreshing"].asBoolOrNull() == true,
                    onRefreshId = m["on_refresh_id"].asStrOrNull(),
                    fillHeight = m["fill_height"].asBoolOrNull() == true,
                )
            "paged_list" -> parsePagedList(m, counter, depth)
            "column" ->
                UiNode.Column(
                    parseChildren(m["children"], counter, depth),
                    m["spacing_dp"].asIntOrNull() ?: SPACING_DP,
                )
            "row" -> {
                val scrollable = m["scrollable"].asBoolOrNull() == true
                val children = parseChildren(m["children"], counter, depth)
                UiNode.Row(
                    children =
                        if (scrollable) children.map(UiNode::insideScrollingRow) else children,
                    spacingDp = m["spacing_dp"].asIntOrNull() ?: SPACING_DP,
                    scrollable = scrollable,
                    imePadding = m["ime_padding"].asBoolOrNull() == true,
                )
            }
            "flow_row" ->
                UiNode.FlowRow(
                    parseChildren(m["children"], counter, depth),
                    m["spacing_dp"].asIntOrNull() ?: SPACING_DP,
                )
            "segmented_card" ->
                UiNode.SegmentedCard(
                    child =
                        m["child"]?.let { parseNode(it, counter, depth + 1) } ?: UiNode.Empty(""),
                    selected = m["selected"].asBoolOrNull() == true,
                    dimmed = m["dimmed"].asBoolOrNull() == true,
                    tone = CardTone.fromId(m["tone"].asStrOrNull()),
                    onClickId = m["on_click_id"].asStrOrNull(),
                    onLongClickId = m["on_long_click_id"].asStrOrNull(),
                )
            "segmented_column" -> UiNode.SegmentedColumn(parseChildren(m["items"], counter, depth))
            "list_item" ->
                UiNode.ListItem(
                    id = m["id"].asStrOrNull(),
                    headline = m["headline"].asStrOrNull().orEmpty(),
                    supporting = m["supporting"].asStrOrNull(),
                    icon = m["icon"].asStrOrNull(),
                    iconDrawable = m["icon_drawable"].asStrOrNull(),
                    thumbnail = m["thumbnail"].asStrOrNull(),
                    trailingChevron = m["trailing_chevron"].asBoolOrNull() == true,
                    trailingText = m["trailing_text"].asStrOrNull(),
                    switchChecked = m["switch_checked"].asBoolOrNull(),
                    switchEnabled = m["switch_enabled"].asBoolOrNull() ?: true,
                    switchId = m["switch_id"].asStrOrNull(),
                    checkboxChecked = m["checkbox_checked"].asBoolOrNull(),
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                    dimmed = m["dimmed"].asBoolOrNull() == true,
                    selected = m["selected"].asBoolOrNull() == true,
                    maxLines = m["max_lines"].asIntOrNull()?.coerceIn(1, TEXT_LINES_MAX),
                    onLongClickId = m["on_long_click_id"].asStrOrNull(),
                    chip = m["chip"]?.let(::parseChip),
                    actionId = m["action_id"].asStrOrNull(),
                    actionIcon = m["action_icon"].asStrOrNull(),
                    actionLabel = m["action_label"].asStrOrNull(),
                    action2Id = m["action2_id"].asStrOrNull(),
                    action2Icon = m["action2_icon"].asStrOrNull(),
                    action2Label = m["action2_label"].asStrOrNull(),
                )
            "app_row" ->
                UiNode.AppRow(
                    id = m["id"].asStrOrNull().orEmpty(),
                    packageName = m["package_name"].asStrOrNull().orEmpty(),
                    userId = m["user_id"].asIntOrNull() ?: 0,
                    label = m["label"].asStrOrNull(),
                    subtitle = m["subtitle"].asStrOrNull(),
                    alsoInText = m["also_in_text"].asStrOrNull(),
                    system = m["system"].asBoolOrNull() == true,
                    pinned = m["pinned"].asBoolOrNull() == true,
                    showPin = m["show_pin"].asBoolOrNull() ?: true,
                    pinId = m["pin_id"].asStrOrNull(),
                    selected = m["selected"].asBoolOrNull() == true,
                    selecting = m["selecting"].asBoolOrNull() == true,
                    switchChecked = m["switch_checked"].asBoolOrNull(),
                    switchEnabled = m["switch_enabled"].asBoolOrNull() ?: true,
                    switchId = m["switch_id"].asStrOrNull(),
                    trailingText = m["trailing_text"].asStrOrNull(),
                    trailingIcon = m["trailing_icon"].asStrOrNull(),
                    trailingChevron = m["trailing_chevron"].asBoolOrNull() == true,
                    actionId = m["action_id"].asStrOrNull(),
                    actionLabel = m["action_label"].asStrOrNull(),
                    actionIcon = m["action_icon"].asStrOrNull(),
                    chips = m["chips"].asArrayOrNull().orEmpty().mapNotNull(::parseChip),
                    footer = m["footer"]?.let { parseNode(it, counter, depth + 1) },
                    onLongClickId = m["on_long_click_id"].asStrOrNull(),
                )
            "app_list" -> AppListParser.parse(m)
            "section_header" -> UiNode.SectionHeader(m["text"].asStrOrNull().orEmpty())
            "section_title" -> UiNode.SectionTitle(m["text"].asStrOrNull().orEmpty())
            "note" ->
                UiNode.Note(
                    m["text"].asStrOrNull().orEmpty(),
                    error = m["error"].asBoolOrNull() == true,
                )
            "text" ->
                UiNode.TextBlock(
                    text = m["text"].asStrOrNull().orEmpty(),
                    monospace = m["monospace"].asBoolOrNull() == true,
                    scrollable = m["scrollable"].asBoolOrNull() == true,
                    style = UiTextStyle.fromId(m["style"].asStrOrNull()),
                    muted = m["muted"].asBoolOrNull() == true,
                    maxLines = m["max_lines"].asIntOrNull()?.coerceIn(1, TEXT_LINES_MAX),
                )
            "icon_action" ->
                UiNode.IconAction(
                    id = m["id"].asStrOrNull().orEmpty(),
                    icon = m["icon"].asStrOrNull() ?: "outlined.widgets",
                    label = m["label"].asStrOrNull().orEmpty(),
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "button" ->
                UiNode.Button(
                    id = m["id"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull().orEmpty(),
                    quiet = m["quiet"].asBoolOrNull() == true,
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "switch" ->
                UiNode.SwitchRow(
                    id = m["id"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull().orEmpty(),
                    supporting = m["supporting"].asStrOrNull(),
                    checked = m["checked"].asBoolOrNull() == true,
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "choice_row" ->
                UiNode.ChoiceRow(
                    id = m["id"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull().orEmpty(),
                    supporting = m["supporting"].asStrOrNull(),
                    selected = m["selected"].asBoolOrNull() == true,
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "segmented_choice" ->
                UiNode.SegmentedChoice(
                    id = m["id"].asStrOrNull().orEmpty(),
                    options = parseOptions(m["options"]),
                    selected = m["selected"].asStrOrNull().orEmpty(),
                )
            "dropdown" ->
                UiNode.Dropdown(
                    id = m["id"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull(),
                    selected = m["selected"].asStrOrNull().orEmpty(),
                    options = parseOptions(m["options"]),
                    supporting = m["supporting"].asStrOrNull(),
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "filter_chip" ->
                UiNode.FilterChip(
                    id = m["id"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull().orEmpty(),
                    selected = m["selected"].asBoolOrNull() == true,
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "assist_chip" ->
                UiNode.AssistChip(
                    id = m["id"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull().orEmpty(),
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                )
            "text_field" ->
                UiNode.TextField(
                    id = m["id"].asStrOrNull().orEmpty(),
                    value = m["value"].asStrOrNull().orEmpty(),
                    label = m["label"].asStrOrNull(),
                    placeholder = m["placeholder"].asStrOrNull(),
                    error = m["error"].asStrOrNull(),
                    monospace = m["monospace"].asBoolOrNull() == true,
                    singleLine = m["single_line"].asBoolOrNull() ?: true,
                    numeric = m["numeric"].asBoolOrNull() == true,
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                    submitId = m["submit_id"].asStrOrNull(),
                    pill = m["pill"].asBoolOrNull() == true,
                )
            "search_field" ->
                UiNode.SearchField(
                    id = m["id"].asStrOrNull().orEmpty(),
                    query = m["query"].asStrOrNull().orEmpty(),
                    hint = m["hint"].asStrOrNull().orEmpty(),
                    watchOpen = m["watch_open"].asBoolOrNull() == true,
                )
            "slider" -> parseSlider(m)
            "progress" ->
                UiNode.Progress(
                    fraction = m["fraction"].asDoubleOrNull()?.toFloat(),
                    caption = m["caption"].asStrOrNull(),
                    tone = UiTone.fromId(m["tone"].asStrOrNull()),
                    heightDp = m["height_dp"].asIntOrNull()?.coerceIn(PROGRESS_HEIGHTS_DP),
                )
            "sparkline" ->
                UiNode.Sparkline(
                    caption = m["caption"].asStrOrNull().orEmpty(),
                    detail = m["detail"].asStrOrNull().orEmpty(),
                    values =
                        m["values"]
                            .asArrayOrNull()
                            .orEmpty()
                            .take(SPARKLINE_POINTS_MAX)
                            .mapNotNull { it.asDoubleOrNull()?.toFloat() }
                            .filter { it.isFinite() },
                    tone = UiTone.fromId(m["tone"].asStrOrNull()),
                )
            "grid" -> {
                val columns = (m["columns"].asIntOrNull() ?: 3).coerceIn(1, 6)
                val spacingDp = (m["spacing_dp"].asIntOrNull() ?: SPACING_DP).coerceIn(0, 32)
                val children =
                    m["children"].asArrayOrNull().orEmpty().take(GRID_CHILDREN_MAX).map {
                        parseNode(it, counter, depth + 1)
                    }
                UiNode.Grid(columns = columns, spacingDp = spacingDp, children = children)
            }
            "surface" -> {
                val child =
                    m["child"]?.let { parseNode(it, counter, depth + 1) } ?: UiNode.Empty("")
                val id = m["id"].asStrOrNull()
                val value = m["value"].asStrOrNull()
                val action =
                    when {
                        id != null && value != null ->
                            SurfaceAction.Selectable(
                                id,
                                value,
                                m["selected"].asBoolOrNull() == true,
                            )
                        id != null -> SurfaceAction.Clickable(id)
                        else -> SurfaceAction.Static
                    }
                UiNode.ColorSurface(
                    action = action,
                    colorArgb = m["color_argb"].asIntOrNull(),
                    contentColorArgb = m["content_color_argb"].asIntOrNull(),
                    borderColorArgb = m["border_color_argb"].asIntOrNull(),
                    borderWidthDp =
                        (m["border_width_dp"].asIntOrNull() ?: 0).coerceIn(BORDER_WIDTHS_DP),
                    radiusDp =
                        (m["radius_dp"].asIntOrNull() ?: SWATCH_RADIUS_DP).coerceIn(
                            SWATCH_INSETS_DP
                        ),
                    paddingDp =
                        (m["padding_dp"].asIntOrNull() ?: SWATCH_PADDING_DP).coerceIn(
                            SWATCH_INSETS_DP
                        ),
                    child = child,
                )
            }
            "swatch_strip" -> {
                val argbs =
                    m["argbs"].asArrayOrNull().orEmpty().take(STRIP_SWATCHES_MAX).mapNotNull {
                        it.asIntOrNull()
                    }
                UiNode.SwatchStrip(
                    argbs = argbs,
                    heightDp =
                        (m["height_dp"].asIntOrNull() ?: STRIP_HEIGHT_DP).coerceIn(
                            STRIP_HEIGHTS_DP
                        ),
                    radiusDp = (m["radius_dp"].asIntOrNull() ?: STRIP_RADIUS_DP).coerceIn(RADII_DP),
                )
            }
            "badge" ->
                UiNode.Badge(
                    text = m["text"].asStrOrNull().orEmpty(),
                    bgArgb = m["bg_argb"].asIntOrNull(),
                    fgArgb = m["fg_argb"].asIntOrNull(),
                    radiusDp = (m["radius_dp"].asIntOrNull() ?: BADGE_RADIUS_DP).coerceIn(RADII_DP),
                    fullWidth = m["full_width"].asBoolOrNull() == true,
                )
            "code_log" -> {
                val given =
                    m["lines"].asArrayOrNull().orEmpty().take(LOG_LINES_MAX).map {
                        it.asMapOrNull()
                    }
                val ids = distinctIds(given.map { it?.get("id").asStrOrNull() })
                val lines =
                    given.zip(ids).mapNotNull { (lm, id) ->
                        if (lm == null) return@mapNotNull null
                        UiLogLine(
                            id = id,
                            prefix = lm["prefix"].asStrOrNull(),
                            boldTag = lm["bold_tag"].asStrOrNull(),
                            text = lm["text"].asStrOrNull().orEmpty(),
                            tone = LogLineTone.fromId(lm["tone"].asStrOrNull()),
                            clickableId = lm["clickable_id"].asStrOrNull(),
                        )
                    }
                UiNode.CodeLog(
                    id = m["id"].asStrOrNull(),
                    lines = lines,
                    emptyText = m["empty_text"].asStrOrNull(),
                    highlightQuery = m["highlight_query"].asStrOrNull(),
                    activeMatchIndex = m["active_match_index"].asIntOrNull() ?: -1,
                    scrollToIndex = m["scroll_to_index"].asIntOrNull(),
                    scrollToToken = m["scroll_to_token"].asIntOrNull() ?: 0,
                    autoFollow = m["auto_follow"].asBoolOrNull() == true,
                    selectable = m["selectable"].asBoolOrNull() == true,
                    showJumpToBottom = m["show_jump_to_bottom"].asBoolOrNull() == true,
                    jumpToBottomLabel = m["jump_to_bottom_label"].asStrOrNull(),
                )
            }
            "live_log" -> {
                val source = m["source"].asStrOrNull()
                LiveLogSource.fromId(source)?.let {
                    UiNode.LiveLog(
                        source = it,
                        query = m["query"].asStrOrNull()?.takeIf(String::isNotEmpty),
                        emptyText = m["empty_text"].asStrOrNull(),
                        jumpToCrashLabel = m["jump_to_crash_label"].asStrOrNull(),
                    )
                } ?: UiNode.Note("There is no log $source", error = true)
            }
            "empty" -> UiNode.Empty(m["text"].asStrOrNull().orEmpty())
            "loading" -> UiNode.Loading(m["text"].asStrOrNull())
            "error_card" ->
                UiNode.ErrorCard(
                    message = m["message"].asStrOrNull().orEmpty(),
                    actionId = m["action_id"].asStrOrNull(),
                    actionLabel = m["action_label"].asStrOrNull(),
                )
            else -> UiNode.Note("Unsupported UI node: $type", error = true)
        }
    }

    private fun parseDialog(raw: LuaValue, counter: Counter, depth: Int): UiDialog? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: "dialog"
        val title = m["title"].asStrOrNull().orEmpty()
        return when (m["type"].asStrOrNull()) {
            "confirm_dialog" ->
                UiDialog.Confirm(
                    id = id,
                    title = title,
                    message = m["message"].asStrOrNull().orEmpty(),
                    confirmLabel = m["confirm_label"].asStrOrNull() ?: "OK",
                    dismissLabel = m["dismiss_label"].asStrOrNull(),
                    content = m["content"]?.let { parseNode(it, counter, depth + 1) },
                )
            "alert_dialog" ->
                UiDialog.Alert(
                    id = id,
                    title = title,
                    message = m["message"].asStrOrNull(),
                    confirmLabel = m["confirm_label"].asStrOrNull() ?: "OK",
                    actions = parseActions(m["actions"]),
                    content = m["content"]?.let { parseNode(it, counter, depth + 1) },
                )
            "name_dialog" ->
                UiDialog.Name(
                    id = id,
                    title = title,
                    label = m["label"].asStrOrNull().orEmpty(),
                    initial = m["initial"].asStrOrNull().orEmpty(),
                    confirmLabel = m["confirm_label"].asStrOrNull(),
                )
            "progress_dialog" ->
                UiDialog.Progress(
                    id = id,
                    title = title,
                    fraction = m["fraction"].asDoubleOrNull()?.toFloat(),
                    caption = m["caption"].asStrOrNull(),
                    cancellable = m["cancellable"].asBoolOrNull() == true,
                    content = m["content"]?.let { parseNode(it, counter, depth + 1) },
                )
            "done_dialog" ->
                UiDialog.Done(
                    id = id,
                    title = title,
                    message = m["message"].asStrOrNull().orEmpty(),
                    content = m["content"]?.let { parseNode(it, counter, depth + 1) },
                )
            "cancel_dialog" ->
                UiDialog.Cancel(
                    id = id,
                    title = title,
                    content =
                        m["content"]?.let { parseNode(it, counter, depth + 1) } ?: UiNode.Empty(""),
                )
            else -> null
        }
    }

    private fun parseSheet(raw: LuaValue, counter: Counter, depth: Int): UiSheet? {
        val m = raw.asMapOrNull() ?: return null
        val id = m["id"].asStrOrNull() ?: "sheet"
        val title = m["title"].asStrOrNull().orEmpty()
        val content = m["content"]?.let { parseNode(it, counter, depth + 1) } ?: return null
        return UiSheet(id = id, title = title, content = content.insideSheet())
    }
}
