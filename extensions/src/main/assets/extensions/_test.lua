-- Hermetic Lua test & assertion library bundled with kirizuku-extensions-api.
local M = {}

local function fmt(v)
  if type(v) == "string" then
    return string.format("%q", v)
  end
  return tostring(v)
end

local function diff_path(a, b, path, seen)
  if a == b then
    return nil
  end
  if type(a) ~= "table" or type(b) ~= "table" then
    return path .. ": expected " .. fmt(b) .. ", got " .. fmt(a)
  end
  seen = seen or {}
  if seen[a] and seen[a][b] then
    return nil
  end
  seen[a] = seen[a] or {}
  seen[a][b] = true
  for k, va in pairs(a) do
    local d = diff_path(va, b[k], path .. "." .. tostring(k), seen)
    if d then
      return d
    end
  end
  for k, vb in pairs(b) do
    if a[k] == nil then
      return path .. "." .. tostring(k) .. ": expected " .. fmt(vb) .. ", got nil"
    end
  end
  return nil
end

function M.eq(actual, expected, msg)
  if actual ~= expected then
    error((msg and (msg .. ": ") or "") .. "expected " .. fmt(expected) .. ", got " .. fmt(actual), 2)
  end
end

function M.ne(actual, unexpected, msg)
  if actual == unexpected then
    error((msg and (msg .. ": ") or "") .. "did not expect " .. fmt(unexpected), 2)
  end
end

function M.deep_eq(actual, expected, msg)
  local diff = diff_path(actual, expected, "$")
  if diff then
    error((msg and (msg .. ": ") or "") .. "tables differ at " .. diff, 2)
  end
end

function M.truthy(v, msg)
  if not v then
    error((msg and (msg .. ": ") or "") .. "expected truthy value, got " .. fmt(v), 2)
  end
end

function M.falsy(v, msg)
  if v then
    error((msg and (msg .. ": ") or "") .. "expected falsy value, got " .. fmt(v), 2)
  end
end

function M.throws(fn, needle, msg)
  local ok, err = pcall(fn)
  if ok then
    error((msg and (msg .. ": ") or "") .. "expected error, but call succeeded", 2)
  end
  if needle and not tostring(err):find(needle, 1, true) then
    error((msg and (msg .. ": ") or "") .. "expected error containing " .. fmt(needle) .. ", got " .. fmt(err), 2)
  end
end

function M.has_tag(val, expected_tag, msg)
  local tag = type(val) == "table" and (val._tag or val.tag) or nil
  if tag ~= expected_tag then
    error((msg and (msg .. ": ") or "") .. "expected tag " .. fmt(expected_tag) .. ", got " .. fmt(tag), 2)
  end
end

function M.spy(fn)
  local calls = {}
  local wrapped = function(...)
    calls[#calls + 1] = { ... }
    if fn then
      return fn(...)
    end
    return nil
  end
  return wrapped, calls
end

function M.with_host(handler, fn)
  local prev_await = kiri.await
  local prev_call = kiri.call
  local prev_spawn = kiri.spawn
  local prev_commit = kiri.commit
  local prev_state = kiri.state
  local prev_toast = kiri.toast
  local prev_sleep = kiri.sleep_ms
  local prev_open = kiri.open_extension
  local prev_pick_open = kiri.pick_open_document
  local prev_pick_create = kiri.pick_create_document

  local state = nil
  local toasts = {}
  local opened = {}
  local queue = {}
  local flushing = false

  local function check_contract(slice, method)
    local contracts = __kiri_contracts
    if contracts and slice ~= nil then
      local methods = contracts[slice]
      if not methods then
        error("unknown capability slice: " .. tostring(slice), 3)
      end
      if not methods[method] then
        error("unknown " .. tostring(slice) .. " method: " .. tostring(method), 3)
      end
    end
  end

  local function flush()
    if flushing then
      return
    end
    flushing = true
    local guard = 0
    while #queue > 0 do
      guard = guard + 1
      if guard > 128 then
        flushing = false
        error("kiri_test: spawn queue exceeded 128 iterations", 2)
      end
      local work = table.remove(queue, 1)
      work()
    end
    flushing = false
  end

  local host = {
    toasts = toasts,
    opened = opened,
    flush = flush,
    get_state = function()
      return state
    end,
    set_state = function(s)
      state = s
    end,
    mount = function(ext)
      state = ext.init()
      flush()
      return state
    end,
    send = function(ext, ev)
      state = ext.update(state, ev)
      flush()
      return state
    end,
    view = function(ext)
      return ext.view(state)
    end,
  }

  local function dispatch(slice, method, args)
    check_contract(slice, method)
    if handler then
      return handler(slice, method, args)
    end
    return nil
  end

  kiri.await = dispatch
  kiri.call = dispatch
  kiri.spawn = function(work)
    queue[#queue + 1] = work
  end
  kiri.commit = function(s)
    state = s
  end
  kiri.state = function()
    return state
  end
  kiri.toast = function(msg)
    toasts[#toasts + 1] = msg
  end
  kiri.sleep_ms = function()
    return false
  end
  kiri.open_extension = function(id)
    opened[#opened + 1] = id
  end
  kiri.pick_open_document = function()
    return nil
  end
  kiri.pick_create_document = function()
    return nil
  end

  local ok, err = pcall(function()
    fn(host)
  end)

  kiri.await = prev_await
  kiri.call = prev_call
  kiri.spawn = prev_spawn
  kiri.commit = prev_commit
  kiri.state = prev_state
  kiri.toast = prev_toast
  kiri.sleep_ms = prev_sleep
  kiri.open_extension = prev_open
  kiri.pick_open_document = prev_pick_open
  kiri.pick_create_document = prev_pick_create

  if not ok then
    error(err, 0)
  end
end

function M.run(suite)
  local names = {}
  for name, fn in pairs(suite) do
    if type(name) == "string" and type(fn) == "function" then
      names[#names + 1] = name
    end
  end
  table.sort(names)

  local results = {}
  local passed = 0
  local failed = 0
  for _, name in ipairs(names) do
    local ok, err = pcall(function()
      suite[name](M)
    end)
    if ok then
      passed = passed + 1
      results[#results + 1] = { name = name, ok = true }
    else
      failed = failed + 1
      results[#results + 1] = { name = name, ok = false, error = tostring(err) }
    end
  end
  return {
    passed = passed,
    failed = failed,
    results = results,
  }
end

return M
