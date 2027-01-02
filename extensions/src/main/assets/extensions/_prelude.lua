-- `kiri` is injected by the C sandbox before _prelude.lua runs and also declared in docs/lua-api/kiri.lua for extension type checking.
---@diagnostic disable: undefined-global, duplicate-set-field
---@diagnostic disable-next-line: undefined-field
local host_call = kiri._host_call

-- Work that is under way at once. More of it is a loop that starts tasks faster than they end.
local TASKS_MAX = 64
-- Built whole each time the screen is drawn, however few of them show. `ui.rows` has no such limit.
local CHILDREN_MAX = 256
local ROWS_FIRST = 60

local next_job_id = 0
local pending_jobs = {}
local tasks_live = 0
-- The newest task of each name of `kiri.latest`, and the names of the tasks that have one.
local newest = {}
local names = setmetatable({}, { __mode = "k" })
local cancelled_jobs = {}
-- Which rows of each `ui.rows` the screen last showed.
local windows = {}
local windows_drawn = {}
local current_state = nil
local current_ext = nil
local state_dirty = false

local function assert_string(label, value, level)
  if type(value) ~= "string" or value == "" then
    error(label .. " must be a non-empty string", level or 3)
  end
end

local function make_enum(name, values)
  assert_string("enum name", name, 3)
  if type(values) ~= "table" or #values == 0 then
    error("enum '" .. name .. "' requires a non-empty array of string values", 3)
  end
  local set = {}
  local members = {}
  for _, v in ipairs(values) do
    assert_string("enum '" .. name .. "' member", v, 3)
    if set[v] then error("enum '" .. name .. "' has duplicate member '" .. v .. "'", 3) end
    set[v] = true
    members[v] = v
  end
  local meta = { name = name, values = values, set = set }
  local proxy = {
    is = function(v)
      return type(v) == "string" and set[v] == true
    end,
    values = function()
      local copy = {}
      for i, v in ipairs(values) do
        copy[i] = v
      end
      return copy
    end,
  }
  return setmetatable(proxy, {
    __kiri_enum = meta,
    __index = function(_, key)
      local member = members[key]
      if member == nil then
        error("unknown member '" .. tostring(key) .. "' in enum '" .. name .. "'", 2)
      end
      return member
    end,
    __newindex = function()
      error("enum '" .. name .. "' is immutable", 2)
    end,
  })
end

local function enum_meta(enum_type)
  local mt = type(enum_type) == "table" and getmetatable(enum_type) or nil
  return mt and mt.__kiri_enum or nil
end

local function make_union(name, variants)
  assert_string("union name", name, 3)
  if type(variants) ~= "table" then
    error(
      "union '" .. name .. "' requires a table mapping variant names to required field arrays",
      3
    )
  end
  local variant_names = {}
  local specs = {}
  for vname, fields in pairs(variants) do
    assert_string("union '" .. name .. "' variant name", vname, 3)
    if type(fields) ~= "table" then
      error("union '" .. name .. "' variant '" .. vname .. "' must list required field names", 3)
    end
    specs[vname] = fields
    variant_names[#variant_names + 1] = vname
  end
  if #variant_names == 0 then
    error("union '" .. name .. "' must define at least one variant", 3)
  end
  table.sort(variant_names)
  local umeta = { name = name, variant_names = variant_names, specs = specs }
  local constructors = {
    is = function(v)
      local mt = type(v) == "table" and getmetatable(v) or nil
      return mt ~= nil and mt.__kiri_union == umeta
    end,
  }
  local instance_mt = {
    __kiri_union = umeta,
    __newindex = function()
      error("union instance of '" .. name .. "' is immutable", 2)
    end,
  }
  for _, vname in ipairs(variant_names) do
    local required = specs[vname]
    constructors[vname] = function(fields)
      if #required > 0 and type(fields) ~= "table" then
        error(
          "union '"
            .. name
            .. "."
            .. vname
            .. "' requires a table with fields: "
            .. table.concat(required, ", "),
          2
        )
      end
      local inst = { tag = vname }
      if type(fields) == "table" then
        for k, v in pairs(fields) do
          inst[k] = v
        end
      end
      for _, fname in ipairs(required) do
        if inst[fname] == nil then
          error(
            "union '" .. name .. "." .. vname .. "' is missing required field '" .. fname .. "'",
            2
          )
        end
      end
      return setmetatable(inst, instance_mt)
    end
  end
  return setmetatable(constructors, {
    __kiri_union = umeta,
    __index = function(_, key)
      error("unknown variant '" .. tostring(key) .. "' in union '" .. name .. "'", 2)
    end,
    __newindex = function()
      error("union '" .. name .. "' is immutable", 2)
    end,
  })
end

local function match_union(value, cases)
  local mt = type(value) == "table" and getmetatable(value) or nil
  local umeta = mt and mt.__kiri_union or nil
  if umeta == nil then error("kiri.match expects a kiri.union value", 2) end
  if type(cases) ~= "table" then error("kiri.match requires a table of case handlers", 2) end
  for _, vname in ipairs(umeta.variant_names) do
    if type(cases[vname]) ~= "function" then
      error(
        "non-exhaustive match on union '" .. umeta.name .. "': missing arm '" .. vname .. "'",
        2
      )
    end
  end
  for k in pairs(cases) do
    if umeta.specs[k] == nil then
      error("unknown match arm '" .. tostring(k) .. "' for union '" .. umeta.name .. "'", 2)
    end
  end
  return cases[value.tag](value)
end

local function match_enum(enum_type, value, cases)
  local emeta = enum_meta(enum_type)
  if emeta == nil then error("kiri.match_enum expects a kiri.enum type as first argument", 2) end
  if not emeta.set[value] then
    error("value '" .. tostring(value) .. "' is not a member of enum '" .. emeta.name .. "'", 2)
  end
  if type(cases) ~= "table" then error("kiri.match_enum requires a table of case handlers", 2) end
  for _, member in ipairs(emeta.values) do
    if type(cases[member]) ~= "function" then
      error(
        "non-exhaustive match on enum '" .. emeta.name .. "': missing arm '" .. member .. "'",
        2
      )
    end
  end
  for k in pairs(cases) do
    if not emeta.set[k] then
      error("unknown match arm '" .. tostring(k) .. "' for enum '" .. emeta.name .. "'", 2)
    end
  end
  return cases[value](value)
end

local function make_machine(spec)
  if type(spec) ~= "table" then error("kiri.machine requires a spec table", 2) end
  local states = spec.states
  local smt = type(states) == "table" and getmetatable(states) or nil
  local umeta = smt and smt.__kiri_union or nil
  if umeta == nil then error("kiri.machine.states must be a kiri.union", 2) end
  if type(spec.initial) ~= "function" then error("kiri.machine.initial must be a function", 2) end
  if type(spec.transition) ~= "function" then
    error("kiri.machine.transition must be a function", 2)
  end
  if type(spec.view) ~= "function" then error("kiri.machine.view must be a function", 2) end
  local function check_state(st, where)
    if not states.is(st) then
      error("kiri.machine " .. where .. " must return a member of union '" .. umeta.name .. "'", 3)
    end
    return st
  end
  local ext = {}
  for k, v in pairs(spec) do
    if k ~= "states" and k ~= "initial" and k ~= "transition" and k ~= "view" then ext[k] = v end
  end
  ext.init = function()
    return check_state(spec.initial(), "initial()")
  end
  ext.update = function(state, ev)
    check_state(state, "current state")
    local next_state = spec.transition(state, ev)
    if next_state == nil then return state end
    return check_state(next_state, "transition()")
  end
  ext.view = function(state)
    check_state(state, "view() state")
    return spec.view(state)
  end
  return ext
end

kiri.enum = make_enum
kiri.union = make_union
kiri.match = match_union
kiri.match_enum = match_enum
kiri.machine = make_machine

local ui_tone = make_enum("UiTone", { "primary", "tertiary", "error" })
local ui_card_tone = make_enum("CardTone", { "default", "high", "error" })
local ui_text_style = make_enum("UiTextStyle", {
  "display_small",
  "headline_medium",
  "title_medium",
  "title_small",
  "body_medium",
  "body_small",
  "label_medium",
  "label_small",
})
local ui_chip_emphasis =
  make_enum("ChipEmphasis", { "none", "soft", "warn", "system", "user", "hidden" })
local ui_log_tone =
  make_enum("LogLineTone", { "default", "primary", "tertiary", "error", "muted", "crash" })

local function require_id(kind, props)
  if type(props) ~= "table" or type(props.id) ~= "string" or props.id == "" then
    error("ui." .. kind .. " requires a non-empty string 'id'", 3)
  end
end

local function require_enum_opt(kind, field, enum_type, value)
  if value ~= nil and not enum_type.is(value) then
    local emeta = enum_meta(enum_type)
    error(
      "ui."
        .. kind
        .. "."
        .. field
        .. " must be a valid "
        .. emeta.name
        .. ", got '"
        .. tostring(value)
        .. "'",
      3
    )
  end
end

local function make_node(kind, props)
  local node = props or {}
  node.type = kind
  return node
end

local function make_container(kind, field, props)
  local children = props and props[field]
  if type(children) == "table" and #children > CHILDREN_MAX then
    error(
      "ui." .. kind .. " takes up to " .. CHILDREN_MAX .. " " .. field .. "; use ui.rows for more",
      3
    )
  end
  return make_node(kind, props)
end

local ui = {
  tone = ui_tone,
  card_tone = ui_card_tone,
  text_style = ui_text_style,
  chip_emphasis = ui_chip_emphasis,
  log_tone = ui_log_tone,
  screen = function(props)
    return make_node("screen", props)
  end,
  top_bar = function(props)
    return make_node("top_bar", props)
  end,
  selection_top_bar = function(props)
    return make_node("selection_top_bar", props)
  end,
  tabs = function(props)
    return make_node("tabs", props)
  end,
  list = function(props)
    return make_container("list", "items", props)
  end,
  -- What is in `head` and then as many rows as `count` says, of which only those near the screen are made.
  rows = function(props)
    require_id("rows", props)
    if math.type(props.count) ~= "integer" or props.count < 0 then
      error("ui.rows requires an integer 'count'", 2)
    end
    if type(props.row) ~= "function" then error("ui.rows requires a 'row' function", 2) end
    local head = props.head or {}
    if #head > CHILDREN_MAX then
      error("ui.rows takes up to " .. CHILDREN_MAX .. " parts in its head", 2)
    end
    local window = windows[props.id] or { offset = 0, limit = ROWS_FIRST }
    windows_drawn[props.id] = window
    local total = #head + props.count
    local first = math.min(window.offset, math.max(total - window.limit, 0))
    local items = {}
    for index = first + 1, math.min(first + window.limit, total) do
      items[#items + 1] = head[index] or props.row(index - #head)
    end
    return make_node("paged_list", {
      id = props.id,
      items = items,
      offset = first,
      total = total,
      spacing_dp = props.spacing_dp or 12,
    })
  end,
  paged_list = function(props)
    require_id("paged_list", props)
    if type(props.items) ~= "table" then error("ui.paged_list requires an 'items' table", 2) end
    if
      math.type(props.total) ~= "integer"
      or math.type(props.offset) ~= "integer"
      or props.offset < 0
    then
      error("ui.paged_list requires integer 'total' and 'offset'", 2)
    end
    if props.offset + #props.items > props.total then
      error("ui.paged_list has more rows than its 'total'", 2)
    end
    return make_node("paged_list", props)
  end,
  column = function(props)
    return make_container("column", "children", props)
  end,
  row = function(props)
    return make_container("row", "children", props)
  end,
  flow_row = function(props)
    return make_container("flow_row", "children", props)
  end,
  segmented_card = function(props)
    if type(props) == "table" then
      require_enum_opt("segmented_card", "tone", ui_card_tone, props.tone)
    end
    return make_node("segmented_card", props)
  end,
  segmented_column = function(props)
    return make_container("segmented_column", "items", props)
  end,
  list_item = function(props)
    return make_node("list_item", props)
  end,
  app_row = function(props)
    return make_node("app_row", props)
  end,
  app_list = function(props)
    require_id("app_list", props)
    local states = props.states or {}
    if props.switch and #states ~= 2 then
      error("ui.app_list with a 'switch' requires two 'states', off and on", 2)
    end
    local known = {}
    for _, state in ipairs(states) do
      if type(state.id) ~= "string" then error("ui.app_list has a state without an 'id'", 2) end
      known[state.id] = true
    end
    for _, app in ipairs(props.apps or {}) do
      if type(app.package_name) ~= "string" or math.type(app.user_id) ~= "integer" then
        error("ui.app_list has an app without 'package_name' and 'user_id'", 2)
      end
      if app.state ~= nil and not known[app.state] then
        error("ui.app_list has an app in an unknown state '" .. tostring(app.state) .. "'", 2)
      end
    end
    return make_node("app_list", props)
  end,
  section_header = function(props)
    return make_node("section_header", props)
  end,
  section_title = function(props)
    return make_node("section_title", props)
  end,
  note = function(props)
    return make_node("note", props)
  end,
  text = function(props)
    if type(props) == "table" then require_enum_opt("text", "style", ui_text_style, props.style) end
    return make_node("text", props)
  end,
  button = function(props)
    require_id("button", props)
    return make_node("button", props)
  end,
  icon_action = function(props)
    require_id("icon_action", props)
    return make_node("icon_action", props)
  end,
  switch = function(props)
    require_id("switch", props)
    return make_node("switch", props)
  end,
  choice_row = function(props)
    require_id("choice_row", props)
    return make_node("choice_row", props)
  end,
  segmented_choice = function(props)
    require_id("segmented_choice", props)
    if type(props.options) ~= "table" then
      error("ui.segmented_choice requires an 'options' table", 2)
    end
    return make_node("segmented_choice", props)
  end,
  dropdown = function(props)
    require_id("dropdown", props)
    if type(props.options) ~= "table" then error("ui.dropdown requires an 'options' table", 2) end
    return make_node("dropdown", props)
  end,
  filter_chip = function(props)
    require_id("filter_chip", props)
    return make_node("filter_chip", props)
  end,
  assist_chip = function(props)
    require_id("assist_chip", props)
    return make_node("assist_chip", props)
  end,
  text_field = function(props)
    require_id("text_field", props)
    return make_node("text_field", props)
  end,
  search_field = function(props)
    require_id("search_field", props)
    return make_node("search_field", props)
  end,
  slider = function(props)
    require_id("slider", props)
    return make_node("slider", props)
  end,
  progress = function(props)
    if type(props) == "table" then require_enum_opt("progress", "tone", ui_tone, props.tone) end
    return make_node("progress", props)
  end,
  sparkline = function(props)
    if type(props) == "table" then require_enum_opt("sparkline", "tone", ui_tone, props.tone) end
    return make_node("sparkline", props)
  end,
  grid = function(props)
    return make_container("grid", "children", props)
  end,
  surface = function(props)
    if type(props) == "table" then
      local has_id = type(props.id) == "string" and props.id ~= ""
      if props.value ~= nil and not has_id then
        error("ui.surface.value requires a non-empty string 'id'", 2)
      end
      if props.selected == true and (not has_id or props.value == nil) then
        error("ui.surface.selected requires both 'id' and 'value'", 2)
      end
    end
    return make_node("surface", props)
  end,
  swatch_strip = function(props)
    return make_node("swatch_strip", props)
  end,
  badge = function(props)
    return make_node("badge", props)
  end,
  code_log = function(props)
    return make_node("code_log", props)
  end,
  live_log = function(props)
    return make_node("live_log", props)
  end,
  empty = function(props)
    return make_node("empty", props)
  end,
  loading = function(props)
    return make_node("loading", props)
  end,
  error_card = function(props)
    return make_node("error_card", props)
  end,
  display_menu = function(props)
    return make_node("display_menu", props)
  end,
  confirm_dialog = function(props)
    return make_node("confirm_dialog", props)
  end,
  alert_dialog = function(props)
    return make_node("alert_dialog", props)
  end,
  name_dialog = function(props)
    return make_node("name_dialog", props)
  end,
  progress_dialog = function(props)
    return make_node("progress_dialog", props)
  end,
  done_dialog = function(props)
    return make_node("done_dialog", props)
  end,
  cancel_dialog = function(props)
    return make_node("cancel_dialog", props)
  end,
  bottom_sheet = function(props)
    return make_node("bottom_sheet", props)
  end,
  bottom_bar = function(props)
    if type(props) ~= "table" or type(props.buttons) ~= "table" or #props.buttons == 0 then
      error("ui.bottom_bar requires a 'buttons' table", 2)
    end
    return make_node("bottom_bar", props)
  end,
  image_viewer = function(props)
    require_id("image_viewer", props)
    if type(props.pictures) ~= "table" or #props.pictures == 0 then
      error("ui.image_viewer requires a 'pictures' table", 2)
    end
    return make_node("image_viewer", props)
  end,
  breadcrumbs = function(props)
    if type(props) ~= "table" or type(props.items) ~= "table" then
      error("ui.breadcrumbs requires an 'items' table", 2)
    end
    return make_node("breadcrumbs", props)
  end,
  fab_menu = function(props)
    require_id("fab_menu", props)
    return make_node("fab_menu", props)
  end,
  drawer = function(props)
    require_id("drawer", props)
    if type(props.sections) ~= "table" then error("ui.drawer requires a 'sections' table", 2) end
    return make_node("drawer", props)
  end,
}

kiri.ui = ui

local function finish(co)
  tasks_live = tasks_live - 1
  local name = names[co]
  if name ~= nil and newest[name] == co then newest[name] = nil end
end

local function pump(co, ...)
  local ok, yielded = coroutine.resume(co, ...)
  if not ok then
    finish(co)
    error(yielded, 0)
  end
  if coroutine.status(co) == "dead" then
    finish(co)
    return nil
  end
  -- One that started its own successor ends where it next waits.
  if names[co] ~= nil and newest[names[co]] ~= co then
    coroutine.close(co)
    finish(co)
    return nil
  end
  if type(yielded) == "table" and yielded.__kiri_await then
    next_job_id = next_job_id + 1
    local job_id = next_job_id
    pending_jobs[job_id] = co
    return {
      id = job_id,
      slice = yielded.slice,
      method = yielded.method,
      args = yielded.args,
      follow = yielded.follow,
    }
  end
  coroutine.close(co)
  finish(co)
  error("a task can only wait with the functions of kiri", 0)
end

-- Lua 5.4 names the main coroutine too, and only a spawned one can wait.
local function in_spawned()
  local _, is_main = coroutine.running()
  return not is_main
end

local queued_jobs = {}

local function enqueue_job(job)
  if job ~= nil then queued_jobs[#queued_jobs + 1] = job end
end

local function drain_jobs()
  local jobs = queued_jobs
  queued_jobs = {}
  return jobs
end

-- Set while `init` runs: its work starts once there is a state for it to read.
local spawned_by_init = nil

local function cancel(co)
  for id, waiting in pairs(pending_jobs) do
    if waiting == co then
      pending_jobs[id] = nil
      cancelled_jobs[#cancelled_jobs + 1] = id
      coroutine.close(co)
      tasks_live = tasks_live - 1
      return
    end
  end
end

local function start(fn, name)
  if spawned_by_init ~= nil then
    spawned_by_init[#spawned_by_init + 1] = { fn = fn, name = name }
    return
  end
  if name ~= nil and newest[name] ~= nil then cancel(newest[name]) end
  if tasks_live >= TASKS_MAX then
    error("kiri.spawn: " .. TASKS_MAX .. " tasks are under way already", 3)
  end
  local co = coroutine.create(fn)
  if name ~= nil then
    names[co] = name
    newest[name] = co
  end
  tasks_live = tasks_live + 1
  enqueue_job(pump(co))
end

function kiri.spawn(fn)
  start(fn, nil)
end

-- As `kiri.spawn`, but ends the task that was started before under the same name, wherever it waits.
function kiri.latest(name, fn)
  assert_string("kiri.latest: the name", name)
  start(fn, name)
end

-- A view looks up dozens of texts, so the languages are asked of the host once each time it calls in.
local languages_known = nil

-- `kiri._core` and `kiri._core_await` carry the functions directly on `kiri`; the test library puts its own in their place.
function kiri._core(method, args)
  if method ~= "languages" then return host_call("core", method, args) end
  languages_known = languages_known or host_call("core", method, args)
  return languages_known
end

function kiri._core_await(method, args)
  if not in_spawned() then return host_call("core", method, args) end
  local ok, value =
    coroutine.yield { __kiri_await = true, slice = "core", method = method, args = args }
  if not ok then error(value, 2) end
  return value
end

-- `kiri._ask` carries every call of the public API; the test library puts its own in its place. `follow` is false for the first call of one that follows, then the number of the last change it knows.
function kiri._ask(path, args, follow)
  if not in_spawned() then return host_call("api", path, args) end
  local ok, value = coroutine.yield {
    __kiri_await = true,
    slice = "api",
    method = path,
    args = args,
    follow = follow,
  }
  if not ok then error(value, 0) end
  return value
end

local API_ENUMS = {
  activities = {
    extra_type = { "string", "int", "long", "float", "double", "boolean" },
    target_kind = { "activity", "broadcast" },
  },
  appops = { mode = { "default", "allow", "ignore", "deny" } },
  apps = {
    background_limit = { "active", "working_set", "frequent", "rare", "restricted", "never" },
    freeze_how = { "suspend", "disable" },
  },
  display = { override = { "size", "density", "min_refresh", "max_refresh" } },
  files = {
    archive_format = { "zip", "tar", "tar_gz" },
    conflict_action = { "skip", "replace", "keep_both", "merge" },
    conflict_scope = { "this_item", "apply_all" },
    operation = { "copy", "move", "delete", "archive", "extract", "save" },
    order = { "ascending", "descending" },
    sort = { "name", "modified", "size", "extension" },
  },
  installer = { location = { "auto", "internal", "shared" } },
  monet = {
    style = {
      "TONAL_SPOT",
      "VIBRANT",
      "EXPRESSIVE",
      "SPRITZ",
      "RAINBOW",
      "FRUIT_SALAD",
      "CONTENT",
      "MONOCHROMATIC",
      "FIDELITY",
    },
  },
  power = { reboot_mode = { "normal", "recovery", "bootloader", "soft" } },
  foreground = {
    event = { "changed", "grace_ended", "grace_skipped" },
  },
  shortcuts = {
    event = { "power", "volume_up", "volume_down", "power_volume_down", "volume_up_down" },
  },
  rotation = { mode = { "off", "auto", "portrait", "landscape" } },
  thermal = { mode = { "saver", "balanced", "performance", "fixed" } },
  wifi = { security = { "open", "owe", "wep", "wpa2", "wpa3" } },
}

local SERVER_EVENTS = { "starting", "started", "start_failed", "stopping", "stopped", "crashed" }

-- Which arguments of a function are members, or lists of members, of an enum of its namespace.
local API_ENUM_ARGS = {
  ["activities.targets"] = { kind = "target_kind" },
  ["appops.set_mode"] = { mode = "mode" },
  ["apps.set_background_limit"] = { limit = "background_limit" },
  ["apps.set_frozen"] = { how = "freeze_how" },
  ["display.reset"] = { override = "override" },
  ["files.list"] = { sort = "sort", order = "order" },
  ["files.names"] = { sort = "sort", order = "order" },
  ["files.resolve"] = { action = "conflict_action", scope = "conflict_scope" },
  ["files.start"] = { op = "operation", format = "archive_format" },
  ["monet.apply_preset"] = { style = "style" },
  ["power.reboot"] = { mode = "reboot_mode" },
  ["rotation.set_mode"] = { mode = "mode" },
  ["shortcuts.set"] = { events = "event" },
  ["thermal.set_mode"] = { mode = "mode" },
  ["wifi.connect"] = { security = "security" },
}

local followed_paths = setmetatable({}, { __mode = "k" })

local function api_function(path, enums, enum_args)
  return function(args)
    if args ~= nil and type(args) ~= "table" then
      error("kiri." .. path .. " takes one table of arguments", 2)
    end
    for field, enum_name in pairs(enum_args) do
      local given = args and args[field]
      for _, value in ipairs(type(given) == "table" and given or { given }) do
        if not enums[enum_name].is(value) then
          local allowed = table.concat(enums[enum_name].values(), ", ")
          error(
            "kiri."
              .. path
              .. ": '"
              .. field
              .. "' must be one of "
              .. allowed
              .. ", got '"
              .. tostring(value)
              .. "'",
            2
          )
        end
      end
    end
    return kiri._ask(path, args or {})
  end
end

local PAGES_MAX = 256

local function check_result(where, result)
  if type(result) ~= "table" or type(result.ok) ~= "boolean" then
    error(where .. " expects the result of a kiri.<namespace> function", 3)
  end
end

-- Called by the host for a manifest whose `api` has the public functions named in `paths`.
function kiri._install_api(paths, followed)
  for _, path in ipairs(paths) do
    local namespace, name = string.match(path, "^([%w_]+)%.([%w_]+)$")
    if kiri[namespace] == nil then
      kiri[namespace] = {}
      for enum_name, values in pairs(API_ENUMS[namespace] or {}) do
        kiri[namespace][enum_name] = make_enum(namespace .. "." .. enum_name, values)
      end
    end
    local call = api_function(path, kiri[namespace], API_ENUM_ARGS[path] or {})
    kiri[namespace][name] = call
    if followed[path] then followed_paths[call] = path end
  end

  kiri.server = { event = make_enum("server.event", SERVER_EVENTS) }

  function kiri.value(result, fallback)
    check_result("kiri.value", result)
    if result.ok then return result.value end
    return fallback
  end

  function kiri.follow(call, args)
    local path = followed_paths[call]
    if path == nil then error("kiri.follow takes a function that can be followed", 2) end
    if not in_spawned() then error("kiri.follow waits, so call it inside kiri.spawn", 2) end
    local seen = false
    return function()
      if seen == nil then return nil end
      local result = kiri._ask(path, type(args) == "function" and args() or args or {}, seen)
      seen = result.seen
      return result
    end
  end

  function kiri.collect(list, args)
    local wanted = {}
    for key, value in pairs(args or {}) do
      wanted[key] = value
    end
    local items = {}
    for _ = 1, PAGES_MAX do
      wanted.offset = #items
      local result = list(wanted)
      check_result("kiri.collect", result)
      if not result.ok then return result end
      local page = result.value
      for _, item in ipairs(page.items) do
        items[#items + 1] = item
      end
      if #page.items == 0 or #items >= page.total then break end
    end
    return { ok = true, value = items }
  end
end

function kiri.commit(next_state)
  current_state = next_state
  state_dirty = true
end

function kiri.state()
  return current_state or {}
end

function kiri.toast(message)
  kiri._core("toast", { message = message })
end

-- The first of the user's languages that has the text wins, and `fallback` when none does.
function kiri.strings(fallback, languages)
  if type(languages) ~= "table" or type(languages[fallback]) ~= "table" then
    error("kiri.strings needs a table for its fallback language, '" .. tostring(fallback) .. "'", 2)
  end
  local function find(key)
    for _, language in ipairs(kiri._core("languages")) do
      local text = languages[language] and languages[language][key]
      if text ~= nil then return text, language end
    end
    return languages[fallback][key], fallback
  end
  return function(key, ...)
    local args = { ... }
    local text, language = find(key)
    if type(text) == "table" then
      if math.type(args[1]) ~= "integer" then
        error("the text '" .. key .. "' has plural forms, so it takes a count first", 2)
      end
      text = text[kiri._core("plural_form", { language = language, count = args[1] })] or text.other
    end
    if type(text) ~= "string" then error("there is no text '" .. tostring(key) .. "'", 2) end
    return (
      string.gsub(text, "{(%d+)}", function(index)
        local arg = args[tonumber(index)]
        return arg ~= nil and tostring(arg) or nil
      end)
    )
  end
end

-- Only the session can navigate, so a call from `update` gets a coroutine of its own.
local function navigate(method, args)
  if in_spawned() then return kiri._core_await(method, args) end
  kiri.spawn(function()
    kiri._core_await(method, args)
  end)
  return true
end

function kiri.open_app_detail(package_name, user_id)
  return navigate("open_app_detail", { package_name = package_name, user_id = user_id or 0 })
end

function kiri.open_extension(id)
  return navigate("open_extension", { id = id })
end

function kiri.shizuku_status()
  return kiri._core("shizuku_status", nil)
end

function kiri.time_text(at)
  return kiri._core("time_text", { at = at })
end

function kiri.clipboard_copy(text, sensitive)
  return kiri._core("clipboard_copy", { text = text, sensitive = sensitive == true })
end

function kiri.read_uri(uri)
  return kiri._core_await("read_uri", { uri = uri })
end

function kiri.write_uri(uri, text)
  return kiri._core_await("write_uri", { uri = uri, text = text })
end

function kiri.open_uri(uri)
  return kiri._core_await("open_uri", { uri = uri })
end

function kiri.read_stream(stream, bytes_max)
  return kiri._core_await("read_stream", { stream = stream, bytes_max = bytes_max })
end

function kiri.close_stream(stream)
  kiri._core("close_stream", { stream = stream })
end

function kiri.json_encode(value)
  return kiri._core("json_encode", { value = value })
end

function kiri.json_decode(text)
  return kiri._core("json_decode", { text = text })
end

function kiri.pick_open_document(mime_types)
  return kiri._core_await("pick_open_document", { mime_types = mime_types or { "*/*" } })
end

function kiri.pick_open_multiple(mime_types)
  return kiri._core_await("pick_open_multiple", { mime_types = mime_types or { "*/*" } })
end

function kiri.pick_create_document(mime_type, suggested_name)
  return kiri._core_await("pick_create_document", {
    mime_type = mime_type or "application/octet-stream",
    suggested_name = suggested_name or "",
  })
end

function kiri._register(ext)
  current_ext = ext
end

local function draw()
  state_dirty = false
  windows_drawn = {}
  local view = current_ext.view and current_ext.view(current_state) or ui.screen {}
  windows = windows_drawn
  return view
end

local function step(view)
  local cancelled = cancelled_jobs
  cancelled_jobs = {}
  return { view = view, jobs = drain_jobs(), cancelled = cancelled, dirty = state_dirty }
end

function kiri._mount()
  if current_ext == nil then
    return { view = ui.error_card { message = "extension did not return a table" }, jobs = {} }
  end
  languages_known = nil
  spawned_by_init = {}
  current_state = current_ext.init and current_ext.init() or {}
  local starting = spawned_by_init
  spawned_by_init = nil
  for _, task in ipairs(starting) do
    start(task.fn, task.name)
  end
  return step(draw())
end

local function take_in(event)
  if event.type == "window" and windows[event.id] ~= nil then
    windows[event.id] = { offset = event.offset, limit = event.limit }
  elseif current_ext.update then
    local next_state = current_ext.update(current_state, event)
    if next_state ~= nil then current_state = next_state end
  end
end

-- What the user did since the last call, which the screen is drawn after once.
function kiri._dispatch(events)
  if current_ext == nil then
    return { view = ui.error_card { message = "extension not mounted" }, jobs = {} }
  end
  languages_known = nil
  for _, event in ipairs(events) do
    take_in(event)
  end
  return step(draw())
end

-- What tasks committed since the screen was last drawn; the session decides when.
function kiri._draw()
  languages_known = nil
  return step(state_dirty and current_ext ~= nil and draw() or nil)
end

function kiri._resume(payload)
  languages_known = nil
  local job_id = payload.id
  local co = pending_jobs[job_id]
  pending_jobs[job_id] = nil
  if co ~= nil then
    local pumped, job = pcall(pump, co, payload.ok == true, payload.value)
    if pumped then
      enqueue_job(job)
    elseif payload.ok == true then
      error(job, 0)
    else
      -- A refused host call that nobody caught ends its own coroutine, not the extension.
      pcall(kiri.toast, tostring(payload.value))
    end
  end
  return step(nil)
end

function kiri._hook(payload)
  if current_ext == nil then return nil end
  languages_known = nil
  local hook = current_ext[payload.name]
  if type(hook) ~= "function" then return nil end
  return hook(payload.arg)
end
