import { chmod, lstat, mkdir } from "node:fs/promises";
import { homedir } from "node:os";
import { join } from "node:path";

// Every path and origin here is overridable so the same protected helper and
// configuration can target an isolated runtime without editing the repository.
// The defaults still point at the live native runtime.
export const nativeOrigin =
  process.env.LOGOS_NATIVE_ORIGIN ?? "http://127.0.0.1:3449";
export const stateDirectory =
  process.env.LOGOS_NATIVE_STATE_DIR ??
  join(homedir(), ".local", "state", "logos-penpot-native", "p0-008b-browser");
export const browserDirectory =
  process.env.LOGOS_BROWSERS_DIR ??
  join(
    homedir(),
    ".local",
    "state",
    "logos-penpot-native",
    "playwright-browsers",
  );
export const authStatePath =
  process.env.LOGOS_AUTH_STATE ?? join(stateDirectory, "storage-state.json");
export const evidenceDirectory =
  process.env.LOGOS_EVIDENCE_DIR ?? join(stateDirectory, "evidence");

export async function ensurePrivateDirectory(path) {
  const relativePath = path.slice(homedir().length).split("/").filter(Boolean);
  let currentPath = homedir();

  for (const [index, segment] of relativePath.entries()) {
    currentPath = join(currentPath, segment);
    await mkdir(currentPath, { mode: 0o700 }).catch((error) => {
      if (error.code !== "EEXIST") throw error;
    });

    const info = await lstat(currentPath);
    if (info.isSymbolicLink() || !info.isDirectory()) {
      throw new Error(`Private state path is not a directory: ${currentPath}`);
    }
    if (typeof process.getuid === "function" && info.uid !== process.getuid()) {
      throw new Error(
        `Private state directory has a different owner: ${currentPath}`,
      );
    }
    if (index < relativePath.length - 1 && (info.mode & 0o022) !== 0) {
      throw new Error(
        `Private state parent is writable by another user: ${currentPath}`,
      );
    }
  }

  await chmod(currentPath, 0o700);
}

export async function ensurePrivateFile(path) {
  const info = await lstat(path);
  if (info.isSymbolicLink() || !info.isFile()) {
    throw new Error(`Authentication state is not a regular file: ${path}`);
  }
  if (typeof process.getuid === "function" && info.uid !== process.getuid()) {
    throw new Error("Authentication state belongs to another user.");
  }
  if ((info.mode & 0o077) !== 0) {
    throw new Error("Authentication state permissions must be owner-only.");
  }
}
