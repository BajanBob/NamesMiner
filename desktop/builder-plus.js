// electron-builder settings for Names Miner Plus (same code, mail and contacts search switched on).
const base = require("./package.json").build;
module.exports = {
  ...base,
  appId: "com.namesminer.plus",
  productName: "Names Miner Plus",
  extraMetadata: { name: "names-miner-plus", productName: "Names Miner Plus", edition: "plus", description: "Names Miner Plus: search Gmail, Yahoo and other mail by keyword, then message the people found" },
  directories: { output: "dist-plus" },
  win: { ...base.win, artifactName: "NamesMinerPlus-Windows.${ext}" },
  nsis: { ...base.nsis, artifactName: "NamesMinerPlus-Windows-Setup.exe" },
  portable: { artifactName: "NamesMinerPlus-Windows-Portable.exe" },
  linux: { ...base.linux, artifactName: "NamesMinerPlus-Linux.${ext}" }
};
