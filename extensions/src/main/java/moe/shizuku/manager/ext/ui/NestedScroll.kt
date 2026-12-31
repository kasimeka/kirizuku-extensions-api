package moe.shizuku.manager.ext.ui

/** Whether it brings a vertical scroll of its own, as the app's renderer sees it. */
private val UiNode.isScrolling: Boolean
    get() =
        this is UiNode.ListContainer ||
            this is UiNode.PagedList ||
            this is UiNode.AppList ||
            this is UiNode.CodeLog ||
            this is UiNode.LiveLog

/** The app makes a sheet scroll unless its content is one of these, or a column that has one. */
private val UiNode.scrollsSheet: Boolean
    get() = isScrolling || (this is UiNode.Column && children.any { it.scrollsSheet })

/**
 * Compose throws on a list that is measured without an end to its height, as it is inside anything
 * that scrolls the same way.
 */
internal fun UiNode.insideList(): UiNode =
    if (isScrolling) {
        UiNode.Note("a list cannot be inside what scrolls already", error = true)
    } else {
        withParts(UiNode::insideList)
    }

internal fun UiNode.insideSheet(): UiNode = if (scrollsSheet) this else insideList()

/** The same for the width: the row around it scrolls for all of them. */
internal fun UiNode.insideScrollingRow(): UiNode =
    when (val node = withParts(UiNode::insideScrollingRow)) {
        is UiNode.Row -> node.copy(scrollable = false)
        is UiNode.TextBlock -> node.copy(scrollable = false)
        else -> node
    }

/** The node with [change] made to each node that it holds. */
private fun UiNode.withParts(change: (UiNode) -> UiNode): UiNode =
    when (this) {
        is UiNode.ListContainer -> copy(items = items.map(change))
        is UiNode.PagedList -> copy(items = items.map(change))
        is UiNode.Column -> copy(children = children.map(change))
        is UiNode.Row -> copy(children = children.map(change))
        is UiNode.FlowRow -> copy(children = children.map(change))
        is UiNode.SegmentedCard -> copy(child = change(child))
        is UiNode.SegmentedColumn -> copy(items = items.map(change))
        is UiNode.AppRow -> copy(footer = footer?.let(change))
        is UiNode.Grid -> copy(children = children.map(change))
        is UiNode.ColorSurface -> copy(child = change(child))
        is UiNode.ListItem,
        is UiNode.AppList,
        is UiNode.SectionHeader,
        is UiNode.SectionTitle,
        is UiNode.Note,
        is UiNode.TextBlock,
        is UiNode.IconAction,
        is UiNode.Button,
        is UiNode.SwitchRow,
        is UiNode.ChoiceRow,
        is UiNode.SegmentedChoice,
        is UiNode.Dropdown,
        is UiNode.FilterChip,
        is UiNode.AssistChip,
        is UiNode.TextField,
        is UiNode.SearchField,
        is UiNode.Slider,
        is UiNode.Progress,
        is UiNode.Sparkline,
        is UiNode.Empty,
        is UiNode.Loading,
        is UiNode.ErrorCard,
        is UiNode.SwatchStrip,
        is UiNode.Badge,
        is UiNode.CodeLog,
        is UiNode.LiveLog -> this
    }
