import fs from 'node:fs';

/**
 * Clean common legacy/OCR Tamil PDF artifacts:
 * 1. Collapse repeated Tamil vowel signs & virama (், ா..ௌ)
 * 2. Remove stray virama (்) immediately after an already-halanted consonant
 * 3. Join spaces between isolated Tamil letters/marks
 * 4. Apply NFC Unicode normalization
 */
export function cleanTamilText(input) {
  let s = input.normalize('NFC');

  // 1. Collapse repeated Tamil combining marks (e.g., ைை -> ை, ொொ -> ொ, ்் -> ்)
  s = s.replace(/([\u0BBE-\u0BCD])\1+/g, '$1');

  // 2. Remove stray virama after an already-halanted consonant + consonant (e.g., ன்்ப -> ன்ப)
  s = s.replace(/([\u0B95-\u0BB9]\u0BCD[\u0B95-\u0BB9])\u0BCD(?=[\u0B80-\u0BFF])/g, '$1');

  // 3. Join spaces between single Tamil characters (e.g., "வ ரு வ தால்" -> "வருவதால்")
  for (let i = 0; i < 4; i++) {
    s = s.replace(
      /(^|[\s.,;!?])([\u0B80-\u0BFF][\u0BBE-\u0BCD]?)\s+(?=[\u0B80-\u0BFF])/gm,
      '$1$2'
    );
  }

  // 4. Clean multiple spaces and normalize NFC
  return s.replace(/[ \t]+/g, ' ').normalize('NFC').trim();
}

// CLI mode: node clean_tamil_text.mjs <input.txt> <output.txt>
if (process.argv[1] && process.argv[1].endsWith('clean_tamil_text.mjs')) {
  const [, , inPath, outPath] = process.argv;
  if (inPath && outPath) {
    const raw = fs.readFileSync(inPath, 'utf8');
    const cleaned = raw
      .split(/\r?\n/)
      .map((line) => cleanTamilText(line))
      .join('\n');
    fs.writeFileSync(outPath, cleaned, 'utf8');
    console.log(`Cleaned ${inPath} -> ${outPath}`);
  } else {
    const sample =
      'நான்கு திசையிலும் நான் நான் வீசுகின்ற திசைைையக் கொொண்டும் தமிழர்கள் எனக்குப் பெெயர் ட்டியுள்ளனர். கிழக்கு என்்பதற்குக் குணக்கு என்னும் பெயருமுண்டு. கிழக்கிலிருந்து வீசும்போது நான் கொொண்ட்டல் எனப்்படுகிறேன். கடல் பகுதிக்கு மேலுள்்ள மழைமேகங்்களைச் சுமந்து வ ரு வ தால் மழைக் ்கா ற் று எனப்்படுகிறேன்.';
    console.log('Sample cleaned:\n' + cleanTamilText(sample));
  }
}
