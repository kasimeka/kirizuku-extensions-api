package moe.shizuku.manager.ext.ui

/** Closed declarative AST of Material 3 Expressive UI nodes emitted by Lua extensions. */
data class UiScreenNode(
    val topBar: UiTopBar?,
    val selectionTopBar: UiSelectionTopBar?,
    val tabs: UiTabs?,
    val filterBar: UiFilterBar? = null,
    val breadcrumbs: UiBreadcrumbs? = null,
    val body: UiNode?,
    val dialog: UiDialog?,
    val sheet: UiSheet?,
    val fabMenu: UiFabMenu? = null,
    val drawer: UiDrawer? = null,
    val bottomBar: UiBottomBar? = null,
    /** Covers the rest of the screen, bars included. */
    val viewer: UiImageViewer? = null,
    val dimmed: Boolean = false,
)

/** One picture: the `thumbnail` of a `files.read` entry, or the uri of a file the user picked. */
data class UiPicture(val source: String, val title: String)

/** Pictures side by side, of which the one at [index] is shown. */
data class UiImageViewer(
    val id: String,
    val pictures: List<UiPicture>,
    val index: Int,
    val actions: List<UiAction> = emptyList(),
) {
    init {
        require(index in pictures.indices) { "no picture at $index of ${pictures.size}" }
    }
}

/** What stays below the part that scrolls: [buttons] side by side, with [child] above them. */
data class UiBottomBar(val buttons: List<UiNode.Button>, val child: UiNode? = null)

data class UiBreadcrumbItem(
    val id: String,
    val label: String,
)

data class UiBreadcrumbs(val items: List<UiBreadcrumbItem>)

data class UiFabMenu(
    val id: String,
    val label: String,
    val icon: String = "outlined.add",
    val expanded: Boolean = false,
    val items: List<UiAction> = emptyList(),
)

data class UiDrawerItem(
    val id: String,
    val label: String,
    val icon: String? = null,
    val selected: Boolean = false,
    val badge: String? = null,
    /** A button at the item's end. */
    val action: UiAction? = null,
)

data class UiDrawerSection(
    val title: String? = null,
    val items: List<UiDrawerItem> = emptyList(),
)

data class UiDrawer(
    val id: String,
    val open: Boolean = false,
    val title: String? = null,
    val sections: List<UiDrawerSection> = emptyList(),
)

data class UiAction(
    val id: String,
    val label: String,
    val icon: String? = null,
    val enabled: Boolean = true,
)

/** What the button before a top bar's title does. */
enum class UiNavigation {
    NONE,
    BACK,
    /** Opens the screen's drawer; Back stays with the system. */
    DRAWER,
}

data class UiTopBar(
    val title: String,
    val subtitle: String? = null,
    val navigation: UiNavigation = UiNavigation.BACK,
    val backId: String? = null,
    val refresh: Boolean = false,
    val refreshing: Boolean = false,
    val switchChecked: Boolean? = null,
    val switchEnabled: Boolean = true,
    val switchId: String? = null,
    val searchQuery: String? = null,
    val searchHint: String? = null,
    val searchOpen: Boolean = false,
    val searchId: String? = null,
    val searchMode: Boolean = false,
    val searchMatchText: String? = null,
    val searchPrevId: String? = null,
    val searchNextId: String? = null,
    val searchCloseId: String? = null,
    val filterButton: UiFilterButton? = null,
    val displayMenu: UiDisplayMenu? = null,
    val actions: List<UiAction> = emptyList(),
    val menu: List<UiAction> = emptyList(),
)

data class UiFilterButton(
    val id: String,
    val activeCount: Int = 0,
)

data class UiFilterPill(
    val id: String,
    val label: String,
    val operatorLabel: String? = null,
)

data class UiFilterBar(
    val pills: List<UiFilterPill> = emptyList(),
    val clearId: String? = null,
)

data class UiDisplayMenu(
    val id: String,
    val orders: List<UiChoiceOption>,
    val selectedOrder: String,
    val switches: List<UiDisplaySwitch> = emptyList(),
    val actions: List<UiAction> = emptyList(),
)

data class UiDisplaySwitch(
    val id: String,
    val label: String,
    val checked: Boolean,
)

data class UiSelectionTopBar(
    val count: Int,
    val total: Int,
    val closeId: String = "selection_close",
    val selectAllId: String = "selection_all",
    val actions: List<UiAction> = emptyList(),
)

data class UiTabItem(
    val id: String,
    val label: String,
    val content: UiNode,
)

data class UiTabs(
    val id: String,
    val selectedIndex: Int,
    val items: List<UiTabItem>,
    val swipeEnabled: Boolean = true,
)

enum class UiTone {
    PRIMARY,
    TERTIARY,
    ERROR;

    companion object {
        fun fromId(raw: String?): UiTone =
            when (raw) {
                "tertiary" -> TERTIARY
                "error" -> ERROR
                else -> PRIMARY
            }
    }
}

enum class CardTone {
    DEFAULT,
    HIGH,
    ERROR;

    companion object {
        fun fromId(raw: String?): CardTone =
            when (raw) {
                "high" -> HIGH
                "error" -> ERROR
                else -> DEFAULT
            }
    }
}

sealed interface UiNode {
    data class ListContainer(
        val id: String? = null,
        val items: List<UiNode>,
        val spacingDp: Int = 12,
        val refreshing: Boolean = false,
        val onRefreshId: String? = null,
        val fillHeight: Boolean = false,
    ) : UiNode

    /**
     * A continuous list of which the extension holds only [window]; [items] are that window's rows.
     */
    data class PagedList(
        val id: String,
        val window: ListWindow,
        val items: List<UiNode>,
        /** Null for rows that reach the screen's edges and touch each other. */
        val spacingDp: Int? = null,
    ) : UiNode

    data class Column(val children: List<UiNode>, val spacingDp: Int = 8) : UiNode

    data class Row(
        val children: List<UiNode>,
        val spacingDp: Int = 8,
        val scrollable: Boolean = false,
        val imePadding: Boolean = false,
    ) : UiNode

    data class FlowRow(val children: List<UiNode>, val spacingDp: Int = 8) : UiNode

    data class SegmentedCard(
        val child: UiNode,
        val selected: Boolean = false,
        val dimmed: Boolean = false,
        val tone: CardTone = CardTone.DEFAULT,
        val onClickId: String? = null,
        val onLongClickId: String? = null,
    ) : UiNode

    data class SegmentedColumn(val items: List<UiNode>) : UiNode

    data class ListItem(
        val id: String? = null,
        val headline: String,
        val supporting: String? = null,
        val icon: String? = null,
        val iconDrawable: String? = null,
        /** As the source of a [UiPicture]; drawn in place of the icon once there is a picture. */
        val thumbnail: String? = null,
        val trailingChevron: Boolean = false,
        val trailingText: String? = null,
        val switchChecked: Boolean? = null,
        val switchEnabled: Boolean = true,
        val switchId: String? = null,
        val checkboxChecked: Boolean? = null,
        val enabled: Boolean = true,
        val dimmed: Boolean = false,
        val selected: Boolean = false,
        val maxLines: Int? = null,
        val onLongClickId: String? = null,
        val chip: UiStatusChip? = null,
        val actionId: String? = null,
        val actionIcon: String? = null,
        val actionLabel: String? = null,
        val action2Id: String? = null,
        val action2Icon: String? = null,
        val action2Label: String? = null,
    ) : UiNode

    data class AppRow(
        val id: String,
        val packageName: String,
        val userId: Int,
        val label: String? = null,
        val subtitle: String? = null,
        val alsoInText: String? = null,
        val system: Boolean = false,
        val pinned: Boolean = false,
        val showPin: Boolean = true,
        val pinId: String? = null,
        val selected: Boolean = false,
        val selecting: Boolean = false,
        val switchChecked: Boolean? = null,
        val switchEnabled: Boolean = true,
        val switchId: String? = null,
        val trailingText: String? = null,
        val trailingIcon: String? = null,
        val trailingChevron: Boolean = false,
        val actionId: String? = null,
        val actionLabel: String? = null,
        val actionIcon: String? = null,
        val chips: List<UiStatusChip> = emptyList(),
        val footer: UiNode? = null,
        val onLongClickId: String? = null,
    ) : UiNode

    /**
     * Every app there is, loaded, filtered, searched and sorted by the host. [apps] are those the
     * extension has something to say about.
     */
    data class AppList(
        val id: String,
        val states: AppListStates,
        val apps: Map<AppListKey, AppListApp>,
        val actions: List<AppListAction>,
        /** Whether apps that are gone for a user but still on the phone are in it. */
        val showsUninstalled: Boolean,
        /** Whether the extension wants to hear of a tap on a row. */
        val isClickable: Boolean,
        val enabled: Boolean,
        /** The extension does not know the states yet. */
        val loading: Boolean,
    ) : UiNode

    data class SectionHeader(val text: String) : UiNode

    data class SectionTitle(val text: String) : UiNode

    data class Note(val text: String, val error: Boolean = false) : UiNode

    data class TextBlock(
        val text: String,
        val monospace: Boolean = false,
        val scrollable: Boolean = false,
        val style: UiTextStyle = UiTextStyle.BODY_MEDIUM,
        val muted: Boolean = false,
        val maxLines: Int? = null,
    ) : UiNode

    data class IconAction(
        val id: String,
        val icon: String,
        val label: String,
        val enabled: Boolean = true,
    ) : UiNode

    data class Button(
        val id: String,
        val label: String,
        val quiet: Boolean = false,
        val enabled: Boolean = true,
    ) : UiNode

    data class SwitchRow(
        val id: String,
        val label: String,
        val supporting: String? = null,
        val checked: Boolean,
        val enabled: Boolean = true,
    ) : UiNode

    data class ChoiceRow(
        val id: String,
        val label: String,
        val supporting: String? = null,
        val selected: Boolean,
        val enabled: Boolean = true,
    ) : UiNode

    data class SegmentedChoice(
        val id: String,
        val options: List<UiChoiceOption>,
        val selected: String,
    ) : UiNode

    data class Dropdown(
        val id: String,
        val label: String? = null,
        val selected: String,
        val options: List<UiChoiceOption>,
        val supporting: String? = null,
        val enabled: Boolean = true,
    ) : UiNode

    data class FilterChip(
        val id: String,
        val label: String,
        val selected: Boolean,
        val enabled: Boolean = true,
    ) : UiNode

    data class AssistChip(
        val id: String,
        val label: String,
        val enabled: Boolean = true,
    ) : UiNode

    data class TextField(
        val id: String,
        val value: String,
        val label: String? = null,
        val placeholder: String? = null,
        val error: String? = null,
        val monospace: Boolean = false,
        val singleLine: Boolean = true,
        val numeric: Boolean = false,
        val enabled: Boolean = true,
        val submitId: String? = null,
        val pill: Boolean = false,
    ) : UiNode

    data class SearchField(
        val id: String,
        val query: String,
        val hint: String,
        val watchOpen: Boolean = false,
    ) : UiNode

    data class Slider(
        val id: String,
        val value: Float,
        val min: Float,
        val max: Float,
        val label: String? = null,
    ) : UiNode

    data class Progress(
        val fraction: Float? = null,
        val caption: String? = null,
        val tone: UiTone = UiTone.PRIMARY,
        val heightDp: Int? = null,
    ) : UiNode

    data class Sparkline(
        val caption: String,
        val detail: String,
        val values: List<Float>,
        val tone: UiTone = UiTone.PRIMARY,
    ) : UiNode

    data class Empty(val text: String) : UiNode

    data class Loading(val text: String? = null) : UiNode

    data class ErrorCard(
        val message: String,
        val actionId: String? = null,
        val actionLabel: String? = null,
    ) : UiNode

    data class Grid(
        val columns: Int = 3,
        val spacingDp: Int = 8,
        val children: List<UiNode>,
    ) : UiNode

    data class ColorSurface(
        val action: SurfaceAction = SurfaceAction.Static,
        val colorArgb: Int? = null,
        val contentColorArgb: Int? = null,
        val borderColorArgb: Int? = null,
        val borderWidthDp: Int = 0,
        val radiusDp: Int = 12,
        val paddingDp: Int = 8,
        val child: UiNode,
    ) : UiNode

    data class SwatchStrip(
        val argbs: List<Int>,
        val heightDp: Int = 10,
        val radiusDp: Int = 4,
    ) : UiNode

    data class Badge(
        val text: String,
        val bgArgb: Int? = null,
        val fgArgb: Int? = null,
        val radiusDp: Int = 8,
        val fullWidth: Boolean = false,
    ) : UiNode

    data class CodeLog(
        val id: String? = null,
        val lines: List<UiLogLine>,
        val emptyText: String? = null,
        val highlightQuery: String? = null,
        val activeMatchIndex: Int = -1,
        val scrollToIndex: Int? = null,
        val scrollToToken: Int = 0,
        val autoFollow: Boolean = false,
        val selectable: Boolean = false,
        val showJumpToBottom: Boolean = false,
        val jumpToBottomLabel: String? = null,
    ) : UiNode

    /** A log that the app draws as it grows, which costs the extension nothing. */
    data class LiveLog(
        val source: LiveLogSource,
        val query: String? = null,
        val emptyText: String? = null,
        val jumpToCrashLabel: String? = null,
    ) : UiNode
}

enum class LiveLogSource {
    LOGCAT_CAPTURE;

    companion object {
        fun fromId(raw: String?): LiveLogSource? =
            when (raw) {
                "logcat.capture" -> LOGCAT_CAPTURE
                else -> null
            }
    }
}

enum class UiTextStyle {
    DISPLAY_SMALL,
    HEADLINE_MEDIUM,
    TITLE_MEDIUM,
    TITLE_SMALL,
    BODY_MEDIUM,
    BODY_SMALL,
    LABEL_MEDIUM,
    LABEL_SMALL;

    companion object {
        fun fromId(raw: String?): UiTextStyle =
            when (raw) {
                "display_small" -> DISPLAY_SMALL
                "headline_medium" -> HEADLINE_MEDIUM
                "title_medium" -> TITLE_MEDIUM
                "title_small" -> TITLE_SMALL
                "body_small" -> BODY_SMALL
                "label_medium" -> LABEL_MEDIUM
                "label_small" -> LABEL_SMALL
                else -> BODY_MEDIUM
            }
    }
}

sealed interface SurfaceAction {
    data object Static : SurfaceAction

    data class Clickable(val id: String) : SurfaceAction

    data class Selectable(val id: String, val value: String, val selected: Boolean) : SurfaceAction
}

enum class LogLineTone {
    DEFAULT,
    PRIMARY,
    TERTIARY,
    ERROR,
    MUTED,
    CRASH;

    companion object {
        fun fromId(raw: String?): LogLineTone =
            when (raw) {
                "primary" -> PRIMARY
                "tertiary" -> TERTIARY
                "error" -> ERROR
                "muted" -> MUTED
                "crash" -> CRASH
                else -> DEFAULT
            }
    }
}

data class UiLogLine(
    val id: String,
    val prefix: String? = null,
    val boldTag: String? = null,
    val text: String,
    val tone: LogLineTone = LogLineTone.DEFAULT,
    val clickableId: String? = null,
)

data class UiChoiceOption(val value: String, val label: String)

enum class ChipEmphasis {
    NONE,
    SOFT,
    WARN,
    SYSTEM,
    USER,
    HIDDEN;

    companion object {
        fun fromId(raw: String?): ChipEmphasis =
            when (raw) {
                "soft" -> SOFT
                "warn" -> WARN
                "system" -> SYSTEM
                "user" -> USER
                "hidden" -> HIDDEN
                else -> NONE
            }
    }
}

data class UiStatusChip(val text: String, val emphasis: ChipEmphasis = ChipEmphasis.NONE)

sealed interface UiDialog {
    data class Confirm(
        val id: String,
        val title: String,
        val message: String,
        val confirmLabel: String,
        val dismissLabel: String? = null,
        val content: UiNode? = null,
    ) : UiDialog

    data class Alert(
        val id: String,
        val title: String,
        val message: String? = null,
        val confirmLabel: String,
        val actions: List<UiAction> = emptyList(),
        val content: UiNode? = null,
    ) : UiDialog

    data class Name(
        val id: String,
        val title: String,
        val label: String,
        val initial: String,
        val confirmLabel: String? = null,
    ) : UiDialog

    data class Progress(
        val id: String,
        val title: String,
        val fraction: Float? = null,
        val caption: String? = null,
        val cancellable: Boolean = false,
        val content: UiNode? = null,
    ) : UiDialog

    data class Done(
        val id: String,
        val title: String,
        val message: String,
        val content: UiNode? = null,
    ) : UiDialog

    data class Cancel(
        val id: String,
        val title: String,
        val content: UiNode,
    ) : UiDialog
}

data class UiSheet(
    val id: String,
    val title: String,
    val content: UiNode,
)
