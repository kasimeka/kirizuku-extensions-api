-- `kiri` is injected by the C sandbox before _prelude.lua runs and also declared in docs/lua-api/kiri.lua for extension type checking.
---@diagnostic disable: undefined-global, duplicate-set-field
---@diagnostic disable-next-line: undefined-field
local host_call = kiri._host_call

local next_job_id = 0
local pending_jobs = {}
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
    if set[v] then
      error("enum '" .. name .. "' has duplicate member '" .. v .. "'", 3)
    end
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
    error("union '" .. name .. "' requires a table mapping variant names to required field arrays", 3)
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
        error("union '" .. name .. "." .. vname .. "' requires a table with fields: " .. table.concat(required, ", "), 2)
      end
      local inst = { tag = vname }
      if type(fields) == "table" then
        for k, v in pairs(fields) do
          inst[k] = v
        end
      end
      for _, fname in ipairs(required) do
        if inst[fname] == nil then
          error("union '" .. name .. "." .. vname .. "' is missing required field '" .. fname .. "'", 2)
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
  if umeta == nil then
    error("kiri.match expects a kiri.union value", 2)
  end
  if type(cases) ~= "table" then
    error("kiri.match requires a table of case handlers", 2)
  end
  for _, vname in ipairs(umeta.variant_names) do
    if type(cases[vname]) ~= "function" then
      error("non-exhaustive match on union '" .. umeta.name .. "': missing arm '" .. vname .. "'", 2)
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
  if emeta == nil then
    error("kiri.match_enum expects a kiri.enum type as first argument", 2)
  end
  if not emeta.set[value] then
    error("value '" .. tostring(value) .. "' is not a member of enum '" .. emeta.name .. "'", 2)
  end
  if type(cases) ~= "table" then
    error("kiri.match_enum requires a table of case handlers", 2)
  end
  for _, member in ipairs(emeta.values) do
    if type(cases[member]) ~= "function" then
      error("non-exhaustive match on enum '" .. emeta.name .. "': missing arm '" .. member .. "'", 2)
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
  if type(spec) ~= "table" then
    error("kiri.machine requires a spec table", 2)
  end
  local states = spec.states
  local smt = type(states) == "table" and getmetatable(states) or nil
  local umeta = smt and smt.__kiri_union or nil
  if umeta == nil then
    error("kiri.machine.states must be a kiri.union", 2)
  end
  if type(spec.initial) ~= "function" then
    error("kiri.machine.initial must be a function", 2)
  end
  if type(spec.transition) ~= "function" then
    error("kiri.machine.transition must be a function", 2)
  end
  if type(spec.view) ~= "function" then
    error("kiri.machine.view must be a function", 2)
  end
  local function check_state(st, where)
    if not states.is(st) then
      error("kiri.machine " .. where .. " must return a member of union '" .. umeta.name .. "'", 3)
    end
    return st
  end
  local ext = {}
  for k, v in pairs(spec) do
    if k ~= "states" and k ~= "initial" and k ~= "transition" and k ~= "view" then
      ext[k] = v
    end
  end
  ext.init = function()
    return check_state(spec.initial(), "initial()")
  end
  ext.update = function(state, ev)
    check_state(state, "current state")
    local next_state = spec.transition(state, ev)
    if next_state == nil then
      return state
    end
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
local ui_chip_emphasis = make_enum("ChipEmphasis", { "none", "soft", "warn", "system", "user", "hidden" })
local ui_log_tone = make_enum("LogLineTone", { "default", "primary", "tertiary", "error", "muted", "crash" })

local function require_id(kind, props)
  if type(props) ~= "table" or type(props.id) ~= "string" or props.id == "" then
    error("ui." .. kind .. " requires a non-empty string 'id'", 3)
  end
end

local function require_enum_opt(kind, field, enum_type, value)
  if value ~= nil and not enum_type.is(value) then
    local emeta = enum_meta(enum_type)
    error("ui." .. kind .. "." .. field .. " must be a valid " .. emeta.name .. ", got '" .. tostring(value) .. "'", 3)
  end
end

local function make_node(kind, props)
  local node = props or {}
  node.type = kind
  return node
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
    return make_node("list", props)
  end,
  paged_list = function(props)
    require_id("paged_list", props)
    if type(props.items) ~= "table" then
      error("ui.paged_list requires an 'items' table", 2)
    end
    if math.type(props.total) ~= "integer" or math.type(props.offset) ~= "integer" or props.offset < 0 then
      error("ui.paged_list requires integer 'total' and 'offset'", 2)
    end
    if props.offset + #props.items > props.total then
      error("ui.paged_list has more rows than its 'total'", 2)
    end
    return make_node("paged_list", props)
  end,
  column = function(props)
    return make_node("column", props)
  end,
  row = function(props)
    return make_node("row", props)
  end,
  flow_row = function(props)
    return make_node("flow_row", props)
  end,
  segmented_card = function(props)
    if type(props) == "table" then
      require_enum_opt("segmented_card", "tone", ui_card_tone, props.tone)
    end
    return make_node("segmented_card", props)
  end,
  segmented_column = function(props)
    return make_node("segmented_column", props)
  end,
  list_item = function(props)
    return make_node("list_item", props)
  end,
  app_row = function(props)
    return make_node("app_row", props)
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
    if type(props) == "table" then
      require_enum_opt("text", "style", ui_text_style, props.style)
    end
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
    if type(props.options) ~= "table" then
      error("ui.dropdown requires an 'options' table", 2)
    end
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
    if type(props) == "table" then
      require_enum_opt("progress", "tone", ui_tone, props.tone)
    end
    return make_node("progress", props)
  end,
  sparkline = function(props)
    if type(props) == "table" then
      require_enum_opt("sparkline", "tone", ui_tone, props.tone)
    end
    return make_node("sparkline", props)
  end,
  grid = function(props)
    return make_node("grid", props)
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
    if type(props.sections) ~= "table" then
      error("ui.drawer requires a 'sections' table", 2)
    end
    return make_node("drawer", props)
  end,
}

kiri.ui = ui

local function pump(co, ...)
  local ok, yielded = coroutine.resume(co, ...)
  if not ok then
    error(yielded, 0)
  end
  if coroutine.status(co) == "dead" then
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
    }
  end
  return nil
end

-- Lua 5.4 names the main coroutine too, and only a spawned one can wait.
local function in_spawned()
  local _, is_main = coroutine.running()
  return not is_main
end

local queued_jobs = {}

local function enqueue_job(job)
  if job ~= nil then
    queued_jobs[#queued_jobs + 1] = job
  end
end

local function drain_jobs()
  local jobs = queued_jobs
  queued_jobs = {}
  return jobs
end

function kiri.spawn(fn)
  local co = coroutine.create(fn)
  enqueue_job(pump(co))
end

function kiri.await(slice, method, args)
  if not in_spawned() then
    return host_call(slice, method, args)
  end
  local ok, value = coroutine.yield({
    __kiri_await = true,
    slice = slice,
    method = method,
    args = args,
  })
  if not ok then
    error(value, 2)
  end
  return value
end

function kiri.call(slice, method, args)
  return host_call(slice, method, args)
end

function kiri.commit(next_state)
  current_state = next_state
  state_dirty = true
end

function kiri.state()
  return current_state or {}
end

function kiri.toast(message)
  kiri.call("core", "toast", { message = message })
end

function kiri.i18n(key, ...)
  return kiri.call("core", "i18n", { key = key, args = { ... } })
end

function kiri.i18n_plural(key, count, ...)
  return kiri.call("core", "i18n_plural", { key = key, count = count, args = { ... } })
end

-- Only the session can navigate, so a call from `update` gets a coroutine of its own.
local function navigate(method, args)
  if in_spawned() then
    return kiri.await("core", method, args)
  end
  kiri.spawn(function()
    kiri.await("core", method, args)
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
  return kiri.call("core", "shizuku_status", nil)
end

function kiri.clipboard_copy(text, sensitive)
  return kiri.call("core", "clipboard_copy", { text = text, sensitive = sensitive == true })
end

function kiri.clipboard_read()
  return kiri.call("core", "clipboard_read", nil)
end

function kiri.read_uri(uri)
  return kiri.await("core", "read_uri", { uri = uri })
end

function kiri.write_uri(uri, text)
  return kiri.await("core", "write_uri", { uri = uri, text = text })
end

function kiri.json_encode(value)
  return kiri.call("core", "json_encode", { value = value })
end

function kiri.json_decode(text)
  return kiri.call("core", "json_decode", { text = text })
end

function kiri.sleep_ms(ms)
  return kiri.await("core", "sleep", { ms = ms })
end

function kiri.pick_open_document(mime_types)
  return kiri.await("core", "pick_open_document", { mime_types = mime_types or { "*/*" } })
end

function kiri.pick_open_multiple(mime_types)
  return kiri.await("core", "pick_open_multiple", { mime_types = mime_types or { "*/*" } })
end

function kiri.pick_create_document(mime_type, suggested_name)
  return kiri.await("core", "pick_create_document", {
    mime_type = mime_type or "application/octet-stream",
    suggested_name = suggested_name or "",
  })
end

function kiri._register(ext)
  current_ext = ext
end

function kiri._mount()
  if current_ext == nil then
    return { view = ui.error_card({ message = "extension did not return a table" }), jobs = {} }
  end
  local initial = current_ext.init and current_ext.init() or {}
  current_state = initial
  state_dirty = false
  local view = current_ext.view and current_ext.view(current_state) or ui.screen({})
  return {
    view = view,
    jobs = drain_jobs(),
  }
end

function kiri._dispatch(event)
  if current_ext == nil then
    return { view = ui.error_card({ message = "extension not mounted" }), jobs = {} }
  end
  if current_ext.update then
    local next_state = current_ext.update(current_state, event)
    if next_state ~= nil then
      current_state = next_state
    end
  end
  state_dirty = false
  local view = current_ext.view and current_ext.view(current_state) or ui.screen({})
  return {
    view = view,
    jobs = drain_jobs(),
  }
end

function kiri._resume(payload)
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
  local view = nil
  if state_dirty and current_ext ~= nil and current_ext.view then
    state_dirty = false
    view = current_ext.view(current_state)
  end
  return {
    view = view,
    jobs = drain_jobs(),
  }
end

function kiri._hook(payload)
  if current_ext == nil then
    return nil
  end
  local hook = current_ext[payload.name]
  if type(hook) ~= "function" then
    return nil
  end
  return hook(payload.arg)
end
