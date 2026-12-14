const { contextBridge, ipcRenderer } = require("electron");
const edition = ipcRenderer.sendSync("edition");
contextBridge.exposeInMainWorld("nm", {
  edition,
  open: (url) => ipcRenderer.send("open-external", url),
  // files: [{ name, base64 }] -> asks for a folder once, writes them, opens the folder
  saveFiles: (files) => ipcRenderer.invoke("save-files", files),
  // Names Miner Plus only
  mailSearch: (cfg) => ipcRenderer.invoke("mail-search", cfg),
  contactsSearch: (cfg) => ipcRenderer.invoke("contacts-search", cfg),
  mailCancel: () => ipcRenderer.send("mail-cancel"),
  onMailProgress: (cb) => { ipcRenderer.removeAllListeners("mail-progress"); ipcRenderer.on("mail-progress", (_e, m) => cb(m)); }
});
