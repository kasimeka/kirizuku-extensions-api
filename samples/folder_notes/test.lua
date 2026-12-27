local ext = require("init")

local function folder(t, calls, overrides)
  return function(namespace, name, args)
    calls[namespace .. "." .. name] = args
    if overrides and overrides[name] then
      return overrides[name](args)
    elseif name == "get" then
      return "/notes"
    elseif name == "list" then
      return t.page {
        { name = "a.txt", ext = "txt", directory = false },
        { name = "photo.png", ext = "png", directory = false },
        { name = "old.txt", ext = "txt", directory = true },
      }
    elseif name == "read_text" then
      return "hello"
    end
  end
end

return {
  ["only the text files of the saved folder are notes"] = function(t)
    local calls = {}
    t.with_host(folder(t, calls), function(host)
      host.mount(ext)
      t.eq(calls["files.list"].path, "/notes")
      t.deep_eq(host.get_state().screen, { tag = "notes", names = { "a.txt" } })
      t.eq(host.view(ext).type, "screen")
    end)
  end,

  ["a note is read, changed and saved"] = function(t)
    local calls = {}
    t.with_host(folder(t, calls), function(host)
      host.mount(ext)
      host.send(ext, { type = "click", id = "open:1" })
      t.eq(host.get_state().screen.text, "hello")
      host.send(ext, { type = "change", id = "text", value = "changed" })
      host.send(ext, { type = "click", id = "save" })
      t.deep_eq(calls["files.write_text"], { path = "/notes/a.txt", text = "changed" })
      t.eq(host.get_state().screen.tag, "notes")
    end)
  end,

  ["what the user refuses is said and the text stays"] = function(t)
    local refuse = {
      write_text = function()
        return t.fail("denied", "not allowed")
      end,
    }
    t.with_host(folder(t, {}, refuse), function(host)
      host.mount(ext)
      host.send(ext, { type = "click", id = "open:1" })
      host.send(ext, { type = "change", id = "text", value = "changed" })
      host.send(ext, { type = "click", id = "save" })
      t.eq(host.toasts[1], "not allowed")
      t.eq(host.get_state().screen.text, "changed")
    end)
  end,

  ["a backup replaces the last one and is followed to its end"] = function(t)
    local calls = {}
    local states = {
      {
        state = "running",
        op = "archive",
        done_count = 0,
        total_count = 1,
        bytes_done = 0,
        current_name = "a.txt",
      },
      {
        state = "conflict",
        op = "archive",
        source = "",
        target = "",
        kind = "file_on_file",
        can_merge = false,
      },
      { state = "done", op = "archive", changed_count = 1, skipped_count = 0 },
    }
    local job = {
      start = function()
        return { job = 5 }
      end,
      job = function()
        local state = table.remove(states, 1)
        return #states > 0 and t.more(state) or state
      end,
    }
    t.with_host(folder(t, calls, job), function(host)
      host.mount(ext)
      host.send(ext, { type = "click", id = "back_up" })
      t.deep_eq(calls["files.start"], {
        op = "archive",
        paths = { "/notes/a.txt" },
        target = "/notes/notes.zip",
        format = "zip",
      })
      t.deep_eq(calls["files.resolve"], { job = 5, action = "replace" })
      t.eq(host.toasts[1], "Backup done")
      t.eq(#states, 0)
    end)
  end,
}
