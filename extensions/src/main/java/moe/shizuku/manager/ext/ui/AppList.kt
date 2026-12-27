package moe.shizuku.manager.ext.ui

import moe.shizuku.manager.ext.api.lua
import moe.shizuku.manager.ext.api.record
import moe.shizuku.manager.ext.vm.LuaValue
import moe.shizuku.manager.ext.vm.asArrayOrNull
import moe.shizuku.manager.ext.vm.asBoolOrNull
import moe.shizuku.manager.ext.vm.asIntOrNull
import moe.shizuku.manager.ext.vm.asMapOrNull
import moe.shizuku.manager.ext.vm.asStrOrNull

/** One user's copy of an app. */
data class AppListKey(val packageName: String, val userId: Int)

data class AppListState(val id: String, val label: String)

/**
 * What the extension can say about each app; the first state is that of every app it does not name.
 */
sealed interface AppListStates {
    data object None : AppListStates

    /** The state's label stands at the row's end. */
    data class Shown(val first: AppListState, val others: List<AppListState>) : AppListStates

    /** A switch stands at the row's end. */
    data class Switched(val off: AppListState, val on: AppListState) : AppListStates

    val all: List<AppListState>
        get() =
            when (this) {
                None -> emptyList()
                is Shown -> listOf(first) + others
                is Switched -> listOf(off, on)
            }
}

/**
 * What the extension says about one app. [chips] are drawn for the user and are used for nothing
 * else.
 */
data class AppListApp(val stateId: String?, val chips: List<String>)

/** Something the extension does to the apps that the user picked. */
data class AppListAction(
    val id: String,
    val label: String,
    val icon: String?,
    val applies: Applies,
    /** Also a button on each row it is for. */
    val isOnRow: Boolean,
) {
    enum class Applies {
        INSTALLED,
        UNINSTALLED,
    }
}

/** An app as the extension hears of it, once the user has touched its row. */
data class AppListRow(val key: AppListKey, val label: String, val isInstalled: Boolean) {
    internal fun lua(): LuaValue =
        record(
            "package_name" to key.packageName.lua(),
            "user_id" to key.userId.lua(),
            "label" to label.lua(),
            "installed" to isInstalled.lua(),
        )
}

/** All that an extension hears of its app list, whose filter and other rows stay with the host. */
sealed interface AppListEvent {
    val listId: String

    data class Clicked(override val listId: String, val app: AppListRow) : AppListEvent

    data class Switched(override val listId: String, val app: AppListRow, val stateId: String) :
        AppListEvent

    data class Acted(
        override val listId: String,
        val actionId: String,
        val apps: List<AppListRow>,
    ) : AppListEvent

    fun lua(): LuaValue =
        when (this) {
            is Clicked ->
                record("type" to "app_click".lua(), "id" to listId.lua(), "app" to app.lua())
            is Switched ->
                record(
                    "type" to "app_switch".lua(),
                    "id" to listId.lua(),
                    "app" to app.lua(),
                    "state" to stateId.lua(),
                )
            is Acted ->
                record(
                    "type" to "app_action".lua(),
                    "id" to listId.lua(),
                    "action" to actionId.lua(),
                    "apps" to apps.lua { it.lua() },
                )
        }
}

internal object AppListParser {
    private const val ID_LENGTH_MAX = 64
    private const val APPS_MAX = 8_192
    private const val STATES_MAX = 16
    private const val ACTIONS_MAX = 6
    private const val CHIPS_MAX = 3
    private const val CHIP_LENGTH_MAX = 24

    fun parse(m: Map<String, LuaValue>): UiNode {
        val id = m["id"].asStrOrNull()?.takeIf { it.length in 1..ID_LENGTH_MAX }
        val states = states(m)
        return when {
            id == null -> refused("needs an id of up to $ID_LENGTH_MAX characters")
            states == null -> refused("has a switch and needs exactly two states")
            else ->
                UiNode.AppList(
                    id = id,
                    states = states,
                    apps = apps(m["apps"]),
                    actions = actions(m["actions"]),
                    showsUninstalled = m["uninstalled"].asBoolOrNull() == true,
                    isClickable = m["clickable"].asBoolOrNull() == true,
                    enabled = m["enabled"].asBoolOrNull() ?: true,
                    loading = m["loading"].asBoolOrNull() == true,
                )
        }
    }

    private fun refused(reason: String) = UiNode.Note("app_list $reason", error = true)

    /** Null for a switch without two sides. */
    private fun states(m: Map<String, LuaValue>): AppListStates? {
        val all =
            m["states"]
                .asArrayOrNull()
                .orEmpty()
                .take(STATES_MAX)
                .mapNotNull { entry ->
                    val state = entry.asMapOrNull().orEmpty()
                    val id = state["id"].asStrOrNull() ?: return@mapNotNull null
                    AppListState(id, state["label"].asStrOrNull() ?: id)
                }
                .distinctBy { it.id }
        return when {
            m["switch"].asBoolOrNull() == true ->
                if (all.size == 2) AppListStates.Switched(off = all[0], on = all[1]) else null
            all.isEmpty() -> AppListStates.None
            else -> AppListStates.Shown(all.first(), all.drop(1))
        }
    }

    private fun apps(raw: LuaValue?): Map<AppListKey, AppListApp> =
        raw.asArrayOrNull()
            .orEmpty()
            .take(APPS_MAX)
            .mapNotNull { entry ->
                val app = entry.asMapOrNull().orEmpty()
                val packageName = app["package_name"].asStrOrNull() ?: return@mapNotNull null
                val userId = app["user_id"].asIntOrNull() ?: return@mapNotNull null
                val chips =
                    app["chips"].asArrayOrNull().orEmpty().take(CHIPS_MAX).mapNotNull { chip ->
                        chip.asStrOrNull()?.trim()?.take(CHIP_LENGTH_MAX)?.takeIf {
                            it.isNotEmpty()
                        }
                    }
                AppListKey(packageName, userId) to AppListApp(app["state"].asStrOrNull(), chips)
            }
            .toMap()

    private fun actions(raw: LuaValue?): List<AppListAction> =
        raw.asArrayOrNull()
            .orEmpty()
            .take(ACTIONS_MAX)
            .mapNotNull { entry ->
                val action = entry.asMapOrNull().orEmpty()
                val id = action["id"].asStrOrNull() ?: return@mapNotNull null
                AppListAction(
                    id = id,
                    label = action["label"].asStrOrNull() ?: id,
                    icon = action["icon"].asStrOrNull(),
                    applies =
                        if (action["uninstalled"].asBoolOrNull() == true)
                            AppListAction.Applies.UNINSTALLED
                        else AppListAction.Applies.INSTALLED,
                    isOnRow = action["on_row"].asBoolOrNull() == true,
                )
            }
            .distinctBy { it.id }
}

/**
 * The app list that the top bar works for: the body's, or that of the selected tab, by itself or in
 * a column.
 */
fun UiScreenNode.appListInFront(): UiNode.AppList? =
    if (tabs != null && tabs.items.isNotEmpty()) tabs.items[tabs.selectedIndex].content.appList()
    else body?.appList()

private fun UiNode.appList(): UiNode.AppList? =
    when (this) {
        is UiNode.AppList -> this
        is UiNode.Column -> children.firstNotNullOfOrNull { it.appList() }
        else -> null
    }
