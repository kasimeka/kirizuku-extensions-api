# `:extensions` — Sandboxed Lua 5.4.9 Extension Runtime

Standalone Android library module with **zero dependency on `:manager`**, Compose, or Material. Any Shizuku manager implementation can embed it to load, sandbox, permission-gate, and execute Lua extensions.

## Embedding in a Host App

1. Add `implementation project(":extensions")` (and ship `libkirilua.so` from the shared Rust workspace, or override its path for host JVM unit tests with `-Pkirilua.rustDir=/path/to/rust`).
2. Answer the public API (`kiri.<namespace>.<name>` in Lua): build an `ApiNamespace` with `apiNamespace("files") { on("mkdir") { ... } }` for each namespace you support and pass them to `CapabilityRegistry(providers, namespaces)`. A handler reads its checked arguments from `args`, returns its value, and fails with `refuse(ApiErrorCode.NOT_FOUND, "...")`. `ApiContract` lists every function with its capability and whether it asks the user; the registry enforces both, and answers `unsupported` for what you leave out.
3. Implement `CapabilityProvider` for the always-available `core` slice, and for the slices that extensions of `api = 1` and `2` call if you want to run those. Slices are closed from `api = 3` on.
4. Create an `ExtensionStore(context, logger)` to discover built-in (`assets/extensions/<id>/`) and user-installed (`<filesDir>/extensions/<id>/`) extensions. Disabled modules serve metadata from cache without loading Lua or creating a VM.
5. Create an `ExtensionPermissions(context)` instance to persist per-module grants (`Permanent`, `Timed`, `Once`, `Denied`). Public functions marked `PROMPTED` in `ApiContract` ask for one; for older slices `CapabilityProvider.requiresRuntimeGrant(method)` decides.
6. Run interactive extensions with `ExtensionSession(...)` and collect `StateFlow<UiScreenState>` (render `UiScreenNode` with your own UI layer), `pickerRequest`, `permissionRequest`, and `navRequest`.
7. Run headless hooks (`is_supported`, `is_active`, `switch_is_on`, `switch_apply`, `on_server_start`) with `ExtensionHeadlessRunner`.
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
  api = 3,
  min_sdk = 24,
  entry = "init.lua",
  has_ui = true,
  capabilities = { "prefs" },
  hooks = {
    on_server_start = true,
  },
}
```

Set `has_ui = false` with `hooks.on_server_start = true` for headless server-start modules (replacing ADB module boot scripts).

Typecheck and lint against `docs/lua-api/kiri.lua`:

```sh
stylua --check .
selene .
lua-language-server --check . --checklevel=Warning
```
