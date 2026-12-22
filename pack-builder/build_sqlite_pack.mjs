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

const TAMIL_EVAL_TXT = path.join(WORKSPACE, 'tamil_eval_110_questions_and_answers.txt');
const MATH_EVAL_TXT = path.join(WORKSPACE, 'math_eval_100_questions_and_answers.txt');
const TAMIL_SYN_TXT = path.join(WORKSPACE, 'tamil_200_synonyms_and_meanings.txt');

const TOKENIZER_PATH =
  'C:/Users/mylam/.gemini/antigravity/brain/1844c9a7-b7aa-48df-b1a1-90114895e14a/scratch/OfflineEducationSLM/Inference/Granite/tokenizer.json';

const EXTRACTED_DIR = path.join(WORKSPACE, 'extracted_text');
const MATH_DIR = path.join(EXTRACTED_DIR, 'math');
const TAMIL_DIR = path.join(EXTRACTED_DIR, 'tamil');
const MATH_SQLITE_OUT = path.join(WORKSPACE, 'math_pack.sqlite');
const TAMIL_SQLITE_OUT = path.join(WORKSPACE, 'tamil_pack.sqlite');
const TAMIL_COMBINED_OUT = path.join(WORKSPACE, 'modified_book_perfect_unicode_tamil.txt');
const MATH_COMBINED_OUT = path.join(WORKSPACE, 'math_ch1_perfect_unicode.txt');

// CLI parameters (token-based!)
const getArgNum = (name, def) => {
  const a = process.argv.find((x) => x.startsWith(`--${name}=`));
  return a ? parseInt(a.split('=')[1], 10) : def;
};
const TARGET_TOKENS = getArgNum('target-tokens', 180);
const MAX_TOKENS = getArgNum('max-tokens', 235); // hard cap <= 240 so topK=3 fits in 600 tokens

// ---------------- Granite 97M R2 BPE Tokenizer ----------------
function loadGraniteTokenizer(tokPath) {
  const tok = JSON.parse(fs.readFileSync(tokPath, 'utf8'));
  const merges = new Map();
  (tok.model.merges || []).forEach((m, i) => {
    merges.set(Array.isArray(m) ? m.join(' ') : m, i);
  });
  const bs = [...Array(94).keys()]
    .map((i) => i + 33)
    .concat(
      [...Array(13).keys()].map((i) => i + 161),
      [173],
      [...Array(82).keys()].map((i) => i + 174)
    );
  let n = 0;
  const byteMap = new Map();
  for (let b = 0; b < 256; b++) {
    if (bs.includes(b)) byteMap.set(b, String.fromCharCode(b));
    else {
      byteMap.set(b, String.fromCharCode(256 + n));
      n++;
    }
  }
  const cache = new Map();
  function bpe(word) {
    if (word.length <= 1) return word;
    let pairs = [];
    for (let i = 0; i < word.length - 1; i++) pairs.push([word[i], word[i + 1]]);
    while (true) {
      let best = null;
      let bestRank = Infinity;
      for (const [a, b] of pairs) {
        const r = merges.get(`${a} ${b}`);
        if (r !== undefined && r < bestRank) {
          bestRank = r;
          best = [a, b];
        }
      }
      if (!best) break;
      const [f, s] = best;
      const nw = [];
      let i = 0;
      while (i < word.length) {
        if (i < word.length - 1 && word[i] === f && word[i + 1] === s) {
          nw.push(f + s);
          i += 2;
        } else {
          nw.push(word[i]);
          i += 1;
        }
      }
      word = nw;
      if (word.length === 1) break;
      pairs = [];
      for (let j = 0; j < word.length - 1; j++) pairs.push([word[j], word[j + 1]]);
    }
    return word;
  }

  return function countTokens(text) {
    if (!text) return 0;
    let total = 2; // CLS + SEP
    const parts = text.match(/\S+|\s+/g) || [];
    for (const p of parts) {
      let cnt = cache.get(p);
      if (cnt === undefined) {
        const bytes = Buffer.from(p, 'utf8');
        cnt = bpe([...bytes].map((b) => byteMap.get(b))).length;
        cache.set(p, cnt);
      }
      total += cnt;
    }
    return total;
  };
}

const countTokens = loadGraniteTokenizer(TOKENIZER_PATH);

function normalizeText(s) {
  return s.normalize('NFC').replace(/[ \t]+/g, ' ').trim();
}

// ---------------- Sentence & Grapheme Safe Splitting ----------------
const sentSegEn = new Intl.Segmenter('en', { granularity: 'sentence' });
const sentSegTa = new Intl.Segmenter('ta', { granularity: 'sentence' });
const wordSeg = new Intl.Segmenter('en', { granularity: 'word' });

function splitSentences(text, lang) {
  const seg = lang === 'ta' ? sentSegTa : sentSegEn;
  return Array.from(seg.segment(text))
    .map((x) => x.segment.trim())
    .filter(Boolean);
}

function splitLongSentenceByWords(sentence, lang, maxTok) {
  const seg = new Intl.Segmenter(lang, { granularity: 'word' });
  const words = Array.from(seg.segment(sentence)).map((x) => x.segment);
  const out = [];
  let buf = '';
  for (const w of words) {
    const candidate = buf + w;
    if (buf.trim() && countTokens(candidate.trim()) > maxTok) {
      out.push(buf.trim());
      buf = w.trimStart();
    } else {
      buf = candidate;
    }
  }
  if (buf.trim()) out.push(buf.trim());
  return out;
}

/**
 * Cleanly pack paragraphs/sentences into chunks <= MAX_TOKENS.
 * - Snaps to whole sentences (never mid-word or mid-grapheme)
 * - Uses 1-sentence overlap ONLY when splitting inside a single long prose block
 */
function chunkProseBlocks(blocks, lang, { targetTokens = TARGET_TOKENS, maxTokens = MAX_TOKENS, overlapSentence = true } = {}) {
  const units = [];
  for (const blk of blocks) {
    const cleanBlk = normalizeText(blk);
    if (!cleanBlk) continue;
    if (countTokens(cleanBlk) <= maxTokens) {
      units.push(cleanBlk);
    } else {
      const sents = splitSentences(cleanBlk, lang);
      for (const s of sents) {
        if (countTokens(s) <= maxTokens) {
          units.push(s);
        } else {
          units.push(...splitLongSentenceByWords(s, lang, maxTokens));
        }
      }
    }
  }

  const chunks = [];
  let cur = [];
  for (let i = 0; i < units.length; i++) {
    const u = units[i];
    const joined = cur.length ? `${cur.join('\n')}\n${u}` : u;
    const tok = countTokens(joined);
    if (cur.length > 0 && (tok > maxTokens || (tok > targetTokens && cur.length >= 2))) {
      chunks.push(cur.join('\n').trim());
      const last = cur[cur.length - 1];
      // Overlap 1 sentence only if it fits cleanly and isn't huge
      if (
        overlapSentence &&
        countTokens(last) <= 45 &&
        countTokens(`${last}\n${u}`) <= maxTokens &&
        !/^[a-z,.;:!?\u0B82\u0BBE-\u0BCD]/.test(last)
      ) {
        cur = [last, u];
      } else {
        cur = [u];
      }
    } else {
      cur.push(u);
    }
  }
  if (cur.length > 0) {
    const tail = cur.join('\n').trim();
    if (
      chunks.length > 0 &&
      countTokens(tail) < 40 &&
      countTokens(`${chunks[chunks.length - 1]}\n${tail}`) <= maxTokens
    ) {
      chunks[chunks.length - 1] = `${chunks[chunks.length - 1]}\n${tail}`;
    } else {
      chunks.push(tail);
    }
  }
  return chunks;
}

// ---------------- Math Extraction (Chapter-Merged, Clean Unicode) ----------------
const PUA_MAP = {
  '\uF020': ' ',
  '\uF028': '(',
  '\uF029': ')',
  '\uF02B': '+',
  '\uF02D': '-',
  '\uF02E': '.',
  '\uF031': '',
  '\uF032': '',
  '\uF033': '',
  '\uF034': '',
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
  s = s.replace(/[\uE000-\uF8FF]/g, (ch) => (ch in PUA_MAP ? PUA_MAP[ch] : ' '));
  s = s
    .replace(/\bReprint\s+20\d{2}-\d{2}\b/gi, '')
    .replace(/\bR\s*EAL\s+N\s*UMBERS\b/g, '')
    .replace(/\bP\s*OLYNOMIALS\b/g, '')
    .replace(/\bA\s*RITHMETIC\s+P\s*ROGRESSIONS\b/g, '')
    .replace(/\bM\s*ATHEMATICS\b/g, '')
    .replace(new RegExp(`^\\s*${pageNum}\\s+`), '')
    .replace(new RegExp(`\\s+${pageNum}\\s*$`), '')
    .replace(/^\s*\d{1,2}\s+(?=\d+\.\d+\s)/, '')
    .replace(/\s+/g, ' ')
    .replace(/\*?\s*Not from the examination point of view\.?/gi, '')
    .replace(/\s+/g, ' ')
    .trim();
  return s;
}

function detectMathChapter(pageNum) {
  if (pageNum <= 9) return { code: 'c01', name: 'Chapter 1: Real Numbers' };
  if (pageNum <= 23) return { code: 'c02', name: 'Chapter 2: Polynomials' };
  return { code: 'c05', name: 'Chapter 5: Arithmetic Progressions' };
}

const MATH_SECTION_TITLES = [
  ['1.1', '1.1 Introduction'],
  ['1.2', '1.2 The Fundamental Theorem of Arithmetic'],
  ['1.3', '1.3 Revisiting Irrational Numbers'],
  ['1.4', '1.4 Summary'],
  ['2.1', '2.1 Introduction'],
  ['2.2', '2.2 Geometrical Meaning of the Zeroes of a Polynomial'],
  ['2.3', '2.3 Relationship between Zeroes and Coefficients of a Polynomial'],
  ['2.4', '2.4 Summary'],
  ['5.1', '5.1 Introduction'],
  ['5.2', '5.2 Arithmetic Progressions'],
  ['5.3', '5.3 nth Term of an AP'],
  ['5.4', '5.4 Sum of First n Terms of an AP'],
  ['5.5', '5.5 Summary'],
];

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
  // Group pages by chapter, then split by known section titles so problems/proofs stay intact across page breaks
  const byChapter = new Map();
  for (const p of pages) {
    if (!byChapter.has(p.chapter.code)) {
      byChapter.set(p.chapter.code, { chapter: p.chapter, pages: [] });
    }
    byChapter.get(p.chapter.code).pages.push(p);
  }

  const chunks = [];
  for (const [chCode, group] of byChapter.entries()) {
    const chNum = chCode.replace('c0', '');
    const chSections = MATH_SECTION_TITLES.filter(([num]) => num.startsWith(`${chNum}.`));

    // Build full chapter text with page markers
    const tagged = group.pages.map((p) => ({ page: p.page, text: p.text }));
    const mergedText = tagged.map((t) => `[PAGE:${t.page}] ${t.text}`).join(' ');

    // Find section split positions
    const splits = [];
    for (const [, fullTitle] of chSections) {
      const idx = mergedText.indexOf(fullTitle);
      if (idx !== -1) splits.push({ idx, title: fullTitle });
    }
    splits.sort((a, b) => a.idx - b.idx);

    const sections = [];
    if (splits.length === 0) {
      sections.push({ title: group.chapter.name, body: mergedText });
    } else {
      for (let i = 0; i < splits.length; i++) {
        const start = splits[i].idx;
        const end = i + 1 < splits.length ? splits[i + 1].idx : mergedText.length;
        sections.push({ title: splits[i].title, body: mergedText.slice(start, end).trim() });
      }
    }

    sections.forEach((sec, sIdx) => {
      const pageMatches = [...sec.body.matchAll(/\[PAGE:(\d+)\]/g)].map((m) => parseInt(m[1], 10));
      const startPage = pageMatches[0] || group.pages[0].page;

      // Split into semantic blocks at Example / Theorem / Solution / EXERCISE boundaries
      const cleanSec = sec.body
        .replace(/\[PAGE:\d+\]\s*/g, ' ')
        .replace(/\s+(?=(?:Example\s+\d+|Solution\s*:|Theorem\s+\d+\.\d+|Proof\s*:|EXERCISE\s+\d+\.\d+))/g, '\n\n')
        .trim();

      const blocks = cleanSec.split(/\n\n+/);
      const secChunks = chunkProseBlocks(blocks, 'en', { overlapSentence: true });

      secChunks.forEach((part, pIdx) => {
        const secCode = `s${String(sIdx + 1).padStart(2, '0')}`;
        const partSuffix = secChunks.length > 1 ? `_p${pIdx + 1}` : '';
        chunks.push({
          chunk_id: `math10_${chCode}_${secCode}${partSuffix}`,
          chapter: group.chapter.name,
          section: sec.title,
          heading_path: `Class 10 Maths > ${group.chapter.name} > ${sec.title} (Page ${startPage})`,
          page: startPage,
          content_language: 'en',
          text: part,
        });
      });
    });
  }
  return chunks;
}

// ---------------- Tamil Extraction (Clean Paragraph & Heading Structure) ----------------
const TAMIL_PDF_PAGE_RANGES = {
  11801: [1, 1], 11802: [2, 3], 11803: [4, 7], 11804: [8, 9],
  11805: [10, 13], 11806: [14, 16], 11807: [16, 18], 11808: [19, 21],
  11809: [22, 22], 11810: [23, 27], 11811: [28, 28], 11812: [29, 30],
  11813: [31, 34], 11814: [35, 37], 11815: [38, 40], 11816: [41, 44],
  11817: [45, 45], 11818: [46, 50], 11819: [51, 52], 11820: [53, 54],
  11821: [55, 57], 11822: [58, 60], 11823: [66, 70], 11824: [61, 65],
  11825: [63, 65], 11826: [66, 70],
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
    .replace(/[ \t]+/g, ' ')
    .trim();
}

function isTamilBoilerplate(line) {
  if (!line) return true;
  if (/^(Prev Page|Next Page|Posted On|Home\s*\||Skip to content)/i.test(line)) return true;
  if (/10th Tamil\s*:|Questions with Answers|Tamil Medium School Samacheer|தமிழ்நாடு பள்ளி சமச்சீர் புத்தகங்கள்/i.test(line)) return true;
  if (/^10 ஆம் வகுப்பு தமிழ்\s*[:|]/i.test(line)) return true;
  if (/^(இயல்\s*\d+\s*\|.*10th Tamil|கேள்விகள் மற்றும் பதில்கள்\s*-\s*இயல்)/i.test(line)) return true;
  if (/^(Answer\.?|Question\s*\d*)$/i.test(line)) return true;
  if (!/[\u0B80-\u0BFF]/.test(line)) return true;
  return false;
}

const TAMIL_SUBHEADING_RE =
  /^(?:நுழையும்\s*முன்|நூல்\s*வெளி|யார்\s*இவர்\??|தெரியுமா\??|சொல்லும்\s*பொருளும்:?|பாடலின்\s*பொருள்|இலக்கணக்?\s*குறிப்பு|பகுபத\s*உறுப்பிலக்கணம்|பலவுள்\s*தெரிக\.?|குறுவினா|சிறுவினா|நெடுவினா|கற்பவை\s*கற்றபின்)$/;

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
    const chCode = item.id <= 11808 ? 'c01' : item.id <= 11816 ? 'c02' : 'c03';
    const chName =
      chCode === 'c01'
        ? 'இயல் 1: அமுத ஊற்று'
        : chCode === 'c02'
          ? 'இயல் 2: உயிரின் ஓசை'
          : 'இயல் 3: கூட்டாஞ்சோறு';

    const lines = item.raw_content.split(/\r?\n/);
    let sectionTitle = `பாடப்பகுதி ${idx + 1}`;
    const subGroups = [{ subTitle: null, paras: [] }];
    const allCleanParas = [];

    for (const raw of lines) {
      const t = raw.trim();
      if (!t) continue;
      if (/^(Related Articles|Comments|Leave a Reply|Tags:|Copyright|Post Views)/i.test(t)) break;

      const hMatch = t.match(/^(#{1,4})\s+(.+)$/);
      if (hMatch) {
        const cleaned = cleanTamilMarkdownLine(hMatch[2]);
        if (!isTamilBoilerplate(cleaned)) {
          if (hMatch[1].length === 1) {
            sectionTitle = cleaned;
          } else {
            subGroups.push({ subTitle: cleaned, paras: [cleaned] });
            allCleanParas.push(cleaned);
          }
        }
        continue;
      }

      const cleaned = cleanTamilMarkdownLine(t);
      if (isTamilBoilerplate(cleaned)) continue;
      allCleanParas.push(cleaned);

      if (TAMIL_SUBHEADING_RE.test(cleaned)) {
        subGroups.push({ subTitle: cleaned, paras: [cleaned] });
      } else {
        subGroups[subGroups.length - 1].paras.push(cleaned);
      }
    }

    if (allCleanParas.length === 0) return;

    const fileName = `ta_${chCode}_${String(idx + 1).padStart(2, '0')}.txt`;
    const fileContent = `# ${chName} > ${sectionTitle}\n\n${allCleanParas.join('\n\n')}\n`;
    fs.writeFileSync(path.join(TAMIL_DIR, fileName), fileContent, 'utf8');
    combinedSections.push(fileContent);

    // Merge any heading-only subGroup (< 40 tokens) into the next subGroup so no orphan 10-token headings exist
    for (let g = 0; g < subGroups.length - 1; g++) {
      const sg = subGroups[g];
      const txt = sg.paras.join('\n').trim();
      if (sg.paras.length > 0 && countTokens(txt) < 40) {
        subGroups[g + 1].paras = [...sg.paras, ...subGroups[g + 1].paras];
        sg.paras = [];
      }
    }

    // Chunk each subtopic independently (0 overlap across subheadings/sidebars)
    const sectionChunks = [];
    for (const sg of subGroups) {
      if (sg.paras.length === 0) continue;
      const parts = chunkProseBlocks(sg.paras, 'ta', { overlapSentence: true });
      for (const part of parts) {
        sectionChunks.push({ subTitle: sg.subTitle, text: part });
      }
    }

    const pageRange = TAMIL_PDF_PAGE_RANGES[item.id] || [1, 1];
    sectionChunks.forEach((sc, pIdx) => {
      const partSuffix = sectionChunks.length > 1 ? `_p${pIdx + 1}` : '';
      const pdfPage = interpolatePage(pageRange, pIdx, sectionChunks.length);
      const subSuffix = sc.subTitle ? ` > ${sc.subTitle}` : '';
      chunks.push({
        chunk_id: `tamil10_${chCode}_s${String(idx + 1).padStart(2, '0')}${partSuffix}`,
        chapter: chName,
        section: sectionTitle,
        heading_path: `Class 10 Tamil > ${chName} > ${sectionTitle}${subSuffix} (Page ${pdfPage})`,
        page: pdfPage,
        content_language: 'ta',
        text: sc.text,
      });
    });
  });

  fs.writeFileSync(TAMIL_COMBINED_OUT, combinedSections.join('\n---\n\n'), 'utf8');
  return chunks;
}

// ---------------- Atomic Q&A Chunking (Never Split Q from A) ----------------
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
  const inScope = raw.split('PART 3:')[0];
  const sections = inScope.split(/^##\s+/m).slice(1);
  const chunks = [];

  sections.forEach((sec, sIdx) => {
    const lines = sec.split(/\r?\n/);
    const chapterTitle = (lines[0] || 'Q&A').trim();
    const pdfPage = inferEvalPdfPage(chapterTitle, lang);

    // Group into atomic Q+A pairs
    const pairs = [];
    let curQ = null;
    for (const l of lines.slice(1)) {
      const t = l.trim();
      if (!t || /^=+$/.test(t) || /^PART\s+\d+:/i.test(t)) continue;
      if (/^(?:Q|BB)\d+\.\s+/.test(t)) {
        if (curQ) pairs.push(curQ);
        curQ = t;
      } else if (curQ) {
        curQ += '\n' + t;
      }
    }
    if (curQ) pairs.push(curQ);

    // Pack 1-2 complete Q&A pairs per chunk <= MAX_TOKENS (0 overlap across Q&As)
    const packed = [];
    let buf = '';
    for (const pair of pairs) {
      if (countTokens(pair) > MAX_TOKENS) {
        if (buf) {
          packed.push(buf);
          buf = '';
        }
        // Keep Question prefix if an exceptionally long single Q&A must split
        const subParts = chunkProseBlocks([pair], lang, { overlapSentence: false });
        packed.push(...subParts);
      } else if (buf && countTokens(`${buf}\n\n${pair}`) > MAX_TOKENS) {
        packed.push(buf);
        buf = pair;
      } else {
        buf = buf ? `${buf}\n\n${pair}` : pair;
      }
    }
    if (buf) packed.push(buf);

    packed.forEach((part, pIdx) => {
      const partSuffix = packed.length > 1 ? `_p${pIdx + 1}` : '';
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

// ---------------- Tamil Synonyms (Mini-Chunks of 2-3 Related Words) ----------------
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
  let buf = [];
  let idx = 1;
  const flush = () => {
    if (buf.length === 0) return;
    chunks.push({
      chunk_id: `tamil10_syn_s${String(idx).padStart(3, '0')}`,
      chapter: 'தமிழ் இணைச்சொற்கள் மற்றும் பொருள் (250 சொற்கள்)',
      section: 'Synonyms & Meanings',
      heading_path: 'Tamil Vocabulary > Synonyms & Meanings (250 Words)',
      page: idx,
      content_language: 'ta',
      text: buf.join('\n').normalize('NFC'),
    });
    idx++;
    buf = [];
  };

  for (const l of lines) {
    const candidate = [...buf, l].join('\n');
    // Max 3 words per mini-chunk and <= 180 tokens so embeddings stay sharp
    if (buf.length >= 3 || (buf.length > 0 && countTokens(candidate) > 180)) {
      flush();
    }
    buf.push(l);
  }
  flush();

  return { chunks, entries };
}

// ---------------- Quality Gates ----------------
function validateChunks(chunks, packName) {
  const errors = [];
  let maxTok = 0;
  let totalTok = 0;

  for (const c of chunks) {
    const tok = countTokens(c.text);
    totalTok += tok;
    if (tok > maxTok) maxTok = tok;

    if (tok > 240) {
      errors.push(`${c.chunk_id}: exceeds 240 tokens (${tok})`);
    }
    if (/^[a-z]{2,}/.test(c.text)) {
      errors.push(`${c.chunk_id}: starts with lowercase ASCII word: "${c.text.slice(0, 30)}"`);
    }
    if (/^[\u0B82\u0BBE-\u0BCD]/.test(c.text)) {
      errors.push(`${c.chunk_id}: starts with Tamil combining mark: "${c.text.slice(0, 30)}"`);
    }
    if (/^(?:Answer|விடை)\b/.test(c.text)) {
      errors.push(`${c.chunk_id}: starts with orphaned Answer/விடை`);
    }
    if (/(?:Q|BB)\d+\.\s*$/.test(c.text)) {
      errors.push(`${c.chunk_id}: ends with orphaned Q/BB number`);
    }
    if (/10th Tamil\s*:|Questions with Answers|Reprint\s+20/i.test(c.text)) {
      errors.push(`${c.chunk_id}: contains scraped boilerplate`);
    }
  }

  const avgTok = Math.round((totalTok / chunks.length) * 10) / 10;
  console.log(
    `[Quality Gate: ${packName}] chunks=${chunks.length}, avg_tokens=${avgTok}, max_tokens=${maxTok}, failures=${errors.length}`
  );
  if (errors.length > 0) {
    console.error('Sample errors:\n' + errors.slice(0, 10).join('\n'));
    throw new Error(`Quality gate failed for ${packName} with ${errors.length} errors`);
  }
}

// ---------------- Lesson Metadata (Lesson Name, Page Range, Author) ----------------
const TAMIL_LESSON_META = [
  { chapter: 'இயல் 1: அமுத ஊற்று', match: 'அன்னை மொழியே', lesson_name: 'கவிதைப்பேழை: அன்னை மொழியே', author: 'பாவலரேறு பெருஞ்சித்திரனார்', page: 2, page_range: '2-3' },
  { chapter: 'இயல் 1: அமுத ஊற்று', match: 'தமிழ்ச்சொல் வளம்', lesson_name: 'உரைநடை: தமிழ்ச்சொல் வளம்', author: 'தேவநேயப் பாவாணர்', page: 4, page_range: '4-7' },
  { chapter: 'இயல் 1: அமுத ஊற்று', match: 'இரட்டுற மொழிதல்', lesson_name: 'கவிதைப்பேழை: இரட்டுற மொழிதல்', author: 'சந்தக்கவிமணி தமிழழகனார்', page: 8, page_range: '8-9' },
  { chapter: 'இயல் 1: அமுத ஊற்று', match: 'உரைநடையின் அணிநலன்கள்', lesson_name: 'துணைப்பாடம்: உரைநடையின் அணிநலன்கள்', author: 'எழில்முதல்வன் (மா. இராமலிங்கம்)', page: 10, page_range: '10-13' },
  { chapter: 'இயல் 1: அமுத ஊற்று', match: 'எழுத்து, சொல்', lesson_name: 'இலக்கணம்: எழுத்து, சொல்', author: 'தமிழ்நாடு பாடநூல் கழகம்', page: 14, page_range: '14-16' },

  { chapter: 'இயல் 2: உயிரின் ஓசை', match: 'கேட்கிறதா என் குரல்', lesson_name: 'உரைநடை: கேட்கிறதா என் குரல்!', author: 'தமிழ்நாடு பாடநூல் கழகம்', page: 23, page_range: '23-27' },
  { chapter: 'இயல் 2: உயிரின் ஓசை', match: 'காற்றே வா', lesson_name: 'கவிதைப்பேழை: காற்றே வா!', author: 'மகாகவி பாரதியார்', page: 28, page_range: '28' },
  { chapter: 'இயல் 2: உயிரின் ஓசை', match: 'முல்லைப்பாட்டு', lesson_name: 'கவிதைப்பேழை: முல்லைப்பாட்டு', author: 'நப்பூதனார்', page: 29, page_range: '29-30' },
  { chapter: 'இயல் 2: உயிரின் ஓசை', match: 'புயலிலே ஒரு தோணி', lesson_name: 'துணைப்பாடம்: புயலிலே ஒரு தோணி', author: 'ப. சிங்காரம்', page: 31, page_range: '31-34' },
  { chapter: 'இயல் 2: உயிரின் ஓசை', match: 'தொகைநிலைத் தொடர்கள்', lesson_name: 'இலக்கணம்: தொகைநிலைத் தொடர்கள்', author: 'தமிழ்நாடு பாடநூல் கழகம்', page: 35, page_range: '35-37' },

  { chapter: 'இயல் 3: கூட்டாஞ்சோறு', match: 'விருந்து போற்றுதும்', lesson_name: 'உரைநடை: விருந்து போற்றுதும்!', author: 'தமிழ்நாடு பாடநூல் கழகம்', page: 46, page_range: '46-50' },
  { chapter: 'இயல் 3: கூட்டாஞ்சோறு', match: 'காசிக்காண்டம்', lesson_name: 'கவிதைப்பேழை: காசிக்காண்டம்', author: 'அதிவீரராம பாண்டியர்', page: 51, page_range: '51-52' },
  { chapter: 'இயல் 3: கூட்டாஞ்சோறு', match: 'மலைபடுகடாம்', lesson_name: 'கவிதைப்பேழை: மலைபடுகடாம்', author: 'பெருங்கௌசிகனார்', page: 53, page_range: '53-54' },
  { chapter: 'இயல் 3: கூட்டாஞ்சோறு', match: 'கோபல்லபுரத்து மக்கள்', lesson_name: 'துணைப்பாடம்: கோபல்லபுரத்து மக்கள்', author: 'கி. ராஜநாராயணன்', page: 55, page_range: '55-57' },
  { chapter: 'இயல் 3: கூட்டாஞ்சோறு', match: 'தொகாநிலைத் தொடர்கள்', lesson_name: 'இலக்கணம்: தொகாநிலைத் தொடர்கள்', author: 'தமிழ்நாடு பாடநூல் கழகம்', page: 58, page_range: '58-60' },
  { chapter: 'இயல் 3: கூட்டாஞ்சோறு', match: 'திருக்குறள்', lesson_name: 'வாழ்வியல்: திருக்குறள்', author: 'திருவள்ளுவர்', page: 66, page_range: '66-70' },
];

const MATH_LESSON_META = [
  { chapter: 'Chapter 1: Real Numbers', match: 'Chapter 1: Real Numbers', lesson_name: 'Real Numbers (1.1 Introduction, 1.2 Fundamental Theorem of Arithmetic, 1.3 Revisiting Irrational Numbers, 1.4 Summary)', author: 'NCERT (National Council of Educational Research and Training)', page: 1, page_range: '1-9' },
  { chapter: 'Chapter 2: Polynomials', match: 'Chapter 2: Polynomials', lesson_name: 'Polynomials (2.1 Introduction, 2.2 Geometrical Meaning of Zeroes, 2.3 Relationship between Zeroes and Coefficients, 2.4 Summary)', author: 'NCERT (National Council of Educational Research and Training)', page: 10, page_range: '10-23' },
  { chapter: 'Chapter 5: Arithmetic Progressions', match: 'Chapter 5: Arithmetic Progressions', lesson_name: 'Arithmetic Progressions (5.1 Introduction, 5.2 Arithmetic Progressions, 5.4 Sum of First n Terms, 5.5 Summary)', author: 'NCERT (National Council of Educational Research and Training)', page: 24, page_range: '24-47' },
];

function lookupMeta(c, metaList) {
  const sec = c.section || '';
  const ch = c.chapter || '';
  for (const m of metaList) {
    if (sec.includes(m.match) || ch.includes(m.match)) {
      return { lesson_name: m.lesson_name, author: m.author, page_range: m.page_range };
    }
  }
  return {
    lesson_name: sec || ch,
    author: c.content_language === 'ta' ? 'தமிழ்நாடு பாடநூல் கழகம்' : 'NCERT',
    page_range: String(c.page || 1),
  };
}

function buildMetaChunks(metaList, prefix, headingBase, lang) {
  const chunks = [];
  for (let i = 0; i < metaList.length; i++) {
    const m = metaList[i];
    const text =
      lang === 'ta'
        ? `பாடம் (Lesson): ${m.lesson_name}\nஇயல்: ${m.chapter}\nஆசிரியர் (Author): ${m.author}\nபக்க எண் (Page): ${m.page_range}`
        : `Chapter / Lesson: ${m.chapter} — ${m.lesson_name}\nAuthor / Publisher: ${m.author}\nPage Number: ${m.page_range}`;
    chunks.push({
      chunk_id: `${prefix}_${String(i + 1).padStart(2, '0')}`,
      chapter: m.chapter,
      section: lang === 'ta' ? 'பாடம், ஆசிரியர், பக்க எண்' : 'Lesson, Author & Page',
      heading_path: `${headingBase} > ${m.chapter} > ${m.lesson_name} (Page ${m.page_range})`,
      page: m.page,
      page_range: m.page_range,
      lesson_name: m.lesson_name,
      author: m.author,
      content_language: lang,
      text,
    });
  }
  return chunks;
}

// ---------------- SQLite Writer ----------------
function buildSqlitePack(allChunks, { outPath, packId, includeMathGlossary = false, synEntries = [], queries = [], metaList = [] }) {
  for (const c of allChunks) {
    if (!c.author || !c.lesson_name || !c.page_range) {
      const m = lookupMeta(c, metaList);
      c.author = c.author || m.author;
      c.lesson_name = c.lesson_name || m.lesson_name;
      c.page_range = c.page_range || m.page_range;
    }
  }
  validateChunks(allChunks, path.basename(outPath));

  if (fs.existsSync(outPath)) fs.unlinkSync(outPath);
  const db = new DatabaseSync(outPath);

  db.exec(`
    CREATE TABLE chunks(
      chunk_id TEXT PRIMARY KEY,
      chapter TEXT,
      section TEXT,
      lesson_name TEXT,
      author TEXT,
      heading_path TEXT,
      page INTEGER,
      page_range TEXT,
      content_language TEXT,
      text TEXT
    );
    CREATE TABLE lesson_index(
      id INTEGER PRIMARY KEY AUTOINCREMENT,
      chapter TEXT,
      lesson_name TEXT,
      author TEXT,
      page_start INTEGER,
      page_range TEXT,
      content_language TEXT
    );
    CREATE VIRTUAL TABLE chunks_fts USING fts5(
      text,
      heading_path,
      author,
      lesson_name,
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

  const insertLesson = db.prepare(
    'INSERT INTO lesson_index (chapter, lesson_name, author, page_start, page_range, content_language) VALUES (?, ?, ?, ?, ?, ?)'
  );
  const lang = includeMathGlossary ? 'en' : 'ta';
  for (const m of metaList) {
    insertLesson.run(m.chapter, m.lesson_name, m.author, m.page, m.page_range, lang);
  }

  const insertChunk = db.prepare(
    'INSERT INTO chunks (chunk_id, chapter, section, lesson_name, author, heading_path, page, page_range, content_language, text) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)'
  );
  const insertVec = db.prepare('INSERT INTO chunk_vec (chunk_id, embedding) VALUES (?, ?)');
  const zeroVec = Buffer.from(new Float32Array(384).buffer);
  const hasher = crypto.createHash('sha256');

  db.exec('BEGIN');
  for (const c of allChunks) {
    insertChunk.run(
      c.chunk_id,
      c.chapter,
      c.section,
      c.lesson_name,
      c.author,
      c.heading_path,
      c.page,
      c.page_range,
      c.content_language,
      c.text
    );
    insertVec.run(c.chunk_id, zeroVec);
    hasher.update(`${c.chunk_id}|${c.text}\n`);
  }
  db.exec('COMMIT');

  db.exec('INSERT INTO chunks_fts(rowid, text, heading_path, author, lesson_name) SELECT rowid, text, heading_path, author, lesson_name FROM chunks;');

  const findChunk = (kw, lang) => {
    const row = db
      .prepare('SELECT chunk_id FROM chunks WHERE content_language = ? AND text LIKE ? LIMIT 1')
      .get(lang, `%${kw}%`);
    if (row) return row.chunk_id;
    const fb = db.prepare('SELECT chunk_id FROM chunks WHERE content_language = ? LIMIT 1').get(lang);
    return fb ? fb.chunk_id : '';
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
    glossaryTerms.push([e.term, 'ta', `${e.meanLine} | இணைச்சொற்கள்: ${e.synLine}`, findChunk(e.term, 'ta')]);
  }

  const insertGloss = db.prepare('INSERT INTO glossary (term, language, meaning_en, chunk_id) VALUES (?, ?, ?, ?)');
  for (const g of glossaryTerms) insertGloss.run(...g);

  const sha256 = hasher.digest('hex');
  const metaRows = [
    ['pack_id', packId],
    ['version', '2.0.0'],
    ['embedder_id', 'pending:granite-97m-r2-onnx (CLS, normalized, no_prefix, 384d)'],
    ['chunking_version', 'token_semantic_v2'],
    ['target_tokens', String(TARGET_TOKENS)],
    ['max_tokens', String(MAX_TOKENS)],
    ['unicode_normalization', 'NFC'],
    ['schema_version', '1'],
    ['sha256', sha256],
  ];
  const insertMeta = db.prepare('INSERT INTO meta (key, value) VALUES (?, ?)');
  for (const [k, v] of metaRows) insertMeta.run(k, v);

  const cCount = db.prepare('SELECT COUNT(*) AS n FROM chunks').get().n;
  const fCount = db.prepare('SELECT COUNT(*) AS n FROM chunks_fts').get().n;
  const vCount = db.prepare('SELECT COUNT(*) AS n FROM chunk_vec').get().n;
  console.log(`=== ${path.basename(outPath)} (${packId}) ===`);
  console.log(`Row counts -> chunks: ${cCount}, chunks_fts: ${fCount}, chunk_vec: ${vCount}, glossary: ${glossaryTerms.length}`);

  for (const q of queries) {
    const hits = db
      .prepare('SELECT c.chunk_id FROM chunks_fts f JOIN chunks c ON c.rowid = f.rowid WHERE chunks_fts MATCH ? LIMIT 2')
      .all(q);
    console.log(`FTS5 "${q}" ->`, hits.map((h) => h.chunk_id).join(', '));
  }
  console.log('SHA256:', sha256, '\n');
  db.close();
}

async function main() {
  console.log(`Building token-aware SQLite packs (target=${TARGET_TOKENS} tokens, max=${MAX_TOKENS} tokens)...`);
  const mathPages = await extractMathPages();
  const mathChunks = buildMathChunks(mathPages);
  const tamilChunks = extractTamilChapters();
  const tamilEvalChunks = extractEvalChunks(TAMIL_EVAL_TXT, 'tamil10_eval', 'Class 10 Tamil', 'ta');
  const mathEvalChunks = extractEvalChunks(MATH_EVAL_TXT, 'math10_eval', 'Class 10 Maths', 'en');
  const { chunks: synChunks, entries: synEntries } = extractTamilSynonyms(TAMIL_SYN_TXT);

  const mathMetaChunks = buildMetaChunks(MATH_LESSON_META, 'math10_meta', 'Class 10 Maths', 'en');
  const tamilMetaChunks = buildMetaChunks(TAMIL_LESSON_META, 'tamil10_meta', 'Class 10 Tamil', 'ta');

  const allMath = [...mathMetaChunks, ...mathChunks, ...mathEvalChunks];
  const allTamil = [...tamilMetaChunks, ...tamilChunks, ...tamilEvalChunks, ...synChunks];

  buildSqlitePack(allMath, {
    outPath: MATH_SQLITE_OUT,
    packId: 'tn_std10_math_v1',
    includeMathGlossary: true,
    synEntries: [],
    metaList: MATH_LESSON_META,
    queries: ['Euclid', 'Fundamental Theorem', 'polynomial', 'arithmetic progression', 'HCF'],
  });

  buildSqlitePack(allTamil, {
    outPath: TAMIL_SQLITE_OUT,
    packId: 'tn_std10_tamil_v1',
    includeMathGlossary: false,
    synEntries,
    metaList: TAMIL_LESSON_META,
    queries: ['அன்னை', 'விருந்து', 'விரிச்சி', 'சூரியன்', 'திருக்குறள்'],
  });
}

main().catch((err) => {
  console.error(err);
  process.exit(1);
});
