import { DatabaseSync } from 'node:sqlite';

const db = new DatabaseSync('textbook_pack.sqlite', { readOnly: true });

console.log('=== TABLES & ROW COUNTS ===');
for (const t of ['chunks', 'chunks_fts', 'chunk_vec', 'glossary', 'meta']) {
  const n = db.prepare(`SELECT COUNT(*) AS n FROM ${t}`).get().n;
  console.log(`${t}: ${n}`);
}

console.log('\n=== META ===');
console.table(db.prepare('SELECT * FROM meta').all());

console.log('=== GLOSSARY ===');
console.table(db.prepare('SELECT * FROM glossary').all());

console.log('=== SAMPLE MATH CHUNKS (en) ===');
console.table(
  db
    .prepare(
      "SELECT chunk_id, page, content_language AS lang, substr(heading_path,1,45) AS heading, length(text) AS len, substr(text,1,55) AS preview FROM chunks WHERE content_language='en' LIMIT 3"
    )
    .all()
);

console.log('=== SAMPLE TAMIL CHUNKS (ta) ===');
console.table(
  db
    .prepare(
      "SELECT chunk_id, page, content_language AS lang, substr(heading_path,1,45) AS heading, length(text) AS len, substr(text,1,55) AS preview FROM chunks WHERE content_language='ta' LIMIT 3"
    )
    .all()
);

console.log('=== CHUNK_VEC BLOB CHECK ===');
console.log(
  db
    .prepare(
      'SELECT chunk_id, length(embedding) AS bytes FROM chunk_vec LIMIT 2'
    )
    .all()
);

db.close();
