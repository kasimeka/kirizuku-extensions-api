# `:extensions` — Sandboxed Lua 5.4.9 Extension Runtime

Standalone Android library module with **zero dependency on `:manager`**, Compose, or Material. Any Shizuku manager implementation can embed it to load, sandbox, permission-gate, and execute Lua extensions.

## Embedding in a Host App

1. Add `implementation project(":extensions")` (and ship `libkirilua.so` from the shared Rust workspace, or override its path for host JVM unit tests with `-Pkirilua.rustDir=/path/to/rust`).
2. Implement `CapabilityProvider` for each privileged slice you expose and register them in a `CapabilityRegistry`. Custom capabilities beyond the pre-registered built-ins can be added with `Capability.register(...)`.
3. Create an `ExtensionStore(context, logger)` to discover built-in (`assets/extensions/<id>/`) and user-installed (`<filesDir>/extensions/<id>/`) extensions. Disabled modules serve metadata from cache without loading Lua or creating a VM.
4. Create an `ExtensionPermissions(context)` instance to persist per-module grants (`Permanent`, `Timed`, `Once`, `Denied`). Sensitive capabilities (`RiskLevel.ELEVATED` / `RiskLevel.HIGH`) are gated by `CapabilityProvider.requiresRuntimeGrant(method)`.
5. Run interactive extensions with `ExtensionSession(...)` and collect `StateFlow<UiScreenState>` (render `UiScreenNode` with your own UI layer), `pickerRequest`, `permissionRequest`, and `navRequest`.
6. Run headless hooks (`is_supported`, `is_active`, `switch_is_on`, `switch_apply`, `on_server_start`) with `ExtensionHeadlessRunner`.
7. Optionally inject an `ExtensionLogger` callback to forward `INSTALLED`, `REMOVED`, `LOAD_FAILED`, `RUNTIME_ERROR`, and `BUDGET_EXCEEDED` events into your app's telemetry.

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
  api = 1,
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

Extensions can be unit- and lifecycle-tested directly inside the real `LuaVm` and `_prelude.lua` (without an Android device) by adding a `test.lua` file next to `init.lua`. `test.lua` returns a table of named test functions receiving the `kiri_test` assertion helper (`eq`, `ne`, `deep_eq`, `truthy`, `falsy`, `throws`, `has_tag`, `spy`, and `with_host`):

```lua
local ext = require("init")

return {
  ["mounts and renders a screen"] = function(t)
    t.with_host(function(slice, method, args)
      if slice == "prefs" and method == "get_str" then
        return "value"
      end
      return nil
    end, function(host)
      host.mount(ext)
      t.eq(host.view(ext).type, "screen")
    end)
  end,
}
```

Currently the runner (`LuaExtensionTestRunner` / `AllExtensionsLuaTest`) lives in the `kirizuku` manager test suite alongside `test/kiri_test.lua` in `kirizuku-extensions`, and validates every `kiri.await(slice, method)` call against the real capability contracts (and excludes `test.lua` / `*_test.lua` from shipped `.zip` bundles):

```sh
sh gradlew :manager:testDebugUnitTest --tests "moe.shizuku.manager.ext.extensions.AllExtensionsLuaTest"
```

> Note: A standalone `kiri-test` CLI inside this repo is not yet packaged; external hosts can embed `LuaVm(VmLimits)` and `_prelude.lua` directly to run `test.lua` suites in their own JVM test harness.
