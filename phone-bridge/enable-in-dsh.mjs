#!/usr/bin/env node
// Safe helper to register dsh-phone-bridge into ~/.dsh/profiles/desktop/package.json.
// Defaults to --dry-run; pass --apply when ready to update (creates a timestamped backup first).
import fs from "node:fs";
import os from "node:os";
import path from "node:path";
import { fileURLToPath } from "node:url";

const apply = process.argv.includes("--apply");
const pluginDir = path.dirname(fileURLToPath(import.meta.url));
const profilePkgPath = path.join(os.homedir(), ".dsh", "profiles", "desktop", "package.json");
const pkgName = "dsh-phone-bridge";
const depValue = `link:${pluginDir}`;

if (!fs.existsSync(profilePkgPath)) {
  console.error(`Desktop profile package.json not found: ${profilePkgPath}`);
  process.exit(1);
}

const raw = fs.readFileSync(profilePkgPath, "utf8");
const json = JSON.parse(raw);
json.dependencies = json.dependencies || {};
json.dsh = json.dsh || {};
json.dsh.profile = json.dsh.profile || {};
json.dsh.profile.bundles = Array.isArray(json.dsh.profile.bundles) ? json.dsh.profile.bundles : [];

const alreadyDep = json.dependencies[pkgName] === depValue;
const alreadyBundle = json.dsh.profile.bundles.includes(pkgName);

if (alreadyDep && alreadyBundle) {
  console.log(`${pkgName} is already registered in ${profilePkgPath}.`);
  process.exit(0);
}

json.dependencies[pkgName] = depValue;
if (!alreadyBundle) json.dsh.profile.bundles.push(pkgName);

if (!apply) {
  console.log("[dry-run] Would update:", profilePkgPath);
  console.log(`  dependencies["${pkgName}"] = "${depValue}"`);
  console.log(`  dsh.profile.bundles += "${pkgName}"`);
  console.log("Run with --apply when you are ready to write and restart DSH.");
  process.exit(0);
}

const stamp = new Date().toISOString().replace(/[:.]/g, "-");
const backupPath = `${profilePkgPath}.bak-phone-bridge-${stamp}`;
fs.copyFileSync(profilePkgPath, backupPath);
fs.writeFileSync(profilePkgPath, JSON.stringify(json, null, 2) + "\n", "utf8");
console.log("Backup saved:", backupPath);
console.log("Updated:", profilePkgPath);
console.log("Restart DSH desktop to load /phone-bridge.");
