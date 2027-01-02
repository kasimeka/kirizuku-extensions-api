# `:extensions` — Sandboxed Lua 5.4.9 Extension Runtime

Standalone Android library module with **zero dependency on `:manager`**, Compose, or Material. Any Shizuku manager implementation can embed it to load, sandbox, permission-gate, and execute Lua extensions.

## Embedding in a Host App

1. Add `implementation project(":extensions")` (and ship `libkirilua.so` from the shared Rust workspace, or override its path for host JVM unit tests with `-Pkirilua.rustDir=/path/to/rust`).
2. Answer the public API (`kiri.<namespace>.<name>` in Lua): build an `ApiNamespace` with `apiNamespace("files") { on("mkdir") { ... } }` for each namespace you support and pass them to `CapabilityRegistry(core, namespaces)`. A handler reads its checked arguments from `args`, returns its value, and fails with `refuse(ApiErrorCode.NOT_FOUND, "...")`. `ApiContract` lists every function with its capability and whether it asks the user; the registry enforces both, and answers `unsupported` for what you leave out.
3. Implement `CoreFunctions` for the functions directly on `kiri` that only the app can do: `toast`, `clipboard_copy`, `shizuku_status`, `languages` (the user's language tags) and `plural_form` (the plural form of a count in a language), among others.
4. Create an `ExtensionStore(context, logger, languages)` to discover built-in (`assets/extensions/<id>/`) and user-installed (`<filesDir>/extensions/<id>/`) extensions. Disabled modules serve metadata from cache without loading Lua or creating a VM. `languages` answers the user's language tags, the closest first, and the store names every extension in them.
5. Create an `ExtensionPermissions(context)` instance to persist per-module grants (`Permanent`, `Timed`, `Once`, `Denied`). Functions marked `PROMPTED` in `ApiContract` ask for one.
6. Run interactive extensions with `ExtensionSession(...)` and collect `StateFlow<UiScreenState>` (render `UiScreenNode` with your own UI layer; a `UiNode.AppList` is yours to load, filter and draw, and answers with `dispatchAppList`), `pickerRequest`, `permissionRequest`, and `navRequest`.
7. Run headless hooks (`is_supported`, `is_active`, `switch_is_on`, `switch_apply`, `on_server_changed`, `on_shortcut`, `on_app_changed`, `on_setting_changed`, `on_first_access`, `on_notification_action`) with `ExtensionHeadlessRunner`.
8. Optionally inject an `ExtensionLogger` callback to forward `INSTALLED`, `REMOVED`, `LOAD_FAILED`, `RUNTIME_ERROR`, and `BUDGET_EXCEEDED` events into your app's telemetry.

## Writing an Extension

Each extension lives in a directory containing `manifest.lua` and `init.lua`:

```lua
---@type KiriManifest
return {
  id = "hello",
  name = "Hello",
  version = "1.0.0",
  description = "Example extension",
  icon = "outlined.widgets",
  api = 6,
  min_sdk = 24,
  entry = "init.lua",
  has_ui = true,
  capabilities = { "prefs", "server.events" },
  hooks = {
    on_server_changed = { "started" },
  },
}
```

`api` is the extension API the extension is written for; this library runs `3` and refuses any other. [`samples/folder_notes`](samples/folder_notes) is a whole extension with tests, and [the guide](https://github.com/kasimeka/kirizuku/blob/main/docs/lua-extensions.md) has an example of each namespace, and how to translate the texts with `kiri.strings`.

Set `has_ui = false` with `hooks.on_server_changed = { "started" }` for headless server-start modules (replacing ADB module boot scripts).

Typecheck and lint against `types/kiri.lua`:

```sh
stylua --check .
selene .
lua-language-server --check . --checklevel=Warning
```

## Testing

### Runtime & Boundary Tests (This Repo)

```sh
sh gradlew :extensions:testDebugUnitTest :extensions:lintDebug
```

### Testing Lua Extensions

`:extensions` ships a public `LuaTestRunner` (`moe.shizuku.manager.ext.test.LuaTestRunner`) and bundled `_test.lua` helper library (`kiri_test`) that execute any extension's `test.lua` inside the real `LuaVm` and `_prelude.lua` (without an Android device). It supports:

- Assertions: `eq`, `ne`, `deep_eq` (with key-path mismatch diffs), `truthy`, `falsy`, `throws`, `has_tag`, `spy`
- Host answers: `t.page(items)` for a list, `t.fail(code, message)` for a refusal; a call without its capability in `manifest.lua` fails the test
- Lifecycle harness: `t.with_host(handler, fn)` answering `kiri.<namespace>` with `handler(namespace, name, args)`, and wrapping `kiri.spawn` and `kiri.latest` (queued + flushed after `init`/`update`), `kiri.commit`, `kiri.state`, `kiri.toast`, `kiri.open_extension`, and `kiri.pick_*_document`
- `LuaTestRunner.validateScreen(luaValue)` to validate UI output via the real `UiNodeParser.parseScreen`

```lua
local ext = require("init")

return {
  ["mounts and renders a screen"] = function(t)
    t.with_host(function(namespace, name, args)
      if namespace == "files" and name == "list" then
        return t.page({ { name = "a.txt", directory = false } })
      elseif namespace == "files" and name == "mkdir" then
        return t.fail("exists", "Old already exists")
      end
      return nil
    end, function(host)
      host.mount(ext)
      t.eq(host.view(ext).type, "screen")
    end)
  end,
}
```

Invoke it from any JVM test suite:

```kotlin
val result = LuaTestRunner.runDirectory(
    extensionDir = File("extensions/my_ext"),
    libDir = File("lib"),
)
assertTrue(result.formatFailureSummary(), result.allPassed)
```
