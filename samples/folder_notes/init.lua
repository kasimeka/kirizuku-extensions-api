local ui = kiri.ui

local FOLDER_KEY = "folder"
local FOLDER_DEFAULT = "/sdcard/Documents"
local BACKUP_NAME = "notes.zip"
local JOB_POLL_MS = 250
local JOB_POLLS_MAX = 2400

---@alias Screen
---| { tag: "loading" }
---| { tag: "failed", message: string }
---| { tag: "notes", names: string[] }
---| { tag: "note", name: string, text: string }
---| { tag: "backing_up", job: integer, done: integer, total: integer }

---@class State
---@field folder string
---@field screen Screen

---@param screen Screen
local function show(screen)
  kiri.commit { folder = kiri.state().folder, screen = screen }
end

---@param err KiriError
local function show_failure(err)
  show { tag = "failed", message = err.message }
end

---@param name string
---@return string
local function path_of(name)
  return kiri.state().folder .. "/" .. name
end

local function load_notes()
  local listed =
    kiri.collect(kiri.files.list, { path = kiri.state().folder, sort = kiri.files.sort.name })
  if not listed.ok then
    show_failure(listed.error)
    return
  end
  local names = {}
  for _, entry in ipairs(listed.value) do
    if not entry.directory and entry.ext == "txt" then names[#names + 1] = entry.name end
  end
  show { tag = "notes", names = names }
end

---@param name string
local function open_note(name)
  local read = kiri.files.read_text { path = path_of(name) }
  if read.ok then
    show { tag = "note", name = name, text = read.value }
  else
    show_failure(read.error)
  end
end

---@param note { name: string, text: string }
local function save_note(note)
  local written = kiri.files.write_text { path = path_of(note.name), text = note.text }
  if written.ok then
    kiri.toast("Saved")
    load_notes()
  else
    kiri.toast(written.error.message)
  end
end

---@param job integer
local function follow_backup(job)
  for _ = 1, JOB_POLLS_MAX do
    local status = kiri.files.job { job = job }
    if not status.ok then
      show_failure(status.error)
      return
    end
    local state = status.value
    if state.state == "running" then
      show { tag = "backing_up", job = job, done = state.done_count, total = state.total_count }
      kiri.sleep_ms(JOB_POLL_MS)
    elseif state.state == "conflict" then
      kiri.files.resolve { job = job, action = kiri.files.conflict_action.replace }
    else
      kiri.toast(state.state == "failed" and state.message or ("Backup " .. state.state))
      load_notes()
      return
    end
  end
  kiri.files.cancel { job = job }
  load_notes()
end

---@param names string[]
local function back_up(names)
  local paths = {}
  for i, name in ipairs(names) do
    paths[i] = path_of(name)
  end
  local started = kiri.files.start {
    op = kiri.files.operation.archive,
    paths = paths,
    target = path_of(BACKUP_NAME),
    format = kiri.files.archive_format.zip,
  }
  if started.ok then
    follow_backup(started.value.job)
  else
    kiri.toast(started.error.message)
  end
end

---@param screen Screen
---@return KiriUiNode
local function body_of(screen)
  if screen.tag == "loading" then
    return ui.loading {}
  elseif screen.tag == "failed" then
    return ui.error_card {
      message = screen.message,
      action_id = "reload",
      action_label = "Try again",
    }
  elseif screen.tag == "backing_up" then
    return ui.column {
      children = {
        ui.progress { caption = screen.done .. " of " .. screen.total },
        ui.button { id = "cancel", label = "Cancel" },
      },
    }
  elseif screen.tag == "note" then
    return ui.column {
      children = {
        ui.text_field { id = "text", value = screen.text, single_line = false },
        ui.button { id = "save", label = "Save" },
      },
    }
  end
  local items = { ui.text_field { id = "folder", value = kiri.state().folder, label = "Folder" } }
  for i, name in ipairs(screen.names) do
    items[#items + 1] =
      ui.segmented_card { child = ui.list_item { id = "open:" .. i, headline = name } }
  end
  if #screen.names > 0 then
    items[#items + 1] = ui.button { id = "back_up", label = "Back up all" }
  end
  return ui.list { items = items }
end

---@type KiriExtension
return {
  init = function()
    kiri.spawn(function()
      local folder =
        kiri.value(kiri.prefs.get { key = FOLDER_KEY, default = FOLDER_DEFAULT }, FOLDER_DEFAULT)
      kiri.commit { folder = folder, screen = { tag = "loading" } }
      load_notes()
    end)
    return { folder = FOLDER_DEFAULT, screen = { tag = "loading" } }
  end,

  update = function(state, event)
    local screen = state.screen
    if event.type == "change" and event.id == "folder" then
      state.folder = event.value
      kiri.prefs.set { key = FOLDER_KEY, value = event.value }
      kiri.spawn(load_notes)
    elseif event.type == "change" and event.id == "text" and screen.tag == "note" then
      state.screen = { tag = "note", name = screen.name, text = event.value }
    elseif
      event.type == "refresh"
      or (event.type == "click" and (event.id == "reload" or event.id == "nav_up"))
    then
      kiri.spawn(load_notes)
    elseif event.type == "click" and event.id == "save" and screen.tag == "note" then
      kiri.spawn(function()
        save_note(screen)
      end)
    elseif event.type == "click" and event.id == "back_up" and screen.tag == "notes" then
      kiri.spawn(function()
        back_up(screen.names)
      end)
    elseif event.type == "click" and event.id == "cancel" and screen.tag == "backing_up" then
      kiri.files.cancel { job = screen.job }
    elseif event.type == "click" and screen.tag == "notes" then
      local name = screen.names[tonumber(string.match(event.id, "^open:(%d+)$"))]
      if name then kiri.spawn(function()
        open_note(name)
      end) end
    end
    return state
  end,

  view = function(state)
    local note = state.screen.tag == "note" and state.screen.name or nil
    return ui.screen {
      top_bar = ui.top_bar {
        title = note or "Folder notes",
        back = true,
        back_id = note and "nav_up" or nil,
      },
      body = body_of(state.screen),
    }
  end,
}
