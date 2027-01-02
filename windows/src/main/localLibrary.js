const fs = require('fs');
const path = require('path');
const crypto = require('crypto');
const AdmZip = require('adm-zip');

const IMAGE_EXTS = new Set(['.jpg', '.jpeg', '.png', '.webp', '.gif', '.bmp', '.avif']);
const ARCHIVE_EXTS = new Set(['.cbz', '.zip']);
const SKIP_DIRS = new Set(['node_modules', '__MACOSX', '$RECYCLE.BIN', 'System Volume Information', '.git', '.trash']);

function naturalCompare(a, b) {
  return String(a || '').localeCompare(String(b || ''), undefined, { numeric: true, sensitivity: 'base' });
}

function toFileUrl(filePath) {
  const normalized = filePath.replace(/\\/g, '/');
  return normalized.startsWith('/') ? `file://${encodeURI(normalized)}` : `file:///${encodeURI(normalized)}`;
}

function hashKey(str) {
  return crypto.createHash('sha1').update(String(str)).digest('hex').slice(0, 16);
}

function extractArchiveCover(archivePath, coversDir) {
  try {
    fs.mkdirSync(coversDir, { recursive: true });
    const id = hashKey(archivePath);
    for (const ext of IMAGE_EXTS) {
      const existing = path.join(coversDir, id + ext);
      if (fs.existsSync(existing)) return toFileUrl(existing);
    }
    const zip = new AdmZip(archivePath);
    const entries = zip.getEntries()
      .filter(e => !e.isDirectory && IMAGE_EXTS.has(path.extname(e.entryName).toLowerCase()) && !e.entryName.includes('__MACOSX'))
      .sort((a, b) => naturalCompare(a.entryName, b.entryName));
    if (!entries.length) return '';
    const first = entries[0];
    const ext = path.extname(first.entryName).toLowerCase() || '.jpg';
    const outPath = path.join(coversDir, id + ext);
    fs.writeFileSync(outPath, first.getData());
    return toFileUrl(outPath);
  } catch {
    return '';
  }
}

/**
 * Recursively scans mapped library root folders (like YACReader / Koodo Reader).
 * Discovers:
 *  - .cbz / .zip archive chapters grouped by their parent folder (series)
 *  - image-folder chapters grouped by their parent folder (series)
 * Never modifies or deletes user files.
 */
function scanLocalLibrary(roots, coversDir, maxDepth = 6) {
  const seriesMap = new Map();

  const ensureSeries = (seriesKey, title, folderPath, rootPath) => {
    if (!seriesMap.has(seriesKey)) {
      seriesMap.set(seriesKey, {
        key: seriesKey,
        title,
        folderPath,
        rootPath,
        coverUrl: '',
        chapters: []
      });
    }
    return seriesMap.get(seriesKey);
  };

  const safeReaddir = (dir) => {
    try {
      return fs.readdirSync(dir, { withFileTypes: true });
    } catch {
      return [];
    }
  };

  const walk = (dir, rootPath, depth) => {
    if (depth > maxDepth) return;
    const entries = safeReaddir(dir);
    if (!entries.length) return;

    const imageFiles = [];
    const archiveFiles = [];
    const subDirs = [];

    for (const ent of entries) {
      const name = ent.name;
      if (SKIP_DIRS.has(name) || name.startsWith('.')) continue;
      const full = path.join(dir, name);
      if (ent.isDirectory()) {
        subDirs.push({ name, full });
      } else if (ent.isFile()) {
        const ext = path.extname(name).toLowerCase();
        if (IMAGE_EXTS.has(ext)) imageFiles.push({ name, full });
        else if (ARCHIVE_EXTS.has(ext)) archiveFiles.push({ name, full, ext });
      }
    }

    // 1) Archive chapters (.cbz / .zip) in this folder
    if (archiveFiles.length) {
      archiveFiles.sort((a, b) => naturalCompare(a.name, b.name));
      const seriesTitle = path.basename(dir) || rootPath;
      const seriesKey = hashKey(dir.toLowerCase());
      const s = ensureSeries(seriesKey, seriesTitle, dir, rootPath);
      for (const arch of archiveFiles) {
        s.chapters.push({
          id: hashKey(arch.full.toLowerCase()),
          title: path.basename(arch.name, arch.ext),
          path: arch.full,
          kind: 'archive',
          pageCount: 0,
          coverUrl: ''
        });
      }
    }

    // 2) If this folder directly holds images (not just subfolders), treat it as an image-folder chapter
    if (imageFiles.length > 0 && dir !== rootPath) {
      imageFiles.sort((a, b) => naturalCompare(a.name, b.name));
      const parentDir = path.dirname(dir);
      // If parent is the mapped root, group as its own series (1-chapter or standalone folder);
      // otherwise group under parent folder (e.g. D:\Manga\Solo Leveling\Ch 001 -> Series "Solo Leveling")
      const isDirectChildOfRoot = path.resolve(parentDir) === path.resolve(rootPath);
      const seriesDir = isDirectChildOfRoot ? dir : parentDir;
      const seriesTitle = path.basename(seriesDir) || path.basename(dir);
      const seriesKey = hashKey(seriesDir.toLowerCase());
      const s = ensureSeries(seriesKey, seriesTitle, seriesDir, rootPath);
      s.chapters.push({
        id: hashKey(dir.toLowerCase()),
        title: path.basename(dir),
        path: dir,
        kind: 'folder',
        pageCount: imageFiles.length,
        coverUrl: toFileUrl(imageFiles[0].full)
      });
    } else if (imageFiles.length > 0 && dir === rootPath) {
      imageFiles.sort((a, b) => naturalCompare(a.name, b.name));
      const seriesTitle = path.basename(rootPath) || 'Local Comics';
      const seriesKey = hashKey(rootPath.toLowerCase());
      const s = ensureSeries(seriesKey, seriesTitle, rootPath, rootPath);
      s.chapters.push({
        id: hashKey(rootPath.toLowerCase()),
        title: seriesTitle,
        path: rootPath,
        kind: 'folder',
        pageCount: imageFiles.length,
        coverUrl: toFileUrl(imageFiles[0].full)
      });
    }

    // 3) Recurse into subdirectories (even if this folder had archives, user may have subfolders)
    for (const sub of subDirs) {
      walk(sub.full, rootPath, depth + 1);
    }
  };

  for (const rawRoot of roots) {
    if (!rawRoot || typeof rawRoot !== 'string') continue;
    const rootPath = path.resolve(rawRoot);
    try {
      if (!fs.existsSync(rootPath) || !fs.statSync(rootPath).isDirectory()) continue;
      walk(rootPath, rootPath, 0);
    } catch {}
  }

  const series = Array.from(seriesMap.values())
    .filter(s => s.chapters.length > 0)
    .map(s => {
      s.chapters.sort((a, b) => naturalCompare(a.title, b.title));
      const firstCh = s.chapters[0];
      if (!s.coverUrl) {
        if (firstCh.coverUrl) {
          s.coverUrl = firstCh.coverUrl;
        } else if (firstCh.kind === 'archive') {
          s.coverUrl = extractArchiveCover(firstCh.path, coversDir);
          firstCh.coverUrl = s.coverUrl;
        }
      }
      return s;
    })
    .sort((a, b) => naturalCompare(a.title, b.title));

  return {
    scannedAt: Date.now(),
    seriesCount: series.length,
    chapterCount: series.reduce((sum, s) => sum + s.chapters.length, 0),
    series
  };
}

module.exports = { scanLocalLibrary, naturalCompare, toFileUrl, hashKey, IMAGE_EXTS };
