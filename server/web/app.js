"use strict";
// Admin dashboard. Talks to the same JSON API as the Admin app. Token lives in sessionStorage
// (gone when the tab closes); all user-provided text is rendered with textContent (no XSS).

const $ = (s, el = document) => el.querySelector(s);
let token = sessionStorage.getItem("pip_token") || "";
let me = null;
let accounts = [];
let current = null;

const GERMAN = [
  ["wrong username or password", "Benutzername oder Passwort falsch"],
  ["too many attempts", "Zu viele Versuche. Warte 15 Minuten."],
  ["only for the server admin", "Nur das Admin-Konto kann sich hier anmelden."],
  ["wrong setup code", "Einrichtungscode falsch"],
  ["already set up", "Server ist schon eingerichtet"],
  ["username taken", "Benutzername vergeben"],
  ["number taken", "Nummer vergeben"],
  ["number must be", "Nummer muss 192.168.x.x sein (0–255)"],
  ["username:", "Benutzername: 3–32 Zeichen, a–z 0–9 _ . -"],
  ["password:", "Passwort: mindestens 8 Zeichen"],
  ["old password wrong", "Altes Passwort falsch"],
  ["password required", "Passwort fehlt"],
  ["no API key for the admin", "Das Admin-Konto bekommt keinen API-Key"],
  ["cannot disable the admin", "Das Admin-Konto kann nicht gesperrt werden"],
  ["account disabled", "Konto gesperrt"],
];
const german = (m) => (GERMAN.find(([en]) => m.includes(en)) || [, m])[1];

async function api(method, path, body) {
  const headers = { "Content-Type": "application/json" };
  if (token) headers.Authorization = "Bearer " + token;
  let res;
  try {
    res = await fetch(path, { method, headers, body: body ? JSON.stringify(body) : undefined });
  } catch {
    throw new Error("Server nicht erreichbar");
  }
  const data = await res.json().catch(() => ({}));
  if (res.status === 401 && path !== "/api/login") { logout(); throw new Error("Sitzung abgelaufen"); }
  if (!res.ok) throw new Error(german(data.error || "HTTP " + res.status));
  return data;
}

function setToken(t) { token = t; sessionStorage.setItem("pip_token", t); }

function logout() {
  token = ""; me = null;
  sessionStorage.removeItem("pip_token");
  start();
}

function toast(msg) {
  const t = $("#toast");
  t.textContent = msg; t.hidden = false;
  clearTimeout(toast.timer);
  toast.timer = setTimeout(() => (t.hidden = true), 2500);
}

// navigator.clipboard needs HTTPS; the dashboard runs on plain HTTP inside the tailnet.
function copyText(text, what) {
  const ta = document.createElement("textarea");
  ta.value = text; ta.style.position = "fixed"; ta.style.opacity = "0";
  document.body.append(ta); ta.select();
  const ok = document.execCommand("copy");
  ta.remove();
  toast(ok ? what + " kopiert" : "Kopieren nicht möglich, bitte markieren");
}

function randomPassword() {
  const chars = "abcdefghijkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789";
  const r = crypto.getRandomValues(new Uint32Array(12));
  return Array.from(r, (n) => chars[n % chars.length]).join("");
}

const ROLE = { admin: ["Admin", "var(--accent)"], bot: ["Bot", "var(--bot)"], user: ["Nutzer", "var(--teal)"] };

function avatar(el, name, role, online) {
  const color = ROLE[role][1];
  el.textContent = (name[0] || "#").toUpperCase();
  el.style.color = color;
  el.style.background = `color-mix(in srgb, ${color} 18%, transparent)`;
  el.style.border = `1px solid color-mix(in srgb, ${color} 50%, transparent)`;
  if (online) { const d = document.createElement("span"); d.className = "dot"; d.title = "online"; el.append(d); }
}

function formError(form, msg) { $("[data-error]", form).textContent = msg || ""; }

// ---------- start: setup / login / dashboard ----------

async function start() {
  $("#app").hidden = true; $("#auth").hidden = false;
  $("#setupForm").hidden = true; $("#loginForm").hidden = true;
  let info;
  try { info = await api("GET", "/api/info"); } catch (e) { $("#authSub").textContent = e.message; return; }
  document.querySelectorAll("[data-fp]").forEach((el) => (el.textContent = info.tlsFingerprint || ""));
  $("#fpBox").hidden = !info.tlsFingerprint;
  if (info.setupRequired) {
    $("#authSub").textContent = "Server einrichten";
    $("#setupForm").hidden = false;
    return;
  }
  if (token) {
    try {
      me = await api("GET", "/api/me");
      if (me.role === "admin") return showApp();
    } catch { /* fall through to login */ }
    token = ""; sessionStorage.removeItem("pip_token");
  }
  $("#authSub").textContent = "Anmelden mit dem Admin-Konto";
  $("#loginForm").hidden = false;
}

$("#setupForm").addEventListener("submit", async (ev) => {
  ev.preventDefault();
  const f = ev.target, v = Object.fromEntries(new FormData(f));
  if (v.password !== v.password2) return formError(f, "Passwörter stimmen nicht überein");
  try {
    const r = await api("POST", "/api/setup", { code: v.code, username: v.username, password: v.password });
    setToken(r.token); me = r.user; f.reset(); showApp();
  } catch (e) { formError(f, e.message); }
});

$("#loginForm").addEventListener("submit", async (ev) => {
  ev.preventDefault();
  const f = ev.target, v = Object.fromEntries(new FormData(f));
  try {
    const r = await api("POST", "/api/login", { username: v.username, password: v.password, admin: true });
    setToken(r.token); me = r.user; f.reset(); formError(f); showApp();
  } catch (e) { formError(f, e.message); }
});

function showApp() {
  $("#auth").hidden = true; $("#app").hidden = false;
  $("#meName").textContent = "@" + me.username;
  $("#meNumber").textContent = me.number;
  load();
}

// ---------- list ----------

async function load() {
  try {
    accounts = await api("GET", "/api/users");
    $("#listError").textContent = "";
    render();
  } catch (e) { $("#listError").textContent = e.message; }
}

function render() {
  const q = $("#search").value.trim().toLowerCase();
  const list = $("#list");
  list.replaceChildren();
  $("#stats").textContent = `${accounts.length} Konten · ${accounts.filter((a) => a.online).length} online`;
  for (const { user: u, online } of accounts) {
    if (q && !u.username.includes(q) && !u.number.includes(q)) continue;
    const row = document.createElement("button");
    row.className = "acc" + (u.disabled ? " off" : "");
    const av = document.createElement("div"); av.className = "avatar"; avatar(av, u.username, u.role, online);
    const main = document.createElement("div"); main.className = "main";
    const name = document.createElement("div"); name.className = "name"; name.textContent = u.username + (u.disabled ? " · gesperrt" : "");
    const num = document.createElement("div"); num.className = "mono muted"; num.textContent = u.number;
    main.append(name, num);
    const [label, color] = ROLE[u.role];
    const tag = document.createElement("span"); tag.className = "tag"; tag.textContent = label;
    tag.style.color = color; tag.style.background = `color-mix(in srgb, ${color} 14%, transparent)`;
    row.append(av, main, tag);
    row.addEventListener("click", () => openEdit(u, online));
    list.append(row);
  }
}

$("#search").addEventListener("input", render);
setInterval(() => { if (me && !document.hidden && !$("dialog[open]")) load(); }, 10000);

// ---------- dialogs: shared wiring ----------

document.querySelectorAll("dialog").forEach((d) => {
  d.addEventListener("click", (ev) => { if (ev.target.matches("[data-close]")) d.close(); });
  d.querySelectorAll("[data-gen]").forEach((b) => b.addEventListener("click", () => {
    b.closest(".row").querySelector("input").value = randomPassword();
  }));
  d.querySelectorAll("[data-copy]").forEach((b) => b.addEventListener("click", () => {
    copyText(d.querySelector(`[name=${b.dataset.copy}]`).value, "Passwort");
  }));
  d.querySelectorAll("[data-copy-el]").forEach((b) => b.addEventListener("click", () => {
    copyText($("#" + b.dataset.copyEl).value, "API-Key");
  }));
});

function showKey(name, key) {
  $("#keyTitle").textContent = "API-Key für " + name;
  $("#keyValue").value = key;
  $("#keyDlg").showModal();
  $("#keyValue").select();
}

// ---------- create ----------

const createForm = $("#createForm");
function syncRole() {
  const bot = createForm.role.value === "bot";
  $("[data-for=user]", createForm).hidden = bot;
  $("[data-for=bot]", createForm).hidden = !bot;
}
createForm.addEventListener("change", syncRole);

$("#newBtn").addEventListener("click", () => {
  createForm.reset();
  createForm.password.value = randomPassword();
  formError(createForm); syncRole();
  $("#createDlg").showModal();
});

createForm.addEventListener("submit", async (ev) => {
  ev.preventDefault();
  const v = Object.fromEntries(new FormData(createForm));
  const body = { username: v.username, role: v.role };
  if (v.role === "user") body.password = v.password;
  if (v.number.trim()) body.number = v.number.trim();
  try {
    const r = await api("POST", "/api/users", body);
    $("#createDlg").close();
    toast("Konto " + r.user.username + " erstellt");
    if (r.apiKey) showKey(r.user.username, r.apiKey);
    load();
  } catch (e) { formError(createForm, e.message); }
});

// ---------- edit ----------

const editForm = $("#editForm");

function fillEdit(online) {
  const u = current;
  const av = $("#eAvatar"); av.replaceChildren(); avatar(av, u.username, u.role, online);
  $("#eName").textContent = u.username;
  $("#eMeta").textContent = `${u.number} · ${ROLE[u.role][0]}${online ? " · online" : ""}`;
  editForm.number.value = u.number;
  editForm.password.value = "";
  $("#ePwBox").hidden = u.role === "bot";
  const isAdmin = u.role === "admin";
  $("#eKeyInfo").textContent = isAdmin ? "Das Admin-Konto bekommt bewusst keinen API-Key."
    : u.hasApiKey ? `Aktiv. Damit verbindet sich ein Bot oder Programm als ${u.number}.` : "Kein Key.";
  $("#eKeyNew").textContent = u.hasApiKey ? "Neu erzeugen" : "Erzeugen";
  $("#eKeyNew").hidden = isAdmin;
  $("#eKeyRevoke").hidden = isAdmin || !u.hasApiKey;
  $("#eDangerBox").hidden = isAdmin;
  $("#eDisabled").checked = u.disabled;
}

function openEdit(u, online) {
  current = { ...u };
  $("#eOk").textContent = ""; formError(editForm);
  fillEdit(online);
  $("#editDlg").showModal();
}

async function act(ok, fn) {
  $("#eOk").textContent = ""; formError(editForm);
  try { await fn(); $("#eOk").textContent = ok; fillEdit(false); load(); } catch (e) { formError(editForm, e.message); }
}

const patch = (body) => api("PATCH", `/api/users/${current.id}`, body).then((u) => Object.assign(current, u));

$("#eNumberSave").addEventListener("click", () => act("Nummer geändert", () => patch({ number: editForm.number.value.trim() })));
$("#ePwSave").addEventListener("click", () => {
  const pw = editForm.password.value;
  if (pw.length < 8) return formError(editForm, "Passwort: mindestens 8 Zeichen");
  act("Passwort gesetzt und kopiert. Alte Sitzungen sind abgemeldet.", async () => { await patch({ password: pw }); copyText(pw, "Passwort"); });
});
$("#eDisabled").addEventListener("change", (ev) => act(ev.target.checked ? "Gesperrt" : "Entsperrt", () => patch({ disabled: ev.target.checked })));
$("#eKeyNew").addEventListener("click", () => act("Neuer Key erstellt", async () => {
  const r = await api("POST", `/api/users/${current.id}/apikey`);
  current.hasApiKey = true;
  showKey(current.username, r.apiKey);
}));
$("#eKeyRevoke").addEventListener("click", () => act("Key widerrufen", async () => {
  await api("DELETE", `/api/users/${current.id}/apikey`);
  current.hasApiKey = false;
}));
$("#eDelete").addEventListener("click", async () => {
  if (!confirm(`${current.username} löschen? Konto und Nummer ${current.number} werden endgültig entfernt.`)) return;
  try { await api("DELETE", `/api/users/${current.id}`); $("#editDlg").close(); toast("Gelöscht"); load(); }
  catch (e) { formError(editForm, e.message); }
});

// ---------- own password / logout ----------

$("#pwBtn").addEventListener("click", () => { $("#pwForm").reset(); formError($("#pwForm")); $("#pwDlg").showModal(); });
$("#pwForm").addEventListener("submit", async (ev) => {
  ev.preventDefault();
  const v = Object.fromEntries(new FormData(ev.target));
  try {
    const r = await api("POST", "/api/me/password", { old: v.old, new: v.new });
    setToken(r.token); $("#pwDlg").close(); toast("Passwort geändert. Andere Geräte sind abgemeldet.");
  } catch (e) { formError(ev.target, e.message); }
});
$("#logoutBtn").addEventListener("click", logout);

start();
