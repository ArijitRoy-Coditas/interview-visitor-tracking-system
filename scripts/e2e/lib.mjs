// Tiny e2e toolkit (Node 20, no dependencies): cookie jar + CSRF header, PNG generator, Mailpit helpers.
import zlib from 'node:zlib';
import { randomUUID } from 'node:crypto';

export const BASE = process.env.BASE_URL || 'http://localhost:8080';
export const MAILPIT = process.env.MAILPIT_URL || 'http://localhost:8025';
export const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
export { randomUUID };

let failures = 0;
export function check(name, cond, detail = '') {
  console.log(`${cond ? '  PASS' : '  FAIL'}  ${name}${cond || !detail ? '' : '  -> ' + detail}`);
  if (!cond) failures++;
}
export const failureCount = () => failures;

export class Client {
  constructor() { this.jar = new Map(); }
  cookieHeader() { return [...this.jar].map(([k, v]) => `${k}=${v}`).join('; '); }
  store(res) {
    for (const c of res.headers.getSetCookie?.() ?? []) {
      const [pair] = c.split(';');
      const i = pair.indexOf('=');
      const k = pair.slice(0, i), v = pair.slice(i + 1);
      if (v === '' || /max-age=0/i.test(c)) this.jar.delete(k); else this.jar.set(k, v);
    }
  }
  async req(method, path, { json, form, raw } = {}) {
    const headers = { Cookie: this.cookieHeader() };
    let body;
    if (json !== undefined) { headers['Content-Type'] = 'application/json'; body = JSON.stringify(json); }
    if (form) body = form;
    if (method !== 'GET') {
      if (!this.jar.has('XSRF-TOKEN')) { const r0 = await fetch(BASE + '/api/auth/me', { headers: { Cookie: this.cookieHeader() } }); this.store(r0); }
      headers['X-XSRF-TOKEN'] = this.jar.get('XSRF-TOKEN') ?? '';
      headers.Cookie = this.cookieHeader();
    }
    const res = await fetch(BASE + path, { method, headers, body });
    this.store(res);
    if (raw) return res;
    const text = await res.text();
    let data; try { data = text ? JSON.parse(text) : null; } catch { data = text; }
    return { status: res.status, data };
  }
  get(p) { return this.req('GET', p); }
  post(p, json) { return this.req('POST', p, { json: json ?? {} }); }
  put(p, json) { return this.req('PUT', p, { json }); }
  async login(email, password) {
    const r = await this.post('/api/auth/login', { email, password });
    if (r.status !== 200) throw new Error(`login ${email} failed: ${r.status} ${JSON.stringify(r.data)}`);
    return r.data;
  }
}

// --- minimal PNG (solid colour, 128x128) so the server's photo pipeline gets a real image
function crc32(buf) {
  let c, crc = ~0;
  for (let n = 0; n < buf.length; n++) { c = (crc ^ buf[n]) & 0xff; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; crc = (crc >>> 8) ^ c; }
  return ~crc >>> 0;
}
function chunk(type, data) {
  const len = Buffer.alloc(4); len.writeUInt32BE(data.length);
  const td = Buffer.concat([Buffer.from(type), data]);
  const crc = Buffer.alloc(4); crc.writeUInt32BE(crc32(td));
  return Buffer.concat([len, td, crc]);
}
export function makePng(w = 128, h = 128) {
  const ihdr = Buffer.alloc(13); ihdr.writeUInt32BE(w, 0); ihdr.writeUInt32BE(h, 4); ihdr[8] = 8; ihdr[9] = 2;
  const row = Buffer.alloc(1 + w * 3); for (let x = 0; x < w; x++) { row[1 + x * 3] = 40; row[2 + x * 3] = 120; row[3 + x * 3] = 200; }
  const raw = Buffer.concat(Array.from({ length: h }, () => row));
  return Buffer.concat([Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]), chunk('IHDR', ihdr), chunk('IDAT', zlib.deflateSync(raw)), chunk('IEND', Buffer.alloc(0))]);
}

// --- Mailpit
export async function clearMail() { await fetch(`${MAILPIT}/api/v1/messages`, { method: 'DELETE' }); }
export async function mails() {
  const r = await (await fetch(`${MAILPIT}/api/v1/messages?limit=500`)).json();
  return r.messages.map((m) => ({ id: m.ID, to: m.To.map((t) => t.Address), cc: (m.Cc ?? []).map((t) => t.Address), subject: m.Subject, created: new Date(m.Created) }));
}
export async function mailBody(id) { const m = await (await fetch(`${MAILPIT}/api/v1/message/${id}`)).json(); return m.Text || m.HTML || ''; }
export async function mailsAbout(needle) { return (await mails()).filter((m) => m.subject.includes(needle)); }

// --- domain helpers
export async function checkIn(guard, { name, interviewerId, roomId, minutes = 5, phone, email }) {
  const n = Date.now().toString().slice(-8) + Math.floor(Math.random() * 100);
  const data = { clientRequestId: randomUUID(), fullName: name, phone: phone ?? `+9198${n}`.slice(0, 13), email: email ?? `c${n}@example.org`,
    position: 'Java Developer', interviewerId, roomId, allottedMinutes: minutes, noticeAcknowledged: true, confirmRoomConflict: true };
  const fd = new FormData();
  fd.append('data', new Blob([JSON.stringify(data)], { type: 'application/json' }));
  fd.append('photo', new Blob([makePng()], { type: 'image/png' }), 'p.png');
  return guard.req('POST', '/api/guard/check-ins', { form: fd });
}
export async function waitFor(fn, { timeout = 30000, every = 250 } = {}) {
  const t0 = Date.now();
  for (;;) { const v = await fn(); if (v) return v; if (Date.now() - t0 > timeout) return null; await sleep(every); }
}
export async function setup() {
  const admin = new Client(), guard = new Client(), priya = new Client();
  const email = process.env.E2E_ADMIN_EMAIL || 'admin@example.com';
  const initial = process.env.E2E_ADMIN_PASSWORD || 'ChangeMe-Admin-123';
  const changed = 'Strong-Pass-98765x';
  try { await admin.login(email, changed); }
  catch {
    await admin.login(email, initial);
    const r = await admin.post('/api/auth/change-password', { currentPassword: initial, newPassword: changed });
    if (r.status !== 200) throw new Error('change-password failed ' + JSON.stringify(r.data));
  }
  await guard.login('guard@example.com', 'Demo-Pass-12345');
  await priya.login('priya@example.com', 'Demo-Pass-12345');
  const interviewers = (await admin.get('/api/lookups/interviewers')).data;
  const rooms = (await admin.get('/api/lookups/rooms')).data;
  return { admin, guard, priya, interviewers, rooms, priyaId: interviewers.find((i) => /priya/i.test(i.name)).id };
}

// --- SSE client (Module 07): fetch streaming + minimal text/event-stream parser
export async function openStream(client, { lastEventId } = {}) {
  const ac = new AbortController();
  const headers = { Cookie: client.cookieHeader(), Accept: 'text/event-stream' };
  if (lastEventId !== undefined) headers['Last-Event-ID'] = String(lastEventId);
  const res = await fetch(BASE + '/api/events/stream', { headers, signal: ac.signal });
  const s = { status: res.status, headers: res.headers, events: [], pings: 0, ended: false, lastId: undefined, abort: () => ac.abort() };
  if (res.status !== 200) return s;
  s.at = (type, pred = () => true) => s.events.find((e) => e.type === type && pred(e.data));
  s.waitFor = (type, pred = () => true, timeout = 8000) => waitFor(() => s.at(type, pred), { timeout, every: 50 });
  (async () => {
    const dec = new TextDecoder();
    let buf = '';
    try {
      for await (const part of res.body) {
        buf += dec.decode(part, { stream: true });
        let i;
        while ((i = buf.indexOf('\n\n')) >= 0) {
          const block = buf.slice(0, i); buf = buf.slice(i + 2);
          let id, type = 'message', data = '';
          for (const line of block.split('\n')) {
            if (line.startsWith(':')) s.pings++;
            else if (line.startsWith('id:')) id = line.slice(3).trim();
            else if (line.startsWith('event:')) type = line.slice(6).trim();
            else if (line.startsWith('data:')) data += line.slice(5).trimStart();
          }
          if (type !== 'message' || data) {
            if (id !== undefined) s.lastId = id;
            let parsed = data; try { parsed = JSON.parse(data); } catch { /* keep raw */ }
            s.events.push({ id, type, data: parsed, at: Date.now() });
          }
        }
      }
    } catch { /* aborted or dropped */ }
    s.ended = true;
  })();
  return s;
}
