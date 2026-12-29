#!/usr/bin/env node

import { spawn, execSync } from "node:child_process";
import { existsSync } from "node:fs";
import { connect } from "node:net";
import { platform, homedir } from "node:os";
import { join } from "node:path";

// The chromium extension reads the same setting. The probes use its host and
// port; the launched browser is always local and listens on that port.
const ENDPOINT_ENV = "PI_CHROMIUM_CDP";
const endpoint = process.env[ENDPOINT_ENV] || "http://localhost:9222";
let HOST;
let PORT;
try {
	const url = new URL(endpoint);
	if (!["http:", "https:", "ws:", "wss:"].includes(url.protocol)) throw new Error();
	HOST = url.hostname;
	PORT = Number(url.port) || (url.protocol === "https:" || url.protocol === "wss:" ? 443 : 80);
} catch {
	console.error(`✗ ${ENDPOINT_ENV} must be an http(s):// or ws(s):// URL; got "${endpoint}"`);
	process.exit(1);
}

/** True when something accepts a TCP connection on the debugging port. */
function portOpen() {
	return new Promise((resolve) => {
		const socket = connect({ host: HOST.replace(/^\[(.*)\]$/, "$1"), port: PORT });
		const finish = (open) => {
			socket.destroy();
			resolve(open);
		};
		socket.setTimeout(1000, () => finish(false));
		socket.once("connect", () => finish(true));
		socket.once("error", () => finish(false));
	});
}

/** CDP liveness probe: /json/version is served by the debugging port itself. */
async function debugPortLive() {
	try {
		const res = await fetch(`http://${HOST}:${PORT}/json/version`);
		return res.ok;
	} catch {
		return false;
	}
}

const useProfile = process.argv[2] === "--profile";

if (process.argv[2] && process.argv[2] !== "--profile") {
	console.log("Usage: browser-start.js [--profile]");
	console.log("\nOptions:");
	console.log("  --profile  Copy your default Chrome/Chromium profile (cookies, logins)");
	process.exit(1);
}

// One live browser per profile: a second port needs its own directory.
const SCRAPING_DIR = join(homedir(), ".cache", String(PORT) === "9222" ? "chromium-debug" : `chromium-debug-${PORT}`);

if (await debugPortLive()) {
	console.log(`✓ Chrome/Chromium already running on :${PORT}`);
	process.exit(0);
}

// A second browser cannot bind an occupied port. A Chrome with remote debugging
// enabled from chrome://inspect listens without serving /json/version.
if (await portOpen()) {
	console.error(`✗ Port ${PORT} is occupied, but serves no CDP discovery (/json/version).`);
	console.error("  It may be a Chrome with remote debugging enabled from chrome://inspect.");
	console.error(`  Accept its prompt and use it, or set ${ENDPOINT_ENV}=http://localhost:<free port> to start a separate browser.`);
	process.exit(1);
}

// ---------------------------------------------------------------------------
// Find Chrome/Chromium binary and default profile path per platform
// ---------------------------------------------------------------------------

function findBrowser() {
	const os = platform();
	const home = homedir();

	if (os === "darwin") {
		const candidates = [
			"/Applications/Google Chrome.app/Contents/MacOS/Google Chrome",
			"/Applications/Chromium.app/Contents/MacOS/Chromium",
			"/Applications/Google Chrome Canary.app/Contents/MacOS/Google Chrome Canary",
		];
		const bin = candidates.find(existsSync);
		if (!bin) {
			console.error("✗ No Chrome or Chromium found in /Applications");
			process.exit(1);
		}
		const profileDir = join(home, "Library", "Application Support", "Google", "Chrome");
		return { bin, profileDir: existsSync(profileDir) ? profileDir : null };
	}

	if (os === "linux") {
		// Try common binary names via which
		const names = ["google-chrome-stable", "google-chrome", "chromium-browser", "chromium"];
		let bin = null;
		for (const name of names) {
			try {
				bin = execSync(`which ${name}`, { encoding: "utf-8" }).trim();
				if (bin) break;
			} catch {}
		}
		if (!bin) {
			// Try common paths
			const paths = [
				"/usr/bin/google-chrome-stable",
				"/usr/bin/google-chrome",
				"/usr/bin/chromium-browser",
				"/usr/bin/chromium",
				"/snap/bin/chromium",
			];
			bin = paths.find(existsSync) ?? null;
		}
		if (!bin) {
			console.error("✗ No Chrome or Chromium found on PATH or in /usr/bin");
			process.exit(1);
		}
		// Default profile locations on Linux
		const profileCandidates = [
			join(home, ".config", "google-chrome"),
			join(home, ".config", "chromium"),
			join(home, "snap", "chromium", "common", "chromium"),
		];
		const profileDir = profileCandidates.find(existsSync) ?? null;
		return { bin, profileDir };
	}

	if (os === "win32") {
		const localAppData = process.env.LOCALAPPDATA ?? join(home, "AppData", "Local");
		const programFiles = process.env["ProgramFiles"] ?? "C:\\Program Files";
		const programFilesX86 = process.env["ProgramFiles(x86)"] ?? "C:\\Program Files (x86)";
		const candidates = [
			join(localAppData, "Google", "Chrome", "Application", "chrome.exe"),
			join(programFiles, "Google", "Chrome", "Application", "chrome.exe"),
			join(programFilesX86, "Google", "Chrome", "Application", "chrome.exe"),
			join(localAppData, "Chromium", "Application", "chrome.exe"),
		];
		const bin = candidates.find(existsSync) ?? null;
		if (!bin) {
			console.error("✗ No Chrome or Chromium found in standard Windows locations");
			process.exit(1);
		}
		const profileDir = join(localAppData, "Google", "Chrome", "User Data");
		return { bin, profileDir: existsSync(profileDir) ? profileDir : null };
	}

	console.error(`✗ Unsupported platform: ${os}`);
	process.exit(1);
}

const { bin, profileDir } = findBrowser();

// Setup scraping directory
execSync(`mkdir -p "${SCRAPING_DIR}"`, { stdio: "ignore" });

// Remove lock files to allow new instance
try {
	for (const lock of ["SingletonLock", "SingletonSocket", "SingletonCookie"]) {
		const lockPath = join(SCRAPING_DIR, lock);
		if (existsSync(lockPath)) {
			execSync(`rm -f "${lockPath}"`, { stdio: "ignore" });
		}
	}
} catch {}

if (useProfile && profileDir) {
	console.log(`Syncing profile from ${profileDir}...`);
	try {
		execSync(
			`rsync -a --delete \
				--exclude='SingletonLock' \
				--exclude='SingletonSocket' \
				--exclude='SingletonCookie' \
				--exclude='*/Sessions/*' \
				--exclude='*/Current Session' \
				--exclude='*/Current Tabs' \
				--exclude='*/Last Session' \
				--exclude='*/Last Tabs' \
				"${profileDir}/" "${SCRAPING_DIR}/"`,
			{ stdio: "pipe" },
		);
	} catch (e) {
		console.warn(`⚠ Profile sync failed: ${e.message}`);
		console.warn("  Continuing without profile...");
	}
} else if (useProfile && !profileDir) {
	console.warn("⚠ No default profile directory found, starting without profile");
}

// Start browser
spawn(
	bin,
	[
		`--remote-debugging-port=${PORT}`,
		`--user-data-dir=${SCRAPING_DIR}`,
		"--no-first-run",
		"--no-default-browser-check",
	],
	{ detached: true, stdio: "ignore" },
).unref();

// Wait for browser to be ready
let connected = false;
for (let i = 0; i < 30; i++) {
	if (await debugPortLive()) {
		connected = true;
		break;
	}
	await new Promise((r) => setTimeout(r, 500));
}

if (!connected) {
	console.error("✗ Failed to connect to browser");
	process.exit(1);
}

console.log(`✓ Browser started on :${PORT}${useProfile ? " with your profile" : ""}`);
console.log(`  ${bin}`);
