const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { chromium } = require('playwright');

// Prefer the project's Playwright browser. CHROME_PATH permits an existing local
// browser when its cached revision differs from this project's Playwright version.
function browserExecutable() {
  if (process.env.CHROME_PATH) return process.env.CHROME_PATH;
  if (fs.existsSync(chromium.executablePath())) return chromium.executablePath();
  const cache = process.platform === 'darwin' ? path.join(os.homedir(), 'Library/Caches/ms-playwright') : path.join(os.homedir(), '.cache/ms-playwright');
  if (fs.existsSync(cache)) {
    for (const revision of fs.readdirSync(cache).filter(name => name.startsWith('chromium_headless_shell-')).sort().reverse()) {
      const directory = path.join(cache, revision);
      for (const platform of fs.readdirSync(directory)) {
        const executable = path.join(directory, platform, process.platform === 'win32' ? 'headless_shell.exe' : 'chrome-headless-shell');
        if (fs.existsSync(executable)) return executable;
      }
    }
  }
  const systemChrome = '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome';
  return fs.existsSync(systemChrome) ? systemChrome : undefined;
}
module.exports = options => chromium.launch({ headless: true, ...options, ...(browserExecutable() ? { executablePath: browserExecutable() } : {}) });
