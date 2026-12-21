/** CSS trong Shadow DOM — không ảnh hưởng và không bị ảnh hưởng bởi CSS của trang chủ. */
export const STYLES = `
:host { all: initial; }
* { box-sizing: border-box; font-family: system-ui, -apple-system, "Segoe UI", Roboto, sans-serif; }
.launcher {
  position: fixed; right: 20px; bottom: 20px; z-index: 2147483000;
  width: 56px; height: 56px; border-radius: 50%; border: none; cursor: pointer;
  background: var(--tcw-color); color: #fff; box-shadow: 0 6px 20px rgba(15, 23, 42, .25);
  display: flex; align-items: center; justify-content: center;
}
.launcher:focus-visible, button:focus-visible, textarea:focus-visible { outline: 2px solid var(--tcw-color); outline-offset: 2px; }
.launcher svg { width: 26px; height: 26px; }
.panel {
  position: fixed; right: 20px; bottom: 88px; z-index: 2147483000;
  width: min(380px, calc(100vw - 24px)); height: min(560px, calc(100vh - 110px));
  background: #fff; color: #0f172a; border-radius: 14px; overflow: hidden;
  box-shadow: 0 12px 40px rgba(15, 23, 42, .28); display: flex; flex-direction: column; font-size: 14px;
}
.panel[hidden] { display: none; }
@media (max-width: 480px) {
  .panel { right: 0; bottom: 0; width: 100vw; height: 100dvh; border-radius: 0; }
}
header {
  background: var(--tcw-color); color: #fff; padding: 12px 14px; display: flex; align-items: center; gap: 8px;
}
header h2 { margin: 0; font-size: 15px; font-weight: 600; flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
header button {
  background: rgba(255,255,255,.15); color: #fff; border: none; border-radius: 6px; cursor: pointer;
  padding: 4px 8px; font-size: 12px;
}
header button:hover { background: rgba(255,255,255,.28); }
.messages { flex: 1; overflow-y: auto; padding: 14px; display: flex; flex-direction: column; gap: 10px; background: #f8fafc; }
.msg { max-width: 85%; padding: 8px 12px; border-radius: 12px; line-height: 1.45; word-wrap: break-word; overflow-wrap: anywhere; }
.msg p { margin: 0 0 6px; } .msg p:last-child { margin-bottom: 0; }
.msg ul, .msg ol { margin: 0 0 6px; padding-left: 20px; }
.msg code { background: rgba(15,23,42,.07); padding: 0 4px; border-radius: 4px; font-family: ui-monospace, monospace; font-size: 12px; }
.msg .cite { color: var(--tcw-color); font-size: 10px; font-weight: 600; }
.user { align-self: flex-end; background: var(--tcw-color); color: #fff; white-space: pre-wrap; }
.assistant { align-self: flex-start; background: #fff; border: 1px solid #e2e8f0; }
.assistant.fallback { background: #fffbeb; border-color: #fde68a; }
.welcome { align-self: flex-start; background: #fff; border: 1px dashed #cbd5e1; color: #334155; white-space: pre-wrap; }
.sources { margin-top: 6px; padding-top: 6px; border-top: 1px solid #e2e8f0; font-size: 12px; color: #475569; }
.sources div { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.typing { color: #64748b; font-style: italic; }
.error { align-self: stretch; background: #fef2f2; color: #b91c1c; border: 1px solid #fecaca; font-size: 13px; }
form { display: flex; gap: 8px; padding: 10px; border-top: 1px solid #e2e8f0; background: #fff; }
textarea {
  flex: 1; resize: none; border: 1px solid #cbd5e1; border-radius: 10px; padding: 8px 10px; font-size: 14px;
  max-height: 120px; min-height: 40px; color: #0f172a; background: #fff;
}
form button {
  border: none; border-radius: 10px; padding: 0 14px; background: var(--tcw-color); color: #fff; cursor: pointer; font-size: 14px;
}
form button:disabled { opacity: .5; cursor: default; }
.footer { text-align: center; font-size: 11px; color: #94a3b8; padding: 0 0 8px; background: #fff; }
`
