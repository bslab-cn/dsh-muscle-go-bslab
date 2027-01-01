window.__ModuleLoader__.load({
  id: "dsh-muscle-link-bslab",
  factory: (require) => {
    var module = { exports: {} };
    var exports = module.exports;
    Object.defineProperty(exports, Symbol.toStringTag, { value: "Module" });

    const name = "dsh-muscle-link-bslab";
    const inject = ["slots"];
    const STYLE_ID = "dsh-muscle-link-ui-style";
    const POLL_INTERVAL_MS = 12_000;
    const RELEASE_DOWNLOAD_URL = "https://github.com/bslab-cn/dsh-muscle-go-bslab/releases/latest";

    function detectHostOs(navigatorObj) {
      const nav = navigatorObj || (typeof navigator !== "undefined" ? navigator : null);
      const hint = String(
        nav?.userAgentData?.platform || nav?.platform || nav?.userAgent || ""
      ).toLowerCase();
      if (hint.includes("win")) return "windows";
      if (hint.includes("linux") && !hint.includes("android")) return "linux";
      return "macos";
    }

    function onboardingCommandForOs(osKey) {
      const key = String(osKey || "").toLowerCase();
      if (key === "windows") {
        return {
          osKey: "windows",
          label: "Windows",
          shell: "PowerShell",
          lanCommand: ".\\dsh-hostd.exe --direct-scope lan-only",
          enrollCommand:
            ".\\dsh-hostd.exe enroll --relay-url https://relay.example.com/mlnk --email you@example.com --password-stdin",
          relayCommand: ".\\dsh-hostd.exe --direct-scope lan-only --relay-url https://relay.example.com/mlnk",
          downloadLabel: "下载 Windows 版 dsh-hostd.exe"
        };
      }
      if (key === "linux") {
        return {
          osKey: "linux",
          label: "Linux",
          shell: "Terminal",
          lanCommand: "./dsh-hostd --direct-scope lan-only",
          enrollCommand:
            "./dsh-hostd enroll --relay-url https://relay.example.com/mlnk --email you@example.com --password-stdin",
          relayCommand: "./dsh-hostd --direct-scope lan-only --relay-url https://relay.example.com/mlnk",
          downloadLabel: "下载 Linux 版 dsh-hostd"
        };
      }
      return {
        osKey: "macos",
        label: "macOS",
        shell: "Terminal",
        lanCommand: "./dsh-hostd --direct-scope lan-only",
        enrollCommand:
          "./dsh-hostd enroll --relay-url https://relay.example.com/mlnk --email you@example.com --password-stdin",
        relayCommand: "./dsh-hostd --direct-scope lan-only --relay-url https://relay.example.com/mlnk",
        downloadLabel: "下载 macOS 版 dsh-hostd"
      };
    }

    function buildUiCss() {
      return `
.dml-slot-anchor {
  display: none !important;
  width: 0;
  height: 0;
  overflow: hidden;
  pointer-events: none;
}
.dml-trigger {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex: 0 0 auto;
  gap: 5px;
  height: 30px;
  padding: 0 9px 0 8px;
  border-radius: 8px;
  border: 1px solid var(--dsw-alias-border-l2, var(--border-subtle, rgba(128, 134, 148, 0.24)));
  background: var(--dsw-alias-bg-layer-2, var(--bg-subtle, rgba(128, 134, 148, 0.08)));
  color: var(--dsw-alias-label-secondary, var(--text-secondary, #4b5563));
  font-size: 12px;
  font-weight: 600;
  line-height: 1;
  cursor: pointer;
  white-space: nowrap;
  transition: background 140ms ease, border-color 140ms ease, color 140ms ease, box-shadow 140ms ease;
}
.dml-trigger:hover,
.dml-trigger[aria-expanded="true"] {
  background: var(--dsw-alias-interactive-bg-hover, var(--dsw-alias-state-hover, var(--bg-hover, rgba(128, 134, 148, 0.16))));
  border-color: var(--dsw-alias-border-l1, var(--border-default, rgba(128, 134, 148, 0.38)));
  color: var(--dsw-alias-label-primary, var(--text-primary, #111827));
}
.dml-trigger[data-state="connected"] {
  background: rgba(16, 185, 129, 0.11);
  border-color: rgba(16, 185, 129, 0.34);
  color: #047857;
}
.dml-trigger[data-state="connected"]:hover,
.dml-trigger[data-state="connected"][aria-expanded="true"] {
  background: rgba(16, 185, 129, 0.18);
  border-color: rgba(16, 185, 129, 0.5);
  color: #065f46;
}
.dml-trigger[data-state="lockdown"] {
  background: rgba(239, 68, 68, 0.11);
  border-color: rgba(239, 68, 68, 0.38);
  color: #b91c1c;
}
.dml-trigger[data-state="lockdown"]:hover,
.dml-trigger[data-state="lockdown"][aria-expanded="true"] {
  background: rgba(239, 68, 68, 0.18);
  border-color: rgba(239, 68, 68, 0.55);
  color: #991b1b;
}
.dml-trigger[data-state="offline"] {
  background: rgba(245, 158, 11, 0.09);
  border-color: rgba(245, 158, 11, 0.32);
  color: #b45309;
}
.dml-trigger[data-state="offline"]:hover,
.dml-trigger[data-state="offline"][aria-expanded="true"] {
  background: rgba(245, 158, 11, 0.16);
  border-color: rgba(245, 158, 11, 0.48);
  color: #92400e;
}
.dml-trigger[data-inline="1"] {
  margin-inline-end: 2px;
}
.dml-phone-icon {
  display: block;
  flex: 0 0 auto;
}
.dml-dot {
  width: 6px;
  height: 6px;
  border-radius: 999px;
  flex: 0 0 auto;
  pointer-events: none;
}
.dml-dot[data-state="connected"] {
  background: #10b981;
  box-shadow: 0 0 0 2px rgba(16, 185, 129, 0.25);
}
.dml-dot[data-state="ready"] {
  background: #0ea5e9;
  box-shadow: 0 0 0 2px rgba(14, 165, 233, 0.24);
}
.dml-dot[data-state="offline"] {
  background: #f59e0b;
  box-shadow: 0 0 0 2px rgba(245, 158, 11, 0.24);
}
.dml-dot[data-state="lockdown"] {
  background: #ef4444;
  box-shadow: 0 0 0 2px rgba(239, 68, 68, 0.28);
}
.dml-count-badge {
  font-size: 12px;
  font-weight: 700;
  line-height: 1;
  font-variant-numeric: tabular-nums;
  letter-spacing: -0.02em;
  pointer-events: none;
}
.dml-trigger[data-compact="1"] {
  width: 36px;
  height: 36px;
  padding: 0;
  gap: 0;
  border-radius: 12px;
}
.dml-trigger[data-compact="1"] .dml-dot {
  position: absolute;
  top: 5px;
  right: 5px;
  width: 6px;
  height: 6px;
  box-shadow: 0 0 0 1.5px var(--dsw-alias-bg-base, var(--bg-surface, #ffffff));
}
.dml-trigger[data-compact="1"] .dml-count-badge {
  position: absolute;
  right: 2px;
  bottom: 2px;
  min-width: 13px;
  height: 13px;
  padding: 0 3px;
  border-radius: 999px;
  font-size: 9px;
  line-height: 13px;
  text-align: center;
  color: #ffffff;
  background: #10b981;
  box-shadow: 0 0 0 1.5px var(--dsw-alias-bg-base, var(--bg-surface, #ffffff));
}
.dml-trigger[data-compact="1"] .dml-count-badge[data-state="lockdown"] {
  background: #ef4444;
}
body[data-ds-dark-theme] .dml-trigger[data-state="connected"] {
  background: rgba(16, 185, 129, 0.16);
  border-color: rgba(52, 211, 153, 0.36);
  color: #34d399;
}
body[data-ds-dark-theme] .dml-trigger[data-state="connected"]:hover,
body[data-ds-dark-theme] .dml-trigger[data-state="connected"][aria-expanded="true"] {
  background: rgba(16, 185, 129, 0.24);
  color: #6ee7b7;
}
body[data-ds-dark-theme] .dml-trigger[data-state="lockdown"] {
  background: rgba(239, 68, 68, 0.16);
  border-color: rgba(248, 113, 113, 0.42);
  color: #fca5a5;
}
body[data-ds-dark-theme] .dml-trigger[data-state="offline"] {
  background: rgba(245, 158, 11, 0.15);
  border-color: rgba(251, 191, 36, 0.36);
  color: #fcd34d;
}
body[data-ds-dark-theme] .dml-trigger[data-compact="1"] .dml-dot,
body[data-ds-dark-theme] .dml-trigger[data-compact="1"] .dml-count-badge {
  box-shadow: 0 0 0 1.5px var(--dsw-alias-bg-base, #171a21);
}
@media (prefers-color-scheme: dark) {
  .dml-trigger[data-state="connected"] {
    background: rgba(16, 185, 129, 0.16);
    border-color: rgba(52, 211, 153, 0.36);
    color: #34d399;
  }
  .dml-trigger[data-state="connected"]:hover,
  .dml-trigger[data-state="connected"][aria-expanded="true"] {
    background: rgba(16, 185, 129, 0.24);
    color: #6ee7b7;
  }
  .dml-trigger[data-state="lockdown"] {
    background: rgba(239, 68, 68, 0.16);
    border-color: rgba(248, 113, 113, 0.42);
    color: #fca5a5;
  }
  .dml-trigger[data-state="offline"] {
    background: rgba(245, 158, 11, 0.15);
    border-color: rgba(251, 191, 36, 0.36);
    color: #fcd34d;
  }
  .dml-trigger[data-compact="1"] .dml-dot,
  .dml-trigger[data-compact="1"] .dml-count-badge {
    box-shadow: 0 0 0 1.5px var(--dsw-alias-bg-base, #171a21);
  }
}
.dml-backdrop {
  position: fixed;
  inset: 0;
  z-index: 9999;
  display: flex;
  align-items: flex-end;
  justify-content: flex-start;
  padding: 18px;
  background: rgba(15, 23, 42, 0.32);
  backdrop-filter: blur(4px);
}
.dml-modal {
  width: 390px;
  max-width: calc(100vw - 36px);
  max-height: calc(100vh - 36px);
  overflow: auto;
  border-radius: 14px;
  border: 1px solid var(--dsw-alias-border-l1, var(--border-default, rgba(128, 134, 148, 0.28)));
  background: var(--dsw-alias-bg-layer-1, var(--bg-elevated, var(--bg-surface, #ffffff)));
  color: var(--dsw-alias-label-primary, var(--text-primary, #111827));
  box-shadow: 0 18px 48px rgba(15, 23, 42, 0.28);
  padding: 16px;
  font-size: 12.5px;
  line-height: 1.5;
}
body[data-ds-dark-theme] .dml-modal {
  background: var(--dsw-alias-bg-layer-1, var(--bg-elevated, var(--bg-surface, #171a21)));
  color: var(--dsw-alias-label-primary, var(--text-primary, #e5e7eb));
  border-color: var(--dsw-alias-border-l1, var(--border-default, rgba(255, 255, 255, 0.12)));
}
@media (prefers-color-scheme: dark) {
  .dml-modal {
    background: var(--dsw-alias-bg-layer-1, var(--bg-elevated, var(--bg-surface, #171a21)));
    color: var(--dsw-alias-label-primary, var(--text-primary, #e5e7eb));
    border-color: var(--dsw-alias-border-l1, var(--border-default, rgba(255, 255, 255, 0.12)));
  }
}
.dml-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-bottom: 12px;
}
.dml-title {
  display: flex;
  align-items: center;
  gap: 7px;
  font-size: 13.5px;
  font-weight: 600;
}
.dml-badge {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 500;
}
.dml-badge[data-state="online"] {
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
}
.dml-badge[data-state="offline"] {
  background: rgba(245, 158, 11, 0.16);
  color: #d97706;
}
.dml-badge[data-state="lockdown"] {
  background: rgba(239, 68, 68, 0.16);
  color: #dc2626;
}
@media (prefers-color-scheme: dark) {
  .dml-badge[data-state="online"] { color: #34d399; }
  .dml-badge[data-state="offline"] { color: #fbbf24; }
  .dml-badge[data-state="lockdown"] { color: #f87171; }
}
.dml-close {
  border: none;
  background: transparent;
  color: var(--text-secondary, currentColor);
  width: 26px;
  height: 26px;
  border-radius: 7px;
  cursor: pointer;
  font-size: 16px;
  line-height: 1;
}
.dml-close:hover {
  background: var(--bg-hover, rgba(128, 134, 148, 0.16));
}
.dml-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 8px;
  margin-bottom: 12px;
}
.dml-stat {
  border-radius: 10px;
  padding: 8px 10px;
  background: var(--bg-subtle, rgba(128, 134, 148, 0.08));
  border: 1px solid var(--border-subtle, rgba(128, 134, 148, 0.16));
}
.dml-stat-label {
  font-size: 10.5px;
  color: var(--text-tertiary, #6b7280);
  margin-bottom: 2px;
}
.dml-stat-val {
  font-size: 13px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  word-break: break-all;
}
.dml-section {
  margin-top: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--border-subtle, rgba(128, 134, 148, 0.16));
}
.dml-section-title {
  font-size: 11px;
  font-weight: 600;
  color: var(--text-secondary, #6b7280);
  margin-bottom: 6px;
}
.dml-mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 11.5px;
  word-break: break-all;
}
.dml-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin: 0;
  padding: 0;
  list-style: none;
}
.dml-list-item {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 5px 8px;
  border-radius: 7px;
  background: var(--bg-subtle, rgba(128, 134, 148, 0.07));
}
.dml-empty {
  color: var(--text-tertiary, #6b7280);
  font-size: 11.5px;
}
.dml-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 12px;
}
.dml-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  height: 30px;
  padding: 0 12px;
  border-radius: 8px;
  border: 1px solid var(--border-default, rgba(128, 134, 148, 0.3));
  background: var(--bg-subtle, rgba(128, 134, 148, 0.1));
  color: var(--text-primary, currentColor);
  font-size: 12px;
  font-weight: 500;
  cursor: pointer;
}
.dml-btn:hover:not(:disabled) {
  background: var(--bg-hover, rgba(128, 134, 148, 0.18));
}
.dml-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
.dml-btn-primary {
  background: #0ea5e9;
  border-color: #0284c7;
  color: #ffffff;
}
.dml-btn-primary:hover:not(:disabled) {
  background: #0284c7;
}
.dml-pair-box {
  margin-top: 8px;
  padding: 10px;
  border-radius: 10px;
  background: var(--bg-subtle, rgba(128, 134, 148, 0.09));
  border: 1px solid var(--border-subtle, rgba(128, 134, 148, 0.2));
}
.dml-qr-card {
  display: flex;
  align-items: center;
  justify-content: center;
  width: fit-content;
  margin: 8px auto 10px;
  padding: 10px;
  border-radius: 10px;
  background: #ffffff;
  box-shadow: 0 1px 4px rgba(15, 23, 42, 0.12);
}
.dml-pill {
  display: inline-flex;
  align-items: center;
  padding: 1px 6px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 500;
  white-space: nowrap;
}
.dml-pill-lan {
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
}
.dml-pill-ipv6 {
  background: rgba(20, 184, 166, 0.14);
  color: #0d9488;
}
.dml-pill-mlnk {
  background: rgba(14, 165, 233, 0.14);
  color: #0284c7;
}
.dml-pill-default {
  background: rgba(100, 116, 139, 0.14);
  color: #475569;
}
.dml-pill-deflate {
  background: rgba(99, 102, 241, 0.13);
  color: #4f46e5;
}
@media (prefers-color-scheme: dark) {
  .dml-pill-lan { color: #34d399; }
  .dml-pill-ipv6 { color: #2dd4bf; }
  .dml-pill-mlnk { color: #38bdf8; }
  .dml-pill-default { color: #94a3b8; }
  .dml-pill-deflate { color: #818cf8; }
}
.dml-row-right {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  flex-shrink: 0;
}
.dml-mini-btn {
  height: 22px;
  padding: 0 7px;
  border-radius: 6px;
  border: 1px solid var(--border-subtle, rgba(128, 134, 148, 0.25));
  background: transparent;
  color: var(--text-secondary, #6b7280);
  font-size: 10.5px;
  font-weight: 500;
  cursor: pointer;
  white-space: nowrap;
}
.dml-mini-btn:hover:not(:disabled) {
  background: var(--bg-hover, rgba(128, 134, 148, 0.16));
  color: var(--text-primary, currentColor);
}
.dml-mini-btn-danger {
  border-color: rgba(220, 38, 38, 0.35);
  color: #dc2626;
}
.dml-mini-btn-danger:hover:not(:disabled) {
  background: rgba(220, 38, 38, 0.12);
  color: #b91c1c;
}
@media (prefers-color-scheme: dark) {
  .dml-mini-btn-danger { color: #f87171; border-color: rgba(248, 113, 113, 0.35); }
  .dml-mini-btn-danger:hover:not(:disabled) { background: rgba(248, 113, 113, 0.16); color: #fca5a5; }
}
.dml-err {
  margin-top: 6px;
  font-size: 11.5px;
  color: #dc2626;
}
.dml-chips {
  display: flex;
  flex-wrap: wrap;
  gap: 5px;
  margin-bottom: 8px;
}
.dml-chip {
  display: inline-flex;
  align-items: center;
  padding: 2px 7px;
  border-radius: 999px;
  font-size: 10.5px;
  font-weight: 500;
  background: rgba(16, 185, 129, 0.12);
  color: #059669;
  border: 1px solid rgba(16, 185, 129, 0.22);
}
.dml-chip-muted {
  background: rgba(100, 116, 139, 0.12);
  color: #475569;
  border-color: rgba(100, 116, 139, 0.22);
}
.dml-lockdown-banner {
  padding: 8px 10px;
  border-radius: 8px;
  background: rgba(239, 68, 68, 0.12);
  border: 1px solid rgba(239, 68, 68, 0.35);
  color: #b91c1c;
  font-size: 11.5px;
  font-weight: 500;
  margin-bottom: 8px;
}
.dml-btn-danger {
  background: rgba(239, 68, 68, 0.12);
  border-color: rgba(239, 68, 68, 0.42);
  color: #dc2626;
}
.dml-btn-danger:hover:not(:disabled) {
  background: rgba(239, 68, 68, 0.2);
}
.dml-btn-emerald {
  background: #10b981;
  border-color: #059669;
  color: #ffffff;
}
.dml-btn-emerald:hover:not(:disabled) {
  background: #059669;
}
.dml-audit-scroll {
  max-height: 150px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin: 0;
  padding: 0;
  list-style: none;
}
.dml-audit-item {
  display: flex;
  flex-direction: column;
  gap: 1px;
  padding: 5px 8px;
  border-radius: 7px;
  background: var(--bg-subtle, rgba(128, 134, 148, 0.07));
  font-size: 11px;
}
.dml-audit-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 6px;
}
.dml-audit-meta {
  color: var(--text-tertiary, #6b7280);
  font-size: 10.5px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.dml-audit-warn {
  color: #dc2626;
  font-weight: 600;
}
.dml-onboard {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.dml-onboard-hero {
  padding: 10px 12px;
  border-radius: 10px;
  background: rgba(14, 165, 233, 0.09);
  border: 1px solid rgba(14, 165, 233, 0.24);
}
.dml-onboard-title {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 3px;
}
.dml-onboard-sub {
  font-size: 11.5px;
  color: var(--text-secondary, #4b5563);
  line-height: 1.45;
}
.dml-os-tabs {
  display: inline-flex;
  gap: 4px;
  padding: 3px;
  border-radius: 9px;
  background: var(--bg-subtle, rgba(128, 134, 148, 0.1));
  border: 1px solid var(--border-subtle, rgba(128, 134, 148, 0.18));
  width: fit-content;
}
.dml-os-tab {
  height: 24px;
  padding: 0 10px;
  border-radius: 6px;
  border: none;
  background: transparent;
  color: var(--text-secondary, #6b7280);
  font-size: 11.5px;
  font-weight: 500;
  cursor: pointer;
}
.dml-os-tab[data-active="1"] {
  background: var(--bg-elevated, #ffffff);
  color: var(--text-primary, #111827);
  box-shadow: 0 1px 2px rgba(15, 23, 42, 0.1);
}
.dml-step {
  display: flex;
  gap: 9px;
  padding: 9px 10px;
  border-radius: 10px;
  background: var(--bg-subtle, rgba(128, 134, 148, 0.07));
  border: 1px solid var(--border-subtle, rgba(128, 134, 148, 0.16));
}
.dml-step-num {
  flex: 0 0 20px;
  width: 20px;
  height: 20px;
  border-radius: 999px;
  background: #0ea5e9;
  color: #ffffff;
  font-size: 11px;
  font-weight: 600;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-top: 1px;
}
.dml-step-body {
  flex: 1 1 auto;
  min-width: 0;
}
.dml-step-title {
  font-size: 12px;
  font-weight: 600;
  margin-bottom: 3px;
}
.dml-step-desc {
  font-size: 11.5px;
  color: var(--text-secondary, #6b7280);
  line-height: 1.45;
}
.dml-onboard-link {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  margin-top: 6px;
  padding: 4px 10px;
  border-radius: 7px;
  border: 1px solid rgba(14, 165, 233, 0.35);
  background: rgba(14, 165, 233, 0.1);
  color: #0284c7;
  font-size: 11.5px;
  font-weight: 500;
  text-decoration: none;
}
.dml-onboard-link:hover {
  background: rgba(14, 165, 233, 0.18);
}
.dml-cmd-box {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 6px;
  padding: 6px 8px;
  border-radius: 7px;
  background: rgba(15, 23, 42, 0.06);
  border: 1px solid var(--border-subtle, rgba(128, 134, 148, 0.2));
}
.dml-cmd-text {
  font-family: ui-monospace, SFMono-Regular, Menlo, Monaco, Consolas, monospace;
  font-size: 11px;
  word-break: break-all;
  color: var(--text-primary, #111827);
}
.dml-relay-details {
  margin-top: 6px;
  font-size: 11px;
  color: var(--text-secondary, #6b7280);
}
.dml-relay-details summary {
  cursor: pointer;
  user-select: none;
}
body[data-ds-dark-theme] .dml-chip { color: #34d399; border-color: rgba(52, 211, 153, 0.28); }
body[data-ds-dark-theme] .dml-chip-muted { color: #94a3b8; border-color: rgba(148, 163, 184, 0.28); }
body[data-ds-dark-theme] .dml-lockdown-banner { color: #fca5a5; border-color: rgba(248, 113, 113, 0.42); background: rgba(239, 68, 68, 0.16); }
body[data-ds-dark-theme] .dml-btn-danger { color: #f87171; border-color: rgba(248, 113, 113, 0.45); background: rgba(239, 68, 68, 0.16); }
body[data-ds-dark-theme] .dml-btn-danger:hover:not(:disabled) { background: rgba(239, 68, 68, 0.26); }
body[data-ds-dark-theme] .dml-audit-warn { color: #f87171; }
body[data-ds-dark-theme] .dml-onboard-hero { background: rgba(14, 165, 233, 0.12); border-color: rgba(56, 189, 248, 0.28); }
body[data-ds-dark-theme] .dml-onboard-sub,
body[data-ds-dark-theme] .dml-step-desc,
body[data-ds-dark-theme] .dml-relay-details { color: #9ca3af; }
body[data-ds-dark-theme] .dml-os-tab[data-active="1"] { background: rgba(255, 255, 255, 0.12); color: #f3f4f6; }
body[data-ds-dark-theme] .dml-onboard-link { color: #38bdf8; border-color: rgba(56, 189, 248, 0.36); background: rgba(14, 165, 233, 0.14); }
body[data-ds-dark-theme] .dml-cmd-box { background: rgba(0, 0, 0, 0.28); }
body[data-ds-dark-theme] .dml-cmd-text { color: #e5e7eb; }
@media (prefers-color-scheme: dark) {
  .dml-chip { color: #34d399; border-color: rgba(52, 211, 153, 0.28); }
  .dml-chip-muted { color: #94a3b8; border-color: rgba(148, 163, 184, 0.28); }
  .dml-lockdown-banner { color: #fca5a5; border-color: rgba(248, 113, 113, 0.42); background: rgba(239, 68, 68, 0.16); }
  .dml-btn-danger { color: #f87171; border-color: rgba(248, 113, 113, 0.45); background: rgba(239, 68, 68, 0.16); }
  .dml-btn-danger:hover:not(:disabled) { background: rgba(239, 68, 68, 0.26); }
  .dml-audit-warn { color: #f87171; }
  .dml-onboard-hero { background: rgba(14, 165, 233, 0.12); border-color: rgba(56, 189, 248, 0.28); }
  .dml-onboard-sub, .dml-step-desc, .dml-relay-details { color: #9ca3af; }
  .dml-os-tab[data-active="1"] { background: rgba(255, 255, 255, 0.12); color: #f3f4f6; }
  .dml-onboard-link { color: #38bdf8; border-color: rgba(56, 189, 248, 0.36); background: rgba(14, 165, 233, 0.14); }
  .dml-cmd-box { background: rgba(0, 0, 0, 0.28); }
  .dml-cmd-text { color: #e5e7eb; }
}
`;
    }

    function ensureStyleElement() {
      if (typeof document === "undefined") return;
      if (document.getElementById(STYLE_ID)) return;
      const el = document.createElement("style");
      el.id = STYLE_ID;
      el.textContent = buildUiCss();
      document.head?.appendChild(el);
    }

    function removeStyleElement() {
      if (typeof document === "undefined") return;
      document.getElementById(STYLE_ID)?.remove();
    }

    /** Crisp 16x16 pixel-aligned smartphone + link signal glyph for 1x/2x DPI displays. */
    function createMobileLinkGlyph(h, state = "ready", size = 16) {
      const children = [
        h("rect", {
          x: "2.25",
          y: "1.75",
          width: "8.5",
          height: "12.5",
          rx: "2"
        }),
        h("line", { x1: "5.25", y1: "11.75", x2: "7.75", y2: "11.75" })
      ];
      if (state === "connected") {
        children.push(
          h("path", { d: "M12.5 5.4a2.9 2.9 0 0 1 0 3.6" }),
          h("path", { d: "M14.3 3.7a5.1 5.1 0 0 1 0 7" })
        );
      } else if (state === "ready") {
        children.push(h("path", { d: "M12.75 5.6a2.7 2.7 0 0 1 0 3.3", opacity: "0.75" }));
      } else if (state === "offline") {
        children.push(h("line", { x1: "1.75", y1: "14.25", x2: "14.25", y2: "1.75" }));
      } else if (state === "lockdown") {
        children.push(
          h("line", { x1: "13.5", y1: "4.25", x2: "13.5", y2: "8.5" }),
          h("circle", { cx: "13.5", cy: "11", r: "0.6", fill: "currentColor", stroke: "none" })
        );
      }
      return h(
        "svg",
        {
          className: "dml-phone-icon",
          width: size,
          height: size,
          viewBox: "0 0 16 16",
          fill: "none",
          stroke: "currentColor",
          strokeWidth: 1.5,
          strokeLinecap: "round",
          strokeLinejoin: "round",
          "aria-hidden": "true"
        },
        ...children
      );
    }

    function createLinkIcon(h, size = 16) {
      return h(
        "svg",
        {
          width: size,
          height: size,
          viewBox: "0 0 24 24",
          fill: "none",
          stroke: "currentColor",
          strokeWidth: 1.9,
          strokeLinecap: "round",
          strokeLinejoin: "round",
          "aria-hidden": "true"
        },
        h("path", { d: "M10 13a5 5 0 0 0 7.07 0l2.12-2.12a5 5 0 1 0-7.07-7.07L11 4.93" }),
        h("path", { d: "M14 11a5 5 0 0 0-7.07 0l-2.12 2.12a5 5 0 0 0 7.07 7.07L13 19.07" })
      );
    }

    function findSidebarFootArea(anchorEl, doc) {
      const targetDoc = anchorEl?.ownerDocument || doc || (typeof document !== "undefined" ? document : null);
      let cur = anchorEl?.parentElement || null;
      for (let i = 0; i < 6 && cur; i += 1) {
        if (cur.querySelector?.('[data-slot="sidebar.settings"]')) {
          return cur;
        }
        const next = cur.nextElementSibling;
        if (
          next &&
          next.querySelector?.('button[aria-haspopup="menu"], button[aria-haspopup="dialog"], [data-slot="settings.launcher"]')
        ) {
          return cur.parentElement || cur;
        }
        cur = cur.parentElement;
      }
      const settingsSlot = targetDoc?.querySelector?.('[data-slot="sidebar.settings"]');
      return settingsSlot?.parentElement?.parentElement || settingsSlot?.parentElement || settingsSlot || null;
    }

    function findAccountTriggerRow(anchorEl, doc) {
      const targetDoc = anchorEl?.ownerDocument || doc || (typeof document !== "undefined" ? document : null);
      if (!targetDoc || typeof targetDoc.querySelector !== "function") return null;

      let settingsArea = null;
      let cur = anchorEl?.parentElement || null;
      for (let i = 0; i < 6 && cur; i += 1) {
        const slot = cur.querySelector?.('[data-slot="sidebar.settings"]');
        if (slot) {
          settingsArea = slot;
          break;
        }
        const next = cur.nextElementSibling;
        if (
          next &&
          next.querySelector?.('button[aria-haspopup="menu"], button[aria-haspopup="dialog"], [data-slot="settings.launcher"]')
        ) {
          settingsArea = next;
          break;
        }
        cur = cur.parentElement;
      }
      if (!settingsArea) {
        settingsArea = targetDoc.querySelector('[data-slot="sidebar.settings"]');
      }
      if (!settingsArea) return null;

      const isFlexVisibleRow = (el) => {
        if (!el || el.hidden) return false;
        const st = targetDoc.defaultView?.getComputedStyle?.(el);
        if (!st) return true;
        return (st.display === "flex" || st.display === "inline-flex") && st.height !== "0px";
      };

      const launcher = settingsArea.querySelector?.('[data-slot="settings.launcher"]');
      if (launcher?.parentElement && launcher.parentElement !== settingsArea && isFlexVisibleRow(launcher.parentElement)) {
        return launcher.parentElement;
      }

      const triggerBtn = settingsArea.querySelector?.(
        'button[aria-haspopup="menu"], button[aria-haspopup="dialog"], button'
      );
      if (!triggerBtn) return null;
      let bestRow = null;
      let node = triggerBtn.parentElement;
      while (node && node !== settingsArea) {
        if (!node.hasAttribute?.("data-slot") && isFlexVisibleRow(node)) {
          bestRow = node;
        }
        node = node.parentElement;
      }
      return bestRow;
    }

    function resolvePluginUrl(apiPath) {
      if (typeof document !== "undefined" && typeof document.baseURI === "string" && document.baseURI) {
        try {
          const base = new URL(document.baseURI);
          if (base.protocol === "http:" || base.protocol === "https:") {
            const rel = String(apiPath || "").replace(/^\/+/, "");
            return new URL(rel, base).toString();
          }
        } catch {}
      }
      return apiPath;
    }

    async function fetchJson(url, options = undefined) {
      const resp = await fetch(resolvePluginUrl(url), {
        credentials: "same-origin",
        cache: "no-store",
        ...(options || {})
      });
      const data = await resp.json().catch(() => null);
      if (!resp.ok || !data) {
        const msg = data?.error || `HTTP ${resp.status}`;
        throw new Error(typeof msg === "string" ? msg : String(msg));
      }
      return data;
    }

    function normalizePairingUri(rawUri) {
      const uri = String(rawUri || "").trim();
      if (!uri || !/^dshmuscle:\/\/pair\?/i.test(uri)) return uri;
      try {
        const qIdx = uri.indexOf("?");
        const prefix = uri.slice(0, qIdx + 1);
        const params = new URLSearchParams(uri.slice(qIdx + 1));
        const server = params.get("server");
        if (!server) return uri;
        const parsed = new URL(server.trim());
        const trimmedPath = parsed.pathname.replace(/\/+$/, "");
        if (trimmedPath === "/mlnk" && !parsed.search && !parsed.hash) {
          params.set("server", parsed.origin);
          return `${prefix}${params.toString()}`;
        }
        return uri;
      } catch {
        return uri;
      }
    }

    function dotStateFromStatus(status) {
      if (!status?.ipcConnected) return "offline";
      if (status?.lockdown === true) return "lockdown";
      return Number(status.connectedSessions || 0) > 0 ? "connected" : "ready";
    }

    const AUDIT_EVENT_LABELS = {
      "handshake.ok": "设备接入",
      "handshake.denied": "拦截未授权",
      "rate_limit.banned": "来源拉黑",
      "quic.punch.opened": "发起 QUIC 穿墙",
      "quic.punch.connected": "QUIC 穿墙成功",
      "blob.download": "文件下载",
      "blob.upload": "文件上传",
      "blob.denied_sensitive": "拦截敏感目录",
      "rescue.pty.open": "开启应急终端",
      "peer.revoked": "设备解绑",
      "lockdown.enabled": "开启熔断",
      "lockdown.disabled": "解除熔断"
    };

    const AUDIT_WARN_EVENTS = new Set([
      "handshake.denied",
      "rate_limit.banned",
      "blob.denied_sensitive",
      "lockdown.enabled"
    ]);

    function auditEventLabel(eventCode) {
      const key = String(eventCode || "").trim();
      return AUDIT_EVENT_LABELS[key] || key || "未知事件";
    }

    function formatAuditTime(tsMs) {
      const n = Number(tsMs);
      if (!Number.isFinite(n) || n <= 0) return "--:--:--";
      const d = new Date(n);
      const pad = (v) => String(v).padStart(2, "0");
      return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`;
    }

    function routeMeta(route) {
      const r = String(route || "").trim().toLowerCase();
      if (r === "direct_quic_ipv6") {
        return { label: "QUIC IPv6 穿墙", className: "dml-pill dml-pill-ipv6" };
      }
      if (r === "direct_quic_lan") {
        return { label: "QUIC 局域网", className: "dml-pill dml-pill-lan" };
      }
      if (r === "direct_lan" || r === "lan" || r === "direct") {
        return { label: "局域网直连", className: "dml-pill dml-pill-lan" };
      }
      if (r === "direct_ipv6") {
        return { label: "IPv6 直连", className: "dml-pill dml-pill-ipv6" };
      }
      if (r === "relay_mlnk") {
        return { label: "纯二进制中转", className: "dml-pill dml-pill-mlnk" };
      }
      return { label: r || "中转", className: "dml-pill dml-pill-default" };
    }

    // ---- Zero-dependency ISO/IEC 18004 QR Code encoder (Byte mode, EC Level L, Versions 1..14) ----
    const QR_EC_L = [
      null,
      { ec: 7, g: [[1, 19]] },
      { ec: 10, g: [[1, 34]] },
      { ec: 15, g: [[1, 55]] },
      { ec: 20, g: [[1, 80]] },
      { ec: 26, g: [[1, 108]] },
      { ec: 18, g: [[2, 68]] },
      { ec: 20, g: [[2, 78]] },
      { ec: 24, g: [[2, 97]] },
      { ec: 30, g: [[2, 116]] },
      { ec: 18, g: [[2, 68], [2, 69]] },
      { ec: 20, g: [[4, 81]] },
      { ec: 24, g: [[2, 92], [2, 93]] },
      { ec: 26, g: [[4, 107]] },
      { ec: 30, g: [[3, 115], [1, 116]] }
    ];

    const QR_ALIGN = [
      null,
      [],
      [6, 18],
      [6, 22],
      [6, 26],
      [6, 30],
      [6, 34],
      [6, 22, 38],
      [6, 24, 42],
      [6, 26, 46],
      [6, 28, 50],
      [6, 30, 54],
      [6, 32, 58],
      [6, 34, 62],
      [6, 26, 46, 66]
    ];

    const GF_EXP = new Uint8Array(512);
    const GF_LOG = new Uint8Array(256);
    {
      let x = 1;
      for (let i = 0; i < 255; i++) {
        GF_EXP[i] = x;
        GF_LOG[x] = i;
        x <<= 1;
        if (x & 0x100) x ^= 0x11d;
      }
      for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255];
    }

    function gfMul(a, b) {
      return a === 0 || b === 0 ? 0 : GF_EXP[GF_LOG[a] + GF_LOG[b]];
    }

    function rsGeneratorPoly(degree) {
      let poly = new Uint8Array([1]);
      for (let i = 0; i < degree; i++) {
        const next = new Uint8Array(poly.length + 1);
        const factor = GF_EXP[i];
        for (let j = 0; j < poly.length; j++) {
          next[j] ^= poly[j];
          next[j + 1] ^= gfMul(poly[j], factor);
        }
        poly = next;
      }
      return poly;
    }

    function rsEncode(data, ecCount) {
      const gen = rsGeneratorPoly(ecCount);
      const msg = new Uint8Array(data.length + ecCount);
      msg.set(data, 0);
      for (let i = 0; i < data.length; i++) {
        const lead = msg[i];
        if (lead === 0) continue;
        for (let j = 1; j < gen.length; j++) {
          msg[i + j] ^= gfMul(gen[j], lead);
        }
      }
      return msg.slice(data.length);
    }

    function encodeUtf8Bytes(text) {
      const str = String(text ?? "");
      if (typeof TextEncoder !== "undefined") {
        return new TextEncoder().encode(str);
      }
      const out = [];
      for (let i = 0; i < str.length; i++) {
        let code = str.charCodeAt(i);
        if (code >= 0xd800 && code <= 0xdbff && i + 1 < str.length) {
          const next = str.charCodeAt(i + 1);
          if (next >= 0xdc00 && next <= 0xdfff) {
            code = 0x10000 + ((code - 0xd800) << 10) + (next - 0xdc00);
            i += 1;
          }
        }
        if (code < 0x80) {
          out.push(code);
        } else if (code < 0x800) {
          out.push(0xc0 | (code >> 6), 0x80 | (code & 0x3f));
        } else if (code < 0x10000) {
          out.push(0xe0 | (code >> 12), 0x80 | ((code >> 6) & 0x3f), 0x80 | (code & 0x3f));
        } else {
          out.push(
            0xf0 | (code >> 18),
            0x80 | ((code >> 12) & 0x3f),
            0x80 | ((code >> 6) & 0x3f),
            0x80 | (code & 0x3f)
          );
        }
      }
      return new Uint8Array(out);
    }

    function totalDataCodewordsForVersion(v) {
      let sum = 0;
      for (const [count, size] of QR_EC_L[v].g) sum += count * size;
      return sum;
    }

    function chooseQrVersion(byteLen) {
      for (let v = 1; v <= 14; v++) {
        const countBits = v <= 9 ? 8 : 16;
        const neededBits = 4 + countBits + byteLen * 8;
        if (neededBits <= totalDataCodewordsForVersion(v) * 8) return v;
      }
      throw new Error(`QR payload too large (${byteLen} bytes > 458 bytes)`);
    }

    function buildQrCodewords(bytes, version) {
      const spec = QR_EC_L[version];
      const totalData = totalDataCodewordsForVersion(version);
      const countBits = version <= 9 ? 8 : 16;
      const bits = [];
      const pushBits = (val, len) => {
        for (let i = len - 1; i >= 0; i--) bits.push((val >>> i) & 1);
      };
      // Byte mode indicator: 0100
      pushBits(0b0100, 4);
      pushBits(bytes.length, countBits);
      for (let i = 0; i < bytes.length; i++) pushBits(bytes[i], 8);
      // Terminator (up to 4 zero bits)
      const maxBits = totalData * 8;
      const termLen = Math.min(4, maxBits - bits.length);
      for (let i = 0; i < termLen; i++) bits.push(0);
      // Align to byte boundary
      while (bits.length % 8 !== 0) bits.push(0);
      const dataBytes = new Uint8Array(totalData);
      const packedLen = bits.length / 8;
      for (let i = 0; i < packedLen; i++) {
        let b = 0;
        for (let j = 0; j < 8; j++) b = (b << 1) | bits[i * 8 + j];
        dataBytes[i] = b;
      }
      // Pad codewords 0xEC, 0x11
      let padToggle = 0;
      for (let i = packedLen; i < totalData; i++) {
        dataBytes[i] = padToggle === 0 ? 0xec : 0x11;
        padToggle ^= 1;
      }

      const dataBlocks = [];
      const ecBlocks = [];
      let offset = 0;
      let maxDataLen = 0;
      for (const [count, size] of spec.g) {
        for (let i = 0; i < count; i++) {
          const blk = dataBytes.slice(offset, offset + size);
          offset += size;
          dataBlocks.push(blk);
          ecBlocks.push(rsEncode(blk, spec.ec));
          if (size > maxDataLen) maxDataLen = size;
        }
      }

      const out = [];
      for (let i = 0; i < maxDataLen; i++) {
        for (let b = 0; b < dataBlocks.length; b++) {
          if (i < dataBlocks[b].length) out.push(dataBlocks[b][i]);
        }
      }
      for (let i = 0; i < spec.ec; i++) {
        for (let b = 0; b < ecBlocks.length; b++) {
          out.push(ecBlocks[b][i]);
        }
      }
      return out;
    }

    function computeBchFormatInfo(maskId) {
      // EC Level L = 01 (2 bits)
      const data = (0b01 << 3) | (maskId & 7);
      let rem = data << 10;
      for (let i = 14; i >= 10; i--) {
        if ((rem >>> i) & 1) rem ^= 0x537 << (i - 10);
      }
      return ((data << 10) | rem) ^ 0x5412;
    }

    function computeBchVersionInfo(version) {
      let rem = version << 12;
      for (let i = 17; i >= 12; i--) {
        if ((rem >>> i) & 1) rem ^= 0x1f25 << (i - 12);
      }
      return (version << 12) | rem;
    }

    function maskMatches(maskId, r, c) {
      switch (maskId) {
        case 0: return (r + c) % 2 === 0;
        case 1: return r % 2 === 0;
        case 2: return c % 3 === 0;
        case 3: return (r + c) % 3 === 0;
        case 4: return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
        case 5: return ((r * c) % 2) + ((r * c) % 3) === 0;
        case 6: return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
        case 7: return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
        default: return false;
      }
    }

    function createQrBaseMatrix(version) {
      const size = version * 4 + 17;
      const modules = Array.from({ length: size }, () => Array(size).fill(false));
      const isFunc = Array.from({ length: size }, () => Array(size).fill(false));

      const setFunc = (r, c, val) => {
        if (r < 0 || c < 0 || r >= size || c >= size) return;
        modules[r][c] = Boolean(val);
        isFunc[r][c] = true;
      };

      const drawFinder = (top, left) => {
        for (let dy = -1; dy <= 7; dy++) {
          for (let dx = -1; dx <= 7; dx++) {
            const r = top + dy;
            const c = left + dx;
            if (r < 0 || c < 0 || r >= size || c >= size) continue;
            const inOuter = dy >= 0 && dy <= 6 && dx >= 0 && dx <= 6;
            const dark =
              inOuter &&
              (dy === 0 ||
                dy === 6 ||
                dx === 0 ||
                dx === 6 ||
                (dy >= 2 && dy <= 4 && dx >= 2 && dx <= 4));
            setFunc(r, c, dark);
          }
        }
      };

      drawFinder(0, 0);
      drawFinder(0, size - 7);
      drawFinder(size - 7, 0);

      // Timing patterns
      for (let i = 8; i < size - 8; i++) {
        const dark = i % 2 === 0;
        setFunc(6, i, dark);
        setFunc(i, 6, dark);
      }

      // Alignment patterns
      const coords = QR_ALIGN[version];
      for (let i = 0; i < coords.length; i++) {
        for (let j = 0; j < coords.length; j++) {
          const isTopLeft = i === 0 && j === 0;
          const isTopRight = i === 0 && j === coords.length - 1;
          const isBottomLeft = i === coords.length - 1 && j === 0;
          if (isTopLeft || isTopRight || isBottomLeft) continue;
          const cy = coords[i];
          const cx = coords[j];
          for (let dy = -2; dy <= 2; dy++) {
            for (let dx = -2; dx <= 2; dx++) {
              const dist = Math.max(Math.abs(dy), Math.abs(dx));
              setFunc(cy + dy, cx + dx, dist !== 1);
            }
          }
        }
      }

      // Dark module
      setFunc(4 * version + 9, 8, true);

      // Reserve format info cells
      for (let i = 0; i <= 8; i++) {
        if (i !== 6) {
          setFunc(8, i, false);
          setFunc(i, 8, false);
        }
      }
      for (let i = 0; i < 8; i++) {
        setFunc(8, size - 1 - i, false);
      }
      for (let i = 0; i < 7; i++) {
        setFunc(size - 1 - i, 8, false);
      }

      // Version info (v7..v14)
      if (version >= 7) {
        const verBits = computeBchVersionInfo(version);
        for (let i = 0; i < 18; i++) {
          const dark = ((verBits >>> i) & 1) === 1;
          const a = size - 11 + (i % 3);
          const b = Math.floor(i / 3);
          setFunc(b, a, dark);
          setFunc(a, b, dark);
        }
      }

      return { size, modules, isFunc };
    }

    function applyFormatBits(modules, size, maskId) {
      const fmt = computeBchFormatInfo(maskId);
      const bit = (i) => ((fmt >>> i) & 1) === 1;
      // Vertical top-left (bit 0 at top row 0 down to bit 5 at row 5, skip timing row 6, bit 6..8 around corner)
      for (let i = 0; i <= 5; i++) modules[i][8] = bit(i);
      modules[7][8] = bit(6);
      modules[8][8] = bit(7);
      modules[8][7] = bit(8);
      for (let i = 9; i < 15; i++) modules[8][14 - i] = bit(i);

      // Copy 2: horizontal top-right (bit 0 at right col size-1 .. bit 7 at size-8)
      // and vertical bottom-left (bit 8 at size-7 .. bit 14 at size-1)
      for (let i = 0; i < 8; i++) modules[8][size - 1 - i] = bit(i);
      for (let i = 8; i < 15; i++) modules[size - 15 + i][8] = bit(i);
      modules[4 * ((size - 17) / 4) + 9][8] = true;
    }

    function scoreQrMask(modules, size) {
      let penalty = 0;
      // Rule 1: 5+ consecutive modules in row or column
      for (let r = 0; r < size; r++) {
        let runColor = modules[r][0];
        let runLen = 1;
        for (let c = 1; c < size; c++) {
          if (modules[r][c] === runColor) {
            runLen += 1;
          } else {
            if (runLen >= 5) penalty += 3 + (runLen - 5);
            runColor = modules[r][c];
            runLen = 1;
          }
        }
        if (runLen >= 5) penalty += 3 + (runLen - 5);
      }
      for (let c = 0; c < size; c++) {
        let runColor = modules[0][c];
        let runLen = 1;
        for (let r = 1; r < size; r++) {
          if (modules[r][c] === runColor) {
            runLen += 1;
          } else {
            if (runLen >= 5) penalty += 3 + (runLen - 5);
            runColor = modules[r][c];
            runLen = 1;
          }
        }
        if (runLen >= 5) penalty += 3 + (runLen - 5);
      }
      // Rule 2: 2x2 blocks of same color
      for (let r = 0; r < size - 1; r++) {
        for (let c = 0; c < size - 1; c++) {
          const v = modules[r][c];
          if (v === modules[r][c + 1] && v === modules[r + 1][c] && v === modules[r + 1][c + 1]) {
            penalty += 3;
          }
        }
      }
      // Rule 3: finder-like patterns
      const matchesFinder = (get, i) => {
        const p1 =
          get(i) && !get(i + 1) && get(i + 2) && get(i + 3) && get(i + 4) && !get(i + 5) && get(i + 6) &&
          !get(i + 7) && !get(i + 8) && !get(i + 9) && !get(i + 10);
        const p2 =
          !get(i) && !get(i + 1) && !get(i + 2) && !get(i + 3) &&
          get(i + 4) && !get(i + 5) && get(i + 6) && get(i + 7) && get(i + 8) && !get(i + 9) && get(i + 10);
        return p1 || p2;
      };
      for (let r = 0; r < size; r++) {
        const row = modules[r];
        const get = (idx) => row[idx];
        for (let c = 0; c <= size - 11; c++) {
          if (matchesFinder(get, c)) penalty += 40;
        }
      }
      for (let c = 0; c < size; c++) {
        const get = (idx) => modules[idx][c];
        for (let r = 0; r <= size - 11; r++) {
          if (matchesFinder(get, r)) penalty += 40;
        }
      }
      // Rule 4: dark/light balance
      let darkCount = 0;
      for (let r = 0; r < size; r++) {
        for (let c = 0; c < size; c++) {
          if (modules[r][c]) darkCount += 1;
        }
      }
      const total = size * size;
      const k = Math.floor(Math.abs((darkCount * 100) / total - 50) / 5);
      penalty += k * 10;
      return penalty;
    }

    function encodeQrMatrix(text) {
      const bytes = encodeUtf8Bytes(text);
      const version = chooseQrVersion(bytes.length);
      const codewords = buildQrCodewords(bytes, version);
      const { size, modules, isFunc } = createQrBaseMatrix(version);

      // Place data bits in zig-zag 2-column strips from right to left
      const totalBits = codewords.length * 8;
      let bitIdx = 0;
      let upward = true;
      for (let right = size - 1; right >= 1; right -= 2) {
        if (right === 6) right = 5;
        for (let step = 0; step < size; step++) {
          const r = upward ? size - 1 - step : step;
          for (let colOff = 0; colOff < 2; colOff++) {
            const c = right - colOff;
            if (isFunc[r][c]) continue;
            if (bitIdx < totalBits) {
              const byte = codewords[bitIdx >>> 3];
              modules[r][c] = ((byte >>> (7 - (bitIdx & 7))) & 1) === 1;
              bitIdx += 1;
            } else {
              modules[r][c] = false;
            }
          }
        }
        upward = !upward;
      }

      let bestMask = 0;
      let bestScore = Infinity;
      let bestMatrix = null;
      for (let maskId = 0; maskId < 8; maskId++) {
        const candidate = modules.map((row) => row.slice());
        for (let r = 0; r < size; r++) {
          for (let c = 0; c < size; c++) {
            if (!isFunc[r][c] && maskMatches(maskId, r, c)) {
              candidate[r][c] = !candidate[r][c];
            }
          }
        }
        applyFormatBits(candidate, size, maskId);
        const s = scoreQrMask(candidate, size);
        if (s < bestScore) {
          bestScore = s;
          bestMask = maskId;
          bestMatrix = candidate;
        }
      }
      void bestMask;
      return bestMatrix;
    }

    function buildQrSvgPath(matrix, quiet = 4) {
      const n = matrix.length;
      const parts = [];
      for (let r = 0; r < n; r++) {
        let c = 0;
        while (c < n) {
          if (!matrix[r][c]) {
            c += 1;
            continue;
          }
          const start = c;
          while (c < n && matrix[r][c]) c += 1;
          const width = c - start;
          parts.push(`M${start + quiet},${r + quiet}h${width}v1h-${width}z`);
        }
      }
      return parts.join("");
    }

    function renderQrSvg(text, sizePx = 188) {
      const quiet = 4;
      const matrix = encodeQrMatrix(text);
      const dim = matrix.length + quiet * 2;
      const d = buildQrSvgPath(matrix, quiet);
      const px = Number.isFinite(sizePx) && sizePx > 0 ? Math.round(sizePx) : 188;
      return `<svg xmlns="http://www.w3.org/2000/svg" width="${px}" height="${px}" viewBox="0 0 ${dim} ${dim}" shape-rendering="crispEdges"><rect width="${dim}" height="${dim}" fill="#fff"/><path d="${d}" fill="#000"/></svg>`;
    }

    function createQrReactElement(h, text, sizePx = 188) {
      try {
        const quiet = 4;
        const matrix = encodeQrMatrix(text);
        const dim = matrix.length + quiet * 2;
        const d = buildQrSvgPath(matrix, quiet);
        return h(
          "svg",
          {
            xmlns: "http://www.w3.org/2000/svg",
            width: sizePx,
            height: sizePx,
            viewBox: `0 0 ${dim} ${dim}`,
            shapeRendering: "crispEdges",
            role: "img",
            "aria-label": "配对二维码"
          },
          h("rect", { width: dim, height: dim, fill: "#ffffff" }),
          h("path", { d, fill: "#000000" })
        );
      } catch {
        return null;
      }
    }

    function apply(ctx) {
      let disposed = false;
      let disposeSlot = null;

      const install = () => {
        ensureStyleElement();

        const React = require("react");
        let createPortal = null;
        try {
          const ReactDOM = require("react-dom");
          if (typeof ReactDOM?.createPortal === "function") {
            createPortal = ReactDOM.createPortal;
          }
        } catch {}
        const h = React.createElement;

        function MuscleLinkFooterBadge(props) {
          const wide = props?.wide !== false;
          const [open, setOpen] = React.useState(false);
          const openRef = React.useRef(false);
          openRef.current = open;
          const [status, setStatus] = React.useState(null);
          const [peers, setPeers] = React.useState([]);
          const [auditEntries, setAuditEntries] = React.useState([]);
          const [pairInfo, setPairInfo] = React.useState(null);
          const [pairBusy, setPairBusy] = React.useState(false);
          const [copied, setCopied] = React.useState(false);
          const [errorText, setErrorText] = React.useState("");
          const [confirmRevokeId, setConfirmRevokeId] = React.useState(null);
          const [revokeBusyId, setRevokeBusyId] = React.useState(null);
          const [confirmLockdown, setConfirmLockdown] = React.useState(false);
          const [lockdownBusy, setLockdownBusy] = React.useState(false);
          const [selectedOs, setSelectedOs] = React.useState(() =>
            detectHostOs(typeof navigator !== "undefined" ? navigator : null)
          );
          const [cmdCopied, setCmdCopied] = React.useState(false);
          const [relayCmdCopied, setRelayCmdCopied] = React.useState(false);
          const [recheckBusy, setRecheckBusy] = React.useState(false);
          const [statusError, setStatusError] = React.useState("");
          const [accountRowTarget, setAccountRowTarget] = React.useState(null);
          const anchorRef = React.useRef(null);
          const statusSeqRef = React.useRef(0);
          const copyTimersRef = React.useRef(new Map());

          React.useEffect(() => {
            if (!wide || !createPortal || typeof document === "undefined") {
              setAccountRowTarget(null);
              return undefined;
            }
            const syncTarget = () => {
              const found = findAccountTriggerRow(anchorRef.current, document);
              setAccountRowTarget((prev) => (prev === found ? prev : found));
            };
            syncTarget();
            const obsRoot = findSidebarFootArea(anchorRef.current, document);
            if (!obsRoot || typeof MutationObserver === "undefined") return undefined;
            const observer = new MutationObserver(() => syncTarget());
            observer.observe(obsRoot, { childList: true, subtree: true });
            return () => observer.disconnect();
          }, [wide]);

          const loadPeers = React.useCallback(async () => {
            try {
              const data = await fetchJson("/plugins/muscle-link/peers");
              if (Array.isArray(data?.peers)) {
                setPeers(data.peers);
              }
            } catch {
              // Keep last known peers instead of wiping the list on transient errors.
            }
          }, []);

          const loadAudit = React.useCallback(async () => {
            try {
              const data = await fetchJson("/plugins/muscle-link/audit?limit=12");
              if (Array.isArray(data?.entries)) {
                setAuditEntries(data.entries);
              }
            } catch {
              // Keep last known audit entries on transient errors.
            }
          }, []);

          const loadStatus = React.useCallback(async () => {
            const seq = ++statusSeqRef.current;
            try {
              const data = await fetchJson("/plugins/muscle-link/status");
              if (seq !== statusSeqRef.current) return;
              setStatus(data);
              setStatusError("");
              if (!data?.ipcConnected || data?.lockdown === true) {
                setPairInfo(null);
              }
              if (openRef.current && data?.ipcConnected) {
                void loadPeers();
                void loadAudit();
              }
            } catch (err) {
              if (seq !== statusSeqRef.current) return;
              setStatus((prev) => ({
                ...(prev || {}),
                ok: false,
                ipcConnected: false,
                connectedSessions: 0,
                activeSessions: [],
                lockdown: false
              }));
              setPairInfo(null);
              if (openRef.current) setStatusError(String(err?.message || err));
            }
          }, [loadPeers, loadAudit]);

          React.useEffect(() => {
            return () => {
              for (const t of copyTimersRef.current.values()) {
                clearTimeout(t);
              }
              copyTimersRef.current.clear();
            };
          }, []);

          React.useEffect(() => {
            void loadStatus();
            const timer = setInterval(() => {
              if (typeof document === "undefined" || document.visibilityState === "visible") {
                void loadStatus();
              }
            }, POLL_INTERVAL_MS);
            const onFocus = () => {
              void loadStatus();
            };
            const onVisibility = () => {
              if (document.visibilityState === "visible") {
                void loadStatus();
              }
            };
            if (typeof window !== "undefined") {
              window.addEventListener("focus", onFocus);
            }
            if (typeof document !== "undefined") {
              document.addEventListener("visibilitychange", onVisibility);
            }
            return () => {
              clearInterval(timer);
              if (typeof window !== "undefined") {
                window.removeEventListener("focus", onFocus);
              }
              if (typeof document !== "undefined") {
                document.removeEventListener("visibilitychange", onVisibility);
              }
            };
          }, [loadStatus]);

          React.useEffect(() => {
            if (!open) {
              setPairInfo(null);
              setConfirmRevokeId(null);
              setConfirmLockdown(false);
              setErrorText("");
              setStatusError("");
              return undefined;
            }
            void loadStatus();
            void loadPeers();
            void loadAudit();
            const onKeyDown = (e) => {
              if (e.key === "Escape") setOpen(false);
            };
            if (typeof window !== "undefined") {
              window.addEventListener("keydown", onKeyDown);
            }
            return () => {
              if (typeof window !== "undefined") {
                window.removeEventListener("keydown", onKeyDown);
              }
            };
          }, [open, loadStatus, loadPeers, loadAudit]);

          const handleCreatePair = async () => {
            setPairBusy(true);
            setCopied(false);
            setErrorText("");
            try {
              const res = await fetchJson("/plugins/muscle-link/pair", { method: "POST" });
              setPairInfo(res && typeof res === "object" ? { ...res, uri: normalizePairingUri(res.uri || "") } : res);
            } catch (err) {
              setErrorText(String(err?.message || err));
            } finally {
              setPairBusy(false);
            }
          };

          const handleCopyText = async (text, setter, timerKey = "default") => {
            if (!text) return;
            try {
              await navigator.clipboard.writeText(text);
              setter(true);
              const prevTimer = copyTimersRef.current.get(timerKey);
              if (prevTimer) clearTimeout(prevTimer);
              const nextTimer = setTimeout(() => {
                copyTimersRef.current.delete(timerKey);
                setter(false);
              }, 1800);
              copyTimersRef.current.set(timerKey, nextTimer);
            } catch {
              setErrorText("复制失败，请手动选中复制");
            }
          };

          const handleCopyUri = async () => {
            await handleCopyText(pairInfo?.uri || "", setCopied, "uri");
          };

          const handleRecheck = async () => {
            setRecheckBusy(true);
            try {
              await Promise.all([loadStatus(), loadPeers(), loadAudit()]);
            } finally {
              setRecheckBusy(false);
            }
          };

          const handleRevokePeer = async (deviceId) => {
            if (!deviceId) return;
            setRevokeBusyId(deviceId);
            setErrorText("");
            try {
              const res = await fetchJson("/plugins/muscle-link/revoke", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ deviceId })
              });
              if (res?.revoked !== true) {
                setErrorText("解绑未生效：设备不存在或已被移除");
              }
              setConfirmRevokeId(null);
              await Promise.all([loadStatus(), loadPeers(), loadAudit()]);
            } catch (err) {
              setErrorText(String(err?.message || err));
            } finally {
              setRevokeBusyId(null);
            }
          };

          const handleSetLockdown = async (enabled, reason = "") => {
            setLockdownBusy(true);
            setErrorText("");
            try {
              await fetchJson("/plugins/muscle-link/lockdown", {
                method: "POST",
                headers: { "Content-Type": "application/json" },
                body: JSON.stringify({ enabled: Boolean(enabled), reason })
              });
              if (enabled) setPairInfo(null);
              setConfirmLockdown(false);
              await Promise.all([loadStatus(), loadPeers(), loadAudit()]);
            } catch (err) {
              setErrorText(String(err?.message || err));
            } finally {
              setLockdownBusy(false);
            }
          };

          const dotState = dotStateFromStatus(status);
          const isOnline = status?.ipcConnected === true;
          const isLocked = isOnline && status?.lockdown === true;
          const directScope = status?.directScope || "lan-only";
          const quicPunchReady = status?.quicPunchEnabled !== false;
          const connectedSessions = isOnline ? Number(status?.connectedSessions || 0) : 0;
          const activeStreams = isOnline ? Number(status?.activeStreams || 0) : 0;
          const activeSessions = isOnline && Array.isArray(status?.activeSessions) ? status.activeSessions : [];
          const fingerprint = status?.host?.fingerprint || "—";
          const relays = Array.isArray(status?.relays) ? status.relays : [];
          const directList = [
            status?.directIpv4 ? `IPv4 ${status.directIpv4}` : null,
            status?.directIpv6 ? `IPv6 ${status.directIpv6}` : null
          ].filter(Boolean);
          const primaryRouteLabel =
            activeSessions.length > 0 && activeSessions[0]?.route
              ? routeMeta(activeSessions[0].route).label
              : "";
          const tooltip = !isOnline
            ? "BSLab Muscle Link · 守护进程离线"
            : isLocked
              ? "BSLab Muscle Link · 已全员熔断锁定"
              : connectedSessions > 0
                ? `BSLab Muscle Link · 已连接 ${connectedSessions} 台${primaryRouteLabel ? `（${primaryRouteLabel}）` : ""}`
                : "BSLab Muscle Link · 守护进程就绪（等待手机连接）";
          const displayError = errorText || statusError;
          const useAccountRowPortal = Boolean(
            wide && createPortal && accountRowTarget && accountRowTarget.isConnected !== false
          );
          const microBadgeText = isLocked
            ? "!"
            : connectedSessions > 0
              ? connectedSessions > 9
                ? "9+"
                : String(connectedSessions)
              : "";

          const buttonEl = h(
            "button",
            {
              ref: useAccountRowPortal ? undefined : anchorRef,
              type: "button",
              className: "dml-trigger",
              "data-state": dotState,
              "data-compact": wide ? "0" : "1",
              "data-inline": useAccountRowPortal ? "1" : "0",
              "aria-label": tooltip,
              "aria-expanded": open ? "true" : "false",
              title: tooltip,
              onClick: () => setOpen((v) => !v)
            },
            h("span", { className: "dml-dot", "data-state": dotState, "aria-hidden": "true" }),
            createMobileLinkGlyph(h, dotState, 16),
            microBadgeText
              ? h(
                  "span",
                  {
                    className: "dml-count-badge",
                    "data-state": isLocked ? "lockdown" : "connected",
                    "aria-hidden": "true"
                  },
                  microBadgeText
                )
              : null
          );

          const triggerNode = useAccountRowPortal
            ? h(
                React.Fragment,
                null,
                h("span", { ref: anchorRef, className: "dml-slot-anchor", "aria-hidden": "true" }),
                createPortal(buttonEl, accountRowTarget)
              )
            : buttonEl;

          if (!open) return triggerNode;

          const osGuide = onboardingCommandForOs(selectedOs);
          const osTabs = ["macos", "windows", "linux"].map((key) => onboardingCommandForOs(key));

          const onboardingBodyEl = h(
            "div",
            { className: "dml-onboard", "data-testid": "dml-onboarding-card" },
            h(
              "div",
              { className: "dml-onboard-hero" },
              h("div", { className: "dml-onboard-title" }, "首次启用：3 步启动本机守护进程"),
              h(
                "div",
                { className: "dml-onboard-sub" },
                "未检测到 dsh-hostd。同一 Wi-Fi 下可直接以「零云端纯局域网模式」运行，无需任何云服务器。"
              )
            ),
            h(
              "div",
              { className: "dml-os-tabs", role: "tablist", "aria-label": "选择操作系统" },
              ...osTabs.map((tab) =>
                h(
                  "button",
                  {
                    key: tab.osKey,
                    type: "button",
                    role: "tab",
                    "aria-selected": selectedOs === tab.osKey ? "true" : "false",
                    "data-active": selectedOs === tab.osKey ? "1" : "0",
                    className: "dml-os-tab",
                    onClick: () => {
                      setSelectedOs(tab.osKey);
                      setCmdCopied(false);
                      setRelayCmdCopied(false);
                    }
                  },
                  tab.label
                )
              )
            ),
            h(
              "div",
              { className: "dml-step" },
              h("span", { className: "dml-step-num" }, "1"),
              h(
                "div",
                { className: "dml-step-body" },
                h("div", { className: "dml-step-title" }, "下载 dsh-hostd 二进制"),
                h(
                  "div",
                  { className: "dml-step-desc" },
                  `前往 GitHub Releases 获取 ${osGuide.label} 对应版本并解压到任意本地目录。`
                ),
                h(
                  "a",
                  {
                    href: RELEASE_DOWNLOAD_URL,
                    target: "_blank",
                    rel: "noopener noreferrer",
                    className: "dml-onboard-link"
                  },
                  osGuide.downloadLabel
                )
              )
            ),
            h(
              "div",
              { className: "dml-step" },
              h("span", { className: "dml-step-num" }, "2"),
              h(
                "div",
                { className: "dml-step-body" },
                h("div", { className: "dml-step-title" }, `启动零云端纯局域网模式（${osGuide.shell}）`),
                h(
                  "div",
                  { className: "dml-step-desc" },
                  "不常开任何公网监听端口，局域网内端到端加密直连。"
                ),
                h(
                  "div",
                  { className: "dml-cmd-box" },
                  h("code", { className: "dml-cmd-text" }, osGuide.lanCommand),
                  h(
                    "button",
                    {
                      type: "button",
                      className: "dml-mini-btn",
                      onClick: () => void handleCopyText(osGuide.lanCommand, setCmdCopied, "lan")
                    },
                    cmdCopied ? "已复制" : "复制命令"
                  )
                ),
                h(
                  "details",
                  { className: "dml-relay-details" },
                  h("summary", null, "需要跨外网远程连接？展开查看自建中转参数"),
                  h(
                    "div",
                    { className: "dml-step-desc", style: { marginTop: "6px" } },
                    "首次使用自建中转需先执行 enroll 注册主机身份（替换中转地址与邮箱），再带 --relay-url 启动："
                  ),
                  h(
                    "div",
                    { className: "dml-cmd-box" },
                    h("code", { className: "dml-cmd-text" }, osGuide.enrollCommand)
                  ),
                  h(
                    "div",
                    { className: "dml-cmd-box" },
                    h("code", { className: "dml-cmd-text" }, osGuide.relayCommand),
                    h(
                      "button",
                      {
                        type: "button",
                        className: "dml-mini-btn",
                        onClick: () => void handleCopyText(osGuide.relayCommand, setRelayCmdCopied, "relay")
                      },
                      relayCmdCopied ? "已复制" : "复制"
                    )
                  )
                )
              )
            ),
            h(
              "div",
              { className: "dml-step" },
              h("span", { className: "dml-step-num" }, "3"),
              h(
                "div",
                { className: "dml-step-body" },
                h("div", { className: "dml-step-title" }, "安装安卓端并扫码配对"),
                h(
                  "div",
                  { className: "dml-step-desc" },
                  "在手机安装 DSH Muscle Go · BSLab，点击下方「重新检测连接」，就绪后扫描二维码即可绑定。"
                )
              )
            ),
            h(
              "div",
              { className: "dml-actions" },
              h(
                "button",
                {
                  type: "button",
                  className: "dml-btn dml-btn-primary",
                  disabled: recheckBusy,
                  onClick: () => void handleRecheck()
                },
                recheckBusy ? "检测中…" : "重新检测连接"
              )
            )
          );

          const modalEl = h(
            "div",
            {
              className: "dml-backdrop",
              role: "dialog",
              "aria-modal": "true",
              "aria-label": "BSLab Muscle Link 状态",
              onMouseDown: (e) => {
                if (e.target === e.currentTarget) setOpen(false);
              }
            },
            h(
              "div",
              { className: "dml-modal" },
              h(
                "div",
                { className: "dml-header" },
                h(
                  "div",
                  { className: "dml-title" },
                  createLinkIcon(h),
                  h("span", null, "BSLab Muscle Link (MLNK v1)"),
                  h(
                    "span",
                    {
                      className: "dml-badge",
                      "data-state": !status?.ipcConnected ? "offline" : isLocked ? "lockdown" : "online"
                    },
                    !status?.ipcConnected
                      ? "守护进程离线"
                      : isLocked
                        ? "已熔断锁定"
                        : "纯二进制直连/中转就绪"
                  )
                ),
                h(
                  "button",
                  {
                    type: "button",
                    className: "dml-close",
                    "aria-label": "关闭",
                    onClick: () => setOpen(false)
                  },
                  "×"
                )
              ),
              !status?.ipcConnected
                ? h(React.Fragment, null, onboardingBodyEl, displayError ? h("div", { className: "dml-err" }, displayError) : null)
                : h(
                    React.Fragment,
                    null,
                    h(
                      "div",
                      { className: "dml-grid" },
                h(
                  "div",
                  { className: "dml-stat" },
                  h("div", { className: "dml-stat-label" }, "主机指纹"),
                  h("div", { className: "dml-stat-val dml-mono" }, fingerprint)
                ),
                h(
                  "div",
                  { className: "dml-stat" },
                  h("div", { className: "dml-stat-label" }, "在线设备"),
                  h("div", { className: "dml-stat-val" }, String(connectedSessions))
                ),
                h(
                  "div",
                  { className: "dml-stat" },
                  h("div", { className: "dml-stat-label" }, "活跃流"),
                  h("div", { className: "dml-stat-val" }, String(activeStreams))
                )
              ),
              h(
                "div",
                { className: "dml-section" },
                h("div", { className: "dml-section-title" }, "中继节点与直连监听"),
                relays.length === 0 && directList.length === 0
                  ? h("div", { className: "dml-empty" }, "暂未上报监听地址")
                  : h(
                      "ul",
                      { className: "dml-list" },
                      ...directList.map((addr) =>
                        h(
                          "li",
                          { key: addr, className: "dml-list-item" },
                          h("span", { className: "dml-mono" }, addr),
                          h("span", { className: "dml-empty" }, "直连")
                        )
                      ),
                      ...relays.map((url) =>
                        h(
                          "li",
                          { key: url, className: "dml-list-item" },
                          h("span", { className: "dml-mono" }, url),
                          h("span", { className: "dml-empty" }, "中继")
                        )
                      )
                    )
              ),
              activeSessions.length > 0
                ? h(
                    "div",
                    { className: "dml-section" },
                    h("div", { className: "dml-section-title" }, `实时活跃连接（${activeSessions.length}）`),
                    h(
                      "ul",
                      { className: "dml-list" },
                      ...activeSessions.map((sess, idx) => {
                        const rm = routeMeta(sess.route);
                        return h(
                          "li",
                          {
                            key: `${sess.clientDeviceId || "sess"}-${sess.connectedAt || idx}`,
                            className: "dml-list-item"
                          },
                          h("span", null, sess.clientName || sess.clientDeviceId || "已连接设备"),
                          h(
                            "span",
                            { className: "dml-row-right" },
                            h("span", { className: rm.className }, rm.label),
                            sess.deflateEnabled
                              ? h("span", { className: "dml-pill dml-pill-deflate" }, "DEFLATE")
                              : null
                          )
                        );
                      })
                    )
                  )
                : null,
              h(
                "div",
                { className: "dml-section" },
                h("div", { className: "dml-section-title" }, `已授权设备（${peers.length}）`),
                peers.length === 0
                  ? h("div", { className: "dml-empty" }, "暂无已授权设备")
                  : h(
                      "ul",
                      { className: "dml-list" },
                      ...peers.map((peer) => {
                        const pid = peer.deviceId || "";
                        const confirming = Boolean(pid) && confirmRevokeId === pid;
                        const busy = Boolean(pid) && revokeBusyId === pid;
                        return h(
                          "li",
                          { key: pid || peer.fingerprint, className: "dml-list-item" },
                          h(
                            "span",
                            { style: { minWidth: 0, overflow: "hidden", textOverflow: "ellipsis" } },
                            peer.name || pid || "未知设备"
                          ),
                          h(
                            "span",
                            { className: "dml-row-right" },
                            confirming
                              ? h(
                                  React.Fragment,
                                  null,
                                  h(
                                    "button",
                                    {
                                      type: "button",
                                      className: "dml-mini-btn dml-mini-btn-danger",
                                      disabled: busy,
                                      onClick: () => void handleRevokePeer(pid)
                                    },
                                    busy ? "解绑中…" : "确认解绑"
                                  ),
                                  h(
                                    "button",
                                    {
                                      type: "button",
                                      className: "dml-mini-btn",
                                      disabled: busy,
                                      onClick: () => setConfirmRevokeId(null)
                                    },
                                    "取消"
                                  )
                                )
                              : h(
                                  React.Fragment,
                                  null,
                                  h("span", { className: "dml-mono dml-empty" }, peer.fingerprint || peer.platform || ""),
                                  pid
                                    ? h(
                                        "button",
                                        {
                                          type: "button",
                                          className: "dml-mini-btn",
                                          disabled: Boolean(revokeBusyId),
                                          onClick: () => setConfirmRevokeId(pid)
                                        },
                                        "解绑"
                                      )
                                    : null
                                )
                          )
                        );
                      })
                    )
              ),
              h(
                "div",
                { className: "dml-section" },
                h("div", { className: "dml-section-title" }, "安全装甲与一键熔断"),
                h(
                  "div",
                  { className: "dml-chips" },
                  h(
                    "span",
                    { className: directScope === "lan-only" ? "dml-chip" : "dml-chip dml-chip-muted" },
                    directScope === "lan-only" ? "零公网监听端口 (lan-only)" : "公网直连已加固 (all)"
                  ),
                  h(
                    "span",
                    { className: quicPunchReady ? "dml-chip" : "dml-chip dml-chip-muted" },
                    quicPunchReady ? "QUIC 双向穿墙就绪" : "QUIC 穿墙已关闭"
                  ),
                  h("span", { className: "dml-chip" }, "敏感目录铁幕已锁")
                ),
                isLocked
                  ? h(
                      React.Fragment,
                      null,
                      h(
                        "div",
                        { className: "dml-lockdown-banner" },
                        "当前处于全员熔断锁定状态，所有远程接入已被拦截"
                      ),
                      h(
                        "button",
                        {
                          type: "button",
                          className: "dml-btn dml-btn-emerald",
                          disabled: lockdownBusy || !status?.ipcConnected,
                          onClick: () => void handleSetLockdown(false)
                        },
                        lockdownBusy ? "解除中…" : "解除熔断"
                      )
                    )
                  : confirmLockdown
                    ? h(
                        "div",
                        { className: "dml-lockdown-banner" },
                        h("div", { style: { marginBottom: "6px" } }, "确认立刻踢下所有设备并锁死？"),
                        h(
                          "div",
                          { style: { display: "flex", gap: "8px" } },
                          h(
                            "button",
                            {
                              type: "button",
                              className: "dml-btn dml-btn-danger",
                              disabled: lockdownBusy,
                              onClick: () => void handleSetLockdown(true, "desktop panic lockdown")
                            },
                            lockdownBusy ? "熔断中…" : "确认熔断"
                          ),
                          h(
                            "button",
                            {
                              type: "button",
                              className: "dml-btn",
                              disabled: lockdownBusy,
                              onClick: () => setConfirmLockdown(false)
                            },
                            "取消"
                          )
                        )
                      )
                    : h(
                        "button",
                        {
                          type: "button",
                          className: "dml-btn dml-btn-danger",
                          disabled: lockdownBusy || !status?.ipcConnected,
                          onClick: () => setConfirmLockdown(true)
                        },
                        "一键全员熔断"
                      )
              ),
              h(
                "div",
                { className: "dml-section" },
                h("div", { className: "dml-section-title" }, "最近安全审计"),
                auditEntries.length === 0
                  ? h("div", { className: "dml-empty" }, "暂无安全审计记录")
                  : h(
                      "ul",
                      { className: "dml-audit-scroll" },
                      ...auditEntries.map((item, idx) => {
                        const evt = String(item?.event || "");
                        const who = item?.clientName || item?.clientDeviceId || item?.remoteAddr || "系统";
                        const metaParts = [who, item?.detail ? String(item.detail) : null].filter(Boolean);
                        return h(
                          "li",
                          { key: `${item?.tsMs || idx}-${evt}-${idx}`, className: "dml-audit-item" },
                          h(
                            "div",
                            { className: "dml-audit-top" },
                            h(
                              "span",
                              { className: AUDIT_WARN_EVENTS.has(evt) ? "dml-audit-warn" : "" },
                              auditEventLabel(evt)
                            ),
                            h("span", { className: "dml-mono dml-empty" }, formatAuditTime(item?.tsMs))
                          ),
                          h("div", { className: "dml-audit-meta" }, metaParts.join(" · "))
                        );
                      })
                    )
              ),
              h(
                "div",
                { className: "dml-actions" },
                h(
                  "button",
                  {
                    type: "button",
                    className: "dml-btn dml-btn-primary",
                    disabled: pairBusy || !status?.ipcConnected || isLocked,
                    onClick: handleCreatePair
                  },
                  pairBusy ? "生成中…" : "生成配对码"
                ),
                h(
                  "button",
                  {
                    type: "button",
                    className: "dml-btn",
                    onClick: () => {
                      void loadStatus();
                      void loadPeers();
                      void loadAudit();
                    }
                  },
                  "刷新"
                )
              ),
              pairInfo?.uri
                ? (() => {
                    const qrEl = createQrReactElement(h, pairInfo.uri, 188);
                    return h(
                      "div",
                      { className: "dml-pair-box" },
                      qrEl
                        ? h(
                            React.Fragment,
                            null,
                            h("div", { className: "dml-stat-label" }, "配对二维码"),
                            h("div", { className: "dml-qr-card" }, qrEl)
                          )
                        : h(
                            "div",
                            { className: "dml-empty" },
                            "配对 URI 超出二维码容量（>458 字节），请点击下方「复制」手动导入"
                          ),
                      h("div", { className: "dml-stat-label" }, "配对 URI"),
                      h("div", { className: "dml-mono" }, pairInfo.uri),
                      h(
                        "div",
                        { className: "dml-actions" },
                        h(
                          "button",
                          {
                            type: "button",
                            className: "dml-btn",
                            onClick: handleCopyUri
                          },
                          copied ? "已复制" : "复制"
                        )
                      )
                    );
                  })()
                : null,
              displayError ? h("div", { className: "dml-err" }, displayError) : null
                    )
            )
          );

          const renderedModal =
            createPortal && typeof document !== "undefined" && document.body
              ? createPortal(modalEl, document.body)
              : modalEl;
          return h(React.Fragment, null, triggerNode, renderedModal);
        }

        const slots = ctx?.slots;
        if (slots && typeof slots.register === "function") {
          const registerFooter = () =>
            slots.register(
              {
                name: "sidebar.footer.action",
                id: "dsh-muscle-link-status",
                order: 40
              },
              MuscleLinkFooterBadge
            );
          disposeSlot =
            typeof slots.inject === "function"
              ? slots.inject("sidebar.footer.action", registerFooter)
              : registerFooter();
        }

        const dispose = () => {
          if (disposed) return;
          disposed = true;
          try {
            if (typeof disposeSlot === "function") disposeSlot();
            else disposeSlot?.dispose?.();
          } catch {}
          disposeSlot = null;
          removeStyleElement();
        };
        return dispose;
      };

      if (ctx && typeof ctx.effect === "function") {
        ctx.effect(install);
      } else {
        return install();
      }
    }

    exports.name = name;
    exports.inject = inject;
    exports.apply = apply;
    exports.dotStateFromStatus = dotStateFromStatus;
    exports.routeMeta = routeMeta;
    exports.auditEventLabel = auditEventLabel;
    exports.encodeQrMatrix = encodeQrMatrix;
    exports.renderQrSvg = renderQrSvg;
    exports.RELEASE_DOWNLOAD_URL = RELEASE_DOWNLOAD_URL;
    exports.detectHostOs = detectHostOs;
    exports.onboardingCommandForOs = onboardingCommandForOs;
    exports.findAccountTriggerRow = findAccountTriggerRow;
    exports.normalizePairingUri = normalizePairingUri;
    return module.exports;
  }
});
