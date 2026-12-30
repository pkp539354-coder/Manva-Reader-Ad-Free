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

/**
 * YACReader bonus: open local .cbz / .zip comic archives or image folders
 * right inside the same P K Reader reader with loupe zoom, filters, and double-page spread!
 */
function openLocalArchive(filePath) {
  const ext = path.extname(filePath).toLowerCase();
  const baseName = path.basename(filePath, ext);
  if (ext !== '.cbz' && ext !== '.zip') {
    throw new Error('Only .cbz and .zip comic archives are supported directly (or choose an Image Folder).');
  }
  const zip = new AdmZip(filePath);
  const extractDir = path.join(os.tmpdir(), 'kuroshield_comic_' + Date.now() + '_' + Math.random().toString(36).slice(2, 6));
  fs.mkdirSync(extractDir, { recursive: true });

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
    mangaTitle: baseName,
    chapterTitle: `${baseName} (Local Archive • ${imageUrls.length} pages)`,
    coverUrl: imageUrls[0],
    imageUrls,
    prevChapterUrl: '',
    nextChapterUrl: '',
    isLocal: true
  };
}

function openLocalFolder(folderPath) {
  const baseName = path.basename(folderPath);
  const files = fs.readdirSync(folderPath)
    .filter(f => IMAGE_EXTS.has(path.extname(f).toLowerCase()))
    .sort(naturalCompare);

  if (!files.length) throw new Error('No image files found in this folder.');
  const imageUrls = files.map(f => toFileUrl(path.join(folderPath, f)));
  return {
    sourceUrl: toFileUrl(folderPath),
    mangaTitle: baseName,
    chapterTitle: `${baseName} (Local Folder • ${imageUrls.length} pages)`,
    coverUrl: imageUrls[0],
    imageUrls,
    prevChapterUrl: '',
    nextChapterUrl: '',
    isLocal: true
  };
}

module.exports = { openLocalArchive, openLocalFolder };
