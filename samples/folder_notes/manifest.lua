---@type KiriManifest
return {
  id = "folder_notes",
  name = "Folder notes",
  version = "1.0.0",
  description = "Text files of one folder as notes, with a backup of all of them",
  icon = "outlined.description",
  api = 4,
  min_sdk = 24,
  entry = "init.lua",
  has_ui = true,
  capabilities = { "files.read", "files.write", "prefs" },
}
