const fs = require('fs');
const path = require('path');
const os = require('os');
const crypto = require('crypto');
const AdmZip = require('adm-zip');

const IMAGE_EXTS = new Set(['.jpg', '.jpeg', '.png', '.webp', '.gif', '.bmp', '.avif']);
const CACHE_ROOT = path.join(os.tmpdir(), 'kuroshield_reader_cache');
const MAX_CACHED_ARCHIVES = 3;

function naturalCompare(a, b) {
  return String(a || '').localeCompare(String(b || ''), undefined, { numeric: true, sensitivity: 'base' });
}

function toFileUrl(filePath) {
  const normalized = filePath.replace(/\\/g, '/');
  return normalized.startsWith('/') ? `file://${encodeURI(normalized)}` : `file:///${encodeURI(normalized)}`;
}

// Track recently used extracted cache folders (LRU order, max 3 kept for instant Prev/Next!)
const lruCache = [];
const inflightExtracts = new Map();

function touchCacheDir(dirPath) {
  const idx = lruCache.indexOf(dirPath);
  if (idx >= 0) lruCache.splice(idx, 1);
  lruCache.push(dirPath);
  while (lruCache.length > MAX_CACHED_ARCHIVES) {
    const old = lruCache.shift();
    if (old && old !== dirPath) {
      fs.promises.rm(old, { recursive: true, force: true }).catch(() => {});
    }
  }
}

function archiveCacheDirFor(filePath) {
  const st = fs.statSync(filePath);
  const sig = `${path.resolve(filePath).toLowerCase()}|${st.size}|${st.mtimeMs}`;
  const hash = crypto.createHash('sha1').update(sig).digest('hex').slice(0, 16);
  return path.join(CACHE_ROOT, hash);
}

function readCachedImages(extractDir) {
  try {
    const manifest = path.join(extractDir, '.ready.json');
    if (!fs.existsSync(manifest)) return null;
    const files = JSON.parse(fs.readFileSync(manifest, 'utf8'));
    if (!Array.isArray(files) || !files.length) return null;
    const urls = [];
    for (const f of files) {
      const full = path.join(extractDir, f);
      if (!fs.existsSync(full)) return null;
      urls.push(toFileUrl(full));
    }
    return urls;
  } catch {
    return null;
  }
}

/**
 * Losslessly extracts original image bytes from a .cbz / .zip archive in parallel batches.
 * Zero resizing, zero re-encoding, zero quality degradation.
 */
async function extractArchiveToCache(filePath) {
  const extractDir = archiveCacheDirFor(filePath);
  const cached = readCachedImages(extractDir);
  if (cached) {
    touchCacheDir(extractDir);
    return cached;
  }

  if (inflightExtracts.has(extractDir)) {
    return inflightExtracts.get(extractDir);
  }

  const job = (async () => {
    await fs.promises.mkdir(extractDir, { recursive: true });
    const zip = new AdmZip(filePath);
    const entries = zip.getEntries()
      .filter(e => !e.isDirectory && IMAGE_EXTS.has(path.extname(e.entryName).toLowerCase()) && !e.entryName.includes('__MACOSX'))
      .sort((a, b) => naturalCompare(a.entryName, b.entryName));

    if (!entries.length) throw new Error('No images found inside this archive.');

    const outNames = new Array(entries.length);
    const BATCH = 8;
    for (let i = 0; i < entries.length; i += BATCH) {
      const slice = entries.slice(i, i + BATCH);
      await Promise.all(slice.map(async (entry, off) => {
        const idx = i + off;
        const ext = path.extname(entry.entryName).toLowerCase() || '.jpg';
        const outName = String(idx + 1).padStart(4, '0') + ext;
        const outPath = path.join(extractDir, outName);
        // Raw original bytes untouched — 100% lossless quality!
        const raw = entry.getData();
        await fs.promises.writeFile(outPath, raw);
        outNames[idx] = outName;
      }));
    }

    await fs.promises.writeFile(path.join(extractDir, '.ready.json'), JSON.stringify(outNames), 'utf8');
    touchCacheDir(extractDir);
    return outNames.map(n => toFileUrl(path.join(extractDir, n)));
  })();

  inflightExtracts.set(extractDir, job);
  try {
    return await job;
  } finally {
    inflightExtracts.delete(extractDir);
  }
}

function preExtractArchive(filePath) {
  try {
    if (!filePath || !fs.existsSync(filePath)) return;
    const ext = path.extname(filePath).toLowerCase();
    if (ext !== '.cbz' && ext !== '.zip') return;
    extractArchiveToCache(filePath).catch(() => {});
  } catch {}
}

/**
 * Open local .cbz / .zip comic archive losslessly with LRU caching.
 */
async function openLocalArchive(filePath, extra = {}) {
  const ext = path.extname(filePath).toLowerCase();
  const baseName = path.basename(filePath, ext);
  if (ext !== '.cbz' && ext !== '.zip') {
    throw new Error('Only .cbz and .zip comic archives are supported directly (or choose an Image Folder).');
  }

  const imageUrls = await extractArchiveToCache(filePath);
  return {
    sourceUrl: toFileUrl(filePath),
    chapterPath: filePath,
    mangaTitle: extra.seriesTitle || baseName,
    chapterTitle: extra.chapterTitle || `${baseName} (${imageUrls.length} pages)`,
    coverUrl: imageUrls[0],
    imageUrls,
    prevChapterUrl: '',
    nextChapterUrl: '',
    prevChapter: extra.prevChapter || null,
    nextChapter: extra.nextChapter || null,
    seriesKey: extra.seriesKey || '',
    chapterIndex: typeof extra.chapterIndex === 'number' ? extra.chapterIndex : -1,
    totalChapters: typeof extra.totalChapters === 'number' ? extra.totalChapters : 1,
    initialPageIndex: typeof extra.initialPageIndex === 'number' ? extra.initialPageIndex : 0,
    isLocal: true
  };
}

/**
 * Zero-copy local image folder reader — Chromium reads your original files directly from disk!
 */
function openLocalFolder(folderPath, extra = {}) {
  const baseName = path.basename(folderPath);
  const files = fs.readdirSync(folderPath)
    .filter(f => IMAGE_EXTS.has(path.extname(f).toLowerCase()))
    .sort(naturalCompare);

  if (!files.length) throw new Error('No image files found in this folder.');
  const imageUrls = files.map(f => toFileUrl(path.join(folderPath, f)));
  return {
    sourceUrl: toFileUrl(folderPath),
    chapterPath: folderPath,
    mangaTitle: extra.seriesTitle || baseName,
    chapterTitle: extra.chapterTitle || `${baseName} (${imageUrls.length} pages)`,
    coverUrl: imageUrls[0],
    imageUrls,
    prevChapterUrl: '',
    nextChapterUrl: '',
    prevChapter: extra.prevChapter || null,
    nextChapter: extra.nextChapter || null,
    seriesKey: extra.seriesKey || '',
    chapterIndex: typeof extra.chapterIndex === 'number' ? extra.chapterIndex : -1,
    totalChapters: typeof extra.totalChapters === 'number' ? extra.totalChapters : 1,
    initialPageIndex: typeof extra.initialPageIndex === 'number' ? extra.initialPageIndex : 0,
    isLocal: true
  };
}

async function openLocalChapter(chapterPath, kind, extra = {}) {
  if (!fs.existsSync(chapterPath)) {
    throw new Error(`File or folder not found:\n${chapterPath}\n\nTry clicking Rescan on your Library.`);
  }
  const actualKind = kind || (fs.statSync(chapterPath).isDirectory() ? 'folder' : 'archive');
  return actualKind === 'folder'
    ? openLocalFolder(chapterPath, extra)
    : await openLocalArchive(chapterPath, extra);
}

module.exports = { openLocalArchive, openLocalFolder, openLocalChapter, preExtractArchive };
