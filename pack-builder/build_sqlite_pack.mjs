import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { DatabaseSync } from 'node:sqlite';
import * as pdfjs from 'file:///C:/ds/node_modules/pdfjs-dist/legacy/build/pdf.mjs';

const WORKSPACE = 'c:/ds/slm data';
const MATH_PDF = path.join(WORKSPACE, 'math ch1.pdf');
const TAMIL_CRAWL_MAIN =
  'C:/Users/mylam/.gemini/antigravity/brain/1844c9a7-b7aa-48df-b1a1-90114895e14a/.system_generated/steps/228/output.txt';
const TAMIL_CRAWL_EXTRA =
  'C:/Users/mylam/.gemini/antigravity/brain/1844c9a7-b7aa-48df-b1a1-90114895e14a/.system_generated/steps/223/output.txt';
const TAMIL_CH3_EXTRA =
  'C:/Users/mylam/.gemini/antigravity/brain/1844c9a7-b7aa-48df-b1a1-90114895e14a/.system_generated/steps/366/output.txt';
const TAMIL_COMBINED_OUT = path.join(
  WORKSPACE,
  'modified_book_perfect_unicode_tamil.txt'
);
const MATH_COMBINED_OUT = path.join(
  WORKSPACE,
  'math_ch1_perfect_unicode.txt'
);
const TAMIL_EVAL_TXT = path.join(
  WORKSPACE,
  'tamil_eval_110_questions_and_answers.txt'
);
const MATH_EVAL_TXT = path.join(
  WORKSPACE,
  'math_eval_100_questions_and_answers.txt'
);
const TAMIL_SYN_TXT = path.join(
  WORKSPACE,
  'tamil_200_synonyms_and_meanings.txt'
);

const EXTRACTED_DIR = path.join(WORKSPACE, 'extracted_text');
const MATH_DIR = path.join(EXTRACTED_DIR, 'math');
const TAMIL_DIR = path.join(EXTRACTED_DIR, 'tamil');
const MATH_SQLITE_OUT = path.join(WORKSPACE, 'math_pack.sqlite');
const TAMIL_SQLITE_OUT = path.join(WORKSPACE, 'tamil_pack.sqlite');

// Parameterized max chunk size & overlap (for Day 5 size comparison)
const argSize = process.argv.find((a) => a.startsWith('--max-chunk-size='));
const MAX_CHUNK_SIZE = argSize ? parseInt(argSize.split('=')[1], 10) : 1000;
const argOverlap = process.argv.find((a) => a.startsWith('--chunk-overlap='));
const CHUNK_OVERLAP = argOverlap ? parseInt(argOverlap.split('=')[1], 10) : 150;

function normalizeText(s) {
  return s.normalize('NFC').replace(/\s+/g, ' ').trim();
}

const PUA_MAP = {
  '\uF020': ' ',
  '\uF028': '(',
  '\uF029': ')',
  '\uF02B': '+',
  '\uF02D': '-',
  '\uF02E': '.',
  '\uF031': '', // underbrace left
  '\uF032': '', // underbrace mid
  '\uF033': '', // underbrace right
  '\uF034': '', // underbrace bar
  '\uF03D': '=',
  '\uF04D': '⋮',
  '\uF05B': '[',
  '\uF05D': ']',
  '\uF061': 'α',
  '\uF062': 'β',
  '\uF067': 'γ',
  '\uF06C': 'λ',
  '\uF070': 'π',
  '\uF07B': '{',
  '\uF07D': '}',
  '\uF0A2': '′',
  '\uF0A3': '≤',
  '\uF0B4': '×',
  '\uF0B9': '≠',
  '\uF0D7': '·',
  '\uF0E6': '(',
  '\uF0E7': '(',
  '\uF0E8': '(',
  '\uF0F6': ')',
  '\uF0F7': ')',
  '\uF0F8': ')',
  '\uF0EC': '{',
  '\uF0ED': '{',
  '\uF0EE': '{',
  '\uF0FC': '}',
  '\uF0FD': '}',
  '\uF0FE': '}',
};

function cleanMathPageText(raw, pageNum) {
  let s = raw.normalize('NFC');
  // Replace Private-Use-Area Symbol/MT Extra glyphs with standard Unicode
  s = s.replace(/[\uE000-\uF8FF]/g, (ch) =>
    ch in PUA_MAP ? PUA_MAP[ch] : ' '
  );
  // Remove common NCERT running headers/footers & stray page numbers
  s = s
    .replace(/\bReprint\s+20\d{2}-\d{2}\b/gi, '')
    .replace(/\bR\s*EAL\s+N\s*UMBERS\b/g, '')
    .replace(/\bP\s*OLYNOMIALS\b/g, '')
    .replace(/\bA\s*RITHMETIC\s+P\s*ROGRESSIONS\b/g, '')
    .replace(/\bM\s*ATHEMATICS\b/g, '')
    .replace(new RegExp(`^\\s*${pageNum}\\s+`), '')
    .replace(new RegExp(`\\s+${pageNum}\\s*$`), '')
    .replace(/\s+/g, ' ')
    .trim();
  return s;
}

function detectMathChapter(pageNum) {
  if (pageNum <= 9) return { code: 'c01', name: 'Chapter 1: Real Numbers' };
  if (pageNum <= 23) return { code: 'c02', name: 'Chapter 2: Polynomials' };
  return { code: 'c05', name: 'Chapter 5: Arithmetic Progressions' };
}

function chunkTextBySize(text, maxSize, overlap = CHUNK_OVERLAP) {
  if (text.length <= maxSize) return [text];
  const chunks = [];
  let start = 0;
  while (start < text.length) {
    let end = Math.min(start + maxSize, text.length);
    if (end < text.length) {
      let splitIdx = text.lastIndexOf('. ', end);
      if (splitIdx <= start + maxSize * 0.4) {
        splitIdx = text.lastIndexOf(' ', end);
      }
      if (splitIdx > start) end = splitIdx + 1;
    }
    const piece = text.slice(start, end).trim();
    if (piece) chunks.push(piece);
    if (end >= text.length) break;
    const nextStart = Math.max(start + 1, end - overlap);
    start = nextStart;
  }
  return chunks;
}

async function extractMathPages() {
  fs.mkdirSync(MATH_DIR, { recursive: true });
  const data = new Uint8Array(fs.readFileSync(MATH_PDF));
  const doc = await pdfjs.getDocument({ data, verbosity: 0 }).promise;
  const pages = [];
  const combined = [];

  for (let p = 1; p <= doc.numPages; p++) {
    const page = await doc.getPage(p);
    const tc = await page.getTextContent();
    const raw = tc.items.map((i) => i.str).join(' ');
    const cleaned = cleanMathPageText(raw, p);
    const ch = detectMathChapter(p);

    const fileName = `page_${String(p).padStart(2, '0')}.txt`;
    const pageContent = `# ${ch.name} | Page ${p}\n\n${cleaned}\n`;
    fs.writeFileSync(path.join(MATH_DIR, fileName), pageContent, 'utf8');
    combined.push(pageContent);
    pages.push({ page: p, chapter: ch, text: cleaned });
  }
  fs.writeFileSync(MATH_COMBINED_OUT, combined.join('\n---\n\n'), 'utf8');
  return pages;
}

function buildMathChunks(pages) {
  const chunks = [];
  let currentSection = 'Introduction';
  let secCounter = {};

  for (const p of pages) {
    // Detect section headings like "1.2 The Fundamental Theorem of Arithmetic"
    const matches = [
      ...p.text.matchAll(/\b(\d+\.\d+)\s+([A-Z][A-Za-z0-9\s,’'()-]{3,55}?)(?=\s+(?:In|For|Consider|Let|We|Now|You|Theorem|Example|EXERCISE|Note|Thus|So)\b|$)/g),
    ];

    if (matches.length > 0) {
      currentSection = `${matches[0][1]} ${matches[0][2].trim()}`;
    }

    const chKey = p.chapter.code;
    secCounter[chKey] = (secCounter[chKey] || 0) + 1;
    const secCode = `s${String(secCounter[chKey]).padStart(2, '0')}`;
    const headingPath = `Class 10 Maths > ${p.chapter.name} > ${currentSection}`;

    const parts = chunkTextBySize(p.text, MAX_CHUNK_SIZE);
    parts.forEach((part, idx) => {
      const partSuffix = parts.length > 1 ? `_p${idx + 1}` : '';
      chunks.push({
        chunk_id: `math10_${chKey}_${secCode}${partSuffix}`,
        chapter: p.chapter.name,
        section: currentSection,
        heading_path: headingPath,
        page: p.page,
        content_language: 'en',
        text: normalizeText(part),
      });
    });
  }
  return chunks;
}

// Exact page ranges in modified book.pdf (Pages 1–70) for each Class 10 Tamil lesson ID
const TAMIL_PDF_PAGE_RANGES = {
  11801: [1, 1],
  11802: [2, 3],
  11803: [4, 7],
  11804: [8, 9],
  11805: [10, 13],
  11806: [14, 16],
  11807: [16, 18],
  11808: [19, 21],
  11809: [22, 22],
  11810: [23, 27],
  11811: [28, 28],
  11812: [29, 30],
  11813: [31, 34],
  11814: [35, 37],
  11815: [38, 40],
  11816: [41, 44],
  11817: [45, 45],
  11818: [46, 50],
  11819: [51, 52],
  11820: [53, 54],
  11821: [55, 57],
  11822: [58, 60],
  11823: [66, 70],
  11824: [61, 65],
  11825: [63, 65],
  11826: [66, 70],
};

function interpolatePage(range, partIdx, totalParts) {
  const [startPg, endPg] = range || [1, 1];
  if (totalParts <= 1 || startPg === endPg) return startPg;
  return Math.round(startPg + (partIdx / (totalParts - 1)) * (endPg - startPg));
}

function cleanTamilMarkdownLine(line) {
  return line
    .replace(/!\[[^\]]*\]\([^)]*\)/g, '')
    .replace(/\[([^\]]+)\]\([^)]*\)/g, '$1')
    .replace(/\*\*([^*]+)\*\*/g, '$1')
    .replace(/__([^_]+)__/g, '$1')
    .replace(/\*([^*]+)\*/g, '$1')
    .replace(/`([^`]+)`/g, '$1')
    .replace(/\[\.\.\.\]/g, '')
    .replace(/\s+/g, ' ')
    .trim();
}

function extractTamilChapters() {
  fs.mkdirSync(TAMIL_DIR, { recursive: true });
  const mainRes = JSON.parse(fs.readFileSync(TAMIL_CRAWL_MAIN, 'utf8')).results || [];
  const extraRes = JSON.parse(fs.readFileSync(TAMIL_CRAWL_EXTRA, 'utf8')).results || [];
  const ch3Res = JSON.parse(fs.readFileSync(TAMIL_CH3_EXTRA, 'utf8')).results || [];

  const byUrl = new Map();
  for (const r of [...extraRes, ...mainRes, ...ch3Res]) {
    if (!r || !r.url) continue;
    const normUrl = r.url.replace(/\/+$/, '');
    const m = normUrl.match(/_(\d+)$/);
    const id = m ? parseInt(m[1], 10) : 999999;
    // Chapters 1-3 (இயல் 1 - இயல் 3, matching modified book.pdf): IDs 11801..11826
    if (id < 11801 || id > 11826) continue;
    if (!/[\u0B80-\u0BFF]/.test(r.raw_content || '')) continue;
    const prev = byUrl.get(normUrl);
    if (!prev || r.raw_content.length > prev.raw_content.length) {
      byUrl.set(normUrl, { id, url: normUrl, raw_content: r.raw_content });
    }
  }

  const sorted = Array.from(byUrl.values()).sort((a, b) => a.id - b.id);
  const chunks = [];
  const combinedSections = [];

  sorted.forEach((item, idx) => {
    const chCode =
      item.id <= 11808 ? 'c01' : item.id <= 11816 ? 'c02' : 'c03';
    const chName =
      chCode === 'c01'
        ? 'இயல் 1: அமுத ஊற்று'
        : chCode === 'c02'
          ? 'இயல் 2: உயிரின் ஓசை'
          : 'இயல் 3: கூட்டாஞ்சோறு';

    const lines = item.raw_content.split(/\r?\n/);
    let sectionTitle = `பாடப்பகுதி ${idx + 1}`;
    const cleanLines = [];

    for (const raw of lines) {
      const t = raw.trim();
      if (!t) continue;
      if (/^(Related Articles|Comments|Leave a Reply|Tags:|Copyright|Post Views)/i.test(t)) break;
      if (/^(Prev Page|Next Page|Posted On|Home\s*\||\* \[Prev|\* \[Next|\[Home\])/i.test(t)) continue;

      const hMatch = t.match(/^(#{1,4})\s+(.+)$/);
      if (hMatch) {
        const cleaned = cleanTamilMarkdownLine(hMatch[2]);
        if (cleaned && /[\u0B80-\u0BFF]/.test(cleaned)) {
          if (hMatch[1].length === 1) sectionTitle = cleaned;
          else cleanLines.push(cleaned);
        }
        continue;
      }

      const cleaned = cleanTamilMarkdownLine(t);
      if (!cleaned) continue;
      if (/^Home\s*\|/i.test(cleaned)) continue;
      if (/தமிழ்நாடு பள்ளி சமச்சீர் புத்தகங்கள்/i.test(cleaned) && cleaned.length < 150) continue;
      if (!/[\u0B80-\u0BFF]/.test(cleaned) && !/^(Question|Answer|\d+\.)/i.test(cleaned)) continue;
      cleanLines.push(cleaned);
    }

    const fullText = normalizeText(cleanLines.join(' '));
    const fileName = `ta_${chCode}_${String(idx + 1).padStart(2, '0')}.txt`;
    const fileContent = `# ${chName} > ${sectionTitle}\n\n${cleanLines.join('\n\n')}\n`;
    fs.writeFileSync(path.join(TAMIL_DIR, fileName), fileContent, 'utf8');
    combinedSections.push(fileContent);

    const parts = chunkTextBySize(fullText, MAX_CHUNK_SIZE);
    const pageRange = TAMIL_PDF_PAGE_RANGES[item.id] || [1, 1];
    parts.forEach((part, pIdx) => {
      const partSuffix = parts.length > 1 ? `_p${pIdx + 1}` : '';
      const pdfPage = interpolatePage(pageRange, pIdx, parts.length);
      chunks.push({
        chunk_id: `tamil10_${chCode}_s${String(idx + 1).padStart(2, '0')}${partSuffix}`,
        chapter: chName,
        section: sectionTitle,
        heading_path: `Class 10 Tamil > ${chName} > ${sectionTitle} (Page ${pdfPage})`,
        page: pdfPage,
        content_language: 'ta',
        text: part,
      });
    });
  });

  fs.writeFileSync(TAMIL_COMBINED_OUT, combinedSections.join('\n---\n\n'), 'utf8');
  return chunks;
}

function inferEvalPdfPage(chapterTitle, lang) {
  if (lang === 'en') {
    if (/Chapter 1|Exercise 1\.1/i.test(chapterTitle)) return 5;
    if (/Exercise 1\.2/i.test(chapterTitle)) return 9;
    if (/Chapter 2|Exercise 2/i.test(chapterTitle)) return 23;
    if (/Exercise 5\.1/i.test(chapterTitle)) return 30;
    if (/Exercise 5\.2/i.test(chapterTitle)) return 36;
    if (/Exercise 5\.3/i.test(chapterTitle)) return 43;
    if (/Exercise 5\.4/i.test(chapterTitle)) return 46;
    if (/Chapter 5/i.test(chapterTitle)) return 24;
    return 1;
  }
  if (/இயல் 1/.test(chapterTitle)) return 16;
  if (/இயல் 2/.test(chapterTitle)) return 38;
  if (/இயல் 3/.test(chapterTitle)) return 61;
  return 1;
}

function extractEvalChunks(filePath, idPrefix, subjectLabel, lang) {
  if (!fs.existsSync(filePath)) return [];
  const raw = fs.readFileSync(filePath, 'utf8').normalize('NFC');
  // Load Part 1 (Custom Q&A) and Part 2 (Book-Back Q&A); exclude Part 3 (Out-of-scope questions)
  const inScope = raw.split('PART 3:')[0];
  const sections = inScope.split(/^##\s+/m).slice(1);
  const chunks = [];

  sections.forEach((sec, sIdx) => {
    const lines = sec.split(/\r?\n/);
    const chapterTitle = (lines[0] || 'Q&A').trim();
    const pdfPage = inferEvalPdfPage(chapterTitle, lang);
    const body = normalizeText(
      lines
        .slice(1)
        .filter((l) => !/^=+$/.test(l.trim()) && !/^PART\s+\d+:/i.test(l.trim()))
        .join(' ')
    );
    const parts = chunkTextBySize(body, MAX_CHUNK_SIZE);
    parts.forEach((part, pIdx) => {
      const partSuffix = parts.length > 1 ? `_p${pIdx + 1}` : '';
      chunks.push({
        chunk_id: `${idPrefix}_s${String(sIdx + 1).padStart(2, '0')}${partSuffix}`,
        chapter: chapterTitle,
        section: 'Custom & Book-Back Q&A',
        heading_path: `${subjectLabel} > Q&A > ${chapterTitle} (Page ${pdfPage})`,
        page: pdfPage,
        content_language: lang,
        text: part,
      });
    });
  });
  return chunks;
}

function extractTamilSynonyms(filePath) {
  if (!fs.existsSync(filePath)) return { chunks: [], entries: [] };
  const raw = fs.readFileSync(filePath, 'utf8').normalize('NFC');
  const blocks = raw.split(/\r?\n\r?\n/).filter((b) => /^\d+\.\s+/.test(b.trim()));
  const entries = [];
  const lines = [];

  for (const b of blocks) {
    const bLines = b.trim().split(/\r?\n/);
    const term = bLines[0].replace(/^\d+\.\s+/, '').trim();
    const synLine = (bLines[1] || '').replace(/^\s*இணைச்சொற்கள்\s*\(Synonyms\):\s*/, '').trim();
    const meanLine = (bLines[2] || '').replace(/^\s*பொருள்\s*\(Meaning\):\s*/, '').trim();
    const formatted = `${term}: இணைச்சொற்கள் — ${synLine}. பொருள் — ${meanLine}.`;
    lines.push(formatted);
    entries.push({ term, synLine, meanLine, formatted });
  }

  const chunks = [];
  let buf = '';
  let idx = 1;
  const flush = () => {
    if (!buf.trim()) return;
    chunks.push({
      chunk_id: `tamil10_syn_s${String(idx).padStart(2, '0')}`,
      chapter: 'தமிழ் இணைச்சொற்கள் மற்றும் பொருள் (200 சொற்கள்)',
      section: 'Synonyms & Meanings',
      heading_path: 'Tamil Vocabulary > Synonyms & Meanings (200 Words)',
      page: idx,
      content_language: 'ta',
      text: normalizeText(buf),
    });
    idx++;
    buf = '';
  };

  for (const l of lines) {
    if (buf.length + l.length + 1 > MAX_CHUNK_SIZE && buf.length > 0) {
      flush();
    }
    buf += (buf ? ' ' : '') + l;
  }
  flush();

  return { chunks, entries };
}

function buildSqlitePack(allChunks, { outPath, packId, includeMathGlossary = false, synEntries = [], queries = [] }) {
  if (fs.existsSync(outPath)) fs.unlinkSync(outPath);
  const db = new DatabaseSync(outPath);

  db.exec(`
    CREATE TABLE chunks(
      chunk_id TEXT PRIMARY KEY,
      chapter TEXT,
      section TEXT,
      heading_path TEXT,
      page INTEGER,
      content_language TEXT,
      text TEXT
    );
    CREATE VIRTUAL TABLE chunks_fts USING fts5(
      text,
      heading_path,
      content='chunks',
      content_rowid='rowid'
    );
    CREATE TABLE chunk_vec(
      chunk_id TEXT PRIMARY KEY,
      embedding BLOB
    );
    CREATE TABLE glossary(
      term TEXT,
      language TEXT,
      meaning_en TEXT,
      chunk_id TEXT
    );
    CREATE TABLE meta(
      key TEXT PRIMARY KEY,
      value TEXT
    );
  `);

  const insertChunk = db.prepare(
    'INSERT INTO chunks (chunk_id, chapter, section, heading_path, page, content_language, text) VALUES (?, ?, ?, ?, ?, ?, ?)'
  );
  const insertVec = db.prepare(
    'INSERT INTO chunk_vec (chunk_id, embedding) VALUES (?, ?)'
  );

  // 384-float placeholder vector (1536 bytes) until Granite 97M R2 ONNX is supplied
  const zeroVec = Buffer.from(new Float32Array(384).buffer);
  const hasher = crypto.createHash('sha256');

  db.exec('BEGIN');
  for (const c of allChunks) {
    insertChunk.run(
      c.chunk_id,
      c.chapter,
      c.section,
      c.heading_path,
      c.page,
      c.content_language,
      c.text
    );
    insertVec.run(c.chunk_id, zeroVec);
    hasher.update(`${c.chunk_id}|${c.text}\n`);
  }
  db.exec('COMMIT');

  // Fill FTS5 table
  db.exec(
    'INSERT INTO chunks_fts(rowid, text, heading_path) SELECT rowid, text, heading_path FROM chunks;'
  );

  // Populate sample glossary terms linked to real chunks
  const findChunk = (kw, lang) => {
    const row = db
      .prepare('SELECT chunk_id FROM chunks WHERE content_language = ? AND text LIKE ? LIMIT 1')
      .get(lang, `%${kw}%`);
    if (row) return row.chunk_id;
    const fallback = db
      .prepare('SELECT chunk_id FROM chunks WHERE content_language = ? LIMIT 1')
      .get(lang);
    return fallback ? fallback.chunk_id : '';
  };

  const glossaryTerms = [];
  if (includeMathGlossary) {
    glossaryTerms.push(
      ['Fundamental Theorem of Arithmetic', 'en', 'Every composite number can be factorised as a product of primes uniquely', findChunk('Fundamental Theorem', 'en')],
      ['HCF', 'en', 'Highest Common Factor of positive integers', findChunk('HCF', 'en')],
      ['Polynomial', 'en', 'Algebraic expression of variables and coefficients', findChunk('polynomial', 'en')],
      ['Arithmetic Progression', 'en', 'Sequence of numbers with constant common difference', findChunk('arithmetic progression', 'en')]
    );
  }

  for (const e of synEntries) {
    glossaryTerms.push([
      e.term,
      'ta',
      `${e.meanLine} | இணைச்சொற்கள்: ${e.synLine}`,
      findChunk(e.term, 'ta'),
    ]);
  }

  const insertGloss = db.prepare(
    'INSERT INTO glossary (term, language, meaning_en, chunk_id) VALUES (?, ?, ?, ?)'
  );
  for (const g of glossaryTerms) {
    insertGloss.run(...g);
  }

  // Record metadata
  const sha256 = hasher.digest('hex');
  const metaRows = [
    ['pack_id', packId],
    ['version', '1.0.0'],
    ['embedder_id', 'pending:granite-97m-r2-onnx (CLS, normalized, no_prefix, 384d)'],
    ['chunking_version', 'heading_section_v1'],
    ['max_chunk_size', String(MAX_CHUNK_SIZE)],
    ['chunk_overlap', String(CHUNK_OVERLAP)],
    ['unicode_normalization', 'NFC'],
    ['schema_version', '1'],
    ['sha256', sha256],
  ];
  const insertMeta = db.prepare('INSERT INTO meta (key, value) VALUES (?, ?)');
  for (const [k, v] of metaRows) insertMeta.run(k, v);

  // Validation
  const cCount = db.prepare('SELECT COUNT(*) AS n FROM chunks').get().n;
  const fCount = db.prepare('SELECT COUNT(*) AS n FROM chunks_fts').get().n;
  const vCount = db.prepare('SELECT COUNT(*) AS n FROM chunk_vec').get().n;
  console.log(`\n=== ${path.basename(outPath)} (${packId}) ===`);
  console.log(`Row counts -> chunks: ${cCount}, chunks_fts: ${fCount}, chunk_vec: ${vCount}, glossary: ${glossaryTerms.length}`);

  for (const q of queries) {
    const hits = db
      .prepare(
        'SELECT c.chunk_id, c.heading_path FROM chunks_fts f JOIN chunks c ON c.rowid = f.rowid WHERE chunks_fts MATCH ? LIMIT 2'
      )
      .all(q);
    console.log(`FTS5 "${q}" ->`, hits.map((h) => h.chunk_id).join(', '));
  }

  console.log('SHA256:', sha256);
  db.close();
}

async function main() {
  console.log(`Building SQLite packs with MAX_CHUNK_SIZE=${MAX_CHUNK_SIZE}, CHUNK_OVERLAP=${CHUNK_OVERLAP}...`);
  const mathPages = await extractMathPages();
  const mathChunks = buildMathChunks(mathPages);
  const tamilChunks = extractTamilChapters();
  const tamilEvalChunks = extractEvalChunks(TAMIL_EVAL_TXT, 'tamil10_eval', 'Class 10 Tamil', 'ta');
  const mathEvalChunks = extractEvalChunks(MATH_EVAL_TXT, 'math10_eval', 'Class 10 Maths', 'en');
  const { chunks: synChunks, entries: synEntries } = extractTamilSynonyms(TAMIL_SYN_TXT);

  const allMath = [...mathChunks, ...mathEvalChunks];
  const allTamil = [...tamilChunks, ...tamilEvalChunks, ...synChunks];

  console.log(
    `Extracted ${mathPages.length} Math pages -> ${mathChunks.length} chunks; Math Eval Q&A -> ${mathEvalChunks.length}; Tamil -> ${tamilChunks.length}; Tamil Eval Q&A -> ${tamilEvalChunks.length}; Tamil Synonyms -> ${synChunks.length} chunks.`
  );

  buildSqlitePack(allMath, {
    outPath: MATH_SQLITE_OUT,
    packId: 'tn_std10_math_v1',
    includeMathGlossary: true,
    synEntries: [],
    queries: ['Euclid', 'Fundamental Theorem', 'polynomial', 'arithmetic progression', 'HCF'],
  });

  buildSqlitePack(allTamil, {
    outPath: TAMIL_SQLITE_OUT,
    packId: 'tn_std10_tamil_v1',
    includeMathGlossary: false,
    synEntries,
    queries: ['அன்னை', 'விருந்து', 'விரிச்சி', 'சூரியன்', 'திருக்குறள்'],
  });
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
