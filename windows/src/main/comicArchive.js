const fs = require('fs');
const path = require('path');
const os = require('os');
const AdmZip = require('adm-zip');

const IMAGE_EXTS = new Set(['.jpg', '.jpeg', '.png', '.webp', '.gif', '.bmp', '.avif']);

function naturalCompare(a, b) {
  return a.localeCompare(b, undefined, { numeric: true, sensitivity: 'base' });
}

function toFileUrl(filePath) {
  const normalized = filePath.replace(/\\/g, '/');
  return normalized.startsWith('/') ? `file://${encodeURI(normalized)}` : `file:///${encodeURI(normalized)}`;
}

let lastExtractDir = '';

function cleanupPrevTemp() {
  if (!lastExtractDir) return;
  try {
    fs.rmSync(lastExtractDir, { recursive: true, force: true });
  } catch {}
  lastExtractDir = '';
}

/**
 * YACReader bonus: open local .cbz / .zip comic archives or image folders
 * right inside the same KuroShield reader with loupe zoom, filters, and double-page spread!
 */
function openLocalArchive(filePath, extra = {}) {
  const ext = path.extname(filePath).toLowerCase();
  const baseName = path.basename(filePath, ext);
  if (ext !== '.cbz' && ext !== '.zip') {
    throw new Error('Only .cbz and .zip comic archives are supported directly (or choose an Image Folder).');
  }
  cleanupPrevTemp();
  const zip = new AdmZip(filePath);
  const extractDir = path.join(os.tmpdir(), 'kuroshield_comic_' + Date.now() + '_' + Math.random().toString(36).slice(2, 6));
  fs.mkdirSync(extractDir, { recursive: true });
  lastExtractDir = extractDir;

  const entries = zip.getEntries()
    .filter(e => !e.isDirectory && IMAGE_EXTS.has(path.extname(e.entryName).toLowerCase()) && !e.entryName.includes('__MACOSX'))
    .sort((a, b) => naturalCompare(a.entryName, b.entryName));

  if (!entries.length) throw new Error('No images found inside this archive.');

  const imageUrls = [];
  entries.forEach((entry, idx) => {
    const outName = String(idx + 1).padStart(4, '0') + path.extname(entry.entryName).toLowerCase();
    const outPath = path.join(extractDir, outName);
    fs.writeFileSync(outPath, entry.getData());
    imageUrls.push(toFileUrl(outPath));
  });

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

function openLocalChapter(chapterPath, kind, extra = {}) {
  if (!fs.existsSync(chapterPath)) {
    throw new Error(`File or folder not found:\n${chapterPath}\n\nTry clicking Rescan on your Library.`);
  }
  const actualKind = kind || (fs.statSync(chapterPath).isDirectory() ? 'folder' : 'archive');
  return actualKind === 'folder'
    ? openLocalFolder(chapterPath, extra)
    : openLocalArchive(chapterPath, extra);
}

module.exports = { openLocalArchive, openLocalFolder, openLocalChapter };
